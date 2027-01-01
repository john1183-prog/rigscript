package com.example.engine

import com.example.data.AnimScript
import com.example.engine.walk.WalkCommand
import com.example.engine.walk.WalkPlan
import com.example.data.PoseDef

/**
 * A single compiled keyframe ready for the render loop.
 *
 * [timeSec]        When this pose change begins (absolute, seconds from audio start).
 * [duration]       Transition duration in seconds.
 * [ease]           Easing type string forwarded to [EasingMath.ease]. `"rigid"` means
 *                  [PlaybackEngine] snaps directly to [toAngles]/camera targets with
 *                  no interpolation and no spring chase, regardless of
 *                  [com.example.data.AmplitudeSettings.easeAllWithSpring].
 * [fromAngles]     Total bone angles (defaultAngle + poseOffset) at the START of transition.
 * [toAngles]       Total bone angles at the END of transition (the target pose).
 * [springStiffness]/[springDamping] Forwarded to the spring integrator when ease=="spring"
 *                  or when [com.example.data.AmplitudeSettings.easeAllWithSpring] applies
 *                  the default spring chase to a non-"rigid" transition.
 * [expression]     Resolved [Expression] constant active as of this keyframe — carries
 *                  forward from the previous keyframe when the source event's
 *                  `expression` field was null (same carry-forward rule as pose).
 * [fromCameraZoom]/[toCameraZoom]           Camera zoom, interpolated like pose angles.
 * [fromCameraPanX]/[toCameraPanX]           Horizontal pan, fraction of canvas width.
 * [fromCameraPanY]/[toCameraPanY]           Vertical pan, fraction of canvas height.
 * [cameraShake]    One-shot shake intensity triggered AT [timeSec]. Does NOT carry
 *                  forward — 0f unless the source event explicitly set it.
 * [fromSkyColor]/[toSkyColor]         Sky/background color, interpolated like
 *                  camera zoom. Null means "no scripted override was ever set
 *                  as of this keyframe" — [PlaybackEngine]/[RigRenderer] fall
 *                  back to [com.example.data.AppearanceSettings]'s bg color in
 *                  that case, so a project with no scene events renders
 *                  exactly as before this feature existed.
 * [fromGroundColor]/[toGroundColor]   Same null-means-no-override rule, for the ground band.
 * [fromHorizonY]/[toHorizonY]         Same null-means-no-override rule, for the horizon line's Y fraction.
 * [sceneShape]     Current background silhouette — one of [SceneShape]'s
 *                  constants. Snap semantics (carry-forward, no interpolation),
 *                  same as [expression].
 * [sceneAtmosphere] Current foreground weather/atmosphere overlay — one of
 *                  [SceneAtmosphere]'s constants. Snap semantics, same as [expression].
 * [fromFigureX]/[toFigureX], [fromFigureY]/[toFigureY],
 * [fromFigureScale]/[toFigureScale], [fromHeadScale]/[toHeadScale],
 * [fromFigureOpacity]/[toFigureOpacity]
 *                  Figure position/scale/opacity, interpolated like camera zoom.
 *                  Null-means-no-override, same rule as [fromSkyColor] —
 *                  BUT unlike camera zoom's universal "1.0 = no-op" default,
 *                  there's no single correct fallback value here (it depends
 *                  on the project's own [com.example.data.AppearanceSettings]),
 *                  which is exactly why these are nullable Float? rather than
 *                  cameraZoom's non-nullable-with-hardcoded-default pattern.
 * [fromBoneColor]/[toBoneColor] .. [fromEyebrowColor]/[toEyebrowColor]
 *                  Figure/scene colors, interpolated like [fromSkyColor],
 *                  same null-means-no-override rule.
 * [backgroundStyle]/[showGroundLine] Snap semantics like [sceneShape] — a
 *                  string/boolean can't meaningfully interpolate. Nullable
 *                  (unlike [sceneShape]'s non-null NONE sentinel) because
 *                  there's no natural "off" state distinct from "inherit
 *                  the project's own setting" for either of these.
 * [fromGroundLineYFraction]/[toGroundLineYFraction] Interpolated like
 *                  [fromHorizonY], same null-means-no-override rule.
 * [fromPoseId]/[toPoseId] The raw pose ID string at each end of this
 *                  transition (e.g. "walk_a", "stand_straight") — [toAngles]
 *                  already bakes the pose's angles in, so nothing else reads
 *                  these for angle math; they exist purely so consumers can
 *                  recognize specific named poses without re-deriving
 *                  identity from angle values. Added for
 *                  [StickFigureRig.WALK_STANCE_TARGET_Y_NORMALIZED] lookups —
 *                  see [PlaybackEngine.currentHipBobOffset].
 */
