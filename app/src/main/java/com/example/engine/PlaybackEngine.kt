package com.example.engine

import com.example.engine.walk.WalkFrame
import com.example.data.AmplitudeSettings
import com.example.engine.acting.ActVerbTimeline
import com.example.engine.acting.ActingContext
import com.example.engine.acting.ActingFault
import com.example.engine.acting.ActingFrame
import com.example.engine.acting.ActingIntensity
import com.example.engine.acting.ActingLayer
import com.example.engine.acting.ActingMotion
import com.example.engine.acting.ActingParams
import com.example.engine.acting.ActingStage
import com.example.engine.acting.ActingTargets
import com.example.engine.acting.MouthTrack
import kotlin.math.*

/**
 * Stateful animation engine. Owns the current joint angles and spring velocities.
 *
 * Thread-safety: designed to be ticked from the SurfaceView's background HandlerThread.
 * The public API (seekTo, updateAmplitudeSettings) uses @Volatile fields for safe
 * cross-thread reads from the UI thread.
 */
class PlaybackEngine {

    private val rig   = StickFigureRig
    private val n     = rig.BONE_COUNT
    private val bones = rig.BONES

    // ── Public readable state ─────────────────────────────────────────────────

    /** Total bone angles (defaultAngle + activeOffset) — read by RigRenderer. */
    val currentAngles: FloatArray = FloatArray(n) { i -> bones[i].defaultAngleDegrees }

    /**
     * The bone angles the renderers must draw (WP2.1). Identical to [currentAngles] (the same array) unless the acting
     * layer (see [actingContext]) produced a different pose, so with acting OFF, or before any acting stage exists,
     * the output is bit-identical to the legacy path. [currentAngles] stays the engine's own base state (pose capture,
     * the hot-reload chase and the goldens read it); the acted angles never feed back into it (I2).
     */
    val renderAngles: FloatArray get() = if (actedActive) actingOut.angles else currentAngles

    /**
     * The acted face for the renderers (WP2.3: blended expression, brows on every expression, gaze, coupled blink), or null
     * when acting is OFF or produced nothing, in which case the renderers draw the legacy face from [currentExpression],
     * [currentEyeOpenness], [currentMouthShape] and [currentAmplitude] exactly as before. Same lifetime as [renderAngles].
     */
    val renderFace: com.example.engine.ResolvedFace? get() = if (actedActive) actingOut.face else null

    /** Cartoon squash and stretch of the body this frame (1 = none; see [MotionFeel.stretch]). Read by the renderers. */
    @Volatile var currentStretch: Float = 1f
        private set

    /** Coarse mouth shape for the current frame — see [MouthShape]. Read by RigRenderer. */
    @Volatile var currentMouthShape: Int = MouthShape.CLOSED

    /** Smoothed audio amplitude (0..1) for the current frame — used by RigRenderer for continuous mouth-openness scaling. */
    val currentAmplitude: Float get() = smoothedAmplitude

    /** Current facial expression — see [Expression]. Snap semantics (no interpolation). Read by RigRenderer. */
    @Volatile var currentExpression: Int = Expression.NORMAL
        private set

    /**
     * Current camera zoom (1 = no zoom) and pan (fraction of canvas width/height).
     * Purely AI-JSON-driven via [com.example.data.ScriptEvent] — no automatic
     * behaviour derives these from amplitude. Read by RigRenderer/VideoExporter.
     */
    @Volatile var currentCameraZoom: Float = 1f
        private set
    @Volatile var currentCameraPanX: Float = 0f
        private set
    @Volatile var currentCameraPanY: Float = 0f
        private set
    /** One-shot camera shake intensity (0..1), decaying over [SHAKE_DECAY_SEC] from the moment it triggers. */
    @Volatile var currentShakeIntensity: Float = 0f
        private set

    // ── V2 scene state ────────────────────────────────────────────────────────
    // Null sky/ground/horizon means no scripted override is active as of the
    // current keyframe — RigRenderer falls back to AppearanceSettings' own
    // bg color / groundLineYFraction in that case, so a project with no scene
    // events renders exactly as it did before this feature existed.
    @Volatile var currentSkyColor: Long? = null
        private set
    @Volatile var currentGroundColor: Long? = null
        private set
    @Volatile var currentHorizonY: Float? = null
        private set
    @Volatile var currentSceneShape: String = SceneShape.NONE
        private set
    @Volatile var currentSceneAtmosphere: String = SceneAtmosphere.NONE
        private set

    // ── Figure transform + figure/scene colors ──────────────────────────────
    // Same null-means-no-override rule as the scene fields above — see
    // FigureOverrides' doc comment for why the project's own
    // AppearanceSettings, not a hardcoded default, is the fallback.
    @Volatile var currentFigureX: Float? = null
        private set
    @Volatile var currentFigureY: Float? = null
        private set
    @Volatile var currentFigureScale: Float? = null
        private set
    @Volatile var currentHeadScale: Float? = null
        private set
    @Volatile var currentFigureOpacity: Float? = null
        private set
    @Volatile var currentBoneColor: Long? = null
        private set
    @Volatile var currentHeadColor: Long? = null
        private set
    @Volatile var currentJointColor: Long? = null
        private set
    @Volatile var currentBgColor: Long? = null
        private set
    @Volatile var currentBackgroundGradientColor: Long? = null
        private set
    @Volatile var currentBackgroundStyle: String? = null
        private set
    @Volatile var currentGroundLineColor: Long? = null
        private set
    @Volatile var currentShowGroundLine: Boolean? = null
        private set
    @Volatile var currentGroundLineYFraction: Float? = null
        private set
    @Volatile var currentMouthColor: Long? = null
        private set
    @Volatile var currentEyeColor: Long? = null
        private set
    @Volatile var currentEyebrowColor: Long? = null
        private set

    /**
     * Per-frame vertical root offset (same normalized units as
     * [StickFigureRig.BoneDef.normalizedLength] — multiply by the render
     * path's own `scale`, not minDim/canvasH directly) correcting for the
     * walk_a/walk_b foot-plant bug — see
     * [StickFigureRig.WALK_STANCE_TARGET_Y_NORMALIZED]'s doc comment for the full
     * derivation. Always a plain non-null Float (unlike the nullable
     * override fields above) because it's derived engine state, not an
     * optional AI-script override layered onto AppearanceSettings — same
     * category as [currentCameraZoom], which is why it's threaded to
     * [RigRenderer.draw] as its own standalone parameter rather than folded
     * into [currentFigureOverrides]/[FigureOverrides].
     */
    @Volatile var currentHipBobOffset: Float = 0f
        private set

