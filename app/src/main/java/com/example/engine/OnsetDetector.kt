package com.example.engine

import kotlin.math.ceil
import kotlin.math.sqrt

/** One onset found in the narration envelope: when it starts and how strong the rise was (the smoothed energy flux at its peak, in envelope units per frame). */
data class Onset(val timeSec: Float, val strength: Float)

/**
 * WP3.3: the beats of the narration, found in the stored amplitude envelope. Pure and deterministic (no clock, no random numbers),
 * no Android types; the Python twin is `tools/acting_proto/onset_proto.py` (change both together).
 *
 * Classification (A4): the onsets only INFORM the prompt pack (WP4.2): "the narration has a beat here, you may name a marker
 * there". They never drive a visual: Direction comes only from the AI-authored script, so nothing in the engine or a renderer
 * reads this.
 *
 * Algorithm: smooth the envelope with a centred 3-frame mean; energy flux = half-wave rectified first difference; smooth the flux
 * the same way; threshold = mean + [THRESHOLD_SIGMAS] x the population standard deviation of the flux over the whole envelope;
 * candidates are local maxima above the threshold and above [FLOOR]; the strongest are kept first and any candidate closer than
 * [MIN_GAP_SEC] to a kept one is dropped (ties: the earlier frame); the onset time is the peak frame minus one (the flux peaks
 * one frame after the rise starts), at least 0. It is syllable-level: the strongest onsets are the word starts after a pause,
 * weaker ones are the stresses inside a word, so a caller that wants few beats takes the strongest ones.
 */
object OnsetDetector {
    const val THRESHOLD_SIGMAS = 1.4
    const val MIN_GAP_SEC = 0.22
    const val FLOOR = 0.004f

    /** The onsets of [envelope] (one value per frame at [fps] frames per second), in time order. Fewer than 3 frames or a bad rate: none. */
    fun detect(envelope: FloatArray, fps: Int): List<Onset> {
        val n = envelope.size
        if (n < 3 || fps <= 0) return emptyList()
        val g = flux(envelope)
        var sum = 0.0
        for (v in g) sum += v
        val mean = sum / n
        var sq = 0.0
        for (v in g) { val d = v - mean; sq += d * d }
        val threshold = mean + THRESHOLD_SIGMAS * sqrt(sq / n)

        val candidates = ArrayList<Int>()
        for (i in 1 until n - 1) {
            if (g[i] > g[i - 1] && g[i] >= g[i + 1] && g[i] > threshold && g[i] > FLOOR) candidates.add(i)
        }
        candidates.sortWith(compareByDescending<Int> { g[it] }.thenBy { it })
        val gap = ceil(MIN_GAP_SEC * fps - 1e-6).toInt().coerceAtLeast(1)
        val kept = ArrayList<Int>()
        for (i in candidates) {
            var ok = true
            for (k in kept) if (kotlin.math.abs(i - k) < gap) { ok = false; break }
            if (ok) kept.add(i)
        }
        kept.sort()
        return kept.map { Onset(maxOf(0, it - 1).toFloat() / fps, g[it]) }
    }

    /** The smoothed energy flux of [envelope] (non-finite samples count as 0). Exposed for tests. */
    fun flux(envelope: FloatArray): FloatArray {
        val clean = FloatArray(envelope.size) { if (envelope[it].isFinite()) envelope[it] else 0f }
        val s = smooth3(clean)
        val f = FloatArray(s.size)
        for (i in 1 until s.size) {
            val d = s[i] - s[i - 1]
            f[i] = if (d > 0f) d else 0f
        }
        return smooth3(f)
    }

    private fun smooth3(x: FloatArray): FloatArray {
        val n = x.size
        val out = FloatArray(n)
        for (i in 0 until n) out[i] = (x[maxOf(0, i - 1)] + x[i] + x[minOf(n - 1, i + 1)]) / 3f
        return out
    }
}
