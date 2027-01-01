package com.example.engine

import com.example.engine.media.ColorAdjust
import com.example.engine.media.VideoClock
import com.example.data.OverlayAnimKeyframe
import com.example.data.OverlayLayer

/**
 * Output of the PARENTING phase — final world-space (fraction of canvas)
 * state, ready for [RigRenderer] to draw. See [OverlayResolver]'s doc
 * comment for why resolution is split into this and [TimeResolvedOverlay].
 */
data class ResolvedOverlay(
    val type: String,
    val shape: String,
    val x: Float,
    val y: Float,
    val scale: Float,
    val rotationDeg: Float,
    val opacity: Float,
    val text: String?,
    val fontSize: Float,
    val bold: Boolean,
    val align: String,
    val color: Long,
    val gradientColor: Long?,
    val width: Float?,
    val height: Float?,
    val radius: Float?,
    val glow: Boolean,
    val glowColor: Long,
    val glowRadius: Float,
    /** World-fraction trail sample points, oldest first, current position last. Empty unless [OverlayLayer.trail] is set on a physics-driven layer. */
    val trailPoints: List<Pair<Float, Float>> = emptyList(),
    /** Only set when [type] == "figure" — resolved bone angles (degrees) for the SAME 10-bone order as [StickFigureRig.BONES]. List<Float>, not FloatArray, so this data class's equals/hashCode stay well-defined. */
    val figurePoseAngles: List<Float>? = null,
    /** Only set when [type] == "figure" — see [com.example.engine.Expression]'s constants. */
    val figureExpression: Int = 0,
    /** A figure layer with its own timeline (see [Cast]); null = the static supporting figure. */
    val actor: ActorState? = null,
    /** See [com.example.data.OverlayLayer.inFrontOfFigure]. */
    val inFrontOfFigure: Boolean = true,
    /** See [com.example.data.OverlayLayer.screenSpace]. */
    val screenSpace: Boolean = false,
    /** Kinetic text (WP3.1): per-unit state of a word/char text layer for the whole window; null = draw as one block (legacy). */
    val textUnits: List<TextUnitState>? = null,
    /** Only for [type] == "media" (L4.4): the imported item's id and how a picture fills its box. */
    val media: String? = null,
    val fit: String = "contain",
    /** L4.5: how far into a video file this moment is, and which layers share that position. */
    val mediaSec: Float = 0f,
    val mediaStream: Long = 0L,
    /** L4.7: colour adjustment of a picture or video; null when untouched. */
    val adjust: ColorAdjust? = null,
    /** Only for [type] == "path" (L4.6): the drawing and how much of it has been drawn. */
    val path: PathLook? = null
)

/** What a renderer needs of a `path` layer; colours are not yet multiplied by the layer's opacity. */
data class PathLook(
    val d: String,
    val repeat: com.example.data.PathRepeat?,
    val stroke: Long?,
    val strokeWidth: Float,
    val fill: Long?,
    /** Share of the stroke's length drawn so far (and of the fill's opacity), 0 to 1. */
    val reveal: Float
)

/**
 * Output of the TIME-BASED phase — everything about a layer's state at a
 * given instant EXCEPT its final world position, which depends on
 * [OverlayLayer.parentBone]/[OverlayLayer.parentLayer] and (for a bone
 * parent) the actual pixel dimensions of whichever canvas it's being
 * drawn to. [localX]/[localY] are either an absolute canvas fraction (no
 * parent) or an offset relative to the parent's resolved position
 * (parent set) — see [OverlayResolver.applyParenting].
 */
data class TimeResolvedOverlay(
    val id: String,
    val type: String,
    val shape: String,
    val parentBone: String?,
    val parentLayer: String?,
    val localX: Float,
    val localY: Float,
    val localRotationDeg: Float,
    val localScale: Float,
    val opacity: Float,
    val text: String?,
    val fontSize: Float,
    val bold: Boolean,
    val align: String,
    val color: Long,
    val gradientColor: Long?,
    val width: Float?,
    val height: Float?,
    val radius: Float?,
    val glow: Boolean,
    val glowColor: Long,
    val glowRadius: Float,
    /** Set only for a physics-driven "arrow" shape — overrides rotation with the direction of travel instead of a static angle. */
    val velocityAngleDeg: Float? = null,
    /** Local-space trail sample points (see [ResolvedOverlay.trailPoints]). */
    val trailPointsLocal: List<Pair<Float, Float>> = emptyList(),
    /** Only set when [type] == "figure" — see [ResolvedOverlay.figurePoseAngles]. */
    val figurePoseAngles: List<Float>? = null,
    /** Only set when [type] == "figure" — see [ResolvedOverlay.figureExpression]. */
    val figureExpression: Int = 0,
    /** A figure layer with its own timeline (see [Cast]); null = the static supporting figure. */
    val actor: ActorState? = null,
    /** See [com.example.data.OverlayLayer.inFrontOfFigure]. */
    val inFrontOfFigure: Boolean = true,
    /** See [com.example.data.OverlayLayer.screenSpace]. */
    val screenSpace: Boolean = false,
    /** Kinetic text (WP3.1): per-unit state of a word/char text layer for the whole window; null = draw as one block (legacy). */
    val textUnits: List<TextUnitState>? = null,
    /** Only for [type] == "media" (L4.4). */
    val media: String? = null,
    val fit: String = "contain",
    /** L4.5: how far into a video file this moment is, and which layers share that position. */
    val mediaSec: Float = 0f,
    val mediaStream: Long = 0L,
    /** L4.7: colour adjustment of a picture or video; null when untouched. */
    val adjust: ColorAdjust? = null,
    /** Only for [type] == "path" (L4.6). */
    val path: PathLook? = null
)

