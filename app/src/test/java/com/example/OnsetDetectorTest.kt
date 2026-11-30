package com.example

import com.example.engine.Onset
import com.example.engine.OnsetDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

/**
 * WP3.3 onsets of the narration envelope, on synthetic envelopes. The expected rows are the ones `tools/acting_proto/onset_proto.py
 * --emit-reference` prints for the same envelopes (change both together). The onsets only inform the prompt pack; nothing visual reads them.
 */
class OnsetDetectorTest {
    private val fps = TestEnvelopes.FPS

    /** Each burst rises linearly to [peak] over [rise] s from its start, then decays with time constant [tau] s; the sum is clamped to 1 (onset_proto.bursts). */
    private fun bursts(seconds: Float, starts: List<Float>, peak: Float = 0.8f, rise: Float = 0.1f, tau: Float = 0.35f): FloatArray =
        FloatArray((seconds * fps).toInt()) { i ->
            val t = i.toFloat() / fps
            var v = 0f
            for (s in starts) {
                if (t < s) continue
                val u = t - s
                v += if (u < rise) peak * (u / rise) else peak * exp(-(u - rise) / tau)
            }
            min(1f, v)
        }

    /** Four words of different loudness with a 3 Hz ripple and pauses between (onset_proto.words_with_pauses). */
    private fun wordsWithPauses(seconds: Float): FloatArray {
        val spec = listOf(Triple(0.5f, 1.3f, 0.55f), Triple(2.0f, 3.2f, 0.75f), Triple(3.9f, 4.6f, 0.45f), Triple(5.2f, 7.0f, 0.85f))
        return FloatArray((seconds * fps).toInt()) { i ->
            val t = i.toFloat() / fps
            var v = 0f
            for ((a, b, loud) in spec) {
                if (t >= a && t < b) {
                    val ripple = 0.75f + 0.25f * sin((2.0 * PI * 3.0 * (t - a)).toFloat())
                    val edge = min(1f, min((t - a) / 0.08f, (b - t) / 0.12f))
                    v = maxOf(v, loud * ripple * edge)
                }
            }
            v
        }
    }

    private val burstStarts = listOf(1.0f, 2.5f, 4.0f, 4.1f, 6.0f, 7.2f)
    private val wordStarts = listOf(0.5f, 2.0f, 3.9f, 5.2f)

    private fun gapsHold(onsets: List<Onset>) {
        for ((a, b) in onsets.zipWithNext()) assertTrue("gap ${b.timeSec - a.timeSec}", b.timeSec - a.timeSec >= OnsetDetector.MIN_GAP_SEC.toFloat() - 1e-4f)
    }

    @Test
    fun burstsGiveOneOnsetEachPinnedToThePrototype() {
        val got = OnsetDetector.detect(bursts(9f, burstStarts), fps)
        // 4.0 and 4.1 are closer than the minimum gap: one onset, the stronger one
        val expected = listOf(1.033333f to 0.199332f, 2.533333f to 0.198115f, 4.033333f to 0.227268f, 6.033333f to 0.198648f, 7.233333f to 0.196441f)
        assertEquals(expected.size, got.size)
        for ((i, e) in expected.withIndex()) {
            assertEquals("time $i", e.first, got[i].timeSec, 1e-4f)
            assertEquals("strength $i", e.second, got[i].strength, 2e-4f)
        }
        gapsHold(got)
    }

    @Test
    fun everyWordStartIsFoundAndTheStrongestOnesAreTheWordStarts() {
        val got = OnsetDetector.detect(wordsWithPauses(8f), fps)
        for (s in wordStarts) assertTrue("word start $s", got.any { Math.abs(it.timeSec - s) <= 0.12f })
        val top4 = got.sortedByDescending { it.strength }.take(4)
        for (o in top4) assertTrue("strong onset ${o.timeSec}", wordStarts.any { Math.abs(o.timeSec - it) <= 0.12f })
        assertEquals(4, top4.map { t -> wordStarts.minByOrNull { Math.abs(it - t.timeSec) } }.toSet().size)
        gapsHold(got)
    }

    @Test
    fun theSpeechLikeTestEnvelopeKeepsTheMinimumGap() {
        val got = OnsetDetector.detect(TestEnvelopes.speechLike(12f), fps)
        assertTrue("onsets: ${got.size}", got.size >= 4)
        gapsHold(got)
    }

    @Test
    fun silenceAConstantLevelAndTinyInputsHaveNoOnsets() {
        assertEquals(emptyList<Onset>(), OnsetDetector.detect(TestEnvelopes.silence(10f), fps))
        assertEquals(emptyList<Onset>(), OnsetDetector.detect(FloatArray(300) { 0.5f }, fps))
        assertEquals(emptyList<Onset>(), OnsetDetector.detect(floatArrayOf(0f, 1f), fps))
        assertEquals(emptyList<Onset>(), OnsetDetector.detect(FloatArray(0), fps))
        assertEquals(emptyList<Onset>(), OnsetDetector.detect(bursts(9f, burstStarts), 0))
    }

    @Test
    fun theResultIsDeterministicAndNonFiniteSamplesCountAsZero() {
        val env = bursts(9f, burstStarts)
        assertEquals(OnsetDetector.detect(env, fps), OnsetDetector.detect(env.copyOf(), fps))
        val withNaN = env.copyOf().also { it[5] = Float.NaN; it[6] = Float.POSITIVE_INFINITY }   // both frames are 0 in the clean envelope
        val clean = env.copyOf().also { it[5] = 0f; it[6] = 0f }
        assertEquals(OnsetDetector.detect(clean, fps), OnsetDetector.detect(withNaN, fps))
    }

    @Test
    fun theOnsetTimeIsNeverNegative() {
        val env = FloatArray(60) { if (it >= 1) 0.9f else 0f }   // a step at the very first frame
        for (o in OnsetDetector.detect(env, fps)) assertTrue(o.timeSec >= 0f)
    }
}