    /**
     * Bundles all the figure/scene overrides above into one object for
     * [RigRenderer.draw] — same reasoning as [FigureOverrides]' own doc
     * comment: one param to thread through call sites instead of fifteen.
     */
    val currentFigureOverrides: FigureOverrides get() = FigureOverrides(
        x = currentFigureX, y = currentFigureY, scale = currentFigureScale, headScale = currentHeadScale,
        opacity = currentFigureOpacity, stretch = currentStretch, walk = timeline.firstOrNull()?.walkPlan?.let { WalkFrame(it, currentTimeSec) },
        boneColor = currentBoneColor, headColor = currentHeadColor, jointColor = currentJointColor,
        bgColor = currentBgColor, backgroundGradientColor = currentBackgroundGradientColor,
        backgroundStyle = currentBackgroundStyle, groundLineColor = currentGroundLineColor,
        showGroundLine = currentShowGroundLine, groundLineYFraction = currentGroundLineYFraction,
        mouthColor = currentMouthColor, eyeColor = currentEyeColor, eyebrowColor = currentEyebrowColor
    )

    /**
     * Caption text active at [currentTimeSec], or null if no caption cue's
     * bounded window currently covers it. See [com.example.data.ScriptEvent.caption]
     * for why this is bounded-window rather than carry-forward.
     */
    val currentCaption: String? get() = resolveCaption(currentTimeSec)
    @Volatile private var captionCues: List<CaptionCue> = emptyList()

    /** Loads the project's caption cues — call whenever the active script changes. */
    fun loadCaptions(cues: List<CaptionCue>) {
        captionCues = cues
    }

    private fun resolveCaption(timeSec: Float): String? {
        // Cue lists are small (a handful per project) — linear scan is fine,
        // same reasoning as the blink/fidget schedule scans below.
        return captionCues.firstOrNull { timeSec >= it.startSec && timeSec <= it.endSec }?.text
    }

    /**
     * TIME-RESOLVED motion-graphics overlay layers active at
     * [currentTimeSec] — see [OverlayResolver]'s doc comment for why the
     * PARENTING step (bone/group attachment) intentionally does NOT
     * happen here, unlike [currentCaption]/[currentAngles] which are
     * fully resolved by this point. [RigRenderer.draw] finishes the job
     * with [OverlayResolver.applyParenting], once it has this specific
     * canvas's own bone positions.
     */
    val currentOverlays: List<TimeResolvedOverlay> get() {
        val resolved = OverlayResolver.resolveTimeBased(overlayLayers, currentTimeSec, audioBands)
        val c = cast() ?: return resolved
        return resolved.map { r ->
            val layer = if (r.type == "figure") overlayLayers.firstOrNull { it.id == r.id && Cast.isActor(it) && currentTimeSec >= it.startSec && currentTimeSec <= it.endSec } else null
            if (layer == null) r else r.copy(actor = c.state(layer, currentTimeSec))
        }
    }

    /**
     * Where `audioReact` overlay layers read their loudness (WP3.7); null until the analysis is ready (the preview then shows no
     * reaction) and for a project without audio. Set by whoever owns the engine (the preview surface, the exporters); it is only
     * read by [currentOverlays]. The `layer:<id>` targets of the acting verbs deliberately ignore it (a gaze or a pointing arm
     * should not jitter with the music).
     */
    @Volatile var audioBands: AudioReactSource? = null
    @Volatile private var overlayLayers: List<com.example.data.OverlayLayer> = emptyList()

    /** WP3.7: the script's camera reaction windows (empty = none); they read [audioBands] too. */
    @Volatile private var cameraReact: List<com.example.data.CameraReactWindow> = emptyList()

    fun loadCameraReact(windows: List<com.example.data.CameraReactWindow>?) {
        cameraReact = windows ?: emptyList()
    }

    /** Loads the project's overlay layers — call whenever the active script changes. */
    fun loadOverlayLayers(
        layers: List<com.example.data.OverlayLayer>, walkStyles: Map<String, Map<String, Float>> = emptyMap()
    ) {
        overlayLayers = layers
        actorStyles = walkStyles
        cast = null
    }

    // ── Supporting figures (engine.Cast) ─────────────────────────────────────
    private var actorStyles: Map<String, Map<String, Float>> = emptyMap()
    private var cast: Cast? = null
    private var castKey: Any? = null

    /** What the narration sounded like this frame, before anyone's `talk` window took it away from the main figure. */
    internal var heardAmplitude = 0f
        private set
    internal var heardMouthShape = MouthShape.CLOSED
        private set

    /** Sets actors apart, so they do not blink in step with the main figure. */
    internal var blinkSeedOffset = 0L

    /** Null for a script without actors, which then costs one scan of the layers when it is loaded. */
    private fun cast(): Cast? {
        val layers = overlayLayers
        val natural = timeline.firstOrNull()?.toLift?.isNaN() == false
        val key = castKey as? Triple<*, *, *>
        if (cast == null || key == null || key.first !== layers || key.second != natural || key.third !== amplitudeSettings) {
            castKey = Triple(layers, natural, amplitudeSettings)
            cast = if (layers.any { Cast.isActor(it) }) Cast(layers, actorStyles, natural, this) else null
        }
        return cast
    }

    // ── Sound effects (V2) — one-shot, edge-triggered, preview-only ─────────────
    // Unlike captions (a pull-based "what's active right now" query), a
    // one-shot trigger needs edge detection: fire exactly once when the
    // playhead crosses the cue's timeSec during forward playback, never on
    // seek (scrubbing shouldn't replay every effect between the old and new
    // position), and never twice for the same cue. Export doesn't use this
    // mechanism at all — VideoExporter mixes sound effects directly via
    // AudioMixer using the same SoundEffectCue list, since export already
    // knows every timestamp up front and doesn't need a live "just crossed
    // it" signal.
    private var soundEffectCues: List<SoundEffectCue> = emptyList()
    private var lastCueScanTimeSec: Float = -1f

    /**
     * Where the next cue scan starts for a playhead at [timeSec]. Scans cover (last, now], so a playhead at the
     * very start must begin below zero or a cue at exactly 0 s would never fire in live playback, although the
     * export mixes it (WP0.5; found by the WP0.4 cue tests).
     */
    private fun cueScanStart(timeSec: Float): Float = if (timeSec <= 0f) -1f else timeSec
    private val pendingSoundEffectTriggers = mutableListOf<SoundEffectCue>()

    /** Loads the project's sound-effect trigger cues — call whenever the active script changes. */
    fun loadSoundEffectCues(cues: List<SoundEffectCue>) {
        soundEffectCues = cues
        lastCueScanTimeSec = cueScanStart(currentTimeSec)
        pendingSoundEffectTriggers.clear()
    }

    /**
     * Returns cues newly crossed since the last call, then clears them.
     * Call once per frame from the same thread that calls [tick] — this app
     * calls both from `AnimationSurfaceView`'s render thread, so no extra
     * synchronization is needed here beyond what already applies to
     * [currentTimeSec] elsewhere in this class.
     */
    fun pollTriggeredSoundEffects(): List<SoundEffectCue> {
        if (pendingSoundEffectTriggers.isEmpty()) return emptyList()
        val out = pendingSoundEffectTriggers.toList()
        pendingSoundEffectTriggers.clear()
        return out
    }