/**
 * Resolves [OverlayLayer] definitions against a point in time and, for
 * parented layers, against the figure's current bone positions.
 *
 * Split into two phases rather than one, for a reason that only shows up
 * with dual-aspect export: [OverlayLayer.parentBone] attachment depends
 * on actual canvas pixel dimensions (bone tip positions come out of
 * [RigRenderer]'s FK pass, which uses `canvasW`/`canvasH`/`minDim`
 * directly) — but [VideoExporter] resolves overlays ONCE per frame and
 * reuses that across dual-aspect export's differently-sized targets (see
 * V2_DECISIONS.md's "Motion graphics overlay layers" section). Splitting
 * lets the expensive, purely time-based work (physics, particle
 * expansion, easing) stay shared across targets exactly like Phase 1,
 * while only the cheap parent-compounding step — [applyParenting] — runs
 * once per target, using that target's own bone positions:
 *   1. [resolveTimeBased] — pure function of (layers, timeSec). No
 *      canvas dimensions involved anywhere in this phase.
 *   2. [applyParenting] — pure function of (time-resolved layers, bone
 *      anchor fractions for THIS target). Cheap: addition/rotation math
 *      over a small list, not the physics/particle work above.
 *
 * Physics ([OverlayLayer.physics]) is closed-form, not frame-stepped —
 * see the private physics functions below for why "bounce" specifically
 * needs a small per-call loop rather than a single formula, and why that
 * loop still counts as closed-form (it solves each flight segment
 * analytically; it does not integrate forward frame by frame).
 *
 * Particles ([OverlayLayer.type] == "particles") are BURST-ONLY for this
 * phase (all spawn at [OverlayLayer.startSec]) — a continuous emission
 * stream was cut from this phase's scope; see V2_DECISIONS.md. Each
 * particle's random angle/speed/size comes from a FRESH
 * `kotlin.random.Random` seeded from `(layer.id, particle index)`, not a
 * shared running generator — that's what makes a burst reproduce
 * identically no matter when/how it's resolved, which
 * [com.example.engine.PlaybackEngine]'s seek-anywhere model requires.
 *
 * [OverlayLayer.parentBone] attachment is POSITION-ONLY (does not inherit
 * the bone's rotation) — an attached text/shape layer keeping its own
 * static rotation avoids it flipping upside down as an arm swings past
 * vertical, which briefly did happen during development of this feature
 * when rotation inheritance was tried for bone parents.
 * [OverlayLayer.parentLayer] (layer-to-layer grouping), in contrast, DOES
 * compound rotation/scale/opacity — full 2D transform inheritance, the
 * conventional meaning of "group" this was ported from the reference
 * tool with.
 */
object OverlayResolver {

    private val SLOT_Y = mapOf(
        "upper"  to 0.22f,
        "center" to 0.50f,
        "lower"  to 0.78f
    )

    // ── Phase 1: time-based resolution ──────────────────────────────────────

    /**
     * [audio] (WP3.7) is where the `audioReact` entries read their loudness; null (the default, and what every caller that has no
     * audio passes) means no layer reacts, and a layer without `audioReact` never touches it.
     */
    fun resolveTimeBased(layers: List<OverlayLayer>, timeSec: Float, audio: AudioReactSource? = null): List<TimeResolvedOverlay> {
        if (layers.isEmpty()) return emptyList()
        val out = mutableListOf<TimeResolvedOverlay>()
        var emitBudget = OverlayEmitters.FRAME_CAP
        for (layer in layers) {
            // WP3.4: a transition and an emitter have their own windows (an emitter's last particles outlive endSec); every other
            // layer takes the legacy path below untouched (I1).
            if (layer.type == "transition") {
                OverlayTransitions.resolve(layer, timeSec)?.let { out += it }
                continue
            }
            if (OverlayEmitters.isEmitter(layer)) {
                emitBudget -= OverlayEmitters.expand(layer, timeSec, out, emitBudget)
                continue
            }
            if (timeSec < layer.startSec || timeSec >= layer.endSec) continue
            if (OverlayCharts.isChart(layer)) { // WP3.6: a chart is a macro of rectangles, a line and text labels
                OverlayCharts.expand(layer, timeSec, out)
                continue
            }
            if (layer.type == "particles") {
                out += expandParticles(layer, timeSec - layer.startSec)
            } else {
                out += resolveOne(layer, timeSec, layers, audio)
            }
        }
        return out
    }

