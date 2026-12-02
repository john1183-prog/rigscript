package com.example.engine

import com.example.data.AudioReactEntry
import com.example.data.OverlayLayer
import kotlin.math.floor

/**
 * Audio-reactive overlays (WP3.7): evaluates the `audioReact` entries of one layer into additive offsets. Direction (A4): the AI
 * writes the entries; nothing here decides that anything reacts. Pure (no clock, no random numbers, no Android types), so preview,
 * export and a seek agree (I2). Python twin: `tools/acting_proto/react_proto.py` (`reaction`); change both together.
 *
 * For each entry: `level` (0..1, [AudioReactSource.level] with the entry's band, smoothing and source) is re-mapped by the gate to
 * `r = 0` below the gate and `(level - gate) / (1 - gate)` above (continuous at the gate), and the offset is
 * `amount * r * presence`. `presence` (0..1, given by the resolver) is how far the layer has entered or left, so a reaction never
 * makes a layer pop into view through its enter or exit animation.
 *
 * Quantization rule for `glowRadius` (the rule WP3.2 asked for): the GLES text cache key contains the glow radius, so a radius
 * that follows the loudness continuously would rasterize a blurred text every frame. On a TEXT layer `r` is rounded to
 * [GLOW_LEVELS] steps (`round(r * 8) / 8`), so a layer has at most 9 glow radii in its whole life and one cached raster each. The
 * rule lives here, in the shared resolver path, so Canvas and GLES draw the same radius. Shapes draw their glow as geometry and
 * react continuously.
 *
 * Nothing here can throw or produce NaN: every number is checked for finiteness and clamped, and an entry with an unknown value does
 * nothing.
 */
object AudioReactions {
    const val MAX_ENTRIES = 3
    val PROPS: List<String> = listOf("scale", "opacity", "x", "y", "rotationDeg", "glowRadius", "width", "height", "radius")

    const val DEFAULT_GATE = 0.05
    const val MAX_GATE = 0.95
    const val GLOW_LEVELS = 8

    /** Legal ranges of the RESULT (the layer's own value plus the offset). */
    const val MAX_SCALE = 10f
    const val MAX_GLOW = 0.25f
    const val MAX_SIZE = 2f
    const val MAX_RADIUS = 1f

    /** A scale amount above this is flagged by the validator (it is still applied, up to the limit). */
    const val LARGE_SCALE_AMOUNT = 1.5f

    /** The additive offsets of all entries of one layer, in each property's own units. */
    class Result {
        @JvmField var dx = 0.0
        @JvmField var dy = 0.0
        @JvmField var dScale = 0.0
        @JvmField var dRotationDeg = 0.0
        @JvmField var dOpacity = 0.0
        @JvmField var dGlow = 0.0
        @JvmField var dWidth = 0.0
        @JvmField var dHeight = 0.0
        @JvmField var dRadius = 0.0
    }

    /** Count and first message of reactions that threw (they never should); the resolver then draws the layer without them. */
    @Volatile var faultCount: Int = 0
        private set
    @Volatile var faultMessage: String? = null
        private set

    internal fun recordFault(e: Throwable) {
        faultCount += 1
        if (faultMessage == null) faultMessage = e::class.java.simpleName + ": " + (e.message ?: "")
    }

    /** True when every named value of [e] is in the closed vocabulary; an entry that is not does nothing. */
    fun isKnown(e: AudioReactEntry): Boolean =
        e.prop in PROPS && BandIds.indexOf(e.band) >= 0 && SmoothIds.indexOf(e.smooth) >= 0 && AudioReactSource.sourceIndexOf(e.source) >= 0

    /** The source indexes ([AudioReactSource.NARRATION], [AudioReactSource.MUSIC]) that the usable entries of [layers] read. */
    fun sourcesUsed(layers: List<OverlayLayer>): Set<Int> {
        val out = HashSet<Int>(2)
        for (l in layers) {
            if (l.type == "particles") continue
            val entries = l.audioReact ?: continue
            for (e in entries.take(MAX_ENTRIES)) if (isKnown(e)) out += AudioReactSource.sourceIndexOf(e.source)
        }
        return out
    }

