package com.example.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import com.example.StartupClock
import com.example.data.AmplitudeSettings
import com.example.data.AnimScript
import com.example.data.AppJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import java.io.File

/**
 * L0.2: the performance group of the Self-test. It measures the numbers of [PerfReport] on this phone and writes
 * `perf_report.json` and `perf_summary.txt` beside `diagnostics_report.json`. The decisions (what is measured, how it
 * is written, what the numbers mean) are in [PerfReport]; this object only runs the measurements.
 *
 * NOT DEVICE-TESTED. It compiles in CI and nothing more is known; the first run on a phone is also the first run of
 * this glue. Rules kept here: a measurement that fails becomes a null number with a note, never an exception out of
 * [run] (cancellation always propagates); the performance group never changes the self-test verdict; the exports go
 * through the real [VideoExporter] and [GlesExporter] via [DiagnosticsRunner.exportFile] (bounded by its timeout).
 */
object PerfRunner {

    private const val TAG = "PerfRunner"

    class Outcome(val summary: String, val written: Boolean)

    suspend fun run(context: Context, dir: File, onLine: (String) -> Unit): Outcome {
        val app = context.applicationContext
        val reportDir = DiagnosticsRunner.reportDir(app)
        // A report of an earlier run must never be shared as this run's.
        runCatching {
            File(reportDir, PerfReport.FILE_JSON).delete()
            File(reportDir, PerfReport.FILE_TEXT).delete()
        }
        val values = LinkedHashMap<String, Double?>()
        val details = LinkedHashMap<String, Any?>()
        val notes = ArrayList<String>()
        val startedAt = DiagnosticsRunner.now()

        val first = StartupClock.firstFrameMs
        values[PerfReport.K_COLD] = if (first >= 0L) first.toDouble() else null
        if (first < 0L) notes += "Cold start: the first frame of this process was not recorded."
        else notes += "Cold start counts from process creation; force-stop the app and open it again just before the self-test for a fresh number."
        values[PerfReport.K_APK] = runCatching { PerfReport.bytesToMb(File(app.applicationInfo.sourceDir).length()) }.getOrNull()

        var script: AnimScript? = null
        var keyframes: List<BakedKeyframe> = emptyList()
        guarded(notes, "Fixture") {
            val s = AppJson.storage.decodeFromString<AnimScript>(PerfReport.perfScriptJson())
            keyframes = TimelineCompiler.compile(s) { StickFigureRig.BUILT_IN_POSE_INDEX[it] }
            script = s
        }
        val fixture = script
        if (fixture != null) {
            guarded(notes, "Preview frames") {
                onLine("Performance: drawing the fixture flat out (a 3-minute preview, 540x960)")
                withContext(Dispatchers.Default) { previewLoop(fixture, keyframes, values, details, notes) }
            }
            for (backend in listOf(Backend.CANVAS, Backend.GLES)) {
                guarded(notes, "${backend.name} export speed") {
                    currentCoroutineContext().ensureActive()
                    onLine("Performance: ${backend.name} export at 720p")
                    val x = measureExport(app, fixture, keyframes, backend, dir, details, notes)
                    values[if (backend == Backend.CANVAS) PerfReport.K_EXPORT_CANVAS else PerfReport.K_EXPORT_GLES] = x
                }
            }
        }

        val result = PerfReport.Result(startedAt, DiagnosticsRunner.appInfo(app), DiagnosticsRunner.deviceInfo(), values, details, notes)
        val text = PerfReport.summary(result)
        val written = try {
            reportDir.mkdirs()
            File(reportDir, PerfReport.FILE_TEXT).writeText(text, Charsets.UTF_8)
            File(reportDir, PerfReport.FILE_JSON).writeText(PerfReport.toJson(result), Charsets.UTF_8)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Performance report not written: ${e.message}")
            false
        }
        return Outcome(text, written)
    }