data class BakedKeyframe(
    val timeSec: Float,
    val duration: Float,
    val ease: String,
    val fromAngles: FloatArray,
    val toAngles: FloatArray,
    val springStiffness: Float,
    val springDamping: Float,
    val expression: Int,
    val fromCameraZoom: Float,
    val toCameraZoom: Float,
    val fromCameraPanX: Float,
    val toCameraPanX: Float,
    val fromCameraPanY: Float,
    val toCameraPanY: Float,
    val cameraShake: Float,
    val fromSkyColor: Long?,
    val toSkyColor: Long?,
    val fromGroundColor: Long?,
    val toGroundColor: Long?,
    val fromHorizonY: Float?,
    val toHorizonY: Float?,
    val sceneShape: String,
    val sceneAtmosphere: String,
    // Figure transform
    val fromFigureX: Float?,
    val toFigureX: Float?,
    val fromFigureY: Float?,
    val toFigureY: Float?,
    val fromFigureScale: Float?,
    val toFigureScale: Float?,
    val fromHeadScale: Float?,
    val toHeadScale: Float?,
    val fromFigureOpacity: Float?,
    val toFigureOpacity: Float?,
    // Figure & scene colors
    val fromBoneColor: Long?,
    val toBoneColor: Long?,
    val fromHeadColor: Long?,
    val toHeadColor: Long?,
    val fromJointColor: Long?,
    val toJointColor: Long?,
    val fromBgColor: Long?,
    val toBgColor: Long?,
    val fromBackgroundGradientColor: Long?,
    val toBackgroundGradientColor: Long?,
    val backgroundStyle: String?,
    val fromGroundLineColor: Long?,
    val toGroundLineColor: Long?,
    val showGroundLine: Boolean?,
    val fromGroundLineYFraction: Float?,
    val toGroundLineYFraction: Float?,
    val fromMouthColor: Long?,
    val toMouthColor: Long?,
    val fromEyeColor: Long?,
    val toEyeColor: Long?,
    val fromEyebrowColor: Long?,
    val toEyebrowColor: Long?,
    val fromPoseId: String,
    val toPoseId: String,
    /** WP2.5 intent verbs and emote carried from the event (null = none); read by `engine.acting.ActVerbTimeline` and `EmoteExpander`. */
    val act: String? = null,
    val actTarget: String? = null,
    val actIntensity: Float = 0.7f,
    val emote: String? = null,
    /** The motion feel an event asked for (carried forward); null = the project's. */
    val feel: MotionFeel? = null,
    /** Grounded (natural) figures only: how far the feet leave the ground in the old and new pose; NaN = not grounded. */
    val fromLift: Float = Float.NaN,
    val toLift: Float = Float.NaN,
    /** The script's walks and turns (the same object on every keyframe); null when it has none. */
    val walkPlan: WalkPlan? = null
)

/**
 * A caption cue extracted from [com.example.data.ScriptEvent.caption]. Kept as
 * a separate flat list rather than folded into [BakedKeyframe] because
 * captions use BOUNDED-WINDOW visibility (show for [durationSec] then vanish)
 * instead of the carry-forward semantics every other keyframe field uses — see
 * [com.example.data.ScriptEvent.caption]'s doc comment. Folding it into
 * BakedKeyframe would require every consumer to re-derive "is this still
 * within its window" from data that doesn't carry-forward, which is exactly
 * the bug class bounded-window semantics exist to avoid.
 */
data class CaptionCue(
    val startSec: Float,
    val endSec: Float,
    val text: String
)

/**
 * A one-shot sound-effect trigger extracted from [com.example.data.ScriptEvent.soundEffect].
 * Bounded to a single instant, not a window — unlike [CaptionCue], there's no
 * "end" time; playback duration is however long the referenced clip actually
 * is. Kept separate from [BakedKeyframe] for the same reason [CaptionCue] is:
 * this doesn't carry forward, so folding it into carry-forward keyframe
 * state would misrepresent it.
 *
 * [clipId] is resolved against the project's sound-effect library
 * (`ProjectDef.soundEffects`) by the caller — [TimelineCompiler] itself has
 * no knowledge of `ProjectDef` and doesn't validate the id exists.
 */
data class SoundEffectCue(
    val timeSec: Float,
    val clipId: String,
    val volumeMultiplier: Float
)

/**
 * Compiles an [AnimScript] into an ordered [List<BakedKeyframe>].
 *
 * [poseResolver] is called with a pose ID and should return the matching [PoseDef]
 * (looking first in the global DB, then in built-in poses). Unknown pose IDs log a
 * warning and fall back to the rest position.
 */