    private fun resolveOne(layer: OverlayLayer, timeSec: Float, layers: List<OverlayLayer>, audio: AudioReactSource?): TimeResolvedOverlay {
        val windowLen = (layer.endSec - layer.startSec).coerceAtLeast(0.001f)
        val halfWindow = windowLen / 2f
        val enterDur = layer.enterDuration.coerceIn(0.001f, halfWindow)
        val exitDur  = layer.exitDuration.coerceIn(0.001f, halfWindow)

        val tSinceStart = timeSec - layer.startSec
        val tUntilEnd   = layer.endSec - timeSec

        // Kinetic text (WP3.1): in a unit mode the enter belongs to the units, so the layer itself skips it.
        val textUnits = if (layer.type == "text") resolveTextUnits(layer, tSinceStart, enterDur, exitDur, windowLen) else null

        val (progress, style, ease) = when {
            tSinceStart < enterDur && textUnits == null -> Triple((tSinceStart / enterDur).coerceIn(0f, 1f), layer.enterStyle, layer.enterEase)
            tUntilEnd < exitDur    -> Triple((tUntilEnd / exitDur).coerceIn(0f, 1f), layer.exitStyle, layer.exitEase)
            else                   -> Triple(1f, "none", "linear")
        }
        val eased = EasingMath.ease(ease, progress)
        val (opacityMul, scaleMul, offsetX, offsetY) = animate(style, eased)

        val usesPhysics = layer.physics != "none"
        val localT = tSinceStart.coerceAtLeast(0f)

        val baseX: Float
        val baseY: Float
        var velocityAngle: Float? = null
        var trailPts: List<Pair<Float, Float>> = emptyList()

        if (usesPhysics) {
            val (px, py) = physicsPosition(layer, localT)
            baseX = px; baseY = py
            if (layer.shape == "arrow") velocityAngle = velocityAngleAt(layer, localT)
            if (layer.trail) trailPts = trailPoints(layer, localT)
        } else {
            baseX = layer.x
            baseY = layer.slot?.let { SLOT_Y[it] } ?: layer.y
        }

        // Sub-timeline animation keyframes (Step 4)
        val animProgress = (tSinceStart / windowLen).coerceIn(0f, 1f)
        val animProps = resolveAnimatedProperties(layer, animProgress, baseX, baseY)

        // When explicit anim keyframes control a property, they take precedence over
        // enter/exit transforms for that property, preventing double-application.
        val finalX = if (animProps.hasAnimX) animProps.x else if (usesPhysics) baseX else baseX + offsetX
        val finalY = if (animProps.hasAnimY) animProps.y else if (usesPhysics) baseY else baseY + offsetY
        val finalScale = if (animProps.hasAnimScale) animProps.scale else layer.scale * scaleMul
        val finalOpacity = if (animProps.hasAnimOpacity) animProps.opacity.coerceIn(0f, 1f) else (layer.opacity * opacityMul).coerceIn(0f, 1f)
        val finalRotation = if (animProps.hasAnimRotation) animProps.rotationDeg else layer.rotationDeg

        // Figure layers — resolved once per call (cheap: 10 bones), not
        // cached, same "pure function of time, no persisted state" spirit
        // as everything else here. BUILT-IN poses only — see OverlayLayer's
        // doc comment for why a supporting figure deliberately doesn't
        // reach into the project's custom pose library.
        val poseAngles: List<Float>? = if (layer.type == "figure") resolveFigurePose(layer.pose) else null
        val expressionIndex = if (layer.type == "figure") Expression.fromString(layer.expression ?: "normal") else 0

        // Behavior (WP3.2): an additive closed-form motion on top of everything above. Skipped entirely (no allocation,
        // no arithmetic) for a layer without one, so legacy layers resolve exactly as before (I1). A fault in a behavior
        // is recorded and the behavior skipped for this frame; it never reaches playback or export (I11).
        var outX = finalX
        var outY = finalY
        var outScale = finalScale
        var outOpacity = finalOpacity
        var outRotation = finalRotation
        var outTrail = trailPts
        val behavior = layer.behavior
        if (behavior != null && OverlayBehaviors.isKnown(behavior)) {
            try {
                val off = OverlayBehaviors.Offsets()
                if (behavior.type == OverlayBehaviors.FOLLOW) {
                    val d = DoubleArray(2)
                    followOffset(layers, layer, behavior, timeSec, 0, d)
                    off.dx = d[0]; off.dy = d[1]
                } else {
                    OverlayBehaviors.accumulate(behavior, layer.id, tSinceStart.toDouble(), off)
                }
                outX += off.dx.toFloat()
                outY += off.dy.toFloat()
                if (off.dScale != 0.0) outScale = (outScale + off.dScale.toFloat()).coerceAtLeast(0f)
                if (off.dOpacity != 0.0) outOpacity = (outOpacity + off.dOpacity.toFloat()).coerceIn(0f, 1f)
                outRotation += off.dRotationDeg.toFloat()
                if (outTrail.isNotEmpty() && (off.dx != 0.0 || off.dy != 0.0)) {
                    // the trail's head is the layer's current position, so it moves with the layer
                    val sx = off.dx.toFloat(); val sy = off.dy.toFloat()
                    outTrail = outTrail.map { (px, py) -> (px + sx) to (py + sy) }
                }
            } catch (e: Throwable) {
                OverlayBehaviors.recordFault(e)
            }
        }

        // Audio reaction (WP3.7): an additive offset from the loudness of the narration or music, on top of everything above
        // (anim, physics, behavior, enter/exit), weighted by how far the layer has entered or left so a reaction never pops a layer
        // into view, then clamped to each property's legal range. Skipped entirely for a layer without `audioReact` or a caller
        // without audio, so legacy layers resolve exactly as before (I1). A fault is recorded and the reaction skipped (I11).
        var outWidth = layer.width
        var outHeight = layer.height
        var outRadius = layer.radius
        var outGlow = layer.glowRadius
        if (audio != null && !layer.audioReact.isNullOrEmpty()) {
            try {
                val presence = minOf(opacityMul.coerceIn(0f, 1f), scaleMul.coerceIn(0f, 1f)).toDouble()
                val r = AudioReactions.Result()
                AudioReactions.accumulate(layer, presence, timeSec.toDouble(), audio, r)
                outX += r.dx.toFloat()
                outY += r.dy.toFloat()
                if (r.dScale != 0.0) outScale = (outScale + r.dScale.toFloat()).coerceIn(0f, AudioReactions.MAX_SCALE)
                if (r.dOpacity != 0.0) outOpacity = (outOpacity + r.dOpacity.toFloat()).coerceIn(0f, 1f)
                outRotation += r.dRotationDeg.toFloat()
                if (r.dGlow != 0.0) outGlow = (outGlow + r.dGlow.toFloat()).coerceIn(0f, AudioReactions.MAX_GLOW)
                if (r.dWidth != 0.0) outWidth = layer.width?.let { (it + r.dWidth.toFloat()).coerceIn(0f, AudioReactions.MAX_SIZE) }
                if (r.dHeight != 0.0) outHeight = layer.height?.let { (it + r.dHeight.toFloat()).coerceIn(0f, AudioReactions.MAX_SIZE) }
                if (r.dRadius != 0.0) outRadius = layer.radius?.let { (it + r.dRadius.toFloat()).coerceIn(0f, AudioReactions.MAX_RADIUS) }
                if (outTrail.isNotEmpty() && (r.dx != 0.0 || r.dy != 0.0)) {
                    val sx = r.dx.toFloat(); val sy = r.dy.toFloat()
                    outTrail = outTrail.map { (px, py) -> (px + sx) to (py + sy) }
                }
            } catch (e: Throwable) {
                AudioReactions.recordFault(e)
            }
        }

        return TimeResolvedOverlay(
            id = layer.id, type = layer.type, shape = layer.shape,
            parentBone = layer.parentBone, parentLayer = layer.parentLayer,
            localX = outX, localY = outY,
            localRotationDeg = outRotation, localScale = outScale,
            opacity = outOpacity,
            text = if (OverlayCounters.isCounter(layer)) OverlayCounters.text(layer, timeSec) else layer.text,
            fontSize = layer.fontSize, bold = layer.bold, align = layer.align,
            color = layer.color, gradientColor = layer.gradientColor,
            width = outWidth, height = outHeight, radius = outRadius,
            glow = layer.glow, glowColor = layer.glowColor ?: layer.color, glowRadius = outGlow,
            velocityAngleDeg = velocityAngle, trailPointsLocal = outTrail,
            figurePoseAngles = poseAngles, figureExpression = expressionIndex,
            inFrontOfFigure = layer.inFrontOfFigure,
            screenSpace = layer.screenSpace,
            textUnits = textUnits,
            media = layer.media, fit = layer.fit,
            mediaSec = if (layer.type == "media") VideoClock.sourceSec(
                timeSec, layer.startSec, layer.trimSec, layer.speed, layer.reverse, layer.endSec) else 0f,
            mediaStream = if (layer.type == "media") VideoClock.stream(
                layer.startSec, layer.trimSec, layer.speed, layer.reverse, layer.endSec) else 0L,
            adjust = if (layer.type == "media") ColorAdjust.of(layer.brightness, layer.contrast, layer.saturation) else null,
            path = if (layer.type == "path") pathLook(layer, tSinceStart) else null
        )
    }

