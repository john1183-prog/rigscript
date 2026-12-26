package com.example.engine

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import androidx.core.content.FileProvider
import com.example.data.ProjectDef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * WP4.5: renders the review sheet of [ReviewSheetPlan] off-screen. The engine is set up exactly like [VideoExporter.export]'s
 * (same timeline, blinks, captions, overlays, camera reactions, acting context) and every frame goes through the same Canvas
 * renderer call, so a frame on the sheet is what the Canvas export draws at that time (the GLES path draws the same shared
 * resolver output). Frames are rendered at most 640 pixels on the long side: the sheet is for an AI and a human to read, and the
 * layout keeps the longest side of each PNG at or below 4096. Files go to the cache folder the FileProvider already shares.
 */
object ReviewSheetExporter {
    private const val LONG_SIDE = 640
    private const val SHEET_BACKGROUND = 0xFF202020.toInt()

    private fun poseChangeSize(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in 0 until min(a.size, b.size)) s += abs(b[i] - a[i])
        return s
    }

    /** Renders the sheet PNG(s) and review_prompt.txt into the cache folder and returns them (PNGs first). */
    suspend fun render(
        context: Context,
        project: ProjectDef,
        keyframes: List<BakedKeyframe>,
        amplitudeSettings: com.example.data.AmplitudeSettings
    ): List<File> = withContext(Dispatchers.Default) {
        val settings = project.exportSettings
        val aspect = if (settings.dualAspectExport) "9:16" else settings.aspectRatio
        val (w0, h0) = settings.dimensions(aspect)
        val shrink = min(1f, LONG_SIDE.toFloat() / max(w0, h0))
        val frameW = max(2, (w0 * shrink).roundToInt())
        val frameH = max(2, (h0 * shrink).roundToInt())

        val lastKf = keyframes.lastOrNull()
        val scriptEnd = if (lastKf != null) lastKf.timeSec + lastKf.duration else 0f
        val totalSec = ExportAudioPlan.totalSec(
            ExportAudioPlan.contentEndSec(scriptEnd, project.script.overlayLayers, project.audioDurationSec), project.audioDurationSec)
        val plan = ReviewSheetPlan.plan(
            project.script.events, project.script.overlayLayers,
            keyframes.map { it.timeSec to poseChangeSize(it.fromAngles, it.toAngles) },
            totalSec, frameW, frameH
        )

        val media = MediaImages(project.media, videoMaxSide = max(frameW, frameH))
        val paint = painter(context, project, keyframes, amplitudeSettings, aspect, frameW, frameH, totalSec, media)
        val frameBitmap = Bitmap.createBitmap(frameW, frameH, Bitmap.Config.ARGB_8888)
        val frameCanvas = Canvas(frameBitmap)

        val dir = File(context.cacheDir, "exports/review")
        dir.mkdirs()
        dir.listFiles()?.forEach { it.delete() }

        val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textSize = ReviewSheetPlan.LABEL_H * 0.5f
        }
        val files = ArrayList<File>()
        media.use { for (sheet in plan.sheets) {
            val sheetBitmap = Bitmap.createBitmap(sheet.layout.width, sheet.layout.height, Bitmap.Config.ARGB_8888)
            val sheetCanvas = Canvas(sheetBitmap)
            sheetCanvas.drawColor(SHEET_BACKGROUND)
            for ((i, slot) in sheet.slots.withIndex()) {
                currentCoroutineContext().ensureActive()
                val timeSec = slot.timeSec
                paint(frameCanvas, timeSec)
                val cell = sheet.layout.cells[i]
                val src = android.graphics.Rect(0, 0, frameW, frameH)
                val dst = android.graphics.Rect(cell.frame.x, cell.frame.y, cell.frame.right, cell.frame.bottom)
                sheetCanvas.drawBitmap(frameBitmap, src, dst, bitmapPaint)
                sheetCanvas.save()
                sheetCanvas.clipRect(cell.label.x, cell.label.y, cell.label.right, cell.label.bottom)
                sheetCanvas.drawText("%.1fs  %s".format(timeSec, slot.label), cell.label.x + 4f, cell.label.y + ReviewSheetPlan.LABEL_H * 0.7f, textPaint)
                sheetCanvas.restore()
            }
            val out = File(dir, sheet.fileName)
            out.outputStream().use { sheetBitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            sheetBitmap.recycle()
            files += out
        } }
        frameBitmap.recycle()
        val prompt = File(dir, "review_prompt.txt")
        prompt.writeText(ReviewSheetPlan.reviewPrompt(plan), Charsets.UTF_8)
        files += prompt
        files
    }

    /** One frame of the project at [timeSec], at most [longSide] pixels long: what the drawing screen draws over (L4.6). */
    suspend fun still(
        context: Context, project: ProjectDef, keyframes: List<BakedKeyframe>,
        amplitudeSettings: com.example.data.AmplitudeSettings, aspect: String, timeSec: Float, longSide: Int = 960
    ): Bitmap = withContext(Dispatchers.Default) {
        val (w0, h0) = project.exportSettings.dimensions(aspect)
        val shrink = min(1f, longSide.toFloat() / max(w0, h0))
        val w = max(2, (w0 * shrink).roundToInt())
        val h = max(2, (h0 * shrink).roundToInt())
        val totalSec = max(timeSec + 1f, project.audioDurationSec)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        MediaImages(project.media, videoMaxSide = max(w, h)).use { media ->
            painter(context, project, keyframes, amplitudeSettings, aspect, w, h, totalSec, media)(Canvas(bitmap), timeSec)
        }
        bitmap
    }

    /** Draws any moment of the project on a [frameW] by [frameH] canvas, as export does. */
    private suspend fun painter(
        context: Context, project: ProjectDef, keyframes: List<BakedKeyframe>,
        amplitudeSettings: com.example.data.AmplitudeSettings, aspect: String, frameW: Int, frameH: Int, totalSec: Float,
        media: MediaImages
    ): (Canvas, Float) -> Unit {
        val appearance = project.appearance
        @Suppress("DEPRECATION")
        val envelope: FloatArray = EnvelopeStore.readAmplitudeWithFallback(project.amplitudeEnvelopePath, project.amplitudeEnvelope)
        @Suppress("DEPRECATION")
        val mouthEnvelope: IntArray = EnvelopeStore.readMouthShapesWithFallback(project.mouthShapeEnvelopePath, project.mouthShapeEnvelope)
        val envFps = AmplitudeAnalyzer.AMPLITUDE_ANALYSIS_FPS
        val audioBands = BandProvider.ensureOrNull(context, project)

        val engine = PlaybackEngine().also {
            it.loadTimeline(keyframes)
            it.audioBands = audioBands
            it.amplitudeSettings = amplitudeSettings
            it.loadBlinkSchedule(project.script.blinkEvents, totalSec)
            it.loadFidgetSchedule(envelope, envFps)
            it.loadCaptions(TimelineCompiler.extractCaptions(project.script))
            it.loadOverlayLayers(TimelineCompiler.extractOverlayLayers(project.script))
            it.loadCameraReact(project.script.cameraReact)
            it.actingContext = com.example.engine.acting.ActingContext.create(
                appearance.actingIntensity, project.id, envelope, envFps, mouthShapes = mouthEnvelope,
                stage = com.example.engine.acting.ActingStage.of(
                    ExportAspect.fraction(aspect),
                    appearance.rootAnchorX, appearance.rootAnchorY, appearance.characterScale))
        }
        val renderer = RigRenderer()
        return { canvas, timeSec ->
            val envIdx = if (envelope.isNotEmpty()) (timeSec * envFps).toInt().coerceIn(0, envelope.size - 1) else -1
            val rawAmp = if (envIdx >= 0) envelope[envIdx] else 0f
            val mouth = if (envIdx >= 0 && mouthEnvelope.isNotEmpty()) mouthEnvelope[envIdx.coerceAtMost(mouthEnvelope.size - 1)] else MouthShape.CLOSED
            engine.seekToWithAmplitude(timeSec, rawAmp, mouth)
            renderer.draw(canvas, engine.renderAngles, appearance, frameW, frameH,
                forExport              = true,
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
                currentTimeSec         = timeSec,
                captionText            = engine.currentCaption,
                referenceOverlay       = null,
                referenceOverlayBitmap = null,
                overlays               = engine.currentOverlays,
                overrides              = engine.currentFigureOverrides,
                face                   = engine.renderFace,
                media                  = media)
        }
    }

    /** The share sheet intent for the rendered files (ACTION_SEND_MULTIPLE through the app's FileProvider). */
    fun shareIntent(context: Context, files: List<File>): Intent {
        val uris = ArrayList<Uri>(files.map { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", it) })
        val send = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, "Share review sheet")
    }
}
