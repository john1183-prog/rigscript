package com.example.engine

import com.example.engine.media.MediaCues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import android.view.Surface
import com.example.data.AmplitudeSettings
import com.example.data.ExportSettings
import com.example.data.ProjectDef
import com.example.data.ReferenceOverlay
import com.example.engine.VideoExporter.OutputTarget
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * The GLES export backend (WP1.3): the same project, timeline, audio and output as [VideoExporter.export], drawn by
 * [GlesFrameRenderer] into the encoder's input surface instead of through a software Canvas.
 *
 * What it shares with the Canvas path (so the two cannot drift): the timeline resolution ([PlaybackEngine], once per
 * frame whatever the number of targets), the length (`ExportAudioPlan.totalSec`), the sizes (`ExportSettings.dimensions`),
 * the audio (`ExportAudio`: narration passthrough, a mix, or nothing, with warnings), the output files (`OutputTarget`),
 * progress and ETA, and cancellation. Differences that are on purpose: the encoder takes a surface (no NV12 conversion),
 * the colour standard is tagged BT.601 limited range so a hardware conversion matches the software one, and the bitrate is
 * clamped into the encoder's reported range (and the person is told).
 *
 * Dual aspect: ONE EGL context with one window surface per encoder input surface (see [GlesFrameRenderer]); each frame
 * resolves the timeline once, then builds and draws one [GlesFigureFrame] per target.
 *
 * Failures that belong to GLES are thrown as [GlesExportException] carrying the stage they happened at, so
 * [ExportRouter] can apply [ExportBackendPlan.onGlesFailure]. Cancellation is never wrapped. Failures that are not
 * GLES's (creating the output file, reading the project) propagate unchanged: Canvas would fail the same way.
 *
 * NOT device-tested: compiled by CI only. Every step that talks to MediaCodec or EGL is bounded (idle watchdog on the end
 * of stream wait, cancellation checks) and released in a `finally` that also runs after cancellation.
 */
object GlesExporter {

    private const val TAG = "GlesExporter"
    private const val MIME = MediaFormat.MIMETYPE_VIDEO_AVC

    /** Results of the encoder trials of this process (P0.1d); see [trialSize]. */
    private val trialCache = EncoderPlan.TrialCache()

    /** One poll of the encoder's output while waiting for the end of the stream. */
    private const val DEQUEUE_TIMEOUT_US = 10_000L

    /** 3000 empty polls of 10 ms: 30 seconds without a single output buffer (the same limit as the Canvas path). */
    private const val MAX_IDLE_POLLS = 3000

    /** A failure of the GLES backend itself, and when in the export it happened. */
    class GlesExportException(
        val stage: ExportBackendPlan.Stage,
        val reason: String,
        cause: Throwable? = null
    ) : Exception("GLES export failed at $stage: $reason", cause)

    /** Everything needed to open one encoder for one aspect, decided before anything is created. */
    private class TargetPlan(
        val aspect: String,
        val width: Int,
        val height: Int,
        val codecName: String,
        val format: MediaFormat,
        val notes: List<String>
    )

    /** All per-output state of one aspect, mirroring the Canvas path's `ExportTarget`. */
    private class Target(
        val aspect: String,
        val width: Int,
        val height: Int,
        val encoder: MediaCodec,
        val inputSurface: Surface
    ) {
        val bufferInfo = MediaCodec.BufferInfo()
        /** The figure is sized from the shorter side in portrait and from a 9:16 box in landscape (as in RigRenderer). */
        val figureScaleDim: Float = if (width < height) width.toFloat() else height * (9f / 16f)
        var output: OutputTarget? = null
        var muxer: MediaMuxer? = null
        var videoTrackIdx = -1
        var audioTrackIdx = -1
        var muxerStarted = false
        var encoderReleased = false
        var muxerReleased = false
    }