    private fun pathLook(layer: OverlayLayer, tSinceStart: Float): PathLook? {
        val d = layer.d?.takeIf { it.isNotBlank() } ?: return null
        val r = layer.reveal
        val from = if (r != null && r.size >= 2) r[0] else 0f
        val to = r?.lastOrNull() ?: 0f
        val shown = when {
            r.isNullOrEmpty() -> 1f
            to <= from -> if (tSinceStart >= from) 1f else 0f
            else -> ((tSinceStart - from) / (to - from)).coerceIn(0f, 1f)
        }
        return PathLook(
            d = d, repeat = layer.repeat,
            stroke = layer.stroke ?: if (layer.fill == null) layer.color else null,
            strokeWidth = layer.strokeWidth, fill = layer.fill, reveal = shown
        )
    }

    /**
     * Follow (WP3.2): the additive (x, y) offset of [layer] for a behavior of type `follow` at absolute time [tAbs], written
     * to [out] (0, 0 when the target is missing, the layer itself, or the chain is [OverlayBehaviors.MAX_FOLLOW_DEPTH]
     * follows deep). It is the target's movement since the target's own start, taken [OverlayBehaviors.followLag] seconds
     * late (clamped into the target's window) and scaled by the gain, so a layer placed beside its target stays beside it.
     * Python twin: `behavior_proto.follow_offset`.
     */
    private fun followOffset(layers: List<OverlayLayer>, layer: OverlayLayer, b: com.example.data.OverlayBehavior, tAbs: Float, depth: Int, out: DoubleArray) {
        out[0] = 0.0; out[1] = 0.0
        if (depth >= OverlayBehaviors.MAX_FOLLOW_DEPTH) return
        val targetId = b.target
        if (targetId.isNullOrBlank()) return
        val target = layers.firstOrNull { it.id == targetId && it !== layer } ?: return
        val gain = OverlayBehaviors.followGain(b)
        val lag = OverlayBehaviors.followLag(b)
        val lo = target.startSec.toDouble()
        val hi = maxOf(lo, target.endSec.toDouble())
        val tb = minOf(maxOf(tAbs.toDouble() - lag, lo), hi).toFloat()
        val now = DoubleArray(2)
        val then = DoubleArray(2)
        followPosition(layers, target, tb, depth + 1, now)
        followPosition(layers, target, target.startSec, depth + 1, then)
        out[0] = gain * (now[0] - then[0])
        out[1] = gain * (now[1] - then[1])
    }