    /**
     * Eye openness for the current frame (1 = fully open, 0 = fully closed).
     * Resolved analytically from [currentTimeSec] against [blinkSchedule] rather
     * than a live frame-to-frame timer — the same reason [seekTo] uses
     * [EasingMath.springAnalytical] instead of physics integration: a stateful
     * random timer would make preview and export blink at different moments for
     * the same timestamp. Call [loadBlinkSchedule] whenever the project loads or
     * its script/audio duration changes.
     */
    val currentEyeOpenness: Float get() = resolveEyeOpenness(currentTimeSec)

    // ── Internal state ────────────────────────────────────────────────────────

    private val springVelocities: FloatArray = FloatArray(n)
    private var timeline: List<BakedKeyframe> = emptyList()
    /** Current playback position in seconds. Public so [com.example.ui.canvas.AnimationSurfaceView] can expose it for the scrubber. */
    var currentTimeSec: Float = 0f
        private set
    private var smoothedAmplitude: Float = 0f

    /** True when the active keyframe's ease is `"rigid"` — [tick] bypasses spring integration entirely when this is set. */
    private var activeKeyframeIsRigid: Boolean = false

    /**
     * True only after [loadTimeline] was called with `snapToCurrentTime = false` (a script edit while
     * playing): until the angles have converged on the new target, [tick] chases it with a spring so the
     * figure does not pop. At every other time [currentAngles] IS the analytic evaluation that seek and
     * export use, so preview and export agree (WP0.5, spring parity).
     */
    private var reloadChase: Boolean = false
    /** Merged, sorted, deterministic blink trigger times (script + natural). Set via [loadBlinkSchedule]. */
    @Volatile private var blinkSchedule: FloatArray = FloatArray(0)
    /** Deterministic idle-fidget trigger times, scheduled only inside sufficiently silent stretches. Set via [loadFidgetSchedule]. */
    @Volatile private var fidgetSchedule: FloatArray = FloatArray(0)

    @Volatile var amplitudeSettings: AmplitudeSettings = AmplitudeSettings()
    @Volatile var rawAmplitude: Float = 0f          // set from AudioPlayer each frame
    @Volatile var rawMouthShape: Int = MouthShape.CLOSED  // set from AudioPlayer each frame

    // Pre-allocated working arrays — zero allocation in the hot path
    private val baseAngles: FloatArray = FloatArray(n)  // target angles from timeline
    private val ampDelta:   FloatArray = FloatArray(n)  // amplitude-driven offsets

    // ── Acting layer (WP2.1) ──────────────────────────────────────────────────
    // The layer reads the base frame (a view of currentAngles) and may fill actingOut; neither is allocated per frame.
    private val actingBase = ActingFrame(currentAngles)
    private val actingOut = ActingFrame(FloatArray(n))
    private var actedActive = false
    private var actingMotion: ActingMotion? = null
    // Speech mouth (WP2.4): baked from the context's envelope and classes; rebuilt only when one of them (by identity) or the
    // silence threshold changes. Touched only by the thread that calls applyActing.
    private var mouthTrack: MouthTrack? = null
    private var mouthTrackEnvelope: FloatArray? = null
    private var mouthTrackShapes: IntArray? = null
    private var mouthTrackThreshold: Float = Float.NaN

    /** Set by the owner of the engine (preview view or exporter). Null or OFF: the legacy path, no work. Re-applies at the current time. */
    @Volatile var actingContext: ActingContext? = null
        set(value) {
            field = value
            applyActing(currentTimeSec)
        }

    /** L2.4: applies the acting layer again at the current time, after a paused preview swapped something a verb aims at (a layer). */
    fun refreshActing() = applyActing(currentTimeSec)

    /** I11: the first fault inside the acting layer (the layer then falls back to the base state). Read by tests and diagnostics. */
    val actingFault = ActingFault()

    // Bone index cache for amplitude modulation
    private val idxTorso    = rig.BONE_INDEX["torso"]    ?: -1
    private val idxHead     = rig.BONE_INDEX["head"]     ?: -1
    private val idxArmR     = rig.BONE_INDEX["upper_arm_r"] ?: -1
    private val idxArmL     = rig.BONE_INDEX["upper_arm_l"] ?: -1

    // ── Timeline loading ──────────────────────────────────────────────────────

    /**
     * Loads a new compiled timeline.
     *
     * Deliberately does NOT reset [currentTimeSec] — replacing the timeline (e.g.
     * after a script edit) should not snap playback back to the start. The target
     * pose is recomputed at the current time; if [snapToCurrentTime] is true (the
     * default — used while paused) [currentAngles] jumps straight to the new
     * target so edits are reflected immediately. While playing, leave it false so
     * the spring eases toward the new target instead of popping.
     */
    fun loadTimeline(keyframes: List<BakedKeyframe>, snapToCurrentTime: Boolean = true) {
        timeline = keyframes
        resolveBaseAngles(currentTimeSec)
        if (snapToCurrentTime) {
            baseAngles.copyInto(currentAngles)
            clearAmplitudeRecord()
            springVelocities.fill(0f)
            reloadChase = false
        } else {
            reloadChase = true
        }
        applyActing(currentTimeSec)
    }

    /**
     * Builds the deterministic blink trigger schedule for this project:
     * [scriptedTimes] (from [com.example.data.AnimScript.blinkEvents], always
     * included) merged with an auto-generated natural-blink sequence spanning
     * `[0, durationSec]` when [AmplitudeSettings.naturalBlinkEnabled] is true.
     * The natural sequence uses a FIXED seed ([BLINK_SEED]) rather than a live
     * random timer, so seeking to the same [currentTimeSec] during preview or
     * export always produces the same eye state — see [currentEyeOpenness].
     *
     * Call whenever the active project's script or audio duration changes.
     */
    fun loadBlinkSchedule(scriptedTimes: List<Float>, durationSec: Float) {
        val settings = amplitudeSettings
        val merged = sortedSetOf<Float>()
        merged.addAll(scriptedTimes)
        if (settings.naturalBlinkEnabled && durationSec > 0f) {
            val rng = kotlin.random.Random(BLINK_SEED + blinkSeedOffset)
            val lo = settings.blinkMinIntervalSec.coerceAtLeast(0.5f)
            val hi = settings.blinkMaxIntervalSec.coerceAtLeast(lo + 0.1f)
            var t = lo + rng.nextFloat() * (hi - lo)
            while (t < durationSec) {
                merged.add(t)
                t += lo + rng.nextFloat() * (hi - lo)
            }
        }
        blinkSchedule = merged.toFloatArray()
    }

