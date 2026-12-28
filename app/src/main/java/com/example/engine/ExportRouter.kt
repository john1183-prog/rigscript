package com.example.engine

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.example.data.AmplitudeSettings
import com.example.data.ProjectDef
import kotlinx.coroutines.CancellationException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Chooses the export backend for one export and applies the fallback rules (WP1.3). The decisions themselves are the
 * pure, tested ones in [ExportBackendPlan]; this object only runs them:
 *
 *  - the renderer setting and the stored GLES verdict pick Canvas or GLES ([ExportBackendPlan.resolve]);
 *  - a GLES failure is classified by stage and answered as [ExportBackendPlan.onGlesFailure] says: `AUTO` runs Canvas
 *    instead (the result carries a visible warning) and may store `INELIGIBLE(reason)`; a forced `GLES` throws
 *    [GlesFailure] so the caller can show the error and offer "Retry with Canvas".
 *
 * Cancellation always propagates; nothing here swallows it.
 */
object ExportRouter {

    private const val TAG = "ExportRouter"

    private fun secondsSince(startedMs: Long): Double = (SystemClock.elapsedRealtime() - startedMs) / 1000.0

    /** One export-log line per file (P0.2). Fail-soft: [ExportLogFile.append] swallows its own problems. */
    private fun logExports(context: Context, results: List<ExportResult>, retry: String, seconds: Double) {
        runCatching {
            val at = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date())
            ExportLogFile.append(context, results.map {
                ExportLog.Entry(at, it.location, it.renderer, it.encoder, it.width, it.height, it.fps, seconds, retry, it.timing)
            })
        }
    }

    /** What an export produced and which backend actually produced it. */
    class Outcome(val results: List<ExportResult>, val backend: Backend)

    /** A forced-GLES export failed; [decision] says what to show and whether to offer a Canvas retry. */
    class GlesFailure(val decision: ExportBackendPlan.FailureDecision, cause: Throwable?) :
        Exception(decision.message, cause)

    suspend fun export(
        context: Context,
        project: ProjectDef,
        keyframes: List<BakedKeyframe>,
        amplitudeSettings: AmplitudeSettings,
        store: GlesEligibilityStore,
        onProgress: (progress: Float, etaSec: Float?) -> Unit,
        /** Set by the "Retry with Canvas" path so the export log says so (P0.2). */
        retryNote: String? = null
    ): Outcome {
        val started = SystemClock.elapsedRealtime()
        val setting = project.exportSettings.renderer
        val choice = ExportBackendPlan.resolve(setting, store.state())
        Log.i(TAG, "Export renderer: ${choice.backend} (${choice.explanation})")

        if (choice.backend == Backend.CANVAS) {
            val results = VideoExporter.export(context, project, keyframes, amplitudeSettings, onProgress)
            logExports(context, results, retryNote ?: "none", secondsSince(started))
            return Outcome(results, Backend.CANVAS)
        }

        try {
            val results = GlesExporter.export(context, project, keyframes, amplitudeSettings, onProgress)
            logExports(context, results, retryNote ?: "none", secondsSince(started))
            return Outcome(results, Backend.GLES)
        } catch (e: CancellationException) {
            throw e
        } catch (e: GlesExporter.GlesExportException) {
            val decision = ExportBackendPlan.onGlesFailure(setting, e.stage, e.reason)
            Log.w(TAG, "GLES export failed at ${e.stage}: ${e.reason}", e)
            if (decision.recordIneligible) store.record(GlesState.Ineligible(e.reason))
            if (!decision.runCanvasInstead) throw GlesFailure(decision, e)

            // AUTO: the person still gets a video, and is told why it took the Canvas path.
            onProgress(0f, null)
            val glesSeconds = secondsSince(started)
            val canvasStarted = SystemClock.elapsedRealtime()
            val results = VideoExporter.export(context, project, keyframes, amplitudeSettings, onProgress)
            logExports(
                context, results,
                "auto fallback from GLES after ${String.format(Locale.ROOT, "%.1f", glesSeconds)} s: ${e.reason.take(160)}",
                secondsSince(canvasStarted)
            )
            return Outcome(
                results.map { it.copy(warnings = (listOf(decision.message) + it.warnings).distinct()) },
                Backend.CANVAS
            )
        }
    }
}