object TimelineCompiler {

    fun compile(
        script: AnimScript,
        poseResolver: (String) -> PoseDef?
    ): List<BakedKeyframe> {
        val rig    = StickFigureRig
        val bones  = rig.BONES
        val n      = rig.BONE_COUNT

        // Default total angles = each bone's defaultAngleDegrees (pose offset = 0)
        val defaultAngles = FloatArray(n) { i -> bones[i].defaultAngleDegrees }

        // Sort events by time, so we can compute fromAngles from the previous event's target.
        val sorted = script.events.sortedBy { it.timeSec }

        val result = mutableListOf<BakedKeyframe>()
        // A natural-style resolver gives the redrawn standing pose: start from it, and ground every keyframe's figure.
        val rest = poseResolver("stand_straight")
        val grounded = rest != null && rest === NaturalPoses.of("stand_straight")
        var prevLift = if (grounded) 0f else Float.NaN
        var prevAngles = defaultAngles.copyOf()   // angles at the END of previous keyframe
        if (grounded) for (i in 0 until n) prevAngles[i] += rest!!.joints[bones[i].id] ?: 0f
        // Matches prevAngles' own "as if we came from rest" initialization —
        // stand_straight is the pose whose angles ARE defaultAngles (emptyMap
        // deltas). See StickFigureRig.WALK_STANCE_TARGET_Y_NORMALIZED's doc comment
        // for why this identity is threaded through at all.
        var prevPoseId = "stand_straight"

        // V2 — carried state across events. Expression and camera both use
        // carry-forward semantics identical to pose: a null field on the event
        // means "keep whatever was active", not "reset to default/NORMAL".
        val walkCommands = ArrayList<WalkCommand>()
        var currentExpression = Expression.NORMAL
        var currentFeel: MotionFeel? = null
        var prevZoom = 1f
        var prevPanX = 0f
        var prevPanY = 0f

        // V2 scene state — null means "no override yet", carried forward exactly
        // like prevZoom/prevPanX/prevPanY above. sceneShape/sceneAtmosphere use
        // "none" as their own not-null default since NONE is itself a valid state.
        var prevSkyColor: Long?    = null
        var prevGroundColor: Long? = null
        var prevHorizonY: Float?   = null
        var currentSceneShape      = SceneShape.NONE
        var currentSceneAtmosphere = SceneAtmosphere.NONE

        // Figure transform + figure/scene colors — same nullable
        // carry-forward pattern as sky/ground/horizon above, for the same
        // reason (see BakedKeyframe's doc comment): no universal "no
        // override" numeric default exists, since it depends on the
        // project's own AppearanceSettings.
        var prevFigureX: Float?      = null
        var prevFigureY: Float?      = null
        var prevFigureScale: Float?  = null
        var prevHeadScale: Float?    = null
        var prevFigureOpacity: Float? = null
        var prevBoneColor: Long?     = null
        var prevHeadColor: Long?     = null
        var prevJointColor: Long?    = null
        var prevBgColor: Long?       = null
        var prevBackgroundGradientColor: Long? = null
        var currentBackgroundStyle: String?    = null
        var prevGroundLineColor: Long?         = null
        var currentShowGroundLine: Boolean?    = null
        var prevGroundLineYFraction: Float?    = null
        var prevMouthColor: Long?    = null
        var prevEyeColor: Long?      = null
        var prevEyebrowColor: Long?  = null

        for (event in sorted) {
            // WP2.5: a missing or unknown pose no longer drops the event. It HOLDS the current pose (from == to), and every
            // other field of the event (expression, camera, scene, colors, caption, act, emote ...) still applies.
            val poseId = event.pose
            val pose = if (poseId.isNullOrBlank()) null else poseResolver(poseId)
            val hold = pose == null
            if (hold && !poseId.isNullOrBlank()) {
                android.util.Log.w("TimelineCompiler", "Pose '$poseId' not found, holding the current pose.")
            }

            // Compute target total angles: defaultAngle + poseRelativeOffset (a hold keeps the previous target)
            val toAngles = if (pose == null) prevAngles.copyOf() else FloatArray(n) { i ->
                val boneId = bones[i].id
                bones[i].defaultAngleDegrees + (pose.joints[boneId] ?: 0f)
            }
            val toPoseId = if (hold) prevPoseId else poseId!!
            val toLift = if (!grounded) Float.NaN else if (hold) prevLift else NaturalPoses.lift(toPoseId)

            if (event.expression != null) {
                currentExpression = Expression.fromString(event.expression)
            }
            event.walk?.let { w ->
                if (w.to != null) walkCommands.add(WalkCommand(event.timeSec, WalkCommand.WALK, x = w.to, style = w.style,
                    yaw = WalkCommand.facingYaw(w.facing) ?: 0f, duration = w.duration, feet = w.feet))
            }
            if (event.walk?.to == null && event.figureX != null) walkCommands.add(WalkCommand(event.timeSec, WalkCommand.MOVE, x = event.figureX))
            event.turn?.takeIf { it.isFinite() && it != 0f }?.let {
                walkCommands.add(WalkCommand(event.timeSec, WalkCommand.TURN, degrees = it.coerceIn(-1440f, 1440f)))
            }
            WalkCommand.facingYaw(event.facing)?.let { walkCommands.add(WalkCommand(event.timeSec, WalkCommand.FACE, yaw = it)) }
            if (event.motion != null) currentFeel = MotionFeel.values().firstOrNull { it.name.equals(event.motion.trim(), ignoreCase = true) } ?: currentFeel
            val toZoom = event.cameraZoom ?: prevZoom
            val toPanX = event.cameraPanX ?: prevPanX
            val toPanY = event.cameraPanY ?: prevPanY

            val toSkyColor    = event.skyColor ?: prevSkyColor
            val toGroundColor = event.groundColor ?: prevGroundColor
            val toHorizonY    = event.horizonY ?: prevHorizonY
            if (event.sceneShape != null) currentSceneShape = SceneShape.fromString(event.sceneShape)
            if (event.sceneAtmosphere != null) currentSceneAtmosphere = SceneAtmosphere.fromString(event.sceneAtmosphere)

            val toFigureX     = event.figureX ?: prevFigureX
            val toFigureY     = event.figureY ?: prevFigureY
            val toFigureScale = event.figureScale ?: prevFigureScale
            val toHeadScale   = event.headScale ?: prevHeadScale
            val toFigureOpacity = event.figureOpacity ?: prevFigureOpacity
            val toBoneColor   = event.boneColor ?: prevBoneColor
            val toHeadColor   = event.headColor ?: prevHeadColor
            val toJointColor  = event.jointColor ?: prevJointColor
            val toBgColor     = event.bgColor ?: prevBgColor
            val toBackgroundGradientColor = event.backgroundGradientColor ?: prevBackgroundGradientColor
            if (event.backgroundStyle != null) currentBackgroundStyle = event.backgroundStyle
            val toGroundLineColor = event.groundLineColor ?: prevGroundLineColor
            if (event.showGroundLine != null) currentShowGroundLine = event.showGroundLine
            val toGroundLineYFraction = event.groundLineYFraction ?: prevGroundLineYFraction
            val toMouthColor  = event.mouthColor ?: prevMouthColor
            val toEyeColor    = event.eyeColor ?: prevEyeColor
            val toEyebrowColor = event.eyebrowColor ?: prevEyebrowColor

            result += BakedKeyframe(
                timeSec         = event.timeSec,
                duration        = event.duration.coerceAtLeast(0.016f),
                ease            = event.ease,
                fromAngles      = prevAngles.copyOf(),
                toAngles        = toAngles.copyOf(),
                springStiffness = event.springStiffness,
                springDamping   = event.springDamping,
                expression      = currentExpression,
                feel            = currentFeel,
                fromLift        = prevLift,
                toLift          = toLift,
                fromCameraZoom  = prevZoom,
                toCameraZoom    = toZoom,
                fromCameraPanX  = prevPanX,
                toCameraPanX    = toPanX,
                fromCameraPanY  = prevPanY,
                toCameraPanY    = toPanY,
                cameraShake     = event.cameraShake ?: 0f,
                fromSkyColor    = prevSkyColor,
                toSkyColor      = toSkyColor,
                fromGroundColor = prevGroundColor,
                toGroundColor   = toGroundColor,
                fromHorizonY    = prevHorizonY,
                toHorizonY      = toHorizonY,
                sceneShape      = currentSceneShape,
                sceneAtmosphere = currentSceneAtmosphere,
                fromFigureX     = prevFigureX,
                toFigureX       = toFigureX,
                fromFigureY     = prevFigureY,
                toFigureY       = toFigureY,
                fromFigureScale = prevFigureScale,
                toFigureScale   = toFigureScale,
                fromHeadScale   = prevHeadScale,
                toHeadScale     = toHeadScale,
                fromFigureOpacity = prevFigureOpacity,
                toFigureOpacity   = toFigureOpacity,
                fromBoneColor   = prevBoneColor,
                toBoneColor     = toBoneColor,
                fromHeadColor   = prevHeadColor,
                toHeadColor     = toHeadColor,
                fromJointColor  = prevJointColor,
                toJointColor    = toJointColor,
                fromBgColor     = prevBgColor,
                toBgColor       = toBgColor,
                fromBackgroundGradientColor = prevBackgroundGradientColor,
                toBackgroundGradientColor   = toBackgroundGradientColor,
                backgroundStyle = currentBackgroundStyle,
                fromGroundLineColor = prevGroundLineColor,
                toGroundLineColor   = toGroundLineColor,
                showGroundLine  = currentShowGroundLine,
                fromGroundLineYFraction = prevGroundLineYFraction,
                toGroundLineYFraction   = toGroundLineYFraction,
                fromMouthColor  = prevMouthColor,
                toMouthColor    = toMouthColor,
                fromEyeColor    = prevEyeColor,
                toEyeColor      = toEyeColor,
                fromEyebrowColor = prevEyebrowColor,
                toEyebrowColor    = toEyebrowColor,
                fromPoseId      = prevPoseId,
                toPoseId        = toPoseId,
                act             = event.act,
                actTarget       = event.actTarget,
                actIntensity    = event.actIntensity,
                emote           = event.emote
            )

            prevAngles = toAngles.copyOf()
            prevPoseId = toPoseId
            prevLift = toLift
            prevZoom = toZoom
            prevPanX = toPanX
            prevPanY = toPanY
            prevSkyColor = toSkyColor
            prevGroundColor = toGroundColor
            prevHorizonY = toHorizonY
            prevFigureX = toFigureX
            prevFigureY = toFigureY
            prevFigureScale = toFigureScale
            prevHeadScale = toHeadScale
            prevFigureOpacity = toFigureOpacity
            prevBoneColor = toBoneColor
            prevHeadColor = toHeadColor
            prevJointColor = toJointColor
            prevBgColor = toBgColor
            prevBackgroundGradientColor = toBackgroundGradientColor
            prevGroundLineColor = toGroundLineColor
            prevGroundLineYFraction = toGroundLineYFraction
            prevMouthColor = toMouthColor
            prevEyeColor = toEyeColor
            prevEyebrowColor = toEyebrowColor
        }

        if (walkCommands.any { it.kind != WalkCommand.MOVE }) {
            val plan = WalkPlan(walkCommands, script.walkStyles)
            return result.map { it.copy(walkPlan = plan) }
        }
        return result
    }