    /** The sources a script's overlay layers AND camera windows read, together (what the band analysis has to cover). */
    fun sourcesUsed(script: com.example.data.AnimScript): Set<Int> = sourcesUsed(script.overlayLayers) + CameraReactions.sourcesUsed(script.cameraReact)

    fun usesAudioReact(layers: List<OverlayLayer>): Boolean = sourcesUsed(layers).isNotEmpty()

    fun defaultAmount(prop: String): Double = when (prop) {
        "scale", "opacity" -> 0.2
        "x", "y" -> 0.02
        "rotationDeg" -> 8.0
        "glowRadius", "radius" -> 0.03
        else -> 0.05   // width, height
    }

    fun amountLimit(prop: String): Double = when (prop) {
        "scale" -> 2.0
        "opacity", "x", "y", "width", "height" -> 1.0
        "rotationDeg" -> 360.0
        "glowRadius" -> 0.25
        else -> 0.5    // radius
    }

    private fun finite(v: Float?, fallback: Double): Double {
        if (v == null) return fallback
        val d = v.toDouble()
        return if (d.isNaN() || d.isInfinite()) fallback else d
    }

    private fun clamp(v: Double, lo: Double, hi: Double): Double = if (v < lo) lo else if (v > hi) hi else v

    /** The level re-mapped by the gate: 0 up to the gate, then rising to 1 at full level. A non-finite gate reads as the default. */
    internal fun gated(level: Double, gate: Float): Double {
        val g0 = gate.toDouble()
        val g = if (g0.isNaN() || g0.isInfinite()) DEFAULT_GATE else clamp(g0, 0.0, MAX_GATE)
        val e = if (level.isNaN()) 0.0 else clamp(level, 0.0, 1.0)
        return if (e <= g) 0.0 else (e - g) / (1.0 - g)
    }

    /** `r` rounded to [GLOW_LEVELS] steps (halves round up), so at most GLOW_LEVELS + 1 distinct values exist. */
    internal fun quantize(r: Double): Double = floor(r * GLOW_LEVELS + 0.5) / GLOW_LEVELS

    /**
     * Adds the offsets of [layer]'s first [MAX_ENTRIES] usable entries at [timeSec] (absolute seconds) to [out]. [presence] is 0..1.
     * width, height and radius only react on a shape layer that sets that size itself.
     */
    fun accumulate(layer: OverlayLayer, presence: Double, timeSec: Double, source: AudioReactSource, out: Result) {
        val entries = layer.audioReact ?: return
        val w = if (presence.isNaN()) 0.0 else clamp(presence, 0.0, 1.0)
        for (k in 0 until minOf(entries.size, MAX_ENTRIES)) {
            val e = entries[k]
            if (!isKnown(e)) continue
            val prop = e.prop
            if (prop == "width" && (layer.type != "shape" || layer.width == null)) continue
            if (prop == "height" && (layer.type != "shape" || layer.height == null)) continue
            if (prop == "radius" && (layer.type != "shape" || layer.radius == null)) continue
            val level = source.level(AudioReactSource.sourceIndexOf(e.source), BandIds.indexOf(e.band), SmoothIds.indexOf(e.smooth), timeSec)
            var r = gated(level.toDouble(), e.gate)
            if (r == 0.0) continue
            if (prop == "glowRadius" && layer.type == "text") r = quantize(r)
            val limit = amountLimit(prop)
            val amount = clamp(finite(e.amount, defaultAmount(prop)), -limit, limit)
            val v = amount * r * w
            when (prop) {
                "scale" -> out.dScale += v
                "opacity" -> out.dOpacity += v
                "x" -> out.dx += v
                "y" -> out.dy += v
                "rotationDeg" -> out.dRotationDeg += v
                "glowRadius" -> out.dGlow += v
                "width" -> out.dWidth += v
                "height" -> out.dHeight += v
                else -> out.dRadius += v
            }
        }
    }
}