    /**
     * Builds the deterministic idle-fidget trigger schedule by scanning
     * [envelope] (sampled at [envFps] — e.g. the project's amplitude
     * envelope) for candidate moments that fall inside a stretch of at least
     * [AmplitudeSettings.fidgetMinSilenceSec] below
     * [AmplitudeSettings.silenceThreshold], spaced using
     * [AmplitudeSettings.fidgetMinIntervalSec]/[AmplitudeSettings.fidgetMaxIntervalSec].
     * Uses a FIXED seed ([FIDGET_SEED]) for the same preview/export-determinism
     * reason as [loadBlinkSchedule] — an idempotent export matters for a
     * production workflow (re-exporting the same project shouldn't change
     * the animation).
     *
     * Trades a small amount of precision for simplicity versus a full
     * contiguous-silence pre-scan: each candidate is accepted if a window of
     * [AmplitudeSettings.fidgetMinSilenceSec] centred on it is entirely below
     * threshold, rather than pre-computing exact silent-range boundaries. In
     * practice this lands in the same places for normal speech audio at a
     * fraction of the bookkeeping — flagging this as a simplification rather
     * than claiming it's the more rigorous approach.
     *
     * Call whenever the active project's audio/amplitude envelope changes.
     * Safe to call with an empty envelope — no fidgets get scheduled, and
     * nothing fires anyway when [AmplitudeSettings.idleFidgetEnabled] is off.
     */
    fun loadFidgetSchedule(envelope: FloatArray, envFps: Int) {
        val settings = amplitudeSettings
        val schedule = mutableListOf<Float>()
        if (settings.idleFidgetEnabled && envelope.isNotEmpty() && envFps > 0) {
            val rng = kotlin.random.Random(FIDGET_SEED)
            val durationSec = envelope.size.toFloat() / envFps
            val lo = settings.fidgetMinIntervalSec.coerceAtLeast(0.5f)
            val hi = settings.fidgetMaxIntervalSec.coerceAtLeast(lo + 0.1f)
            val checkFrames = (settings.fidgetMinSilenceSec * envFps).toInt().coerceAtLeast(1)
            var t = lo + rng.nextFloat() * (hi - lo)
            while (t < durationSec) {
                val centerFrame = (t * envFps).toInt()
                val fromFrame = (centerFrame - checkFrames / 2).coerceAtLeast(0)
                val toFrame = (centerFrame + checkFrames / 2).coerceAtMost(envelope.size - 1)
                val isSilentWindow = fromFrame <= toFrame &&
                    (fromFrame..toFrame).all { envelope[it] <= settings.silenceThreshold }
                if (isSilentWindow) schedule.add(t)
                t += lo + rng.nextFloat() * (hi - lo)
            }
        }
        fidgetSchedule = schedule.toFloatArray()
    }

    /** Returns playback to the start. Used by the Stop control. */
    fun reset() {
        currentTimeSec = 0f
        smoothedAmplitude = 0f
        springVelocities.fill(0f)
        reloadChase = false
        resolveBaseAngles(0f)
        baseAngles.copyInto(currentAngles)
        clearAmplitudeRecord()
        lastCueScanTimeSec = cueScanStart(0f)
        pendingSoundEffectTriggers.clear()
        applyActing(0f)
    }

    // ── Tick (called ~60fps from background thread) ───────────────────────────

    /**
     * Advances time by [dtSec] seconds and updates [currentAngles].
     * [rawAmp] is the normalised audio amplitude for this frame (0..1).
     */
    fun tick(dtSec: Float, rawAmp: Float = this.rawAmplitude) {
        val safeDt = dtSec.coerceIn(0f, 0.05f)   // cap to prevent spring explosion on lag
        currentTimeSec += safeDt

        // V2 — fire any sound-effect cues the playhead just crossed. Must run
        // BEFORE lastCueScanTimeSec is updated below, and uses (last, current]
        // so a cue at exactly the new currentTimeSec still fires this frame
        // rather than being skipped to the next.
        if (soundEffectCues.isNotEmpty()) {
            for (cue in soundEffectCues) {
                if (cue.timeSec > lastCueScanTimeSec && cue.timeSec <= currentTimeSec) {
                    pendingSoundEffectTriggers += cue
                }
            }
        }
        lastCueScanTimeSec = currentTimeSec

        // 1. Resolve the pose with the SAME evaluation seek and export use (analytic spring for "spring"
        //    events and, with easeAllWithSpring, for every non-rigid ease; the event's own stiffness and
        //    damping apply). Preview therefore shows what the export will contain (WP0.5, spring parity;
        //    before this, the preview chased the eased value with a fixed stiffness 320 / damping 32 spring).
        resolveBaseAngles(currentTimeSec)

        // 2. currentAngles is that evaluation. The one exception is a hot reload while playing
        //    (loadTimeline with snapToCurrentTime = false): chase the new target with the spring until it
        //    has converged, so an edit does not make the figure pop. "rigid" keyframes always snap.
        if (reloadChase && !activeKeyframeIsRigid) {
            applySpringIntegration(safeDt)
            if (chaseConverged()) reloadChase = false
        } else {
            baseAngles.copyInto(currentAngles)
            springVelocities.fill(0f)
            reloadChase = false
        }

        // 3. Layer amplitude-driven motion on top
        clearAmplitudeRecord()
        val heard = hear(rawAmp, rawMouthShape)
        applyAmplitudeMotion(safeDt, heard)

        // 4. Propagate mouth shape from AudioPlayer → renderer
        currentMouthShape = if (heard == 0f && rawAmp != 0f) MouthShape.CLOSED else rawMouthShape

        // 5. Acting layer (WP2.1): pure function of the state above; a no-op with acting OFF.
        applyActing(currentTimeSec)
    }

    /** Seek without physics — instantly snaps to the correct pose at [timeSec]. */
    fun seekTo(timeSec: Float) {
        currentTimeSec = timeSec
        springVelocities.fill(0f)
        reloadChase = false
        resolveBaseAngles(timeSec)
        baseAngles.copyInto(currentAngles)
        clearAmplitudeRecord()
        // V2 — a seek/scrub should never replay every sound effect between the
        // old and new position; just move the scan pointer, don't fire anything.
        lastCueScanTimeSec = cueScanStart(timeSec)
        pendingSoundEffectTriggers.clear()
        applyActing(timeSec)
    }

    /**
     * Export-only variant of [seekTo] that also applies the amplitude motion
     * layer (idle breathing + talk sway) on top of the scripted pose.
     *
     * Like [tick] (since WP0.5), the pose is resolved analytically (no spring integration,
     * no inter-frame carry-over for the bones). However, [smoothedAmplitude]
     * IS stateful — its low-pass filter accumulates correctly only when frames
     * are called sequentially (0, 1, 2, ...). Never call this out of order.
     *
     * [rawAmp] should be indexed from the pre-baked amplitude envelope at
     * [timeSec], using [AmplitudeAnalyzer.AMPLITUDE_ANALYSIS_FPS] as the
     * envelope sample rate — independent of the export FPS.
     */
    fun seekToWithAmplitude(timeSec: Float, rawAmp: Float, mouthShape: Int = MouthShape.CLOSED) {
        currentTimeSec = timeSec
        springVelocities.fill(0f)
        reloadChase = false
        resolveBaseAngles(timeSec)
        baseAngles.copyInto(currentAngles)
        clearAmplitudeRecord()
        val heard = hear(rawAmp, mouthShape)
        applyAmplitudeMotion(1f / 30f, heard)
        currentMouthShape = if (heard == 0f && rawAmp != 0f) MouthShape.CLOSED else mouthShape
        applyActing(timeSec)
    }