    /**
     * Local (x, y) of [layer] at absolute time [tAbs] as a follower sees it: its position, [OverlayLayer.anim] and physics
     * plus its own behavior, but NOT its enter/exit offsets (a slide-in is not motion to copy). Mirrors
     * `behavior_proto.position`.
     */
    private fun followPosition(layers: List<OverlayLayer>, layer: OverlayLayer, tAbs: Float, depth: Int, out: DoubleArray) {
        val ts = (tAbs - layer.startSec).coerceAtLeast(0f)
        val windowLen = (layer.endSec - layer.startSec).coerceAtLeast(0.001f)
        val baseX: Float
        val baseY: Float
        if (layer.physics != "none") {
            val (px, py) = physicsPosition(layer, ts)
            baseX = px; baseY = py
        } else {
            baseX = layer.x
            baseY = layer.slot?.let { SLOT_Y[it] } ?: layer.y
        }
        val anim = resolveAnimatedProperties(layer, (ts / windowLen).coerceIn(0f, 1f), baseX, baseY)
        var x = (if (anim.hasAnimX) anim.x else baseX).toDouble()
        var y = (if (anim.hasAnimY) anim.y else baseY).toDouble()
        val b = layer.behavior
        if (b != null && layer.type != "particles" && OverlayBehaviors.isKnown(b)) {
            if (b.type == OverlayBehaviors.FOLLOW) {
                val d = DoubleArray(2)
                followOffset(layers, layer, b, tAbs, depth, d)
                x += d[0]; y += d[1]
            } else {
                val off = OverlayBehaviors.Offsets()
                OverlayBehaviors.accumulate(b, layer.id, ts.toDouble(), off)
                x += off.dx; y += off.dy
            }
        }
        out[0] = x; out[1] = y
    }

    /**
     * Kinetic text (WP3.1): the per-unit enter of a `textMode` "word"/"char" layer at [tSinceStart], or null for a
     * block layer. Unit i starts `i * stagger` after the layer ([KineticText.effectiveStagger]) and plays the
     * layer's enter style, duration and ease on its own; before its start it is hidden, after it the state is the
     * identity (the exit is the layer's). Python twin: `kinetic_proto.py`.
     */
    private fun resolveTextUnits(layer: OverlayLayer, tSinceStart: Float, enterDur: Float, exitDur: Float, windowLen: Float): List<TextUnitState>? {
        val text = layer.text
        if (text.isNullOrBlank() || layer.textMode == KineticText.MODE_BLOCK || layer.textMode == KineticText.MODE_COUNTER) return null
        val ranges = KineticText.unitRanges(text, layer.textMode)
        val n = ranges.size / 2
        if (n < 2) return null
        val eff = KineticText.effectiveStagger(layer.stagger, n, enterDur, exitDur, windowLen)
        val out = ArrayList<TextUnitState>(n)
        for (i in 0 until n) {
            val delay = i * eff
            if (tSinceStart < delay) {
                out.add(TextUnitState(ranges[2 * i], ranges[2 * i + 1], 0f, 1f, 0f, 0f))
                continue
            }
            val p = ((tSinceStart - delay) / enterDur).coerceIn(0f, 1f)
            val f = animate(layer.enterStyle, EasingMath.ease(layer.enterEase, p))
            out.add(TextUnitState(ranges[2 * i], ranges[2 * i + 1], f.a.coerceIn(0f, 1f), f.b, f.c, f.d))
        }
        return out
    }

    private data class ResolvedAnimProperties(
        val x: Float,
        val y: Float,
        val scale: Float,
        val opacity: Float,
        val rotationDeg: Float,
        val hasAnimX: Boolean,
        val hasAnimY: Boolean,
        val hasAnimScale: Boolean,
        val hasAnimOpacity: Boolean,
        val hasAnimRotation: Boolean
    )

