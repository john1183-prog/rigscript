package com.example

import com.example.engine.TimelineBars
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelineBarsTest {

    private fun covered(vararg spans: Pair<Float, Float>) = TimelineBars.covered(
        FloatArray(spans.size) { spans[it].first }, FloatArray(spans.size) { spans[it].second }, 100f, 100f, 3f
    ).toList()

    @Test
    fun overlappingAndTouchingSpansBecomeOneStretch() {
        assertEquals(listOf(10f, 31f, 50f, 61f), covered(50f to 60f, 10f to 20f, 15f to 30f))
    }

    @Test
    fun aShortSpanHasTheSmallestWidthAndTheEndStaysInside() {
        assertEquals(listOf(5f, 9f), covered(5f to 5f))
        assertEquals(listOf(99f, 100f), covered(100f to 120f))
        assertEquals(emptyList<Float>(), covered())
    }

    @Test
    fun manySpansDrawFewStretches() {
        val starts = FloatArray(10_000) { it * 0.2f }
        val ends = FloatArray(10_000) { it * 0.2f + 1.4f }
        val out = TimelineBars.covered(starts, ends, 2001.2f, 1000f, 3f)
        assertTrue("${out.size}", out.size == 2)
    }

    @Test
    fun ticksAreAtMostOnePerStep() {
        val t = TimelineBars.ticks(FloatArray(10_000) { it * 0.01f }, 100f, 300f, 3f)
        assertTrue("${t.size}", t.size in 100..101)
        assertEquals(listOf(0f, 150f), TimelineBars.ticks(floatArrayOf(0f, 50f), 100f, 300f, 3f).toList())
    }
}