    // ── Private helpers ───────────────────────────────────────────────────────

    /** Records what was heard and returns what the main figure says of it: nothing while an actor has the voice. */
    private fun hear(amplitude: Float, mouthShape: Int): Float {
        heardAmplitude = amplitude
        heardMouthShape = mouthShape
        return if (cast()?.someoneElseSpeaks(currentTimeSec) == true) 0f else amplitude
    }

    /**
     * WP2.6: what the legacy amplitude motion put into the CURRENT frame (idle breath amplitude and frequency, and the talk-sway plus
     * fidget degrees on the torso, head and upper arms), for the acting layer's mood idles to scale. Zero for a frame built without
     * amplitude motion (a paused seek, a reset); nothing here changes the legacy arithmetic.
     */
    private var ampBreathDeg = 0f
    private var ampBreathHz = 0f
    private val ampSway = FloatArray(4)

    private fun clearAmplitudeRecord() {
        ampBreathDeg = 0f
        ampBreathHz = 0f
        ampSway.fill(0f)
    }

    /**
     * Runs the acting layer on the state just computed and records whether the renderers should read [actingOut]
     * ([renderAngles]). Fail-soft (I11): any exception falls back to the base state. With no context or intensity OFF
     * it only clears the flag, so the legacy path does no work and allocates nothing.
     */
    private fun applyActing(timeSec: Float) {
        applyActingLayer(timeSec)
        // natural figures: hips placed from the legs as finally posed, so bent or spread legs keep the feet on the ground
        if (!groundLift.isNaN()) currentHipBobOffset = NaturalPoses.groundOffset(renderAngles, groundLift)
    }

    /** The lift of the current keyframe (see [BakedKeyframe.toLift]); NaN when the figure is not grounded. */
    private var groundLift = Float.NaN

    private fun applyActingLayer(timeSec: Float) {
        val ctx = actingContext
        val off = ctx == null || ctx.intensity == ActingIntensity.OFF
        // WP2.5: the intent verbs are Direction and run at every intensity. A script without verbs (every legacy script) has an empty
        // timeline, so OFF stays the no-work path it always was.
        val verbs = verbsFor()
        if (off && !verbs.mayBeActive(timeSec)) {
            actedActive = false
            return
        }
        actingBase.expression = currentExpression
        actingBase.mouthShape = currentMouthShape
        actingBase.amplitude = smoothedAmplitude
        actingBase.eyeOpenness = resolveEyeOpenness(timeSec)
        actingBase.blinkDurationSec = amplitudeSettings.blinkDurationSec.coerceAtLeast(0.02f)
        actingBase.ampBreathDeg = ampBreathDeg
        actingBase.ampBreathHz = ampBreathHz
        ampSway.copyInto(actingBase.ampSway)
        actingBase.verbs = verbs
        actingBase.faceTurns = !groundLift.isNaN()
        val stage = ctx?.stage ?: ActingStage.DEFAULT
        val place = actingBase.verbPlacement
        place.aspect = stage.aspect.toDouble()
        place.rootX = (currentFigureX ?: stage.rootX).toDouble()
        place.rootY = (currentFigureY ?: stage.rootY).toDouble()
        place.characterScale = (currentFigureScale ?: stage.characterScale).toDouble()
        actingBase.verbTargets = verbTargets
        if (ctx == null || off) {
            actingBase.motion = null
            actingBase.mouthTrack = null
        } else {
            // The motion model reads the compiled timeline; it is rebuilt only when the timeline or the spring setting changes.
            val easeAll = amplitudeSettings.easeAllWithSpring
            val feel = MotionFeel.parse(amplitudeSettings.motionFeel)
            var motion = actingMotion
            if (motion == null || motion.keyframes !== timeline || motion.easeAllWithSpring != easeAll || motion.defaultFeel != feel) {
                motion = ActingMotion(timeline, easeAll, feel)
                actingMotion = motion
            }
            actingBase.motion = motion
            // I11: a failing bake leaves the legacy mouth and is recorded like any other acting fault.
            actingBase.mouthTrack = try { speechMouthTrack(ctx) } catch (e: Throwable) { actingFault.record(e); null }
        }
        val acted = actingFault.guard(actingBase) { ActingLayer.apply(actingBase, ctx, timeSec, actingOut) }
        actedActive = acted === actingOut
    }

    // ── Intent verbs (WP2.5) ───────────────────────────────────────────────────
    private var verbTimeline: ActVerbTimeline? = null
    private var verbTimelineSource: List<BakedKeyframe>? = null

    /** The verbs of the current timeline, rebuilt only when the timeline object changes (identity). Empty for every script without `act`. */
    private fun verbsFor(): ActVerbTimeline {
        var vt = verbTimeline
        if (vt == null || verbTimelineSource !== timeline) {
            vt = ActVerbTimeline.fromKeyframes(timeline)
            verbTimeline = vt
            verbTimelineSource = timeline
        }
        return vt
    }

    /** Resolves `layer:<id>` for the aimed verbs from this engine's own overlay layers (normalized screen position at the time; camera not applied). */
    private val verbTargets: ActingTargets = object : ActingTargets {
        override fun resolve(targetId: String, timeSec: Float, out: FloatArray): Boolean {
            if (!targetId.startsWith("layer:")) return false
            val id = targetId.substring(6)
            val layers = overlayLayers
            if (layers.none { it.id == id }) return false
            val partials = OverlayResolver.resolveTimeBased(layers, timeSec)
            val j = partials.indexOfFirst { it.id == id }
            if (j < 0) return false
            val resolved = OverlayResolver.applyParenting(partials, emptyMap())
            out[0] = resolved[j].x
            out[1] = resolved[j].y
            return true
        }
    }

    /**
     * The baked speech mouth for [ctx], or null when the legacy mouth must stay: amplitude motion switched off, no envelope,
     * or an envelope that is not at the analysis rate. The bake runs once per (envelope, classes, threshold).
     */
    private var mouthTrackCast: Cast? = null

    private fun speechMouthTrack(ctx: ActingContext): MouthTrack? {
        val s = amplitudeSettings
        if (!s.enabled || ctx.envelope.isEmpty() || ctx.envelopeFps != ActingParams.MOUTH_ENV_FPS) return null
        var track = mouthTrack
        if (track == null || mouthTrackEnvelope !== ctx.envelope || mouthTrackShapes !== ctx.mouthShapes ||
            mouthTrackThreshold != s.silenceThreshold || mouthTrackCast !== cast()) {
            mouthTrackCast = cast()
            val c = cast()
            val spoken = if (c == null || !c.anyoneTalks) ctx.envelope
                         else c.masked(ctx.envelope, ctx.envelopeFps) { !c.someoneElseSpeaks(it) }
            track = MouthTrack.bake(spoken, ctx.mouthShapes, s.silenceThreshold)
            mouthTrack = track
            mouthTrackEnvelope = ctx.envelope
            mouthTrackShapes = ctx.mouthShapes
            mouthTrackThreshold = s.silenceThreshold
        }
        return track
    }