    /**
     * Exports [project] through GLES and returns one [ExportResult] per aspect.
     *
     * [limitSec] renders only that many seconds (the debug test); `null` renders the full length like Canvas.
     * [singleAspect] ignores `dualAspectExport` (the debug test). [nameSuffix] is appended to the file name and
     * [aspectLabel], when given, replaces the aspect text in the result. [outputDir] (diagnostics) writes into that
     * app-private directory instead of the public Movies collection.
     */
    suspend fun export(
        context: Context,
        project: ProjectDef,
        keyframes: List<BakedKeyframe>,
        amplitudeSettings: AmplitudeSettings = AmplitudeSettings(),
        onProgress: (progress: Float, etaSec: Float?) -> Unit,
        limitSec: Float? = null,
        singleAspect: Boolean = false,
        nameSuffix: String = "",
        aspectLabel: String? = null,
        outputDir: File? = null
    ): List<ExportResult> = withContext(Dispatchers.Default) {

        val settings = project.exportSettings
        val fps = settings.fps.coerceAtLeast(1)
        val appearance = project.appearance
        val aspects: List<String> =
            if (settings.dualAspectExport && !singleAspect) listOf("9:16", "16:9") else listOf(settings.aspectRatio)

        // Same length rule as the Canvas path: the longer of the script and the audio, plus a one second tail.
        val lastKf = keyframes.lastOrNull()
        val scriptEnd = if (lastKf != null) lastKf.timeSec + lastKf.duration else 0f
        // L4.4: a video made of pictures and sounds lasts as long as the last of them.
        val contentEnd = ExportAudioPlan.contentEndSec(scriptEnd, project.script.overlayLayers, project.audioDurationSec)
        val totalSec = limitSec ?: ExportAudioPlan.totalSec(contentEnd, project.audioDurationSec)
        val totalFrames = (totalSec * fps).toInt().coerceAtLeast(1)

        @Suppress("DEPRECATION")
        val envelope: FloatArray = EnvelopeStore.readAmplitudeWithFallback(
            project.amplitudeEnvelopePath, project.amplitudeEnvelope)
        @Suppress("DEPRECATION")
        val mouthEnvelope: IntArray = EnvelopeStore.readMouthShapesWithFallback(
            project.mouthShapeEnvelopePath, project.mouthShapeEnvelope)
        val envFps = AmplitudeAnalyzer.AMPLITUDE_ANALYSIS_FPS

        // WP3.7: audio-reactive overlays read the analysed loudness of the narration/music. Waits for the analysis (cached after the
        // first time); null when no layer reacts or no audio could be analysed, and then the overlays resolve exactly as before.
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
                    ExportAspect.stageFraction(settings.dualAspectExport, settings.aspectRatio),
                    appearance.rootAnchorX, appearance.rootAnchorY, appearance.characterScale))
        }

        // Decoded once, shared by every target: I/O never happens inside the per-frame loop.
        val overlay = project.referenceOverlay
        val overlayBitmap: Bitmap? =
            if (overlay.type == ReferenceOverlay.OverlayType.IMAGE && overlay.imagePath != null)
                runCatching { BitmapFactory.decodeFile(overlay.imagePath) }.getOrNull()
            else null

        // L4.5: a video is read at no less than the largest target's long side.
        val media = MediaImages(project.media,
            videoMaxSide = aspects.maxOf { a -> settings.dimensions(a).let { maxOf(it.first, it.second) } })

        val targets = ArrayList<Target>()
        var renderer: GlesFrameRenderer? = null
        var success = false
        try {
            // ── PROBE: can this device encode these sizes from a surface at all? Nothing is created yet. ──────
            val plans: List<TargetPlan> = guard(ExportBackendPlan.Stage.PROBE) { aspects.map { planTarget(settings, it, fps) } }

            // ── INIT: encoders with input surfaces, then ONE EGL context with a surface per encoder. ──────────
            guard(ExportBackendPlan.Stage.INIT) {
                for (p in plans) {
                    val encoder = MediaCodec.createByCodecName(p.codecName)
                    val surface: Surface = try {
                        encoder.configure(p.format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                        val created = encoder.createInputSurface()
                        try {
                            encoder.start()
                        } catch (e: Throwable) {
                            runCatching { created.release() }
                            throw e
                        }
                        created
                    } catch (e: Throwable) {
                        runCatching { encoder.stop() }
                        runCatching { encoder.release() }
                        throw e
                    }
                    targets += Target(p.aspect, p.width, p.height, encoder, surface)
                }
                val r = GlesFrameRenderer(targets.map { it.inputSurface })
                renderer = r          // assigned before init(), so a failing init is still released below
                r.init()
            }
            val glRenderer = renderer!!

            // Audio is prepared once and written into every target (the Canvas path's single-pass rule). It is not
            // GLES's business: a problem here is reported by ExportAudio as warnings, not as a GLES failure.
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

            // Output files and muxers. Not a GLES failure either (a full disk fails Canvas the same way).
            for (t in targets) {
                val labelSuffix = if (aspects.size > 1) "_${t.aspect.replace(":", "x")}" else ""
                val out = OutputTarget.create(context, project.projectName + labelSuffix + nameSuffix, outputDir)
                t.output = out
                t.muxer = out.openMuxer()
            }

            val job: Job? = currentCoroutineContext()[Job]
            val audioWriteWarnings = ArrayList<String>()

            // ── FRAMES ──────────────────────────────────────────────────────────────────────────────────────────
            val matrices = Array(StickFigureRig.BONE_COUNT) { android.graphics.Matrix() }
            val showJoints = appearance.showJointsOnExport
            val exportStartMs = System.currentTimeMillis()

            // The whole loop runs inside ONE withContext(dispatcher): every EGL/GL call must run on the thread the
            // context is current on (see GlesFrameRenderer.drawFigureFrame). Draining the encoder does not touch GL,
            // so it can run there too.
            withContext(glRenderer.dispatcher) {
                for (frameIdx in 0 until totalFrames) {
                    // Cancellation is cooperative: without a check in this tight loop the cancel button would only
                    // take effect when the loop ends.
                    if (frameIdx % 10 == 0) currentCoroutineContext().ensureActive()
                    try {
                        val timeSec = frameIdx.toFloat() / fps
                        val envIdx = if (envelope.isNotEmpty())
                            (timeSec * envFps).toInt().coerceIn(0, envelope.size - 1) else -1
                        val rawAmp = if (envIdx >= 0) envelope[envIdx] else 0f
                        val mouth = if (envIdx >= 0 && mouthEnvelope.isNotEmpty())
                            mouthEnvelope[envIdx.coerceAtMost(mouthEnvelope.size - 1)] else MouthShape.CLOSED

                        // The expensive timeline resolution happens ONCE per frame, not once per target.
                        engine.seekToWithAmplitude(timeSec, rawAmp, mouth)
                        val overrides = engine.currentFigureOverrides
                        // Time-resolved overlays, read once per frame: `currentOverlays` re-walks every layer on each
                        // read, and parenting (which depends on the canvas size) happens per target inside
                        // fromFkMatrices, so one read serves both aspects.
                        val timeResolvedOverlays = engine.currentOverlays
                        val presentationTimeNs = frameIdx.toLong() * 1_000_000_000L / fps

                        for ((targetIndex, t) in targets.withIndex()) {
                            val scale = t.figureScaleDim * (overrides.scale ?: appearance.characterScale)
                            val rootX = t.width * (overrides.x ?: appearance.rootAnchorX)
                            val rootY = t.height * (overrides.y ?: appearance.rootAnchorY) + engine.currentHipBobOffset * scale

                            RigRenderer.computeFkMatrices(engine.renderAngles, rootX, rootY, scale, matrices)
                            val frame = GlesFigureFrame.fromFkMatrices(
                                matrices, appearance, overrides, t.width, t.height, scale, showJoints,
                                mouthShape             = engine.currentMouthShape,
                                mouthOpenness          = engine.currentAmplitude,
                                eyeOpenness            = engine.currentEyeOpenness,
                                expression             = engine.currentExpression,
                                skyColor               = engine.currentSkyColor,
                                groundColor            = engine.currentGroundColor,
                                horizonY               = engine.currentHorizonY,
                                sceneShape             = engine.currentSceneShape,
                                sceneAtmosphere        = engine.currentSceneAtmosphere,
                                timeSec                = timeSec,
                                cameraZoom             = engine.currentCameraZoom,
                                cameraPanX             = engine.currentCameraPanX,
                                cameraPanY             = engine.currentCameraPanY,
                                cameraShakeIntensity   = engine.currentShakeIntensity,
                                overlays               = timeResolvedOverlays,
                                captionText            = engine.currentCaption,
                                referenceOverlay       = overlay,
                                referenceOverlayBitmap = overlayBitmap,
                                face                   = engine.renderFace,
                                media                  = media
                            )
                            glRenderer.drawFigureFrame(frame, presentationTimeNs, targetIndex)
                            drain(t, audio, untilEos = false, job = job)
                        }
                        onProgress(frameIdx.toFloat() / totalFrames * 0.90f, VideoExporter.computeEtaSec(frameIdx + 1, totalFrames, exportStartMs))
                    } catch (e: Throwable) {
                        if (e is CancellationException) throw e
                        throw GlesExportException(ExportBackendPlan.stageForFrame(frameIdx, fps), ExportAudioPlan.reasonOf(e), e)
                    }
                }
            }

            // ── FINISH: end of stream, audio, release, publish the files. ───────────────────────────────────────
            guard(ExportBackendPlan.Stage.LATER) {
                for (t in targets) t.encoder.signalEndOfInputStream()
                for (t in targets) {
                    drain(t, audio, untilEos = true, job = job)
                    check(t.muxerStarted) { "The encoder produced no video" }
                    if (t.audioTrackIdx >= 0) {
                        audioWriteWarnings += audio.write(t.muxer!!, t.audioTrackIdx, (totalSec * 1_000_000L).toLong())
                    }
                }
                onProgress(1f, 0f)

                for (t in targets) {
                    t.encoder.stop(); t.encoder.release(); t.encoderReleased = true
                    t.muxer!!.stop(); t.muxer!!.release(); t.muxerReleased = true
                    t.output!!.finish(context)
                }
            }
            success = true

            Log.i(TAG, "GLES export: $totalFrames frames x ${targets.size} target(s) -> " +
                targets.joinToString { it.output!!.location })

            val warnings = (plans.flatMap { it.notes } + audio.allWarnings + audioWriteWarnings + media.problems()).distinct()
            targets.map { t ->
                ExportResult(
                    t.output!!.uri, t.output!!.location, aspectLabel ?: t.aspect, warnings,
                    "GLES", plans.firstOrNull { it.aspect == t.aspect }?.codecName ?: "", t.width, t.height, fps
                )
            }
        } finally {
            // After a cancellation withContext() refuses to start, which would skip the GL teardown and leak the
            // render thread; NonCancellable lets the clean-up run to the end.
            withContext(NonCancellable) {
                renderer?.let { r -> runCatching { r.release() } }
                media.close()
                for (t in targets) {
                    if (!t.encoderReleased) {
                        runCatching { t.encoder.stop() }
                        runCatching { t.encoder.release() }
                    }
                    runCatching { t.inputSurface.release() }
                    val m = t.muxer
                    if (m != null && !t.muxerReleased) {
                        if (t.muxerStarted) runCatching { m.stop() }
                        runCatching { m.release() }
                    }
                    if (!success) t.output?.let { o -> runCatching { o.abort(context) } }
                }
            }
        }
    }

    /**
     * Runs only the PROBE stage for [settings]'s sizes and fps: `null` when an H.264 encoder that takes a surface exists
     * for them, else the reason (one line). This is what "Re-run GLES check" runs until WP1.6 adds
     * the full on-device check. Since P0.1d the size is a real trial (an encoder is created, configured, started and
     * stopped once per size and fps, then remembered in memory).
     */
    fun probe(settings: ExportSettings): ExportBackendPlan.ProbeResult = try {
        val fps = settings.fps.coerceAtLeast(1)
        val aspects = if (settings.dualAspectExport) listOf("9:16", "16:9") else listOf(settings.aspectRatio)
        for (aspect in aspects) planTarget(settings, aspect, fps)
        ExportBackendPlan.ProbeResult(null, false)
    } catch (e: GlesExportException) {
        ExportBackendPlan.ProbeResult(e.reason, e.stage == ExportBackendPlan.Stage.PROBE_SIZE)
    } catch (e: Throwable) {
        ExportBackendPlan.ProbeResult(ExportAudioPlan.reasonOf(e), false)
    }

    /** Runs [block]; anything it throws (except cancellation) becomes a [GlesExportException] for [stage]. */
    private inline fun <T> guard(stage: ExportBackendPlan.Stage, block: () -> T): T = try {
        block()
    } catch (e: Throwable) {
        if (e is CancellationException || e is GlesExportException) throw e
        throw GlesExportException(stage, ExportAudioPlan.reasonOf(e), e)
    }

    /**
     * A real trial of one size (P0.1d): create the encoder by name, configure it with [format] (surface input), create the
     * input surface, start, stop, release. Only a thrown exception is a miss, like the Canvas path, which never asks
     * `isSizeSupported` (the MTK encoders report heights up to 1440, so 1088x1920 reads as unsupported, yet it encodes).
     * Cached per codec, size and fps; a transient codec error is not cached.
     */
    private fun trialSize(codecName: String, w: Int, h: Int, fps: Int, format: MediaFormat): EncoderPlan.Trial =
        trialCache.getOrRun(EncoderPlan.TrialKey(codecName, w, h, fps)) {
            var codec: MediaCodec? = null
            var surface: Surface? = null
            try {
                codec = MediaCodec.createByCodecName(codecName)
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                surface = codec.createInputSurface()
                codec.start()
                codec.stop()
                Log.d(TAG, "trial $codecName ${w}x$h at $fps fps: started")
                EncoderPlan.Trial(null) to true
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                val transient = e is MediaCodec.CodecException && e.isTransient
                Log.d(TAG, "trial $codecName ${w}x$h at $fps fps: ${ExportAudioPlan.reasonOf(e)}")
                EncoderPlan.Trial(ExportAudioPlan.reasonOf(e)) to !transient
            } finally {
                runCatching { surface?.release() }
                runCatching { codec?.release() }
            }
        }

    /** What this phone lists for H.264 encoding, for the message when GLES is refused: name, surface input yes/no, the size yes/no. */
    private fun describeAvcEncoders(list: MediaCodecList, w: Int, h: Int): String = runCatching {
        val encoders = list.codecInfos.filter { it.isEncoder && it.supportedTypes.any { t -> t.equals(MIME, ignoreCase = true) } }
        if (encoders.isEmpty()) "found: no H.264 encoder at all"
        else "found: " + encoders.joinToString("; ") { info ->
            val caps = info.getCapabilitiesForType(MIME)
            val surface = caps.colorFormats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            val video = caps.videoCapabilities
            EncoderPlan.describeEncoder(
                name = info.name,
                surfaceInput = surface,
                widths = runCatching { video?.supportedWidths?.let { it.lower..it.upper } }.getOrNull(),
                heights = runCatching { video?.supportedHeights?.let { it.lower..it.upper } }.getOrNull(),
                width = w, height = h,
                widthByHeight = runCatching { video?.isSizeSupported(w, h) }.getOrNull(),
                heightByWidth = runCatching { video?.isSizeSupported(h, w) }.getOrNull()
            )
        }
    }.getOrDefault("could not list the encoders")

    /**
     * Decides sizes, bitrate and encoder for one aspect from what the device reports. Throws [GlesExportException]
     * (stage PROBE) when GLES export is impossible here.
     */
    private fun planTarget(settings: ExportSettings, aspect: String, fps: Int): TargetPlan {
        val (requestedW, requestedH) = settings.dimensions(aspect)
        val codecList = MediaCodecList(MediaCodecList.REGULAR_CODECS)

        fun format(w: Int, h: Int, bitrateBps: Int, colourKeys: Boolean = true, frameRate: Boolean = true): MediaFormat =
            MediaFormat.createVideoFormat(MIME, w, h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps)
                if (frameRate) setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                // Same 5 s keyframe interval as the Canvas path.
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 5)
                if (colourKeys) {
                    // Explicit, not left to the driver: BT.601 limited range matches the coefficients the software path's
                    // NV12 conversion uses, so a GLES export is not shifted in tint or contrast.
                    setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT601_PAL)
                    setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
                }
            }

        val requestedBps = EncoderPlan.bitrate(settings.bitrateMbps, null, null).bps
        // findEncoderForFormat is strict: it answers null when no encoder accepts this exact size, bitrate, frame rate and
        // colour keys, which is not the same as "no H.264 encoder with surface input" (a phone that really has none is
        // very rare). So it is tried in steps, ending with the encoder the platform picks by type; the real GLES check
        // (a short export) still decides eligibility, so a wrong guess here becomes a real error message, not a false "no".
        var codecName: String? = runCatching { codecList.findEncoderForFormat(format(requestedW, requestedH, requestedBps)) }.getOrNull()
        var lookupNote: String? = null
        if (codecName == null) {
            val relaxed = listOf(
                "without the colour standard and range" to format(requestedW, requestedH, requestedBps, colourKeys = false),
                "without the colour keys and the frame rate" to format(requestedW, requestedH, requestedBps, colourKeys = false, frameRate = false)
            )
            for ((label, f) in relaxed) {
                codecName = runCatching { codecList.findEncoderForFormat(f) }.getOrNull()
                if (codecName != null) { lookupNote = "The H.264 encoder was found only $label."; break }
            }
        }
        if (codecName == null) {
            codecName = runCatching { MediaCodec.createEncoderByType(MIME).let { c -> val n = c.name; c.release(); n } }.getOrNull()
            if (codecName != null) lookupNote = "The H.264 encoder was picked by type; the strict lookup found none for this format."
        }
        ExportBackendPlan.probeProblem(hasAvcSurfaceEncoder = codecName != null, hasRecordableEglConfig = null)
            ?.let { throw GlesExportException(ExportBackendPlan.Stage.PROBE, "$it (${describeAvcEncoders(codecList, requestedW, requestedH)})") }

        val caps = runCatching {
            codecList.codecInfos.first { it.name == codecName }.getCapabilitiesForType(MIME)
        }.getOrNull()
        val video = caps?.videoCapabilities

        val aligned = EncoderPlan.alignedSize(requestedW, requestedH, video?.widthAlignment ?: 1, video?.heightAlignment ?: 1)
        val w = aligned.size.width
        val h = aligned.size.height

        val range = runCatching { video?.bitrateRange }.getOrNull()
        val bitrate = EncoderPlan.bitrate(settings.bitrateMbps, range?.lower, range?.upper)

        // VBR when the encoder supports it, exactly like the Canvas path.
        val supportsVbr = runCatching {
            caps?.encoderCapabilities?.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
        }.getOrNull() ?: false
        fun targetFormat(fw: Int, fh: Int): MediaFormat = format(fw, fh, bitrate.bps).also {
            if (supportsVbr) it.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
        }
        val mediaFormat = targetFormat(w, h)

        // The size is a real trial, not the encoder's list (P0.1d). A miss also tries the swapped size, for the message only.
        val name = codecName!!
        val trial = trialSize(name, w, h, fps, mediaFormat)
        if (!trial.passed) {
            val other = trialSize(name, h, w, fps, targetFormat(h, w))
            EncoderPlan.trialProblem(w, h, trial, other)
                ?.let { throw GlesExportException(ExportBackendPlan.Stage.PROBE_SIZE, "$it (${describeAvcEncoders(codecList, w, h)})") }
        }

        val notes = listOfNotNull(
            lookupNote,
            EncoderPlan.trialNote(w, h, runCatching { video?.isSizeSupported(w, h) }.getOrNull()),
            EncoderPlan.sizeNote(EncoderPlan.Size(requestedW, requestedH), aligned.size),
            EncoderPlan.bitrateNote(bitrate)
        )
        return TargetPlan(aspect, w, h, name, mediaFormat, notes)
    }

    /** Adds both tracks and starts the muxer once the encoder has reported its output format. */
    private fun startMuxerIfNeeded(t: Target, audio: ExportAudio.PreparedAudio) {
        if (t.muxerStarted) return
        val m = t.muxer!!
        t.videoTrackIdx = m.addTrack(t.encoder.outputFormat)
        t.audioTrackIdx = audio.addTrack(m)
        m.start()
        t.muxerStarted = true
    }

    /**
     * Moves encoded video from [t]'s encoder into its muxer. With [untilEos] false it takes what is ready and returns
     * (called once per frame per target); with true it waits for the end of the stream, giving up after
     * [MAX_IDLE_POLLS] polls without any output and honouring cancellation on every poll.
     */
    private fun drain(t: Target, audio: ExportAudio.PreparedAudio, untilEos: Boolean, job: Job?) {
        var idle = 0
        while (true) {
            val outIdx = t.encoder.dequeueOutputBuffer(t.bufferInfo, if (untilEos) DEQUEUE_TIMEOUT_US else 0L)
            when {
                outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!untilEos) return
                    job?.ensureActive()
                    check(++idle < MAX_IDLE_POLLS) { "Encoder did not signal end of stream within 30 seconds" }
                }
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    idle = 0
                    startMuxerIfNeeded(t, audio)
                }
                outIdx >= 0 -> {
                    idle = 0
                    val isConfig = t.bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (!isConfig && t.muxerStarted && t.bufferInfo.size > 0) {
                        t.muxer!!.writeSampleData(t.videoTrackIdx, t.encoder.getOutputBuffer(outIdx)!!, t.bufferInfo)
                    }
                    t.encoder.releaseOutputBuffer(outIdx, false)
                    if (t.bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
                // Any other negative value (a deprecated "buffers changed" notice) needs no action.
            }
        }
    }
}
