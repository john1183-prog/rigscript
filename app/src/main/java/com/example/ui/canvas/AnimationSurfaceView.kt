package com.example.ui.canvas

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import com.example.data.AmplitudeSettings
import com.example.data.AppearanceSettings
import com.example.data.ReferenceOverlay
import com.example.engine.*
import kotlin.math.*

class AnimationSurfaceView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : SurfaceView(context, attrs), SurfaceHolder.Callback {

    private val engine     = PlaybackEngine()
    private val renderer   = RigRenderer()
    private var appearance = AppearanceSettings()
    @Volatile private var isPlaying  = false

    // V2 — manual reference overlay. Bitmap is decoded once here (not per
    // frame, not inside RigRenderer, which must stay allocation-free in its
    // hot draw loop) and re-decoded only when the overlay's imagePath changes.
    private var referenceOverlay: ReferenceOverlay = ReferenceOverlay()
    @Volatile private var referenceOverlayBitmap: Bitmap? = null
    private var loadedOverlayImagePath: String? = null

    // V2 — sound effects. See SoundEffectPlayer's doc comment for why this
    // is a live-preview-only concern, separate from export's AudioMixer path.
    private val soundEffectPlayer = SoundEffectPlayer()
    private val synthPlayer = com.example.engine.SynthPreviewPlayer()

    // B1: Use SystemClock.elapsedRealtime() — monotonic, never jumps backward
    // on clock sync or forward on DST. System.currentTimeMillis() could produce
    // a negative dt before coerceIn() caught it, freezing animation for that frame.
    private var lastTickMs = 0L

    @Volatile private var audioPlayer: AudioPlayer? = null
    /** Imported sounds that move the mouth (L4.7b); read at the engine's own time, with or without a narration. */
    @Volatile private var soundDrive: com.example.engine.media.SoundDrive.Result? = null

    private val renderThread  = HandlerThread("RigRenderThread").also { it.start() }
    private val renderHandler = Handler(renderThread.looper)
    private var surfaceReady  = false

    private val frameRunnable = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()   // B1: monotonic clock
            val dt  = if (lastTickMs == 0L) 0.016f else ((now - lastTickMs) / 1000f)
            lastTickMs = now

            if (isPlaying) {
                val player = audioPlayer
                val step = dt.coerceIn(0f, 0.05f)
                var amp = 0f
                var shape = com.example.engine.MouthShape.CLOSED
                if (player != null) {
                    player.updateAmplitude()
                    shape = player.currentMouthShape
                    amp = player.currentAmplitude
                }
                soundDrive?.let { d ->
                    val t = engine.currentTimeSec + step
                    val voice = d.amplitudeAt(t)
                    if (voice > amp) { amp = voice; shape = d.shapeAt(t) }
                }
                engine.rawMouthShape = shape
                engine.tick(step, amp)
                soundEffectPlayer.playTriggered(engine.pollTriggeredSoundEffects())
            }
            synthPlayer.sync(engine.currentTimeSec, isPlaying)