    /**
     * Fills [baseAngles] with the target total angles at [timeSec].
     *
     * For each keyframe whose transition window contains [timeSec], the
     * progress [t] is computed and the appropriate easing applied.
     * The LAST matching keyframe wins (since events are sorted by time).
     */
    private fun resolveBaseAngles(timeSec: Float) {
        if (timeline.isEmpty()) {
            bones.forEachIndexed { i, b -> baseAngles[i] = b.defaultAngleDegrees }
            activeKeyframeIsRigid = false
            currentExpression = Expression.NORMAL
            currentCameraZoom = 1f
            currentCameraPanX = 0f
            currentCameraPanY = 0f
            currentShakeIntensity = 0f
            currentSkyColor = null
            currentGroundColor = null
            currentHorizonY = null
            currentSceneShape = SceneShape.NONE
            currentSceneAtmosphere = SceneAtmosphere.NONE
            currentFigureX = null
            currentFigureY = null
            currentFigureScale = null
            currentHeadScale = null
            currentFigureOpacity = null
            currentBoneColor = null
            currentHeadColor = null
            currentJointColor = null
            currentBgColor = null
            currentBackgroundGradientColor = null
            currentBackgroundStyle = null
            currentGroundLineColor = null
            currentShowGroundLine = null
            currentGroundLineYFraction = null
            currentMouthColor = null
            currentEyeColor = null
            currentEyebrowColor = null
            currentHipBobOffset = 0f
            currentStretch = 1f
            groundLift = Float.NaN
            return
        }

        // Find the active keyframe — binary search for the rightmost keyframe
        // whose timeSec <= timeSec. Safe because TimelineCompiler always hands
        // us `timeline` pre-sorted ascending by timeSec (see its sortedBy call),
        // and this must handle BOTH sequential tick() calls and random-access
        // seekTo()/seekToWithAmplitude() calls correctly — a forward-only
        // cursor would break on scrubbing backward, so binary search (stateless,
        // correct for any access pattern) is used instead of an advancing index.
        var lo = 0
        var hi = timeline.size - 1
        var activeIdx = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (timeline[mid].timeSec <= timeSec) {
                activeIdx = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }

        val kf = if (activeIdx >= 0) timeline[activeIdx] else timeline.first()
        val elapsed  = (timeSec - kf.timeSec).coerceAtLeast(0f)
        val t        = (elapsed / kf.duration).coerceIn(0f, 1f)

        activeKeyframeIsRigid = kf.ease == "rigid"

        // The motion feel shapes the joints; camera, scene and colours follow the plain authored ease (in SNAPPY, the joints'
        // own curve, as before). "rigid" snaps in every feel.
        val feel = kf.feel ?: MotionFeel.parse(amplitudeSettings.motionFeel)
        val easeAll = amplitudeSettings.easeAllWithSpring
        val poseT = MotionFeel.shape(feel, kf.ease, t, easeAll, kf.springStiffness, kf.springDamping)
        val easedT = if (feel == MotionFeel.SNAPPY) poseT
            else MotionFeel.shape(MotionFeel.NATURAL, kf.ease, t, false, kf.springStiffness, kf.springDamping)
        currentStretch = if (feel == MotionFeel.CARTOON && !activeKeyframeIsRigid) {
            var largest = 0f
            for (i in 0 until n) largest = max(largest, abs(kf.toAngles[i] - kf.fromAngles[i]))
            MotionFeel.stretch(feel, t, if (largest < 15f) 0f else largest / 90f)
        } else 1f

        groundLift = if (kf.toLift.isNaN()) Float.NaN else {
            val from = if (kf.fromLift.isNaN()) 0f else kf.fromLift
            from + (kf.toLift - from) * easedT.coerceIn(0f, 1f)
        }
        for (i in 0 until n) {
            baseAngles[i] = kf.fromAngles[i] + (kf.toAngles[i] - kf.fromAngles[i]) * poseT
        }

        // ── V2 — face + camera, resolved from the same active keyframe/progress ──
        currentExpression = kf.expression
        currentCameraZoom = kf.fromCameraZoom + (kf.toCameraZoom - kf.fromCameraZoom) * easedT
        currentCameraPanX = kf.fromCameraPanX + (kf.toCameraPanX - kf.fromCameraPanX) * easedT
        currentCameraPanY = kf.fromCameraPanY + (kf.toCameraPanY - kf.fromCameraPanY) * easedT

        // Shake is a one-shot burst tied to this keyframe's OWN start time, not
        // to transition progress — it decays over a fixed short window
        // regardless of how long the pose transition itself takes.
        val shakeElapsed = timeSec - kf.timeSec
        currentShakeIntensity = if (kf.cameraShake > 0f && shakeElapsed < SHAKE_DECAY_SEC) {
            kf.cameraShake * (1f - shakeElapsed / SHAKE_DECAY_SEC)
        } else 0f

        // ── WP3.7 camera reactivity: additive offsets on what the events set, only inside a script-opened window and only when
        // the audio is analysed. A fault is recorded and the reaction skipped (I11); the camera is then exactly the scripted one. ──
        val reactWindows = cameraReact
        val reactSource = audioBands
        if (reactWindows.isNotEmpty() && reactSource != null) {
            try {
                val r = CameraReactions.Result()
                CameraReactions.accumulate(reactWindows, timeSec.toDouble(), reactSource, r)
                if (r.dZoom != 0.0) currentCameraZoom = (currentCameraZoom + r.dZoom.toFloat()).coerceIn(CameraReactions.MIN_ZOOM, CameraReactions.MAX_ZOOM)
                if (r.dShake != 0.0) currentShakeIntensity = (currentShakeIntensity + r.dShake.toFloat()).coerceIn(0f, 1f)
            } catch (e: Throwable) {
                CameraReactions.recordFault(e)
            }
        }

        // ── V2 — scene, same active-keyframe/progress basis as camera above ──
        currentSkyColor    = lerpNullableColor(kf.fromSkyColor, kf.toSkyColor, easedT)
        currentGroundColor = lerpNullableColor(kf.fromGroundColor, kf.toGroundColor, easedT)
        currentHorizonY    = lerpNullableFloat(kf.fromHorizonY, kf.toHorizonY, easedT)
        currentSceneShape      = kf.sceneShape
        currentSceneAtmosphere = kf.sceneAtmosphere

        // ── Figure transform + figure/scene colors, same active-keyframe/
        // progress basis, reusing the exact same lerp helpers as scene above ──
        currentFigureX     = lerpNullableFloat(kf.fromFigureX, kf.toFigureX, easedT)
        currentFigureY     = lerpNullableFloat(kf.fromFigureY, kf.toFigureY, easedT)
        currentFigureScale = lerpNullableFloat(kf.fromFigureScale, kf.toFigureScale, easedT)
        currentHeadScale   = lerpNullableFloat(kf.fromHeadScale, kf.toHeadScale, easedT)
        currentFigureOpacity = lerpNullableFloat(kf.fromFigureOpacity, kf.toFigureOpacity, easedT)
        currentBoneColor   = lerpNullableColor(kf.fromBoneColor, kf.toBoneColor, easedT)
        currentHeadColor   = lerpNullableColor(kf.fromHeadColor, kf.toHeadColor, easedT)
        currentJointColor  = lerpNullableColor(kf.fromJointColor, kf.toJointColor, easedT)
        currentBgColor     = lerpNullableColor(kf.fromBgColor, kf.toBgColor, easedT)
        currentBackgroundGradientColor = lerpNullableColor(kf.fromBackgroundGradientColor, kf.toBackgroundGradientColor, easedT)
        currentBackgroundStyle    = kf.backgroundStyle
        currentGroundLineColor    = lerpNullableColor(kf.fromGroundLineColor, kf.toGroundLineColor, easedT)
        currentShowGroundLine     = kf.showGroundLine
        currentGroundLineYFraction = lerpNullableFloat(kf.fromGroundLineYFraction, kf.toGroundLineYFraction, easedT)
        currentMouthColor  = lerpNullableColor(kf.fromMouthColor, kf.toMouthColor, easedT)
        currentEyeColor    = lerpNullableColor(kf.fromEyeColor, kf.toEyeColor, easedT)
        currentEyebrowColor = lerpNullableColor(kf.fromEyebrowColor, kf.toEyebrowColor, easedT)

        // Live per-frame correction, not a lerped precomputed offset — see
        // StickFigureRig.WALK_STANCE_TARGET_Y_NORMALIZED's doc comment for
        // why (verified numerically: lerping a fixed offset drifts ~0.06
        // normalized units at the transition's midpoint; this doesn't).
        // Gated on BOTH ends being walk_a/walk_b (not "either end") so a
        // transition into/out of the walk cycle just holds 0f rather than
        // popping — the discontinuity that would cause is a smaller, more
        // localized visual cost than trying to correct partway through an
        // unrelated pose's own leg geometry.
        currentHipBobOffset = if (setOf(kf.fromPoseId, kf.toPoseId) == StickFigureRig.WALK_POSE_PAIR) {
            val idxUpperR = rig.BONE_INDEX.getValue("upper_leg_r")
            val idxLowerR = rig.BONE_INDEX.getValue("lower_leg_r")
            val idxUpperL = rig.BONE_INDEX.getValue("upper_leg_l")
            val idxLowerL = rig.BONE_INDEX.getValue("lower_leg_l")
            val absUpperR = baseAngles[idxUpperR]
            val absLowerR = absUpperR + baseAngles[idxLowerR]
            val absUpperL = baseAngles[idxUpperL]
            val absLowerL = absUpperL + baseAngles[idxLowerL]
            val footYR = bones[idxUpperR].normalizedLength * sin(Math.toRadians(absUpperR.toDouble())).toFloat() +
                         bones[idxLowerR].normalizedLength * sin(Math.toRadians(absLowerR.toDouble())).toFloat()
            val footYL = bones[idxUpperL].normalizedLength * sin(Math.toRadians(absUpperL.toDouble())).toFloat() +
                         bones[idxLowerL].normalizedLength * sin(Math.toRadians(absLowerL.toDouble())).toFloat()
            val liveStanceDepth = max(footYR, footYL)
            StickFigureRig.WALK_STANCE_TARGET_Y_NORMALIZED - liveStanceDepth
        } else 0f
    }