    private inline fun guarded(notes: MutableList<String>, what: String, block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "$what failed", e)
            notes += "$what failed: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    private suspend fun pssMb(): Double {
        System.gc()
        delay(150)
        System.gc()
        val info = Debug.MemoryInfo()
        Debug.getMemoryInfo(info)
        return PerfReport.kbToMb(info.totalPss)
    }

    /**
     * Steps the real engine at [PerfReport.PREVIEW_FPS] and draws each frame with the real renderer into an offscreen
     * bitmap of preview size, flat out, for the frames of a "3-minute preview" (or until the wall-clock cap). The first
     * frames are warm-up; the next [PerfReport.TIMED_FRAMES] give p50 and p95 of tick plus draw.
     */
    private suspend fun previewLoop(
        script: AnimScript,
        keyframes: List<BakedKeyframe>,
        values: MutableMap<String, Double?>,
        details: MutableMap<String, Any?>,
        notes: MutableList<String>
    ) {
        val project = DiagnosticsFixtures.visualProject(script, Backend.CANVAS.name, "720p", "perf")
        val appearance = project.appearance
        val loopSec = PerfReport.LOOP_SEC.toFloat()
        val engine = PlaybackEngine().also {
            it.loadTimeline(keyframes)
            it.amplitudeSettings = AmplitudeSettings()
            it.loadBlinkSchedule(script.blinkEvents, loopSec)
            it.loadFidgetSchedule(FloatArray(0), AmplitudeAnalyzer.AMPLITUDE_ANALYSIS_FPS)
            it.loadCaptions(TimelineCompiler.extractCaptions(script))
            it.loadOverlayLayers(TimelineCompiler.extractOverlayLayers(script), script.walkStyles)
            it.loadCameraReact(script.cameraReact)
            it.actingContext = com.example.engine.acting.ActingContext.create(
                appearance.actingIntensity, project.id, FloatArray(0), AmplitudeAnalyzer.AMPLITUDE_ANALYSIS_FPS,
                mouthShapes = IntArray(0),
                stage = com.example.engine.acting.ActingStage.of(
                    ExportAspect.fraction("9:16"), appearance.rootAnchorX, appearance.rootAnchorY, appearance.characterScale
                )
            )
        }
        val renderer = RigRenderer()
        val bitmap = Bitmap.createBitmap(PerfReport.PREVIEW_W, PerfReport.PREVIEW_H, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            fun drawFrame() {
                renderer.draw(canvas, engine.renderAngles, appearance, PerfReport.PREVIEW_W, PerfReport.PREVIEW_H,
                    mouthShape             = engine.currentMouthShape,
                    mouthOpenness          = engine.currentAmplitude,
                    expression             = engine.currentExpression,
                    eyeOpenness            = engine.currentEyeOpenness,
                    cameraZoom             = engine.currentCameraZoom,
                    cameraPanX             = engine.currentCameraPanX,
                    cameraPanY             = engine.currentCameraPanY,
                    cameraShakeIntensity   = engine.currentShakeIntensity,
                    hipBobNormalized       = engine.currentHipBobOffset,
                    skyColor               = engine.currentSkyColor,
                    groundColor            = engine.currentGroundColor,
                    horizonY               = engine.currentHorizonY,
                    sceneShape             = engine.currentSceneShape,
                    sceneAtmosphere        = engine.currentSceneAtmosphere,
                    currentTimeSec         = engine.currentTimeSec,
                    captionText            = engine.currentCaption,
                    referenceOverlay       = null,
                    referenceOverlayBitmap = null,
                    overlays               = engine.currentOverlays,
                    overrides              = engine.currentFigureOverrides,
                    face                   = engine.renderFace)
            }

            engine.seekTo(0f)
            drawFrame()
            values[PerfReport.K_PSS_LOAD] = pssMb()

            val dt = 1f / PerfReport.PREVIEW_FPS
            val loopFrames = PerfReport.framesPerLoop()
            val total = PerfReport.previewFrameCount()
            val timed = DoubleArray(PerfReport.TIMED_FRAMES)
            var timedCount = 0
            var drawn = 0
            val wallStart = SystemClock.elapsedRealtime()
            for (i in 0 until total) {
                if (i % 120 == 0) currentCoroutineContext().ensureActive()
                val t0 = System.nanoTime()
                if (i % loopFrames == 0) engine.seekTo(0f) else engine.tick(dt)
                drawFrame()
                val ns = System.nanoTime() - t0
                if (i >= PerfReport.WARMUP_FRAMES && timedCount < timed.size) timed[timedCount++] = PerfReport.nanosToMs(ns)
                drawn++
                if (SystemClock.elapsedRealtime() - wallStart > PerfReport.PREVIEW_WALL_CAP_MS) break
            }
            val wallSec = (SystemClock.elapsedRealtime() - wallStart) / 1000.0
            details["previewSize"] = "${PerfReport.PREVIEW_W}x${PerfReport.PREVIEW_H}"
            details["previewFps"] = PerfReport.PREVIEW_FPS
            details["previewFramesDrawn"] = drawn
            details["previewSecondsSimulated"] = drawn.toDouble() / PerfReport.PREVIEW_FPS
            details["previewWallSec"] = PerfReport.round2(wallSec)
            details["previewFramesTimed"] = timedCount
            details["gcBeforePss"] = true
            if (drawn < total) notes += "The preview stopped after $drawn of $total frames (wall-clock cap)."
            if (timedCount > 0) {
                val sample = timed.copyOf(timedCount)
                values[PerfReport.K_P50] = PerfReport.percentile(sample, 50.0)
                values[PerfReport.K_P95] = PerfReport.percentile(sample, 95.0)
            } else {
                notes += "No frame was timed."
            }
            values[PerfReport.K_PSS_PREVIEW] = pssMb()
        } finally {
            bitmap.recycle()
        }
    }

    /** Exports the fixture at 720p 9:16 on [backend] and returns content seconds made per second of work, or null. */
    private suspend fun measureExport(
        context: Context,
        script: AnimScript,
        keyframes: List<BakedKeyframe>,
        backend: Backend,
        dir: File,
        details: MutableMap<String, Any?>,
        notes: MutableList<String>
    ): Double? {
        val project = DiagnosticsFixtures.visualProject(script, backend.name, "720p", "perf")
        val ex = DiagnosticsRunner.exportFile(context, project, keyframes, backend, dir)
        val label = backend.name.lowercase()
        details["${label}ExportSec"] = PerfReport.round2(ex.elapsedMs / 1000.0)
        val path = ex.path
        if (ex.error != null || path == null) {
            notes += "${backend.name} export at 720p: ${ex.error ?: "no file"}"
            return null
        }
        val contentSec = DiagnosticsMedia.containerDurationSec(path)
        runCatching { File(path).delete() }
        details["${label}ContentSec"] = if (contentSec.isNaN()) null else PerfReport.round2(contentSec)
        val x = PerfReport.xRealtime(contentSec, ex.elapsedMs)
        if (x == null) notes += "${backend.name} export at 720p: the length of the file could not be read."
        return x
    }
}
