package com.example.engine

import com.example.data.AppearanceSettings
import com.example.data.AnimScript
import com.example.data.OverlayLayer
import com.example.engine.acting.ActingContext
import com.example.engine.walk.FigureDraw
import com.example.engine.walk.FigureFrame
import com.example.engine.walk.WalkPlan

/** One actor at one moment: everything its own [PlaybackEngine] decided, for the renderers. Valid until the next frame. */
class ActorState(
    private val plan: WalkPlan,
    private val time: Float,
    private val anchorX: Float,
    private val angles: FloatArray,
    private val own: FigureOverrides,
    private val hipDrop: Float,
    private val mouthShape: Int,
    private val amplitude: Float,
    private val expression: Int,
    private val eyeOpenness: Float,
    private val face: ResolvedFace?
) {
    /**
     * The actor's figure for a layer resolved to ([x], [y], [scale], [opacity], [color]). Scale 1 is the size of the main figure.
     * The layer's colour is the figure's colour unless an event of the actor set one. One list for both renderers.
     */
    fun frame(
        x: Float, y: Float, scale: Float, opacity: Float, color: Int, appearance: AppearanceSettings, canvasW: Int, canvasH: Int
    ): FigureFrame {
        val dim = if (canvasW < canvasH) canvasW.toFloat() else canvasH * (9f / 16f)
        val size = (own.scale ?: appearance.characterScale) * scale
        val alpha = ((color ushr 24) / 255f * opacity * (own.opacity ?: 1f)).coerceIn(0f, 1f)
        val a = (alpha * 255f + 0.5f).toInt() shl 24
        fun ink(override: Long?, fallback: Long): Long = ((override ?: fallback) and 0xFFFFFFL) or a.toLong().and(0xFF000000L)
        val body = color.toLong() and 0xFFFFFFL
        val o = own.copy(
            x = own.x ?: x, y = own.y ?: y, scale = size,
            boneColor = ink(own.boneColor, body), headColor = ink(own.headColor ?: own.boneColor, body),
            jointColor = ink(own.jointColor ?: own.boneColor, body), mouthColor = ink(own.mouthColor, appearance.mouthColor),
            eyeColor = ink(own.eyeColor, appearance.eyeColor), eyebrowColor = ink(own.eyebrowColor, appearance.eyebrowColor)
        )
        val moment = plan.moment(time, canvasW / (dim * size).coerceAtLeast(1f), anchorX, appearance.walkFeet)
        return FigureDraw.build(
            moment, angles, appearance, o, canvasW, canvasH, dim, hipDrop, mouthShape, amplitude, expression, eyeOpenness, face,
            false, appearance.exportBgColor.toInt()
        )
    }
}

/**
 * The supporting figures of a script. Each actor is a second [PlaybackEngine] on its own events, so whatever the main figure can do
 * an actor can do. Built when first needed and rebuilt only when the layers, styles or settings change.
 */
class Cast(
    private val layers: List<OverlayLayer>,
    walkStyles: Map<String, Map<String, Float>>,
    private val natural: Boolean,
    private val lead: PlaybackEngine
) {
    private class Actor(val layer: OverlayLayer, val engine: PlaybackEngine, val plan: WalkPlan) {
        var context: ActingContext? = null
        var source: ActingContext? = null
    }

    private val actors: Map<OverlayLayer, Actor> = java.util.IdentityHashMap<OverlayLayer, Actor>().also { map ->
        layers.forEachIndexed { index, layer ->
            if (!isActor(layer)) return@forEachIndexed
            val resolver: (String) -> com.example.data.PoseDef? = { StickFigureRig.BUILT_IN_POSE_INDEX[it] }
            val first = com.example.data.ScriptEvent(
                timeSec = 0f, pose = layer.pose ?: "stand_straight", expression = layer.expression, duration = 0.02f
            )
            val script = AnimScript(events = listOf(first) + (layer.events ?: emptyList()), walkStyles = walkStyles)
            val timeline = TimelineCompiler.compile(script, if (natural) NaturalPoses.resolver(FigureStyle.NATURAL, resolver) else resolver)
            val engine = PlaybackEngine()
            engine.blinkSeedOffset = index + 1L
            engine.amplitudeSettings = lead.amplitudeSettings
            engine.loadTimeline(timeline)
            engine.loadBlinkSchedule(emptyList(), maxOf(layer.endSec, 0f))
            map[layer] = Actor(layer, engine, timeline.firstOrNull()?.walkPlan ?: WalkPlan(emptyList(), walkStyles))
        }
    }

    /** The actor of [layer] at [timeSec]: a function of time only, so preview, seeking and export agree. */
    fun state(layer: OverlayLayer, timeSec: Float): ActorState? {
        val actor = actors[layer] ?: return null
        val e = actor.engine
        val speaking = speaks(layer, timeSec)
        val main = lead.actingContext
        if (main !== actor.source) {
            actor.source = main
            actor.context = main?.let {
                ActingContext(it.intensity, it.seed + layer.id.hashCode(), masked(it.envelope, it.envelopeFps) { t -> speaks(layer, t) },
                    it.envelopeFps, it.targets, it.mouthShapes, it.stage)
            }
        }
        e.actingContext = actor.context
        e.seekToWithAmplitude(timeSec, if (speaking) lead.heardAmplitude else 0f, if (speaking) lead.heardMouthShape else MouthShape.CLOSED)
        return ActorState(
            actor.plan, timeSec, layer.x, e.renderAngles, e.currentFigureOverrides, e.currentHipBobOffset, e.currentMouthShape,
            if (speaking) lead.heardAmplitude else 0f, e.currentExpression, e.currentEyeOpenness, e.renderFace
        )
    }

    /** True while some actor has the voice: the main figure's mouth then stays shut. */
    fun someoneElseSpeaks(timeSec: Float): Boolean = actors.values.any { speaks(it.layer, timeSec) }

    /** [envelope] with the samples this [keeps] rejects silenced. */
    fun masked(envelope: FloatArray, fps: Int, keeps: (Float) -> Boolean): FloatArray =
        if (envelope.isEmpty() || fps <= 0) envelope else FloatArray(envelope.size) { if (keeps((it + 0.5f) / fps)) envelope[it] else 0f }

    val anyoneTalks: Boolean = actors.values.any { !it.layer.talk.isNullOrEmpty() }

    companion object {
        fun isActor(layer: OverlayLayer): Boolean = layer.type == "figure" && (layer.events != null || layer.talk != null)

        fun speaks(layer: OverlayLayer, timeSec: Float): Boolean =
            layer.talk?.any { it.size >= 2 && timeSec >= it[0] && timeSec < it[1] } == true
    }
}
