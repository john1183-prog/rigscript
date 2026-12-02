package com.example.engine

import com.example.data.OverlayLayer

/**
 * Continuous particle emitters (WP3.4): a `particles` layer with `emit: true` keeps spawning particles from `startSec` until
 * `endSec`, `emitRate` per second, instead of one burst. Particle `k` is born at `startSec + k / rate` and lives
 * `particleLifetimeSec`; its position is the burst formula (angle, speed and size from [OverlayResolver.hash01] of the layer id
 * and `k`) evaluated at its own age, so every particle is a closed-form function of the time and nothing is stepped or stored
 * (I2: a seek equals sequential playback). The particles alive when the window ends finish their life, so the effect fades out
 * instead of vanishing at `endSec`.
 *
 * Limits: at most [CAP_ALIVE] particles alive per emitter (the newest are kept) and [FRAME_CAP] expanded emitter particles in one
 * frame over all emitters (a burst keeps its own legacy behaviour and does not count). The rate is clamped to
 * [MIN_RATE]..[MAX_RATE]. The ScriptValidator warns when the cap would bite. Pinned to `tools/acting_proto/transition_proto.py`.
 */
internal object OverlayEmitters {

    const val MIN_RATE = 0.5f
    const val MAX_RATE = 60f
    const val DEFAULT_RATE = 10f
    const val CAP_ALIVE = 200
    const val FRAME_CAP = 256

    fun rate(layer: OverlayLayer): Float {
        val r = layer.emitRate
        return if (r.isNaN()) DEFAULT_RATE else r.coerceIn(MIN_RATE, MAX_RATE)
    }

    fun lifetime(layer: OverlayLayer): Float {
        val l = layer.particleLifetimeSec
        return if (l.isNaN()) 1f else l.coerceAtLeast(0.05f)
    }

    /** True for a layer this object handles. */
    fun isEmitter(layer: OverlayLayer): Boolean = layer.type == "particles" && layer.emit

    /**
     * Appends the particles of [layer] alive at [timeSec] to [out] and returns how many; at most [budget] (and [CAP_ALIVE]).
     * Nothing is appended before `startSec` or once the last particle has died (`endSec + lifetime`).
     */
    fun expand(layer: OverlayLayer, timeSec: Float, out: MutableList<TimeResolvedOverlay>, budget: Int): Int {
        val localT = timeSec - layer.startSec
        if (localT < 0f || budget <= 0) return 0
        val rate = rate(layer).toDouble()
        val life = lifetime(layer)
        val window = (layer.endSec - layer.startSec).coerceAtLeast(0f)
        val kLast = Math.ceil(window.toDouble() * rate).toInt() - 1 // births k / rate < window
        if (kLast < 0) return 0
        val kMax = minOf(Math.floor(localT.toDouble() * rate).toInt(), kLast)
        val cap = minOf(CAP_ALIVE, budget)
        val kMin = maxOf(0, Math.ceil((localT - life).toDouble() * rate).toInt(), kMax - (cap - 1))
        if (kMin > kMax) return 0

        val seed = layer.id.hashCode()
        var n = 0
        for (k in kMin..kMax) {
            val age = (localT.toDouble() - k / rate).toFloat()
            if (age < 0f || age > life) continue
            val angleDeg = OverlayResolver.hash01(seed, k * 3) * 360f
            val speed = layer.particleSpeed * (0.3f + OverlayResolver.hash01(seed, k * 3 + 1) * 0.7f)
            val size = layer.particleSizeMin + OverlayResolver.hash01(seed, k * 3 + 2) * (layer.particleSizeMax - layer.particleSizeMin)
            val rad = Math.toRadians(angleDeg.toDouble())
            val vx = (Math.cos(rad) * speed).toFloat()
            val vy = (Math.sin(rad) * speed).toFloat()
            val px = layer.x + vx * age
            val py = layer.y + vy * age + 0.5f * layer.particleGravity * age * age
            val opacity = ((1f - age / life) * layer.opacity).coerceIn(0f, 1f)
            out += TimeResolvedOverlay(
                id = "", type = "shape", shape = layer.particleShape,
                parentBone = layer.parentBone, parentLayer = layer.parentLayer,
                localX = px, localY = py, localRotationDeg = 0f, localScale = 1f,
                opacity = opacity,
                text = null, fontSize = 0f, bold = false, align = "center",
                color = layer.color, gradientColor = layer.gradientColor,
                // A burst's rect particle has no size of its own and draws at the renderers' default (0.3 x 0.15 of the canvas, seen in
                // the contact sheet); an emitter's rect particle is a small square: its full side is twice the particle size.
                width = if (layer.particleShape == "rect") size * 2f else null,
                height = if (layer.particleShape == "rect") size * 2f else null,
                radius = size,
                // no per-particle glow, same as a burst (a blur per particle per frame is a real cost)
                glow = false, glowColor = layer.color, glowRadius = 0f,
                inFrontOfFigure = layer.inFrontOfFigure,
                screenSpace = layer.screenSpace
            )
            n++
        }
        return n
    }
}
