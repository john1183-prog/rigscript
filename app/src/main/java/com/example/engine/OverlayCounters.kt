package com.example.engine

import com.example.data.OverlayLayer

/**
 * Counters (WP3.6): a text layer with `textMode: "counter"` shows a number that counts from `from` to `to` over `duration`
 * seconds, then holds `to`. The shared resolver swaps the layer's text for the formatted number, so both renderers draw an
 * ordinary text layer (I3). Closed form in the time since `startSec`, no stored state (I2).
 *
 * The number is re-quantized to [QUANT_HZ] (15 Hz): a text layer costs one cached raster per distinct string on GLES (the
 * overlay text cache holds 200), so a count is at most 15 new strings per second and `duration` is clamped to
 * [MIN_DURATION]..[MAX_DURATION]. After the count the string is constant. The ease is the layer's `enterEase` (default ease_out).
 * `text` is a template: `{n}` is replaced by the number ("{n} views"); without `{n}` the number replaces the whole text.
 * Formats (`format`, unknown reads as int): int "1235", comma "1,234,567", dec1 "12.3", dec2 "12.35", percent "42%",
 * compact "1.2K" / "3.4M" / "5.6B". Rounding is half up on the magnitude, integer arithmetic, no minus on a result of all zeros.
 * Python twin and plot: `tools/acting_proto/chart_proto.py`. Digits are proportional: use align left or right for a counter
 * that should not wobble sideways while it counts.
 */
internal object OverlayCounters {
    const val QUANT_HZ = 15.0
    const val MIN_DURATION = 0.1f
    const val MAX_DURATION = 120f
    const val DEFAULT_DURATION = 0.4f
    const val PLACEHOLDER = "{n}"
    private const val MAX_MAGNITUDE = 1.0e15
    val FORMATS = listOf("int", "comma", "dec1", "dec2", "percent", "compact")

    fun isKnownFormat(format: String): Boolean = format in FORMATS

    fun isCounter(layer: OverlayLayer): Boolean = layer.type == "text" && layer.textMode == KineticText.MODE_COUNTER

    /** The duration actually used (also by charts): clamped, the default for a NaN. */
    fun duration(layer: OverlayLayer): Float {
        val d = layer.duration
        return if (d.isNaN()) DEFAULT_DURATION else d.coerceIn(MIN_DURATION, MAX_DURATION)
    }

    private fun finite(v: Double): Double = if (v.isNaN() || v.isInfinite()) 0.0 else v

    /** The (unformatted) number at [timeSec]. */
    fun value(layer: OverlayLayer, timeSec: Float): Double {
        val from = finite(layer.from)
        val to = finite(layer.to)
        val t = (timeSec - layer.startSec).toDouble()
        val d = duration(layer).toDouble()
        if (t <= 0.0) return from
        if (t >= d) return to
        val tq = Math.floor(t * QUANT_HZ) / QUANT_HZ
        return from + (to - from) * EasingMath.ease(layer.enterEase, (tq / d).toFloat()).toDouble()
    }

    /** The text to draw at [timeSec]. */
    fun text(layer: OverlayLayer, timeSec: Float): String {
        val n = format(layer.format, value(layer, timeSec))
        val template = layer.text
        return if (template != null && template.contains(PLACEHOLDER)) template.replace(PLACEHOLDER, n) else n
    }

    private fun rnd(x: Double): Long = Math.floor(x + 0.5).toLong()

    fun format(kind: String, v: Double): String {
        if (v.isNaN() || v.isInfinite()) return "0"
        val body = formatAbs(kind, Math.min(Math.abs(v), MAX_MAGNITUDE))
        return if (v < 0.0 && body.any { it in '1'..'9' }) "-$body" else body
    }

    private fun formatAbs(kind: String, a: Double): String = when (kind) {
        "comma" -> group(rnd(a))
        "dec1" -> { val q = rnd(a * 10.0); "${q / 10}.${q % 10}" }
        "dec2" -> { val q = rnd(a * 100.0); val f = q % 100; "${q / 100}." + (if (f < 10) "0$f" else "$f") }
        "percent" -> "${rnd(a)}%"
        "compact" -> compact(a)
        else -> rnd(a).toString()
    }

    private fun group(n: Long): String {
        val s = n.toString()
        val sb = StringBuilder()
        for (i in s.indices) {
            if (i > 0 && (s.length - i) % 3 == 0) sb.append(',')
            sb.append(s[i])
        }
        return sb.toString()
    }

    private fun compact(a: Double): String {
        var unit = 1.0
        var suffix = ""
        if (a >= 1e9) { unit = 1e9; suffix = "B" } else if (a >= 1e6) { unit = 1e6; suffix = "M" } else if (a >= 1e3) { unit = 1e3; suffix = "K" }
        if (suffix.isEmpty()) return rnd(a).toString()
        var q = rnd(a / unit * 10.0)
        if (q >= 10000L && suffix != "B") { unit *= 1000.0; suffix = if (suffix == "K") "M" else "B"; q = rnd(a / unit * 10.0) }
        return (q / 10).toString() + (if (q % 10 != 0L) "." + (q % 10) else "") + suffix
    }
}
