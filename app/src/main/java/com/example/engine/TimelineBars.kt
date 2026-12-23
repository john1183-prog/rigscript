package com.example.engine

/**
 * What the timeline needs to draw very many layers and events (V3 L3.3): the stretches of pixel columns that are covered,
 * instead of one line per layer on every scrub frame. One pass over the items and one over the columns.
 */
object TimelineBars {
    /** Up to this many items each is drawn by itself, as before. */
    const val ONE_BY_ONE = 300

    /**
     * The covered stretches, as pairs [x0, x1, x0, x1, ...] in pixels from left to right, of the spans [starts]..[ends]
     * (seconds) on a timeline of [duration] seconds that is [width] pixels wide. A span is at least [minWidth] pixels.
     */
    fun covered(starts: FloatArray, ends: FloatArray, duration: Float, width: Float, minWidth: Float): FloatArray {
        val columns = width.toInt()
        if (columns <= 0 || duration <= 0f) return FloatArray(0)
        val delta = IntArray(columns + 1)
        for (i in starts.indices) {
            val x0 = (starts[i] / duration).coerceIn(0f, 1f) * width
            val x1 = maxOf((ends[i] / duration).coerceIn(0f, 1f) * width, x0 + minWidth)
            val a = x0.toInt().coerceIn(0, columns - 1)
            val b = x1.toInt().coerceIn(a, columns - 1)
            delta[a]++
            delta[b + 1]--
        }
        val out = ArrayList<Float>()
        var depth = 0
        var from = -1
        for (c in 0..columns) {
            depth += delta[c]
            if (depth > 0 && c < columns) {
                if (from < 0) from = c
            } else if (from >= 0) {
                out.add(from.toFloat())
                out.add(c.toFloat())
                from = -1
            }
        }
        return out.toFloatArray()
    }

    /** The positions in pixels at which to draw a tick for the [times], at most one in every [step] pixels. */
    fun ticks(times: FloatArray, duration: Float, width: Float, step: Float): FloatArray {
        if (width <= 0f || duration <= 0f || step <= 0f) return FloatArray(0)
        val taken = BooleanArray((width / step).toInt() + 1)
        for (t in times) taken[((t / duration).coerceIn(0f, 1f) * width / step).toInt().coerceIn(0, taken.size - 1)] = true
        val out = ArrayList<Float>()
        for (i in taken.indices) if (taken[i]) out.add(minOf(i * step, width))
        return out.toFloatArray()
    }
}
