package com.example.engine

import com.example.engine.media.MediaCues
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import android.view.Surface
import androidx.core.content.FileProvider
import com.example.data.ProjectDef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.Future

/**
 * Result of one completed export output file.
 *
 * [uri]         A `content://` URI suitable for `ACTION_VIEW` / `ACTION_SEND` — works
 *               for both the MediaStore path (API 29+) and the FileProvider-wrapped
 *               legacy path (API 26-28).
 * [location]    Human-readable location, for display in the UI.
 * [aspectLabel] Which aspect ratio this file is ("9:16" or "16:9") — [export]
 *               always returns a list (one entry normally, two when
 *               [com.example.data.ExportSettings.dualAspectExport] is set),
 *               and the UI needs to label which file is which.
 */
data class ExportResult(
    val uri: Uri,
    val location: String,
    val aspectLabel: String,
    /** Things the export did NOT do as asked (a skipped sound-effect cue, a failed mix, ...), for the UI to show. */
    val warnings: List<String> = emptyList(),
    /** Evidence for the export log (P0.2): the backend, the encoder and the size that really produced the file. */
    val renderer: String = "",
    val encoder: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val fps: Int = 0,
    /** Where the time of the frame loop went, per frame (P1), for the export log. */
    val timing: String = ""
)

/**
 * Encodes the animation to an H.264/MP4 file (or, with
 * [com.example.data.ExportSettings.dualAspectExport], two files at once —
 * one per aspect ratio) and optionally muxes the source audio track
 * verbatim (no re-encoding, lossless, fast) or a mixed background-music/
 * sound-effect track (see [AudioMixer]).
 *
 * Each frame is drawn onto an off-screen [Bitmap] by the software Canvas. P1:
 * the bitmap then goes into the encoder's input surface through
 * [VideoSurfaceWriter] (the video hardware converts the colours) while the next
 * frame is drawn. A phone that cannot do that gets the older path: convert to
 * NV12 (YUV420SemiPlanar) in Kotlin, queue as a byte-buffer input, no EGL.
 *
 * Dual-aspect export is a genuine single-pass optimization, not two
 * sequential exports: [PlaybackEngine.seekToWithAmplitude] — the actual
 * timeline/pose/expression/camera/scene resolution — runs exactly once per
 * frame regardless of target count, and audio (verbatim copy or the mixed
 * track) is computed once and written into both outputs. Only the
 * per-target draw+YUV-convert+encode genuinely repeats, since two different
 * pixel grids are unavoidably two different encode jobs — see
 * [ExportTarget] and the loop in [export].
 *
 * Output location: API 29+ writes to the public `Movies/RigScript/` collection
 * via [MediaStore] (shows up in Gallery/Files immediately, no permission needed).
 * API 26-28 writes to the legacy public Movies directory and requires
 * `WRITE_EXTERNAL_STORAGE` to be granted by the caller first — see
 * `EditorScreen`'s permission-request flow.
 */
object VideoExporter {

    private const val TAG  = "VideoExporter"
    private const val MIME = MediaFormat.MIMETYPE_VIDEO_AVC
    private const val TIMEOUT = 10_000L
    /** Frames measured before reporting an ETA — throughput from the first
     *  couple of frames (JIT warm-up, first-allocation overhead) tends to
     *  undershoot steady-state, so a too-early estimate would read as overly
     *  pessimistic and then visibly jump. */
    private const val MIN_FRAMES_FOR_ETA = 10