            drawFrame()
            renderHandler.postDelayed(this, 16)
        }
    }

    // ── Touch state for pose editor ───────────────────────────────────────────

    var poseEditorMode: Boolean = false
    var onBoneAngleChanged: ((boneIndex: Int, totalAngle: Float) -> Unit)? = null
    private var dragBoneIdx:   Int = -1
    // B3: Cache FK endpoints from ACTION_DOWN so ACTION_MOVE uses the same geometry.
    private var dragEndpoints: Array<FloatArray>? = null

    // ── SurfaceHolder.Callback ────────────────────────────────────────────────

    init { holder.addCallback(this) }

    override fun surfaceCreated(h: SurfaceHolder) {
        surfaceReady = true; lastTickMs = 0L
        renderHandler.post(frameRunnable)
    }
    override fun surfaceChanged(h: SurfaceHolder, fmt: Int, w: Int, h2: Int) {}
    override fun surfaceDestroyed(h: SurfaceHolder) {
        renderHandler.post { synthPlayer.sync(engine.currentTimeSec, false) }
        renderHandler.post { media?.releaseDecoders() }     // an export or another app may need them
        surfaceReady = false
        renderHandler.removeCallbacks(frameRunnable)
    }

    // ── Playback API ──────────────────────────────────────────────────────────

    // L2.4 incremental preview: each part of the script is handed over on its own and only when its object changed, so an edit of a
    // layer neither restarts the pose timeline nor anything else, and playback goes on undisturbed. These fields are UI thread only.
    private var loadedKeyframes: List<BakedKeyframe>? = null
    private var loadedCaptions: List<CaptionCue>? = null
    private var loadedSoundCues: List<SoundEffectCue>? = null
    private var loadedSynth: List<Any>? = null
    private var loadedLibrary: List<com.example.data.MediaItem>? = null
    /** Render thread only. */
    private var media: com.example.engine.MediaImages? = null
    private val PREVIEW_VIDEO_SIDE = 960
    private var loadedOverlays: List<com.example.data.OverlayLayer>? = null
    private var loadedCameraReact: List<com.example.data.CameraReactWindow>? = null

    /** The compiled pose timeline. While paused the figure jumps to the new pose; while playing it eases there. */
    fun loadTimeline(keyframes: List<BakedKeyframe>) {
        if (keyframes === loadedKeyframes) return
        loadedKeyframes = keyframes
        val snap = !isPlaying
        renderHandler.post { engine.loadTimeline(keyframes, snapToCurrentTime = snap) }
    }

    /** Captions, sound-effect cues, overlay layers and camera windows: whichever of them is a new object is loaded. */
    fun setScriptParts(
        captions: List<CaptionCue>,
        soundCues: List<SoundEffectCue>,
        overlays: List<com.example.data.OverlayLayer>,
        cameraReact: List<com.example.data.CameraReactWindow>?,
        walkStyles: Map<String, Map<String, Float>> = emptyMap()
    ) {
        if (captions !== loadedCaptions) {
            loadedCaptions = captions
            renderHandler.post { engine.loadCaptions(captions) }
        }
        if (soundCues !== loadedSoundCues) {
            loadedSoundCues = soundCues
            renderHandler.post { engine.loadSoundEffectCues(soundCues) }
        }
        if (overlays !== loadedOverlays) {
            loadedOverlays = overlays
            renderHandler.post { engine.loadOverlayLayers(overlays, walkStyles); engine.refreshActing() }
        }
        if (cameraReact !== loadedCameraReact) {
            loadedCameraReact = cameraReact
            renderHandler.post { engine.loadCameraReact(cameraReact) }
        }
    }

    /** Loads the project's sound-effect clip library. Cheap to call redundantly — see SoundEffectPlayer.loadClips. */
    fun setSoundEffectLibrary(clips: List<com.example.data.SoundEffectClip>) {
        renderHandler.post { soundEffectPlayer.loadClips(clips) }
    }

    /**
     * The imported pictures and sounds (L4.4) and the synthesized ones (L4.2b). Planning is cheap; decoding and rendering
     * happen off the render thread.
     */
    fun setSynth(
        cues: List<SoundEffectCue>, clips: List<com.example.data.SoundEffectClip>, bank: com.example.engine.audio.SynthBank,
        markers: Map<String, Float>, layers: List<com.example.data.OverlayLayer>, library: List<com.example.data.MediaItem>
    ) {
        if (library !== loadedLibrary) {
            loadedLibrary = library
            // the frame loop redraws all the time, so a picture appears as soon as it has loaded
            renderHandler.post {
                media?.close()
                // L4.5: the preview reads video smaller than export does, to keep up while playing
                media = com.example.engine.MediaImages(library, {}, PREVIEW_VIDEO_SIDE)
            }
        }
        val args = listOf<Any>(cues, clips, bank, markers, layers, library)
        if (loadedSynth?.let { old -> old.indices.all { old[it] === args[it] } } == true) return
        loadedSynth = args
        renderHandler.post {
            val plan = com.example.engine.audio.SynthCues.plan(cues, clips.mapTo(HashSet()) { it.id }, bank, markers)
            synthPlayer.load(plan.placements, bank, com.example.engine.media.MediaCues.plan(layers, library))
        }
    }

    /**
     * Sets the manual reference overlay (see [ReferenceOverlay]'s doc
     * comment). Re-decodes the bitmap only when [ReferenceOverlay.imagePath]
     * actually changes, on the render thread — decoding is I/O + allocation
     * and must never happen inside [drawFrame]'s hot path.
     */
    fun setReferenceOverlay(overlay: ReferenceOverlay) {
        referenceOverlay = overlay
        renderHandler.post {
            if (overlay.type == ReferenceOverlay.OverlayType.IMAGE && overlay.imagePath != null) {
                if (overlay.imagePath != loadedOverlayImagePath) {
                    referenceOverlayBitmap = runCatching { BitmapFactory.decodeFile(overlay.imagePath) }.getOrNull()
                    loadedOverlayImagePath = overlay.imagePath
                }
            } else {
                referenceOverlayBitmap = null
                loadedOverlayImagePath = null
            }
        }
    }

    /**
     * Derives the blink and fidget schedules from their inputs, apart from the pose timeline: the scripted blinks, the narration's
     * length and envelope (which the acting layer reads too) and the amplitude settings, set here so the order of updates cannot matter.
     */
    fun refreshBlinkAndFidgetSchedules(blinkTimes: List<Float>, durationSec: Float, fidgetEnvelope: FloatArray, settings: AmplitudeSettings) {
        if (fidgetEnvelope !== actingEnvelope) {
            actingEnvelope = fidgetEnvelope
            pushActing()
        }
        renderHandler.post {
            engine.amplitudeSettings = settings
            engine.loadBlinkSchedule(blinkTimes, durationSec)
            engine.loadFidgetSchedule(fidgetEnvelope, AmplitudeAnalyzer.AMPLITUDE_ANALYSIS_FPS)
        }
    }

    fun setAppearance(a: AppearanceSettings) {
        // the acting stage depends on where and how big the figure stands; a colour change does not rebuild it
        val moved = a.rootAnchorX != appearance.rootAnchorX || a.rootAnchorY != appearance.rootAnchorY ||
            a.characterScale != appearance.characterScale
        appearance = a
        if (moved) pushActing()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        pushActing()
    }

    // ── Acting (WP2.1) ────────────────────────────────────────────────────────
    private var actingIntensityName: String? = null
    private var actingProjectId: String? = null
    private var actingEnvelope: FloatArray = FloatArray(0)
    private var actingMouthShapes: IntArray = IntArray(0)

    /** Mouth classes per envelope frame for the acted speech mouth (WP2.4); the same data the exporters use, so preview matches export. */
    fun setMouthShapes(shapes: IntArray) {
        if (shapes === actingMouthShapes) return
        actingMouthShapes = shapes
        pushActing()
    }

    /**
     * Tells the engine how much acting to apply. [intensityName] is the stored setting, or "OFF" while the editor's A/B
     * toggle is on (preview only; exports always use the stored setting). Cheap to call on every recomposition: the
     * engine is only touched when something changed.
     */
    fun setActing(intensityName: String, projectId: String) {
        if (intensityName == actingIntensityName && projectId == actingProjectId) return
        actingIntensityName = intensityName
        actingProjectId = projectId
        pushActing()
    }

    private fun pushActing() {
        val ctx = com.example.engine.acting.ActingContext.create(
            actingIntensityName, actingProjectId ?: "", actingEnvelope, AmplitudeAnalyzer.AMPLITUDE_ANALYSIS_FPS,
            mouthShapes = actingMouthShapes,
            stage = com.example.engine.acting.ActingStage.of(
                if (width > 0 && height > 0) width.toFloat() / height else 9f / 16f,
                appearance.rootAnchorX, appearance.rootAnchorY, appearance.characterScale))
        renderHandler.post { engine.actingContext = ctx }
    }
    fun setAmplitudeSettings(s: AmplitudeSettings) { renderHandler.post { engine.amplitudeSettings = s } }

    /** WP3.7: where audio-reactive overlay layers read their loudness; null until the analysis is ready (no reaction shown meanwhile). */
    fun setAudioBands(src: com.example.engine.AudioReactSource?) { engine.audioBands = src }
    fun setAudioPlayer(player: AudioPlayer?) { audioPlayer = player }
    fun setSoundDrive(drive: com.example.engine.media.SoundDrive.Result?) { soundDrive = drive }
    fun play()  { isPlaying = true;  lastTickMs = 0L }
    fun pause() { isPlaying = false }
    fun stop()  { isPlaying = false; renderHandler.post { engine.reset() } }

    /** Jumps to [timeSec]. Playing stays playing and paused stays paused (L2.4: a scrub during playback used to freeze the picture). */
    fun seekTo(timeSec: Float) {
        renderHandler.post { engine.seekTo(timeSec) }
    }

    /** Current playback position in seconds. Read from the UI thread for the scrubber. */
    fun currentTimeSec(): Float = engine.currentTimeSec

    fun release() {
        renderHandler.removeCallbacks(frameRunnable)
        soundEffectPlayer.release()
        synthPlayer.release()
        renderHandler.post { media?.close(); media = null }   // quitSafely still runs what is already queued
        renderThread.quitSafely()
    }

    // ── Pose-editor API ───────────────────────────────────────────────────────

    fun applyPose(joints: Map<String, Float>) {
        val bones = StickFigureRig.BONES
        bones.forEachIndexed { i, bone ->
            engine.setBoneAngle(i, bone.defaultAngleDegrees + (joints[bone.id] ?: 0f))
        }
    }
    fun captureCurrentPose(): Map<String, Float> = engine.captureRelativeAngles()

    // ── Rendering ─────────────────────────────────────────────────────────────

    private fun drawFrame() {
        if (!surfaceReady) return
        val canvas: Canvas = try { holder.lockCanvas() ?: return } catch (e: Exception) { return }
        try {
            // Background is now painted by RigRenderer itself (V2 — solid or
            // gradient, oversized for camera safety), so no pre-fill here.
            // Acting (WP2.1): draw the acted pose, except while the pose editor is open (its hit-testing works on the base pose).
            renderer.draw(canvas, if (poseEditorMode) engine.currentAngles else engine.renderAngles, appearance, width, height,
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
                referenceOverlay       = referenceOverlay,
                referenceOverlayBitmap = referenceOverlayBitmap,
                overlays               = engine.currentOverlays,
                overrides              = engine.currentFigureOverrides,
                media                  = media,
                // WP2.3: the acted face, except in the pose editor (it draws the base pose, so it draws the base face).
                face                   = if (poseEditorMode) null else engine.renderFace)
        } finally { holder.unlockCanvasAndPost(canvas) }
    }

    // ── Touch (pose editor mode) — B3 fix ─────────────────────────────────────
    //
    // Previously, pivot and nearest-bone positions were derived with a one-hop
    // formula: rootX + parentBone.length * cos(angles[parentIdx]). This ignored
    // all ancestors above the immediate parent, so lower_arm and lower_leg bones
    // had wrong pivots and the drag didn't track the finger.
    //
    // Fix: call renderer.worldEndpoints() on ACTION_DOWN to get FK-accurate
    // world positions for every bone, then use those in ACTION_MOVE for the pivot
    // and parent world rotation. The parent's world rotation is extracted from
    // its own endpoints via atan2(endY-startY, endX-startX) — no need to walk
    // the ancestor chain manually.

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!poseEditorMode) return false
        val tx = event.x; val ty = event.y
        val figureScaleDim =
            if (width < height) width.toFloat()
            else height * (9f / 16f)
        val scale  = figureScaleDim * appearance.characterScale
        val rootX  = width  * appearance.rootAnchorX
        val rootY  = height * appearance.rootAnchorY + engine.currentHipBobOffset * scale

        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                val eps = renderer.worldEndpoints(engine.currentAngles, scale, rootX, rootY)
                dragEndpoints = eps
                dragBoneIdx   = findNearestBone(tx, ty, eps)
            }
            MotionEvent.ACTION_MOVE -> {
                val eps = dragEndpoints ?: return true
                if (dragBoneIdx >= 0) {
                    val bone = StickFigureRig.BONES[dragBoneIdx]
                    val pIdx = bone.parentId?.let { StickFigureRig.BONE_INDEX[it] } ?: -1

                    // Pivot = where this bone starts = parent's world tip
                    val pivotX = if (pIdx < 0) rootX else eps[pIdx][2]
                    val pivotY = if (pIdx < 0) rootY else eps[pIdx][3]

                    // Direction from pivot to finger in world space
                    val worldAngle = Math.toDegrees(
                        atan2((ty - pivotY).toDouble(), (tx - pivotX).toDouble())
                    ).toFloat()

                    // Parent's world rotation — extracted from its FK endpoints so the
                    // full ancestor chain is already baked in, no manual summation needed
                    val parentWorldRot = if (pIdx < 0) 0f else Math.toDegrees(
                        atan2(
                            (eps[pIdx][3] - eps[pIdx][1]).toDouble(),
                            (eps[pIdx][2] - eps[pIdx][0]).toDouble()
                        )
                    ).toFloat()

                    // currentAngles[i] stores the angle RELATIVE to the parent —
                    // subtracting the parent's world rotation gives us exactly that.
                    val relativeAngle = worldAngle - parentWorldRot
                    engine.setBoneAngle(dragBoneIdx, relativeAngle)
                    onBoneAngleChanged?.invoke(dragBoneIdx, relativeAngle)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragBoneIdx   = -1
                dragEndpoints = null
            }
        }
        return true
    }

    private fun findNearestBone(tx: Float, ty: Float, endpoints: Array<FloatArray>): Int {
        var bestIdx  = -1
        var bestDist = Float.MAX_VALUE
        for (i in endpoints.indices) {
            val sx = endpoints[i][0]; val sy = endpoints[i][1]
            val dist = sqrt((tx - sx) * (tx - sx) + (ty - sy) * (ty - sy))
            if (dist < bestDist && dist < 80f) { bestDist = dist; bestIdx = i }
        }
        return bestIdx
    }
}