    /**
     * Resolves sub-timeline [OverlayLayer.anim] keyframes at [progress] in [0, 1].
     * Missing properties carry forward from prior keyframes, or fall back to
     * base values if never introduced. Keyframe [OverlayAnimKeyframe.ease] governs
     * the segment between that keyframe and the next keyframe.
     */
    private fun resolveAnimatedProperties(
        layer: OverlayLayer,
        progress: Float,
        baseX: Float,
        baseY: Float
    ): ResolvedAnimProperties {
        val anim = layer.anim
        if (anim.isNullOrEmpty()) {
            return ResolvedAnimProperties(
                x = baseX, y = baseY, scale = layer.scale, opacity = layer.opacity, rotationDeg = layer.rotationDeg,
                hasAnimX = false, hasAnimY = false, hasAnimScale = false, hasAnimOpacity = false, hasAnimRotation = false
            )
        }

        val hasAnimX = anim.any { it.x != null }
        val hasAnimY = anim.any { it.y != null }
        val hasAnimScale = anim.any { it.scale != null }
        val hasAnimOpacity = anim.any { it.opacity != null }
        val hasAnimRotation = anim.any { it.rotationDeg != null }

        val sorted = anim.map { it.copy(t = it.t.coerceIn(0f, 1f)) }.sortedBy { it.t }

        // Build normalized keyframe list ensuring bounds at t = 0f and t = 1f
        val kfs = ArrayList<OverlayAnimKeyframe>(sorted.size + 2)
        if (sorted.first().t > 0f) {
            kfs.add(OverlayAnimKeyframe(t = 0f, ease = "linear"))
        }
        kfs.addAll(sorted)
        if (kfs.last().t < 1f) {
            kfs.add(OverlayAnimKeyframe(t = 1f, ease = "linear"))
        }

        val clampedP = progress.coerceIn(0f, 1f)

        // Find the active segment [segIdx, segIdx + 1]: keyframes 0..segIdx are at or before the progress, the rest after it.
        var segIdx = 0
        for (i in 0 until kfs.size - 1) {
            if (clampedP >= kfs[i].t) {
                segIdx = i
            }
        }

        /**
         * Standard keyframe interpolation, PER PROPERTY (WP1.4 / R9). The value runs from the nearest keyframe at or
         * before the progress that DEFINES the property (the layer's base value at t = 0 when none does) to the nearest
         * keyframe after it that defines it, over the span between those two and eased by the ease of the keyframe the
         * span starts at. A keyframe that leaves the property out is skipped, so a property omitted from a middle
         * keyframe moves smoothly across it (it used to hold flat and then move only in the last segment). After the
         * last keyframe that defines the property the value holds. When the two keyframes around the progress both
         * define the property, this is exactly the old segment-by-segment rule, number for number.
         */
        fun interpolateProp(
            getter: (OverlayAnimKeyframe) -> Float?,
            baseVal: Float
        ): Float {
            var startIdx = -1
            for (i in segIdx downTo 0) {
                if (getter(kfs[i]) != null) { startIdx = i; break }
            }
            var endIdx = -1
            for (j in segIdx + 1 until kfs.size) {
                if (getter(kfs[j]) != null) { endIdx = j; break }
            }
            val startVal = (if (startIdx >= 0) getter(kfs[startIdx]) else null) ?: baseVal
            val endVal = (if (endIdx >= 0) getter(kfs[endIdx]) else null) ?: return startVal

            // With no defining keyframe at or before the progress the span starts at t = 0 (kfs[0]).
            val startKf = if (startIdx >= 0) kfs[startIdx] else kfs[0]
            val dt = kfs[endIdx].t - startKf.t
            val segT = if (dt > 0.00001f) ((clampedP - startKf.t) / dt).coerceIn(0f, 1f) else 1f
            val easedT = EasingMath.ease(startKf.ease, segT)
            return startVal + (endVal - startVal) * easedT
        }

        return ResolvedAnimProperties(
            x = interpolateProp({ it.x }, baseX),
            y = interpolateProp({ it.y }, baseY),
            scale = interpolateProp({ it.scale }, layer.scale),
            opacity = interpolateProp({ it.opacity }, layer.opacity),
            rotationDeg = interpolateProp({ it.rotationDeg }, layer.rotationDeg),
            hasAnimX = hasAnimX,
            hasAnimY = hasAnimY,
            hasAnimScale = hasAnimScale,
            hasAnimOpacity = hasAnimOpacity,
            hasAnimRotation = hasAnimRotation
        )
    }

    /**
     * Resolves a BUILT-IN pose id (only — see [OverlayLayer]'s doc comment
     * for why) into an absolute bone-angle list, same defaultAngle +
     * relativeOffset formula [TimelineCompiler.compile] uses for the main
     * figure. Falls back to "stand_straight" for a null/unrecognized id —
     * a figure layer is never left with no pose at all.
     */
    private fun resolveFigurePose(poseId: String?): List<Float> {
        val pose = StickFigureRig.BUILT_IN_POSE_INDEX[poseId]
            ?: StickFigureRig.BUILT_IN_POSE_INDEX["stand_straight"]
        return StickFigureRig.BONES.map { bone -> bone.defaultAngleDegrees + (pose?.joints?.get(bone.id) ?: 0f) }
    }

    private fun animate(style: String, p: Float): FourFloats = when (style) {
        "fade"      -> FourFloats(p, 1f, 0f, 0f)
        "pop"       -> FourFloats(p, p, 0f, 0f)
        "zoom"      -> FourFloats(p, 0.4f + 0.6f * p, 0f, 0f)
        "slideup"   -> FourFloats(p, 1f, 0f, (1f - p) * 0.15f)
        "slidedown" -> FourFloats(p, 1f, 0f, -(1f - p) * 0.15f)
        "none"      -> FourFloats(1f, 1f, 0f, 0f)
        else        -> FourFloats(p, 1f, 0f, 0f)
    }

    private data class FourFloats(val a: Float, val b: Float, val c: Float, val d: Float)

    // ── Physics (closed-form) ───────────────────────────────────────────────

    /**
     * Local (x, y) fraction position for a physics-driven layer at
     * [localT] seconds since [OverlayLayer.startSec]. "projectile" is a
     * single closed-form evaluation; "bounce" walks a small number of
     * analytically-solved flight segments to find which one [localT]
     * falls in (see the class doc comment for why this still counts as
     * closed-form rather than simulation).
     */
    private fun physicsPosition(layer: OverlayLayer, localT: Float): Pair<Float, Float> {
        val x = layer.x + layer.physicsVx * localT
        if (layer.physics != "bounce") {
            val y = layer.y + layer.physicsVy * localT + 0.5f * layer.physicsGravity * localT * localT
            return x to y
        }

        val g = layer.physicsGravity.coerceAtLeast(0.01f)
        val floor = layer.physicsFloorY
        val damping = layer.physicsBounceDamping.coerceIn(0f, 0.98f)

        var segStartT = 0f
        var segY0 = layer.y
        var segVy0 = layer.physicsVy
        // At most 40 segments -- speed decays geometrically each bounce,
        // so this comfortably covers any gravity/damping combination
        // before remaining bounces become visually meaningless. If a
        // pathological config somehow exhausts this, the fallthrough
        // below just rests the layer at the floor rather than crashing.
        repeat(40) {
            val tImpact = timeToReachY(segY0, segVy0, g, floor)
            if (tImpact == null || segStartT + tImpact > localT) {
                val tLocal = (localT - segStartT).coerceAtLeast(0f)
                val y = segY0 + segVy0 * tLocal + 0.5f * g * tLocal * tLocal
                return x to y
            }
            val vyImpact = segVy0 + g * tImpact
            val vyNext = -vyImpact * damping
            segStartT += tImpact
            segY0 = floor
            segVy0 = vyNext
            if (kotlin.math.abs(vyNext) < 0.02f) {
                return x to floor
            }
        }
        return x to floor
    }