    /**
     * All per-output-file mutable state for one aspect ratio's encode job.
     * [export] creates one of these per target (one normally, two for dual
     * export) and drives them together from a single shared frame loop.
     */
    private class ExportTarget(
        val aspectLabel: String,
        val width: Int,
        val height: Int,
        val output: OutputTarget,
        val encoder: MediaCodec,
        val muxer: MediaMuxer,
        val encoderName: String = "",
        /** P1: the encoder's input surface; null on the CPU path. */
        val inputSurface: Surface? = null
    ) {
        /** With surface input two bitmaps take turns: the next frame is drawn while the last one is still being encoded. */
        val bitmaps = Array(if (inputSurface != null) 2 else 1) { Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) }
        val canvases = Array(bitmaps.size) { Canvas(bitmaps[it]) }
        /** The writer's work on each bitmap, if it may still be reading it. */
        val pending = arrayOfNulls<Future<*>>(bitmaps.size)
        val pixels = IntArray(if (inputSurface == null) width * height else 0)
        val nv12   = ByteArray(if (inputSurface == null) width * height * 3 / 2 else 0)
        val bufferInfo = MediaCodec.BufferInfo()
        var videoTrackIdx      = -1
        var audioTrackIdx      = -1
        var muxerStarted       = false
        var encoderReleased    = false
        var muxerReleased      = false
        /** The encoder's end-of-stream output has been taken. It comes once, and either drain may be the one to take it. */
        var sawEndOfStream     = false
    }

    // ── Public API ────────────────────────────────────────────────────────────

    /** The GPU input failed (setup or a frame): the export is run again on the CPU path. */
    private class GpuInputFailed(cause: Throwable) : Exception(cause.message ?: cause.javaClass.simpleName, cause)

    /** How frames reach the encoder (P1). AUTO times both once per size on this phone and keeps the faster. */
    enum class ColourPath { AUTO, GPU, CPU }

    /**
     * GPU and CPU force a path (the emulator speed test compares them). On the GPU path any failure restarts the whole
     * export on the CPU path, so a phone that cannot do it still gets its video.
     */
    suspend fun export(
        context: Context,
        project: ProjectDef,
        keyframes: List<BakedKeyframe>,
        amplitudeSettings: com.example.data.AmplitudeSettings = com.example.data.AmplitudeSettings(),
        onProgress: (progress: Float, etaSec: Float?) -> Unit,
        outputDir: File? = null,
        colourPath: ColourPath = ColourPath.AUTO
    ): List<ExportResult> {
        val settings = project.exportSettings
        val (width, height) = settings.dimensions(if (settings.dualAspectExport) "9:16" else settings.aspectRatio)
        val useGpu = when (colourPath) {
            ColourPath.GPU -> true
            ColourPath.CPU -> false
            ColourPath.AUTO -> withContext(Dispatchers.Default) {
                VideoColourProbe.preferGpu(context, width, height, settings.fps, settings.bitrateMbps * 1_000_000)
            }
        }
        val measured = if (colourPath == ColourPath.AUTO) VideoColourProbe.measured(context, width, height) else null
        fun noted(results: List<ExportResult>) =
            if (measured == null) results else results.map { it.copy(timing = "${it.timing}; measured $measured") }
        if (useGpu) {
            try {
                return noted(exportFrames(context, project, keyframes, amplitudeSettings, onProgress, outputDir, gpuInput = true))
            } catch (e: GpuInputFailed) {
                Log.w(TAG, "GPU input failed, exporting on the CPU path: ${e.message}", e)
                if (colourPath == ColourPath.AUTO) VideoColourProbe.gpuFailed(context, width, height)
                onProgress(0f, null)
                return exportFrames(context, project, keyframes, amplitudeSettings, onProgress, outputDir, gpuInput = false)
                    .map { it.copy(timing = "GPU input failed (${e.message?.take(120)}); ${it.timing}") }
            }
        }
        return noted(exportFrames(context, project, keyframes, amplitudeSettings, onProgress, outputDir, gpuInput = false))
    }

    private suspend fun exportFrames(
        context: Context,
        project: ProjectDef,
        keyframes: List<BakedKeyframe>,
        amplitudeSettings: com.example.data.AmplitudeSettings,
        onProgress: (progress: Float, etaSec: Float?) -> Unit,
        outputDir: File?,
        gpuInput: Boolean
    ): List<ExportResult> = withContext(Dispatchers.Default) {

        val settings   = project.exportSettings
        val fps        = settings.fps
        val bitrate    = settings.bitrateMbps * 1_000_000
        val appearance = project.appearance

        val aspectsToExport: List<String> =
            if (settings.dualAspectExport) listOf("9:16", "16:9") else listOf(settings.aspectRatio)

        // Duration = max(script length, actual audio length) + 1s tail. If the
        // audio runs longer than the scripted pose changes, the figure holds its
        // final pose (with idle/talk motion still active) for the remainder
        // instead of the export being truncated.
        val lastKf    = keyframes.lastOrNull()
        val scriptEnd = if (lastKf != null) lastKf.timeSec + lastKf.duration else 0f
        // L4.4: a video made of pictures and sounds lasts as long as the last of them.
        val contentEnd = ExportAudioPlan.contentEndSec(scriptEnd, project.script.overlayLayers, project.audioDurationSec)
        val totalSec  = ExportAudioPlan.totalSec(contentEnd, project.audioDurationSec)
        val totalFrames = (totalSec * fps).toInt().coerceAtLeast(1)

        // The narration's envelope at 30 fps (independent of the export FPS), the band analysis for audioReact (WP3.7), and on top
        // of both the imported sounds that drive them (L4.7b). Waits for any analysis; without one, everything resolves as before.
        val heard = AudioInputs.load(context, project)
        val envelope = heard.envelope
        val mouthEnvelope = heard.mouthShapes
        val envFps = AmplitudeAnalyzer.AMPLITUDE_ANALYSIS_FPS
        val audioBands = heard.bands

        val engine = PlaybackEngine().also {
            it.loadTimeline(keyframes)
            it.audioBands = audioBands
            it.amplitudeSettings = amplitudeSettings
            it.loadBlinkSchedule(project.script.blinkEvents, totalSec)
            it.loadFidgetSchedule(envelope, envFps)
            it.loadCaptions(TimelineCompiler.extractCaptions(project.script))
            it.loadOverlayLayers(TimelineCompiler.extractOverlayLayers(project.script), project.script.walkStyles)
            it.loadCameraReact(project.script.cameraReact)
            it.actingContext = com.example.engine.acting.ActingContext.create(
                appearance.actingIntensity, project.id, envelope, envFps, mouthShapes = mouthEnvelope,
                stage = com.example.engine.acting.ActingStage.of(
                    ExportAspect.stageFraction(settings.dualAspectExport, settings.aspectRatio),
                    appearance.rootAnchorX, appearance.rootAnchorY, appearance.characterScale))
        }
        // One shared renderer instance across all targets — safe because targets
        // are drawn sequentially within a single thread here, not concurrently.
        // (The "never a shared singleton" rule on RigRenderer is specifically
        // about preview and export running on DIFFERENT threads at the same
        // time; that doesn't apply between targets within one export call.)
        val renderer = RigRenderer()
        // L4.5: a video is read at no less than the largest target's long side.
        val media = MediaImages(project.media,
            videoMaxSide = aspectsToExport.maxOf { a -> settings.dimensions(a).let { maxOf(it.first, it.second) } })

        // V2 — reference overlay image decoded ONCE up front, shared by every
        // target — I/O + allocation must never happen inside the per-frame loop.
        val overlay = project.referenceOverlay
        val overlayBitmap: Bitmap? =
            if (overlay.type == com.example.data.ReferenceOverlay.OverlayType.IMAGE && overlay.imagePath != null)
                runCatching { BitmapFactory.decodeFile(overlay.imagePath) }.getOrNull()
            else null

        // WP1.1 — the audio, prepared ONCE and reused for every target below (see the class doc comment's
        // "single pass" explanation): narration passthrough, or a mix of narration, music and sound effects,
        // or nothing. ExportAudioPlan decides; every skipped cue or fallback becomes a warning on the result.
        val audio = ExportAudio.prepare(
            embedAudio    = settings.embedAudio,
            narrationPath = project.audioFilePath,
            music         = project.backgroundMusic,
            cues          = TimelineCompiler.extractSoundEffectCues(project.script),
            library       = project.soundEffects,
            bank          = project.audio,
            mediaSounds   = MediaCues.plan(project.script.overlayLayers, project.media),
            markers       = project.script.markers,
            totalSec      = totalSec,
            stillActive   = { isActive }
        )

        val builtTargets = ArrayList<ExportTarget>()
        val targets: List<ExportTarget> = try {
            aspectsToExport.map { aspect ->
                val (w, h) = settings.dimensions(aspect)
                val videoFormat = MediaFormat.createVideoFormat(MIME, w, h).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT,
                        if (gpuInput) MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
                        else MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar)
                    setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                    setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                    // 1 I-frame/sec was needlessly dense for a final shareable
                    // file with no scrubbing requirement of its own — every
                    // I-frame costs several times what a P-frame does for the
                    // same visual quality. 5s intervals free up bits for the
                    // encoder to spend on actual detail instead, which also
                    // helps the blockiness report above independent of the
                    // bitrate bump.
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 5)
                }
                // VBR lets the encoder spend more bits on genuinely complex
                // frames (a particle burst, a scene change) and fewer on
                // simple ones, rather than a flat per-frame budget starving
                // exactly the moments most likely to look blocky at a flat
                // rate. Checked against actual encoder capabilities rather
                // than assumed — there's no device in this loop to verify
                // an unsupported mode fails gracefully rather than throwing.
                val codecList = MediaCodecList(MediaCodecList.REGULAR_CODECS)
                val encoderName = codecList.findEncoderForFormat(videoFormat)
                val supportsVbr = encoderName?.let { name ->
                    runCatching {
                        codecList.codecInfos.first { it.name == name }
                            .getCapabilitiesForType(MIME)
                            .encoderCapabilities
                            .isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
                    }.getOrDefault(false)
                } ?: false
                if (supportsVbr) {
                    videoFormat.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
                }
                if (gpuInput) {
                    // Set after the encoder lookup above, which is strict about colour keys. BT.601 limited range is what
                    // the CPU path's NV12 coefficients produce, so both paths give the same colours.
                    videoFormat.setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT601_PAL)
                    videoFormat.setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
                }
                val encoder = MediaCodec.createEncoderByType(MIME)
                var createdOutput: OutputTarget? = null
                var inputSurface: Surface? = null
                try {
                    try {
                        encoder.configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                        if (gpuInput) inputSurface = encoder.createInputSurface()
                        encoder.start()
                    } catch (e: Exception) {
                        if (gpuInput) throw GpuInputFailed(e)
                        throw e
                    }

                    val labelSuffix = if (aspectsToExport.size > 1) "_${aspect.replace(":", "x")}" else ""
                    val output = OutputTarget.create(context, project.projectName + labelSuffix, outputDir)
                    createdOutput = output
                    val muxer  = output.openMuxer()

                    ExportTarget(aspect, w, h, output, encoder, muxer, runCatching { encoder.name }.getOrDefault(""), inputSurface)
                        .also { builtTargets += it }
                } catch (e: Throwable) {
                    // This target failed half-built: release its own encoder and partial output file.
                    runCatching { encoder.stop() }
                    runCatching { encoder.release() }
                    runCatching { inputSurface?.release() }
                    createdOutput?.let { o -> runCatching { o.abort(context) } }
                    throw e
                }
            }
        } catch (e: Throwable) {
            // WP0.5: the targets built before the failure (encoder started, output file created) would
            // otherwise leak, because the `finally` below only covers a build that succeeded.
            for (t in builtTargets) {
                t.bitmaps.forEach { it.recycle() }
                runCatching { t.encoder.stop() }
                runCatching { t.encoder.release() }
                runCatching { t.inputSurface?.release() }
                runCatching { t.muxer.release() }
                runCatching { t.output.abort(context) }
            }
            runCatching { media.close() }
            throw e
        }

        fun startMuxerIfNeeded(t: ExportTarget) {
            if (!t.muxerStarted) {
                t.videoTrackIdx = t.muxer.addTrack(t.encoder.outputFormat)
                t.audioTrackIdx = audio.addTrack(t.muxer)
                t.muxer.start(); t.muxerStarted = true
            }
        }

        /** Non-blocking drain — called once per rendered frame per target to keep each encoder's output queue from backing up. */
        fun drainAvailable(t: ExportTarget): Boolean {
            while (true) {
                val outIdx = t.encoder.dequeueOutputBuffer(t.bufferInfo, 0)
                when {
                    outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> return false
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> startMuxerIfNeeded(t)
                    outIdx >= 0 -> {
                        val isConfig = t.bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (!isConfig && t.muxerStarted && t.bufferInfo.size > 0) {
                            t.muxer.writeSampleData(t.videoTrackIdx, t.encoder.getOutputBuffer(outIdx)!!, t.bufferInfo)
                        }
                        t.encoder.releaseOutputBuffer(outIdx, false)
                        if (t.bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            t.sawEndOfStream = true
                            return true
                        }
                    }
                }
            }
        }

        /** Blocking variant used only for the final drain, where we must wait for EOS. */
        fun drainUntilEndOfStream(t: ExportTarget) {
            // The drain after the last frame may already have taken it: waiting again would fail a finished export after 30 s.
            if (t.sawEndOfStream) return
            var idle = 0
            while (true) {
                val outIdx = t.encoder.dequeueOutputBuffer(t.bufferInfo, TIMEOUT)
                // WP0.5 (B3): an encoder that never signals end of stream would otherwise hang the export
                // for good. 3000 empty polls of 10 ms is 30 seconds without a single output buffer.
                if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    check(++idle < 3000) { "Encoder did not signal end of stream within 30 seconds" }
                } else {
                    idle = 0
                }
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> startMuxerIfNeeded(t)
                    outIdx >= 0 -> {
                        val isConfig = t.bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (!isConfig && t.muxerStarted && t.bufferInfo.size > 0) {
                            t.muxer.writeSampleData(t.videoTrackIdx, t.encoder.getOutputBuffer(outIdx)!!, t.bufferInfo)
                        }
                        t.encoder.releaseOutputBuffer(outIdx, false)
                        if (t.bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                }
            }
        }

        /**
         * Queues one frame of NV12 data to [t]'s encoder. EOS must be signalled
         * via [MediaCodec.BUFFER_FLAG_END_OF_STREAM] on the last buffer —
         * signalEndOfInputStream() is only valid for Surface-input mode.
         */
        fun queueFrame(t: ExportTarget, data: ByteArray, presentationTimeUs: Long, isEos: Boolean) {
            var inIdx = -1; var attempts = 0
            while (inIdx < 0) {
                inIdx = t.encoder.dequeueInputBuffer(TIMEOUT)
                if (inIdx < 0) {
                    drainAvailable(t)
                    check(++attempts < 500) { "Encoder stalled: no input buffer became available" }
                }
            }
            val inputBuffer = t.encoder.getInputBuffer(inIdx)!!
            inputBuffer.clear()
            // WP0.5: an input buffer smaller than one frame would make put() throw a BufferOverflowException
            // with no hint of the cause. KEY_MAX_INPUT_SIZE is not set on the encoder format: for encoders it
            // is only a hint, and its effect cannot be verified without devices.
            check(data.size <= inputBuffer.remaining()) {
                "Encoder input buffer too small for one frame: the frame is ${data.size} bytes, " +
                    "the buffer holds ${inputBuffer.remaining()}"
            }
            inputBuffer.put(data)
            t.encoder.queueInputBuffer(inIdx, 0, data.size, presentationTimeUs,
                if (isEos) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
        }

        val audioWriteWarnings = ArrayList<String>()
        /** Writes the shared mixed/verbatim audio into [t]'s muxer — same source data, once per target, no re-decode/re-mix. */
        fun writeAudio(t: ExportTarget) {
            if (!t.muxerStarted || t.audioTrackIdx < 0) return
            audioWriteWarnings += audio.write(t.muxer, t.audioTrackIdx, (totalSec * 1_000_000L).toLong())
        }

        var overallSuccess = false
        var writer: VideoSurfaceWriter? = null
        /** Per-stage totals in ns: draw, wait for the writer, colour conversion, queue, drain (the last three CPU path). */
        var drawNs = 0L; var waitNs = 0L; var copyNs = 0L; var queueNs = 0L; var drainNs = 0L
        /** Runs a step of the GPU path; its failure means "use the CPU path". */
        fun <T> onGpu(step: () -> T): T = try {
            step()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw GpuInputFailed(e)
        }
        try {
            if (gpuInput) {
                val w = VideoSurfaceWriter(targets.map { it.inputSurface!! }, targets.map { it.width to it.height })
                writer = w
                onGpu { w.init() }
            }
            // ── Render + encode loop — ONE pass shared across all targets ─────
            // ensureActive() every 10 frames is the key fix for real cancellation.
            // Coroutine cancellation is cooperative — without a suspension/check
            // point inside this tight CPU loop, cancelExport() sets the flag but
            // the loop keeps running to completion. ensureActive() throws
            // CancellationException as soon as the flag is seen, propagating to
            // the finally block which releases every target's encoder/muxer and
            // aborts every target's output.
            val exportStartMs = System.currentTimeMillis()
            for (frameIdx in 0 until totalFrames) {
                if (frameIdx % 10 == 0) currentCoroutineContext().ensureActive()

                val timeSec = frameIdx.toFloat() / fps
                val envIdx  = if (envelope.isNotEmpty())
                    (timeSec * envFps).toInt().coerceIn(0, envelope.size - 1) else -1
                val rawAmp  = if (envIdx >= 0) envelope[envIdx] else 0f
                val mouth   = if (envIdx >= 0 && mouthEnvelope.isNotEmpty())
                    mouthEnvelope[envIdx.coerceAtMost(mouthEnvelope.size - 1)] else MouthShape.CLOSED

                // Timeline resolution — the expensive per-frame animation
                // computation — happens exactly ONCE here, not once per target.
                engine.seekToWithAmplitude(timeSec, rawAmp, mouth)
                val presentationTimeUs = frameIdx.toLong() * 1_000_000L / fps
                val isEos = frameIdx == totalFrames - 1
                // Resolved ONCE per frame, same reasoning as everything else
                // this comment block already covers — currentOverlays is a
                // computed property (re-walks every layer on each read), so
                // reading it once and reusing across targets avoids doing
                // that walk twice for dual-aspect export.
                // TIME-RESOLVED only, shared across every dual-aspect
                // target below — parenting (bone/group attachment) is
                // canvas-size-dependent and happens per-target inside
                // RigRenderer.draw itself. See OverlayResolver's doc comment.
                val timeResolvedOverlays = engine.currentOverlays
                // Also hoisted for the same reason as timeResolvedOverlays
                // above — a plain stored-field read (like currentAngles),
                // not per-target-dependent, so no reason to redo it per
                // dual-aspect target.
                val figureOverrides = engine.currentFigureOverrides

                for ((targetIndex, t) in targets.withIndex()) {
                    val slot = frameIdx % t.bitmaps.size
                    val waitStart = System.nanoTime()
                    t.pending[slot]?.let { f -> onGpu { writer!!.await(f) } }    // this bitmap has been uploaded
                    t.pending[slot] = null
                    val drawStart = System.nanoTime()
                    waitNs += drawStart - waitStart
                    renderer.draw(t.canvases[slot], engine.renderAngles, appearance, t.width, t.height,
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
                        referenceOverlay       = overlay,
                        referenceOverlayBitmap = overlayBitmap,
                        overlays               = timeResolvedOverlays,
                        overrides              = figureOverrides,
                        face                   = engine.renderFace,
                        media                  = media)
                    val drawn = System.nanoTime()
                    drawNs += drawn - drawStart

                    val w = writer
                    if (w != null) {
                        val future = w.submit(targetIndex, t.bitmaps[slot], frameIdx.toLong() * 1_000_000_000L / fps) { drainAvailable(t) }
                        t.pending[slot] = future
                        // the first frame is waited for, so a phone that cannot do this falls back before rendering more
                        if (frameIdx == 0) onGpu { w.await(future) }
                    } else {
                        t.bitmaps[0].getPixels(t.pixels, 0, t.width, 0, 0, t.width, t.height)
                        argbToNV12(t.pixels, t.width, t.height, t.nv12)
                        val converted = System.nanoTime()
                        queueFrame(t, t.nv12, presentationTimeUs, isEos)
                        val queued = System.nanoTime()
                        drainAvailable(t)
                        copyNs += converted - drawn
                        queueNs += queued - converted
                        drainNs += System.nanoTime() - queued
                    }
                }

                onProgress(frameIdx.toFloat() / totalFrames * 0.90f, computeEtaSec(frameIdx + 1, totalFrames, exportStartMs))
            }

            // ── Drain + audio + finish, per target ─────────────────────────────
            writer?.let { w ->
                val waitStart = System.nanoTime()
                for (t in targets) for (f in t.pending) f?.let { onGpu { w.await(it) } }
                waitNs += System.nanoTime() - waitStart
                for (t in targets) onGpu { t.encoder.signalEndOfInputStream() }
            }
            val loopMs = System.currentTimeMillis() - exportStartMs
            for (t in targets) {
                if (writer != null) onGpu { drainUntilEndOfStream(t) } else drainUntilEndOfStream(t)
                writeAudio(t)
            }
            onProgress(1f, 0f)

            for (t in targets) {
                t.encoder.stop(); t.encoder.release(); t.encoderReleased = true
                if (t.muxerStarted) { t.muxer.stop(); t.muxer.release(); t.muxerReleased = true }
                t.output.finish(context)
            }
            overallSuccess = true

            Log.i(TAG, "Exported $totalFrames frames x ${targets.size} target(s) -> " +
                targets.joinToString { it.output.location })

            fun perFrame(ns: Long) = String.format(Locale.ROOT, "%.1f", ns / 1e6 / totalFrames)
            val w = writer
            val timing = "ms per frame: total ${String.format(Locale.ROOT, "%.1f", loopMs.toDouble() / totalFrames)}, " +
                "draw ${perFrame(drawNs)}, " + if (w != null)
                "wait ${perFrame(waitNs)} | on the encode thread: upload ${perFrame(w.uploadNs)}, swap ${perFrame(w.swapNs)}, " +
                    "drain ${perFrame(w.afterNs)} (GPU input)"
            else "pixels+colour ${perFrame(copyNs)}, queue ${perFrame(queueNs)}, drain ${perFrame(drainNs)} (CPU input)"
            Log.i(TAG, timing)

            val warnings = (audio.allWarnings + audioWriteWarnings + media.problems()).distinct()
            targets.map { ExportResult(it.output.uri, it.output.location, it.aspectLabel, warnings, "CANVAS", it.encoderName, it.width, it.height, fps, timing) }

        } finally {
            writer?.release()      // first: it may still be reading a bitmap, and its EGL surfaces use the encoders'
            media.close()
            for (t in targets) {
                t.bitmaps.forEach { it.recycle() }
                // Release hardware resources if the success path didn't get there —
                // covers both cancellation (CancellationException) and unexpected errors.
                if (!t.encoderReleased) { runCatching { t.encoder.stop() }; runCatching { t.encoder.release() } }
                runCatching { t.inputSurface?.release() }
                if (t.muxerStarted && !t.muxerReleased) { runCatching { t.muxer.stop() }; runCatching { t.muxer.release() } }
                if (!overallSuccess) t.output.abort(context)
            }
        }

    } // end withContext(Dispatchers.Default)

    // ── GLES diagnostic (the debug buttons in the export panel) ───────────────────────────────────────────────

    /**
     * The debug "GLES export test": the real GLES backend ([GlesExporter]) on the active project, single aspect, for
     * [durationSec] seconds (the plain test is about 3 s; the stress test passes the project's full length), named
     * `<project>_gles_test` and labelled "GLES figure test". Since WP1.3 this is no longer a separate, narrower
     * implementation: it exercises exactly the code a GLES export uses (including the project's bitrate, VBR when the
     * encoder has it, and audio through [ExportAudio]). A failure comes back as [Result.failure] with the reason;
     * cancellation is rethrown so the caller can report it as a cancellation. WP1.6 moves the buttons under Diagnostics.
     */
    suspend fun exportGlesSmokeTest(
        context: Context,
        project: ProjectDef,
        keyframes: List<BakedKeyframe>,
        amplitudeSettings: com.example.data.AmplitudeSettings = com.example.data.AmplitudeSettings(),
        durationSec: Float = 3f,
        onProgress: ((progress: Float, etaSec: Float?) -> Unit)? = null
    ): Result<ExportResult> = try {
        Result.success(
            GlesExporter.export(
                context           = context,
                project           = project,
                keyframes         = keyframes,
                amplitudeSettings = amplitudeSettings,
                onProgress        = { progress, eta -> onProgress?.invoke(progress, eta) },
                limitSec          = durationSec,
                singleAspect      = true,
                nameSuffix        = "_gles_test",
                aspectLabel       = "GLES figure test"
            ).first()
        )
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }

    /**
     * Encapsulates where/how the encoded file is written, isolating the
     * API-29+ (MediaStore, scoped storage) vs API 26-28 (legacy public dir +
     * runtime permission + manual media-scan) code paths.
     */
    internal sealed class OutputTarget {
        abstract val uri: Uri
        abstract val location: String
        abstract fun openMuxer(): MediaMuxer
        abstract fun finish(context: Context)
        /** Called on cancellation or error — deletes the partial output cleanly. */
        abstract fun abort(context: Context)

        companion object {
            /**
             * [outputDir] (WP1.6b, diagnostics only) writes the file into that app-private directory instead of the
             * public Movies collection, so a self-test never fills the person's gallery. `null` is the old behaviour.
             */
            fun create(context: Context, projectName: String, outputDir: File? = null): OutputTarget {
                val safe = projectName.replace(Regex("[^a-zA-Z0-9_\\-]"), "_")
                val name = "${safe}_${System.currentTimeMillis()}.mp4"
                if (outputDir != null) return PrivateFileOutput(outputDir, name)
                return if (Build.VERSION.SDK_INT >= 29) MediaStoreOutput(context, name)
                       else LegacyFileOutput(context, name)
            }
        }
    }

    /** A file in an app-private directory (diagnostics): no MediaStore entry, no media scan, no permission. */
    private class PrivateFileOutput(dir: File, name: String) : OutputTarget() {
        private val file: File
        override val uri: Uri
        override val location: String

        init {
            dir.mkdirs()
            file = File(dir, name)
            location = file.absolutePath
            uri = Uri.fromFile(file)
        }

        override fun openMuxer(): MediaMuxer =
            MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

        override fun finish(context: Context) {}

        override fun abort(context: Context) {
            runCatching { file.delete() }
        }
    }

    /** API 29+: writes into the public Movies/RigScript collection via MediaStore. */
    private class MediaStoreOutput(context: Context, name: String) : OutputTarget() {
        override val uri: Uri
        override val location: String = "Movies/RigScript/$name"
        private val pfd: ParcelFileDescriptor

        init {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/RigScript")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("MediaStore insert failed")
            pfd = resolver.openFileDescriptor(uri, "w")
                ?: throw IllegalStateException("Could not open output descriptor")
        }

        override fun openMuxer(): MediaMuxer =
            MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

        override fun finish(context: Context) {
            val values = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
            context.contentResolver.update(uri, values, null, null)
            pfd.close()
        }

        override fun abort(context: Context) {
            runCatching { pfd.close() }
            runCatching { context.contentResolver.delete(uri, null, null) }
        }
    }

    /**
     * API 26-28: writes directly to the legacy public Movies directory.
     * Requires `WRITE_EXTERNAL_STORAGE` (declared with maxSdkVersion=28) granted
     * at runtime — the caller is responsible for requesting it before exporting.
     */
    private class LegacyFileOutput(context: Context, name: String) : OutputTarget() {
        private val file: File
        override val uri: Uri
        override val location: String

        init {
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "RigScript")
            dir.mkdirs()
            file = File(dir, name)
            location = file.absolutePath
            uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }

        override fun openMuxer(): MediaMuxer =
            MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

        override fun finish(context: Context) {
            MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), arrayOf("video/mp4"), null)
        }

        override fun abort(context: Context) {
            runCatching { file.delete() }
        }
    }

    // ── YUV conversion ────────────────────────────────────────────────────────

    /**
     * Converts a bulk-read ARGB pixel array to NV12 (YUV420SemiPlanar).
     * [pixels] must be filled with [Bitmap.getPixels] before calling.
     * Using getPixels() once per frame instead of getPixel() per pixel
     * eliminates ~400M JNI calls for a 7-minute 1080p export.
     */
    /**
     * Estimated seconds remaining, from ACTUAL measured throughput so far
     * (frames done / wall-clock elapsed) rather than a separate benchmark
     * pass — a dedicated pre-flight benchmark would either add its own time
     * to every export by re-rendering warm-up frames, or use a different code
     * path than the real render+encode loop and risk not matching its speed.
     * Returns null before [MIN_FRAMES_FOR_ETA] frames — see that constant's
     * doc comment for why.
     */
    internal fun computeEtaSec(framesDone: Int, totalFrames: Int, startMs: Long): Float? {
        if (framesDone < MIN_FRAMES_FOR_ETA) return null
        val elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
        val msPerFrame = elapsedMs.toFloat() / framesDone
        val framesLeft = (totalFrames - framesDone).coerceAtLeast(0)
        return (framesLeft * msPerFrame) / 1000f
    }

    /**
     * Converts [pixels] (ARGB, [w]x[h]) into NV12 in [out]. Single
     * synchronous loop — deliberately NOT parallelized across coroutines.
     *
     * A prior version split this into 4 row-chunks dispatched via
     * `async(Dispatchers.Default)`, reasoning this was the #1 export
     * bottleneck and could be sped up by parallelizing it. In practice it
     * was a regression: this is memory-bound work sharing one mobile
     * memory bus, which doesn't parallelize the way CPU-bound work does,
     * plus real coroutine dispatch/scheduling overhead on top of that.
     * Measured real-world effect: 30-60 minutes for an 8-minute video,
     * with device heating/freezing reported. Reverted to this simple loop,
     * matching the code at commit dc1c11d (V2_DECISIONS.md — "argbToNV12
     * performance regression").
     */
    internal fun argbToNV12(pixels: IntArray, w: Int, h: Int, out: ByteArray) {
        var yOff  = 0
        var uvOff = w * h
        for (row in 0 until h) {
            val rowBase = row * w
            for (col in 0 until w) {
                val p = pixels[rowBase + col]
                val r = (p shr 16) and 0xFF
                val g = (p shr  8) and 0xFF
                val b =  p         and 0xFF
                val y = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                out[yOff++] = y.coerceIn(0, 255).toByte()
                if (row % 2 == 0 && col % 2 == 0) {
                    val u = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                    val v = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                    out[uvOff++] = u.coerceIn(0, 255).toByte()
                    out[uvOff++] = v.coerceIn(0, 255).toByte()
                }
            }
        }
    }
}