    /**
     * Interpolates two nullable ARGB colors. Null means "no scripted override
     * yet" (see [BakedKeyframe]'s doc comment) — if [to] is null there's
     * nothing to transition toward, so the result is just [from] (itself
     * possibly null). If only [from] is null (the very first override just
     * appeared this keyframe), interpolating from garbage would flash — so we
     * snap-hold [to] for this keyframe rather than lerp from nothing.
     */
    private fun lerpNullableColor(from: Long?, to: Long?, t: Float): Long? {
        if (to == null) return from
        val start = from ?: return to
        return lerpColor(start, to, t)
    }

    private fun lerpNullableFloat(from: Float?, to: Float?, t: Float): Float? {
        if (to == null) return from
        val start = from ?: return to
        return start + (to - start) * t
    }

    /** Component-wise ARGB lerp between two 0xAARRGGBB Longs. */
    private fun lerpColor(from: Long, to: Long, t: Float): Long {
        val ct = t.coerceIn(0f, 1f)
        fun ch(shift: Int): Long {
            val a = (from shr shift) and 0xFFL
            val b = (to shr shift) and 0xFFL
            return (a + (b - a) * ct).toLong().coerceIn(0L, 255L) shl shift
        }
        return ch(24) or ch(16) or ch(8) or ch(0)
    }

    private fun resolveEyeOpenness(timeSec: Float): Float {
        val schedule = blinkSchedule
        if (schedule.isEmpty()) return 1f
        // Same "last matching wins" scan as the keyframe search above — blink
        // counts are small (at most a few dozen per project) so a linear scan
        // costs nothing meaningful at 60fps.
        var lastBlinkTime = -1f
        for (bt in schedule) {
            if (bt <= timeSec) lastBlinkTime = bt else break
        }
        if (lastBlinkTime < 0f) return 1f
        val dur = amplitudeSettings.blinkDurationSec.coerceAtLeast(0.02f)
        val elapsed = timeSec - lastBlinkTime
        if (elapsed >= dur) return 1f
        // Triangular curve: open → fully closed at the midpoint → open.
        val half = dur / 2f
        return if (elapsed < half) 1f - (elapsed / half) else (elapsed - half) / half
    }

    /**
     * Returns a signed -1..1 "bump" for the fidget active at [timeSec] (0 if
     * none) — magnitude follows a smooth ease-in/hold/ease-out curve, sign
     * gives a cheap left/right variation derived from the trigger's own
     * timestamp so consecutive fidgets don't look identical. Not a real
     * random source — just enough variety for a barely-visible cosmetic
     * effect; not worth a second parallel schedule array for this.
     */
    private fun resolveFidgetBump(timeSec: Float): Float {
        val schedule = fidgetSchedule
        if (schedule.isEmpty()) return 0f
        var lastFidgetTime = -1f
        for (ft in schedule) {
            if (ft <= timeSec) lastFidgetTime = ft else break
        }
        if (lastFidgetTime < 0f) return 0f
        val dur = amplitudeSettings.fidgetDurationSec.coerceAtLeast(0.1f)
        val elapsed = timeSec - lastFidgetTime
        if (elapsed >= dur) return 0f
        val shape = sin(PI.toFloat() * (elapsed / dur).coerceIn(0f, 1f))
        val sign = if (((lastFidgetTime * 137f).toInt()) % 2 == 0) 1f else -1f
        return shape * sign
    }

