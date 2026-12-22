package com.example.engine

import com.example.data.OverlayLayer

/**
 * Bar charts (WP3.6): a layer of `type: "chart"` is a macro the shared resolver expands every frame into plain overlay
 * primitives (a baseline, one rectangle per bar, a category label under each bar and a value label above it), so both renderers
 * draw them with the code they already have (I3). Direction: the script supplies the data and the timing, the engine only lays it out.
 *
 * Fields: `values` (at most [MAX_BARS] used; below 0 or NaN reads as 0), `labels` (optional, one per bar), `x`/`y` (the chart's
 * centre), `width`/`height` (the chart box, fractions of the canvas; default [DEFAULT_WIDTH] x [DEFAULT_HEIGHT]), `color` and
 * `gradientColor` (bars and baseline), `labelColor` (labels, default white), `fontSize` (the labels use half of it), `format` (the
 * value labels, same ids as the counter), `duration` (how long one bar grows, clamped like a counter's), `stagger` (delay between
 * bars, 0..[MAX_STAGGER]), `enterEase` (the growth ease), `exitStyle` "none" or any other value (the whole chart fades over
 * `exitDuration` before `endSec`), `opacity` and the window. Bars grow from the baseline in order; the largest value fills the
 * box height. Value labels are the FINAL numbers, shown as static strings that fade in with their bar, so a chart never changes
 * text per frame (the GLES text cache stays small: at most 2 x [MAX_BARS] strings). `anim`, `physics`, `behavior`, `audioReact`,
 * `scale` and rotation are not used by charts (the validator warns). Closed form in the time since `startSec` (I2).
 * Python twin: `tools/acting_proto/chart_proto.py`.
 */
internal object OverlayCharts {
    const val MAX_BARS = 24
    const val DEFAULT_WIDTH = 0.7f
    const val DEFAULT_HEIGHT = 0.4f
    const val MAX_STAGGER = 10f
    const val DEFAULT_STAGGER = 0.1f
    const val BAR_FILL = 0.6f
    private const val AXIS_THICKNESS = 0.004f
    private const val AXIS_OPACITY = 0.6f
    private const val AXIS_FADE_IN = 0.2f
    private const val LABEL_FONT_SCALE = 0.5f
    private const val LABEL_GAP = 0.012f
    private const val LABEL_OFFSET = 0.6f
    private const val MIN_OPACITY = 0.002f
    private const val DEFAULT_LABEL_COLOR = 0xFFFFFFFFL

    fun isChart(layer: OverlayLayer): Boolean = layer.type == "chart"

    fun stagger(layer: OverlayLayer): Float {
        val s = layer.stagger
        return if (s.isNaN()) DEFAULT_STAGGER else s.coerceIn(0f, MAX_STAGGER)
    }

    /** The bar values actually drawn: the first [MAX_BARS], with NaN, infinite and negative values read as 0. */
    fun bars(layer: OverlayLayer): FloatArray {
        val v = layer.values ?: return FloatArray(0)
        val n = minOf(v.size, MAX_BARS)
        return FloatArray(n) { val x = v[it]; if (x.isNaN() || x.isInfinite() || x < 0f) 0f else x }
    }

    /** How far bar [i] has grown (0..1) [sinceStart] seconds after the layer starts. */
    fun growth(layer: OverlayLayer, i: Int, sinceStart: Float): Float {
        val p = ((sinceStart - i * stagger(layer)) / OverlayCounters.duration(layer)).coerceIn(0f, 1f)
        return EasingMath.ease(layer.enterEase, p)
    }

    private fun shape(layer: OverlayLayer, shape: String, x: Float, y: Float, w: Float, h: Float, opacity: Float) = TimeResolvedOverlay(
        id = "", type = "shape", shape = shape, parentBone = layer.parentBone, parentLayer = layer.parentLayer,
        localX = x, localY = y, localRotationDeg = 0f, localScale = 1f, opacity = opacity,
        text = null, fontSize = 0f, bold = false, align = "center",
        color = layer.color, gradientColor = layer.gradientColor,
        width = w, height = h, radius = null,
        glow = false, glowColor = layer.color, glowRadius = 0f,
        inFrontOfFigure = layer.inFrontOfFigure, screenSpace = layer.screenSpace
    )

    private fun label(layer: OverlayLayer, text: String, x: Float, y: Float, fontSize: Float, color: Long, opacity: Float) = TimeResolvedOverlay(
        id = "", type = "text", shape = "rect", parentBone = layer.parentBone, parentLayer = layer.parentLayer,
        localX = x, localY = y, localRotationDeg = 0f, localScale = 1f, opacity = opacity,
        text = text, fontSize = fontSize, bold = true, align = "center",
        color = color, gradientColor = null,
        width = null, height = null, radius = null,
        glow = false, glowColor = color, glowRadius = 0f,
        inFrontOfFigure = layer.inFrontOfFigure, screenSpace = layer.screenSpace
    )

    /** Appends the primitives of [layer] at [timeSec] to [out] (nothing before `startSec` or without values) and returns how many. */
    fun expand(layer: OverlayLayer, timeSec: Float, out: MutableList<TimeResolvedOverlay>): Int {
        val v = bars(layer)
        val sinceStart = timeSec - layer.startSec
        if (v.isEmpty() || sinceStart < 0f) return 0
        val before = out.size

        val window = (layer.endSec - layer.startSec).coerceAtLeast(0.001f)
        val untilEnd = layer.endSec - timeSec
        val exitDur = layer.exitDuration.coerceIn(0.001f, window / 2f)
        val fade = if (layer.exitStyle != "none" && untilEnd < exitDur) EasingMath.ease(layer.exitEase, (untilEnd / exitDur).coerceIn(0f, 1f)) else 1f
        val ceiling = (layer.opacity * fade).coerceIn(0f, 1f)

        val w = (layer.width ?: DEFAULT_WIDTH).coerceIn(0.05f, 1.5f)
        val h = (layer.height ?: DEFAULT_HEIGHT).coerceIn(0.05f, 1.5f)
        val n = v.size
        val slot = w / n
        val barW = slot * BAR_FILL
        val base = layer.y + h / 2f
        val left = layer.x - w / 2f
        var maxV = 0f
        for (x in v) if (x > maxV) maxV = x
        if (maxV <= 0f) maxV = 1f
        val fs = (layer.fontSize * LABEL_FONT_SCALE).coerceIn(0.005f, 0.3f)
        val labelColor = layer.labelColor ?: DEFAULT_LABEL_COLOR

        val axisOpacity = ceiling * AXIS_OPACITY * (sinceStart / AXIS_FADE_IN).coerceIn(0f, 1f)
        if (axisOpacity >= MIN_OPACITY) out += shape(layer, "line", layer.x, base, w, AXIS_THICKNESS, axisOpacity)

        for (i in 0 until n) {
            val g = growth(layer, i, sinceStart)
            val opacity = ceiling * g
            val cx = left + slot * (i + 0.5f)
            val barH = h * (v[i] / maxV) * g
            if (barH > 1e-4f) out += shape(layer, "rect", cx, base - barH / 2f, barW, barH, ceiling)
            if (opacity >= MIN_OPACITY) {
                val names = layer.labels
                if (names != null && i < names.size && names[i].isNotEmpty()) {
                    out += label(layer, names[i], cx, base + LABEL_GAP + fs * LABEL_OFFSET, fs, labelColor, opacity)
                }
                out += label(layer, OverlayCounters.format(layer.format, v[i].toDouble()), cx, base - barH - LABEL_GAP - fs * LABEL_OFFSET, fs, labelColor, opacity)
            }
        }
        return out.size - before
    }
}
