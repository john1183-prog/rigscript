package com.example.engine

import com.example.data.OverlayLayer

/**
 * Transitions (WP3.4): an overlay layer of `type: "transition"` is a scene-change device the AI places on the cut. The shared
 * resolver turns it into ONE full-frame rectangle per frame (a plain shape overlay, screen space, in front of the figure), so
 * both renderers draw it with the code they already have (I3, parity by construction). Direction: the script decides where and
 * when; the engine only executes the motion.
 *
 * `style`: `wipe_left | wipe_right | wipe_up | wipe_down | flash | fade_color`; `color` is the layer's colour; `duration`
 * (default 0.4 s, clamped to 0.1..15) is the length of the whole transition, which runs from `startSec` to `startSec + duration`
 * ([OverlayLayer.endSec] is not used). The frame is fully covered from 40% to 60% of the duration: put that moment on the cut.
 *
 * Closed form in the progress `p`, no stored state (I2). Pinned to `tools/acting_proto/transition_proto.py`, which is where the
 * numbers come from (the first version used cubic eases and the plot showed the frame covered for half the time, so the wipes
 * use quadratic ones). A wipe slides the rectangle in over [COVER], holds it over [HOLD], slides it out over the rest; `flash`
 * jumps to full opacity in [FLASH_ATTACK] and falls as `(1 - q)^3`; `fade_color` dips to the colour and back with ease-in-out.
 */
internal object OverlayTransitions {

    const val WIPE_LEFT = "wipe_left"
    const val WIPE_RIGHT = "wipe_right"
    const val WIPE_UP = "wipe_up"
    const val WIPE_DOWN = "wipe_down"
    const val FLASH = "flash"
    const val FADE_COLOR = "fade_color"
    val STYLES = listOf(WIPE_LEFT, WIPE_RIGHT, WIPE_UP, WIPE_DOWN, FLASH, FADE_COLOR)

    const val DEFAULT_DURATION = 0.4f
    const val MIN_DURATION = 0.1f
    const val MAX_DURATION = 15f

    /** Extra size on every side so no seam shows at the frame edge. */
    private const val MARGIN = 0.01f
    private const val SIZE = 1f + 2f * MARGIN
    private const val COVER = 0.4f
    private const val HOLD = 0.2f
    private const val FLASH_ATTACK = 0.12f

    fun isKnown(style: String?): Boolean = style != null && style in STYLES

    /** The duration actually used: clamped, and the default for a NaN. */
    fun duration(layer: OverlayLayer): Float {
        val d = layer.duration
        return if (d.isNaN()) DEFAULT_DURATION else d.coerceIn(MIN_DURATION, MAX_DURATION)
    }

    /** Signed travel along the wipe axis: +SIZE on the entering side, 0 when covered, -SIZE on the leaving side. */
    private fun wipeOffset(p: Float): Float = when {
        p < COVER -> { val u = p / COVER; SIZE * (1f - u) * (1f - u) }
        p < COVER + HOLD -> 0f
        else -> { val u = (p - COVER - HOLD) / (1f - COVER - HOLD); -SIZE * u * u }
    }

    private fun easeInOut(t: Float): Float =
        if (t < 0.5f) 4f * t * t * t else { val inv = -2f * t + 2f; 1f - inv * inv * inv / 2f }

    /** The frame-covering rectangle at [timeSec], or null outside `startSec .. startSec + duration` or for an unknown style. */
    fun resolve(layer: OverlayLayer, timeSec: Float): TimeResolvedOverlay? {
        val style = layer.style
        if (!isKnown(style)) return null
        val d = duration(layer)
        if (timeSec < layer.startSec || timeSec >= layer.startSec + d) return null
        val p = ((timeSec - layer.startSec) / d).coerceIn(0f, 1f)

        var cx = 0.5f
        var cy = 0.5f
        var o = 1f
        when (style) {
            WIPE_LEFT -> cx = 0.5f + wipeOffset(p)
            WIPE_RIGHT -> cx = 0.5f - wipeOffset(p)
            WIPE_UP -> cy = 0.5f + wipeOffset(p)
            WIPE_DOWN -> cy = 0.5f - wipeOffset(p)
            FLASH -> o = if (p < FLASH_ATTACK) p / FLASH_ATTACK else { val r = 1f - (p - FLASH_ATTACK) / (1f - FLASH_ATTACK); r * r * r }
            else -> o = when { // FADE_COLOR
                p < COVER -> easeInOut(p / COVER)
                p < COVER + HOLD -> 1f
                else -> 1f - easeInOut((p - COVER - HOLD) / (1f - COVER - HOLD))
            }
        }
        return TimeResolvedOverlay(
            id = "", type = "shape", shape = "rect",
            parentBone = null, parentLayer = null,
            localX = cx, localY = cy, localRotationDeg = 0f, localScale = 1f,
            opacity = (o * layer.opacity).coerceIn(0f, 1f),
            text = null, fontSize = 0f, bold = false, align = "center",
            color = layer.color, gradientColor = layer.gradientColor,
            width = SIZE, height = SIZE, radius = null,
            glow = false, glowColor = layer.color, glowRadius = 0f,
            inFrontOfFigure = true, screenSpace = true
        )
    }
}