    /** Pre-allocated output buffer for springEulerStep — avoids Pair allocation in the hot path. */
    private val springStep = FloatArray(2)   // [0]=newPos, [1]=newVel

    /** 4-step Euler spring integration toward [baseAngles]. */
    /** True once every bone is within 0.01 degrees of its target and has almost stopped moving. */
    private fun chaseConverged(): Boolean {
        for (i in 0 until n) {
            if (abs(currentAngles[i] - baseAngles[i]) > 0.01f || abs(springVelocities[i]) > 0.1f) return false
        }
        return true
    }

    private fun applySpringIntegration(dt: Float) {
        val subDt = dt / 4f
        repeat(4) {
            for (i in 0 until n) {
                EasingMath.springEulerStep(
                    pos       = currentAngles[i],
                    vel       = springVelocities[i],
                    target    = baseAngles[i],
                    stiffness = 320f,
                    damping   = 32f,
                    dt        = subDt,
                    out       = springStep
                )
                currentAngles[i]    = springStep[0]
                springVelocities[i] = springStep[1]
            }
        }
    }

    /**
     * Adds amplitude-driven oscillation on top of the timeline-driven angles.
     *
     * Two layers:
     *  - Idle breathing: always present, low amplitude, slow sin wave.
     *  - Talk motion: active above [AmplitudeSettings.silenceThreshold],
     *    proportional to smoothed amplitude, faster oscillation.
     */
    private fun applyAmplitudeMotion(dt: Float, rawAmp: Float) {
        val s = amplitudeSettings
        if (!s.enabled) return

        // Smooth amplitude with a one-pole low-pass filter
        smoothedAmplitude += (rawAmp - smoothedAmplitude) * (1f - s.smoothingFactor)

        val t = currentTimeSec.toDouble()

        // ── Idle breathing ────────────────────────────────────────────────────
        val breathOsc = sin(2.0 * PI * s.breathFreqHz * t).toFloat()
        if (idxTorso  >= 0) currentAngles[idxTorso]  += breathOsc * s.idleBreathAmplitude
        if (idxHead   >= 0) currentAngles[idxHead]   -= breathOsc * (s.idleBreathAmplitude * 0.5f)
        // WP2.6: remember what this frame carries so the mood idles can scale it (read only by the acting layer).
        ampBreathDeg = s.idleBreathAmplitude
        ampBreathHz = s.breathFreqHz

        // ── Talk motion (only when above silence threshold) ───────────────────
        if (smoothedAmplitude > s.silenceThreshold) {
            val talkOsc  = sin(2.0 * PI * s.talkFreqHz * t).toFloat()
            val strength = smoothedAmplitude - s.silenceThreshold

            if (idxTorso >= 0) {
                val x = talkOsc * s.talkTorsoAmplitude * strength
                currentAngles[idxTorso] += x
                ampSway[0] += x
            }
            if (idxHead  >= 0) {
                val x = talkOsc * s.talkHeadNodAmplitude * strength
                currentAngles[idxHead]  += x
                ampSway[1] += x
            }

            if (s.armSwayEnabled) {
                val armOsc = sin(2.0 * PI * (s.talkFreqHz * 0.5) * t).toFloat()
                if (idxArmR >= 0) {
                    val x = armOsc * s.armSwayAmplitude * strength
                    currentAngles[idxArmR] += x
                    ampSway[2] += x
                }
                if (idxArmL >= 0) {
                    val x = armOsc * s.armSwayAmplitude * strength
                    currentAngles[idxArmL] -= x
                    ampSway[3] -= x
                }
            }
        }

        // ── Idle fidget ──────────────────────────────────────────────────────
        // loadFidgetSchedule() only ever places triggers inside confirmed-quiet
        // stretches, so no extra runtime amplitude check is needed here — the
        // schedule itself already encodes "only during silence".
        if (s.idleFidgetEnabled) {
            val fidget = resolveFidgetBump(currentTimeSec)
            if (fidget != 0f) {
                if (idxTorso >= 0) {
                    val x = fidget * s.fidgetAmplitude
                    currentAngles[idxTorso] += x
                    ampSway[0] += x
                }
                if (idxHead  >= 0) {
                    val x = fidget * s.fidgetAmplitude * 0.4f
                    currentAngles[idxHead]  -= x
                    ampSway[1] -= x
                }
                val armIdx = if (fidget > 0f) idxArmR else idxArmL
                if (armIdx >= 0) {
                    val x = fidget * s.fidgetAmplitude * 0.6f
                    currentAngles[armIdx] += x
                    if (fidget > 0f) ampSway[2] += x else ampSway[3] += x
                }
            }
        }

        // Apply angle constraints
        for (i in 0 until n) {
            val bone = bones[i]
            val totalMin = bone.minAngleDegrees?.let { bone.defaultAngleDegrees + it }
            val totalMax = bone.maxAngleDegrees?.let { bone.defaultAngleDegrees + it }
            if (totalMin != null && totalMax != null) {
                if (currentAngles[i] < totalMin) {
                    currentAngles[i] = totalMin
                    springVelocities[i] = 0f
                } else if (currentAngles[i] > totalMax) {
                    currentAngles[i] = totalMax
                    springVelocities[i] = 0f
                }
            }
        }
    }

    // ── Pose editor helpers ───────────────────────────────────────────────────

    /** Directly set a bone's total angle (for the interactive pose editor). */
    fun setBoneAngle(boneIndex: Int, totalAngleDegrees: Float) {
        if (boneIndex in 0 until n) {
            currentAngles[boneIndex]    = totalAngleDegrees
            springVelocities[boneIndex] = 0f
            baseAngles[boneIndex]       = totalAngleDegrees
        }
    }

    /** Returns the active rotation offset (total − default) for each bone. */
    fun captureRelativeAngles(): Map<String, Float> {
        return bones.mapIndexedNotNull { i, bone ->
            val offset = currentAngles[i] - bone.defaultAngleDegrees
            if (abs(offset) > 0.5f) bone.id to offset else null
        }.toMap()
    }

    companion object {
        /** Fixed window over which a one-shot [com.example.data.ScriptEvent.cameraShake] burst decays to zero. */
        private const val SHAKE_DECAY_SEC = 0.3f
        /**
         * Fixed seed for the natural-blink sequence in [loadBlinkSchedule]. Must
         * never change to a time-based or otherwise non-deterministic value —
         * doing so would make preview and export blink at different times for
         * the same project.
         */
        private const val BLINK_SEED = 20260701L
        /** Fixed seed for [loadFidgetSchedule] — same determinism reasoning as [BLINK_SEED]. */
        private const val FIDGET_SEED = 20260702L
    }
}