    /** The main figure's events and those of the actors (their captions and sounds count like any other). */
    private fun everyEvent(script: AnimScript): List<com.example.data.ScriptEvent> =
        if (script.overlayLayers.none { it.events != null }) script.events
        else script.events + script.overlayLayers.filter { Cast.isActor(it) }.flatMap { it.events ?: emptyList() }

    /**
     * Extracts caption cues from [script]'s events. Kept as a separate pass
     * (rather than something computed alongside [compile]'s keyframe loop)
     * because captions don't need pose resolution or any of the carry-forward
     * state above — see [CaptionCue]'s doc comment for why they're not folded
     * into [BakedKeyframe] at all.
     */
    fun extractCaptions(script: AnimScript): List<CaptionCue> =
        everyEvent(script)
            .filter { !it.caption.isNullOrBlank() }
            .sortedBy { it.timeSec }
            .map { CaptionCue(it.timeSec, it.timeSec + it.captionDurationSec.coerceAtLeast(0.1f), it.caption!!) }

    /** Extracts one-shot sound-effect trigger points — see [SoundEffectCue]'s doc comment. */
    fun extractSoundEffectCues(script: AnimScript): List<SoundEffectCue> =
        everyEvent(script)
            .filter { !it.soundEffect.isNullOrBlank() }
            .sortedBy { it.timeSec }
            .map { SoundEffectCue(it.timeSec, it.soundEffect!!, it.soundEffectVolume) }

    /**
     * Extracts the motion-graphics overlay layers, sorted by [com.example.data.OverlayLayer.startSec].
     * Unlike [compile]'s keyframe loop, there's no carry-forward state to
     * thread through here — each [com.example.data.OverlayLayer] is already
     * fully self-contained (explicit start AND end), so sorting is the only
     * "compilation" needed. Per-frame resolution happens later, in
     * [OverlayResolver.resolve].
     */
    fun extractOverlayLayers(script: AnimScript): List<com.example.data.OverlayLayer> {
        val emotes = EmoteExpander.expand(script)   // WP2.5: empty for every script without `emote`, so legacy output is unchanged
        return if (emotes.isEmpty()) script.overlayLayers.sortedBy { it.startSec }
        else (script.overlayLayers + emotes).sortedBy { it.startSec }
    }
}
