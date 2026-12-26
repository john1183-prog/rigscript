package com.example.engine.media

/**
 * Speed, reverse and filters for an imported sound (L4.7), on interleaved stereo. Speed works like tape: faster is
 * also higher. Only the output is allocated, so a long file costs no more than what is played. The Python twin is
 * `tools/acting_proto/shape_proto.py`.
 */
object SoundShaping {
    const val MIN_SPEED = 0.25f
    const val MAX_SPEED = 4f
    const val MAX_HZ = 20_000f

    /** A usable speed: 1 for anything that is not a positive number, else inside the limits. */
    fun speed(v: Float): Float = if (v.isFinite() && v > 0f) v.coerceIn(MIN_SPEED, MAX_SPEED) else 1f

    /** A filter cutoff in Hz, 0 for off. */
    fun cutoff(v: Float): Float = if (v.isFinite() && v > 0f) v.coerceAtMost(MAX_HZ) else 0f

    /** Second order, maximally flat; the cutoff is kept under 0.45 of the sample rate. */
    private class Biquad(rate: Int, hz: Double, high: Boolean) {
        private val b0: Double
        private val b1: Double
        private val b2: Double
        private val a1: Double
        private val a2: Double
        private var x1 = 0.0
        private var x2 = 0.0
        private var y1 = 0.0
        private var y2 = 0.0

        init {
            val w = 2.0 * Math.PI * minOf(hz, 0.45 * rate) / rate
            val c = Math.cos(w)
            val a = Math.sin(w) / (2.0 * Math.sqrt(0.5))
            val edge = if (high) (1 + c) / 2 else (1 - c) / 2
            b0 = edge / (1 + a)
            b1 = (if (high) -(1 + c) else 1 - c) / (1 + a)
            b2 = edge / (1 + a)
            a1 = -2 * c / (1 + a)
            a2 = (1 - a) / (1 + a)
        }

        fun next(x: Double): Double {
            val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1; x1 = x; y2 = y1; y1 = y
            return y
        }
    }

    private fun sample(v: Double): Short = Math.round(v).coerceIn(-32768L, 32767L).toInt().toShort()

    /**
     * The stretch of [pcm] from [trimSec] that [seconds] of timeline cover at [speed] (less when the file ends first),
     * played backwards when [reverse], then through the filters.
     */
    fun shape(
        pcm: ShortArray, rate: Int, trimSec: Float, seconds: Float, speed: Float, reverse: Boolean,
        lowPassHz: Float, highPassHz: Float
    ): ShortArray {
        val frames = pcm.size / 2
        val rateOf = speed(speed).toDouble()
        val first = (trimSec.toDouble() * rate).toLong().coerceIn(0L, frames.toLong()).toInt()
        val wanted = Math.round(seconds.toDouble() * rateOf * rate).coerceAtLeast(0L)
        val length = minOf(wanted, (frames - first).toLong()).toInt()
        val count = (length / rateOf).toInt()
        val out = ShortArray(maxOf(count, 0) * 2)
        if (count <= 0) return out
        for (channel in 0..1) {
            // twice through a filter below the new limit keeps a sped-up sound from folding back
            val guard = if (rateOf > 1.0) Array(2) { Biquad(rate, 0.4 * rate / rateOf, false) } else null
            var k = -1
            var previous = 0.0
            var current = 0.0
            for (n in 0 until count) {
                val at = n * rateOf
                val i = at.toInt().coerceAtMost(length - 1)
                val until = minOf(i + 1, length - 1)
                while (k < until) {
                    k++
                    var v = pcm[(first + k) * 2 + channel].toDouble()
                    if (guard != null) for (f in guard) v = f.next(v)
                    previous = current
                    current = v
                }
                val value = if (i + 1 < length) previous + (current - previous) * (at - i) else current
                out[n * 2 + channel] = sample(value)
            }
        }
        if (reverse) {
            var a = 0
            var b = count - 1
            while (a < b) {
                for (channel in 0..1) {
                    val t = out[a * 2 + channel]
                    out[a * 2 + channel] = out[b * 2 + channel]
                    out[b * 2 + channel] = t
                }
                a++
                b--
            }
        }
        val low = cutoff(lowPassHz)
        val high = cutoff(highPassHz)
        if (low > 0f || high > 0f) for (channel in 0..1) {
            val filters = listOfNotNull(
                if (high > 0f) Biquad(rate, high.toDouble(), true) else null,
                if (low > 0f) Biquad(rate, low.toDouble(), false) else null)
            for (n in 0 until count) {
                var v = out[n * 2 + channel].toDouble()
                for (f in filters) v = f.next(v)
                out[n * 2 + channel] = sample(v)
            }
        }
        return out
    }
}