    /** Smallest positive t solving `y0 + v0*t + 0.5*g*t^2 = targetY`, or null if it's never reached going forward. */
    private fun timeToReachY(y0: Float, v0: Float, g: Float, targetY: Float): Float? {
        if (g <= 0.0001f) {
            if (kotlin.math.abs(v0) < 0.0001f) return null
            val t = (targetY - y0) / v0
            return if (t > 0.0005f) t else null
        }
        val a = 0.5f * g
        val b = v0
        val c = y0 - targetY
        val disc = b * b - 4f * a * c
        if (disc < 0f) return null
        val sqrtDisc = kotlin.math.sqrt(disc)
        val t1 = (-b + sqrtDisc) / (2f * a)
        val t2 = (-b - sqrtDisc) / (2f * a)
        val candidates = listOfNotNull(t1.takeIf { it > 0.0005f }, t2.takeIf { it > 0.0005f })
        return candidates.minOrNull()
    }

    /** Direction of travel in degrees, via central-difference sampling of [physicsPosition] -- avoids hand-differentiating the bounce solver's segment logic. */
    private fun velocityAngleAt(layer: OverlayLayer, localT: Float): Float {
        val dt = 0.02f
        val (x0, y0) = physicsPosition(layer, (localT - dt).coerceAtLeast(0f))
        val (x1, y1) = physicsPosition(layer, localT + dt)
        return Math.toDegrees(kotlin.math.atan2((y1 - y0).toDouble(), (x1 - x0).toDouble())).toFloat()
    }

    private fun trailPoints(layer: OverlayLayer, localT: Float): List<Pair<Float, Float>> {
        val samples = 6
        val pts = ArrayList<Pair<Float, Float>>(samples)
        for (i in 0 until samples) {
            val t = (localT - layer.trailLengthSec * (samples - 1 - i) / (samples - 1f)).coerceAtLeast(0f)
            pts += physicsPosition(layer, t)
        }
        return pts
    }

    // ── Particles (burst, deterministic) ────────────────────────────────────

    private fun expandParticles(layer: OverlayLayer, localT: Float): List<TimeResolvedOverlay> {
        if (localT < 0f) return emptyList()
        val out = ArrayList<TimeResolvedOverlay>(layer.particleCount)
        val lifetime = layer.particleLifetimeSec.coerceAtLeast(0.05f)
        val seed = layer.id.hashCode()
        for (i in 0 until layer.particleCount) {
            if (localT > lifetime) continue
            // Pure hash function per particle index, NOT a
            // kotlin.random.Random instance -- a burst active for its
            // whole lifetime was allocating particleCount Random objects
            // EVERY FRAME (20-30/frame for a typical burst), the same
            // class of hot-path allocation this project already fixed
            // once for springEulerStep. hash01 is still fully
            // deterministic per (seed, salt) pair, so re-seeking to any
            // time still reproduces the identical burst -- same guarantee
            // the Random-based version made, at zero allocation cost.
            val angleDeg = hash01(seed, i * 3) * 360f
            val speed = layer.particleSpeed * (0.3f + hash01(seed, i * 3 + 1) * 0.7f)
            val size = layer.particleSizeMin + hash01(seed, i * 3 + 2) * (layer.particleSizeMax - layer.particleSizeMin)
            val rad = Math.toRadians(angleDeg.toDouble())
            val vx = (kotlin.math.cos(rad) * speed).toFloat()
            val vy = (kotlin.math.sin(rad) * speed).toFloat()

            val px = layer.x + vx * localT
            val py = layer.y + vy * localT + 0.5f * layer.particleGravity * localT * localT
            val lifeProgress = (localT / lifetime).coerceIn(0f, 1f)
            val opacity = (1f - lifeProgress) * layer.opacity

            out += TimeResolvedOverlay(
                id = "", type = "shape",
                // A burst particle is always a small circle of its own size: a "rect" burst used to fall back to the default
                // rectangle (0.3 x 0.15 of the canvas) and drew a cloud of huge blocks (known issue 3b, changed with John's yes).
                shape = "circle",
                parentBone = layer.parentBone, parentLayer = layer.parentLayer,
                localX = px, localY = py, localRotationDeg = 0f, localScale = 1f,
                opacity = opacity.coerceIn(0f, 1f),
                text = null, fontSize = 0f, bold = false, align = "center",
                color = layer.color, gradientColor = layer.gradientColor,
                width = null, height = null, radius = size,
                // Glow deliberately NOT inherited per-particle — a burst
                // with glow:true was triggering particleCount separate
                // BlurMaskFilter operations every frame (a real cost,
                // BlurMaskFilter is not cheap), for a visual difference
                // that's barely distinguishable at typical particle sizes.
                // Pair a glowing non-particle layer at the same beat if a
                // glowing burst effect is genuinely wanted.
                glow = false, glowColor = layer.color, glowRadius = 0f,
                inFrontOfFigure = layer.inFrontOfFigure,
                screenSpace = layer.screenSpace
            )
        }
        return out
    }

    /**
     * Deterministic pseudo-random float in [0,1), zero allocation — see
     * [expandParticles]'s doc comment for why this replaced a per-particle
     * `kotlin.random.Random` instance. Same (seed, salt) pair always
     * produces the same result; different salts for the same seed produce
     * independent-looking values, the same role calling `nextFloat()`
     * multiple times on a seeded `Random` would have played. Not
     * cryptographic quality — doesn't need to be, this is cosmetic.
     */
    internal fun hash01(seed: Int, salt: Int): Float {
        var h = seed * -0x61c8864f + salt * -0x7a143595 // 0x9E3779B1 / 0x85EBCA6B as signed Int literals, verified numerically before use
        h = h xor (h ushr 15)
        h *= 0x2C1B3C6D
        h = h xor (h ushr 12)
        h *= 0x297A2D39
        h = h xor (h ushr 15)
        return (h ushr 8).toFloat() / 16777216f // top 24 bits -> [0, 1)
    }

    // ── Phase 2: parenting ───────────────────────────────────────────────────

    /**
     * [screenSpace] is the EFFECTIVE draw space (WP1.4 / R7): parenting wins over a layer's own
     * [OverlayLayer.screenSpace] flag, because a layer drawn in a different space than what it is attached to
     * would drift away from it whenever the camera moves. A layer attached to a bone is in world space (the figure
     * is); a layer attached to another layer takes that layer's effective space; only an unparented layer (or one
     * whose parent cannot be resolved, which is treated as unparented) uses its own flag.
     */
    private data class WorldState(
        val x: Float, val y: Float, val rotationDeg: Float, val scale: Float, val opacity: Float,
        val screenSpace: Boolean
    )

    /**
     * Compounds [TimeResolvedOverlay.localX]/etc into final world-fraction
     * state, given this specific target's current bone anchor positions
     * (fraction of ITS OWN canvas dimensions — a different value per
     * dual-aspect target, which is exactly why this step can't be shared
     * across targets the way [resolveTimeBased] is).
     *
     * [boneAnchors] maps bone id (see [StickFigureRig.BONES]) to its tip
     * position, fraction of canvas width/height.
     */
    fun applyParenting(partials: List<TimeResolvedOverlay>, boneAnchors: Map<String, Pair<Float, Float>>): List<ResolvedOverlay> {
        if (partials.isEmpty()) return emptyList()
        val byId = partials.filter { it.id.isNotBlank() }.associateBy { it.id }
        val cache = HashMap<String, WorldState>()

        return partials.map { p ->
            val w = resolveWorld(p, byId, boneAnchors, cache, mutableSetOf())
            ResolvedOverlay(
                type = p.type, shape = p.shape,
                x = w.x, y = w.y, scale = w.scale,
                rotationDeg = p.velocityAngleDeg ?: w.rotationDeg,
                opacity = w.opacity.coerceIn(0f, 1f),
                text = p.text, fontSize = p.fontSize, bold = p.bold, align = p.align,
                color = p.color, gradientColor = p.gradientColor,
                width = p.width, height = p.height, radius = p.radius,
                glow = p.glow, glowColor = p.glowColor, glowRadius = p.glowRadius,
                trailPoints = p.trailPointsLocal,
                figurePoseAngles = p.figurePoseAngles, figureExpression = p.figureExpression, actor = p.actor,
                inFrontOfFigure = p.inFrontOfFigure,
                screenSpace = w.screenSpace,
                textUnits = p.textUnits,
                media = p.media, fit = p.fit, mediaSec = p.mediaSec, mediaStream = p.mediaStream, adjust = p.adjust,
                path = p.path
            )
        }
    }

    private fun resolveWorld(
        p: TimeResolvedOverlay,
        byId: Map<String, TimeResolvedOverlay>,
        boneAnchors: Map<String, Pair<Float, Float>>,
        cache: MutableMap<String, WorldState>,
        visiting: MutableSet<String>
    ): WorldState {
        if (p.id.isNotBlank()) cache[p.id]?.let { return it }

        val world: WorldState = when {
            p.parentBone != null -> {
                val anchor = boneAnchors[p.parentBone]
                if (anchor == null) WorldState(p.localX, p.localY, p.localRotationDeg, p.localScale, p.opacity, p.screenSpace)
                else WorldState(anchor.first + p.localX, anchor.second + p.localY, p.localRotationDeg, p.localScale, p.opacity, screenSpace = false)
            }
            !p.parentLayer.isNullOrBlank() && p.id !in visiting && visiting.size < 8 -> {
                val parentLayerId = p.parentLayer as String
                val parent = byId[parentLayerId]
                if (parent == null) {
                    WorldState(p.localX, p.localY, p.localRotationDeg, p.localScale, p.opacity, p.screenSpace)
                } else {
                    visiting += p.id
                    val pw = resolveWorld(parent, byId, boneAnchors, cache, visiting)
                    visiting -= p.id
                    val rad = Math.toRadians(pw.rotationDeg.toDouble())
                    val cos = kotlin.math.cos(rad).toFloat()
                    val sin = kotlin.math.sin(rad).toFloat()
                    val rx = (p.localX * cos - p.localY * sin) * pw.scale
                    val ry = (p.localX * sin + p.localY * cos) * pw.scale
                    WorldState(
                        pw.x + rx, pw.y + ry,
                        pw.rotationDeg + p.localRotationDeg,
                        pw.scale * p.localScale,
                        pw.opacity * p.opacity,
                        pw.screenSpace
                    )
                }
            }
            else -> WorldState(p.localX, p.localY, p.localRotationDeg, p.localScale, p.opacity, p.screenSpace)
        }
        if (p.id.isNotBlank()) cache[p.id] = world
        return world
    }
}
