package com.example

import com.example.data.AmplitudeSettings
import com.example.data.AnimScript
import com.example.data.ScriptEvent
import com.example.engine.MotionFeel
import com.example.engine.StickFigureRig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The motion feels: natural honours the authored duration, cartoon winds up, overshoots and squashes, snappy is the old timing. */
class MotionFeelTest {

    private val eases = listOf("linear", "ease_in", "ease_out", "ease_in_out", "spring", "back", "elastic_out", "bounce")

    private fun shape(feel: MotionFeel, p: Float, ease: String = "ease_in_out") = MotionFeel.shape(feel, ease, p, true, 280f, 28f)

    @Test
    fun everyFeelStartsAtZeroAndLandsExactly() {
        for (feel in MotionFeel.values()) for (ease in eases) {
            assertEquals("$feel $ease start", 0f, shape(feel, 0f, ease), 1e-5f)
            assertEquals("$feel $ease end", 1f, shape(feel, 1f, ease), 1e-5f)
        }
    }

    @Test
    fun naturalSpreadsTheMoveOverItsDuration() {
        assertTrue("snappy is nearly there at a tenth", shape(MotionFeel.SNAPPY, 0.1f) > 0.9f)
        assertTrue("natural is just starting at a tenth", shape(MotionFeel.NATURAL, 0.1f) < 0.1f)
        assertTrue("a spring the author asked for fills its duration too", shape(MotionFeel.NATURAL, 0.1f, "spring") < 0.5f)
        assertTrue("natural has arrived by 60 percent", shape(MotionFeel.NATURAL, 0.6f) > 0.98f)
    }

    @Test
    fun noFeelJumps() {
        for (feel in listOf(MotionFeel.NATURAL, MotionFeel.CARTOON)) for (ease in eases) {
            var prev = 0f
            var i = 1
            while (i <= 400) {
                val v = shape(feel, i / 400f, ease)
                assertTrue("$feel $ease jumps at ${i / 400f}: $prev to $v", kotlin.math.abs(v - prev) < 0.06f)
                prev = v
                i++
            }
        }
    }

    @Test
    fun cartoonWindsUpAndOvershoots() {
        var low = 0f
        var high = 0f
        for (i in 0..200) {
            val v = shape(MotionFeel.CARTOON, i / 200f)
            low = minOf(low, v)
            high = maxOf(high, v)
        }
        assertTrue("wind-up $low", low < -0.05f)
        assertTrue("overshoot $high", high > 1.1f)
    }

    @Test
    fun squashAndStretchOnlyInCartoonAndOnlyDuringAMove() {
        var least = 1f
        var most = 1f
        for (i in 0..200) {
            val p = i / 200f
            assertEquals(1f, MotionFeel.stretch(MotionFeel.NATURAL, p, 1f), 0f)
            least = minOf(least, MotionFeel.stretch(MotionFeel.CARTOON, p, 1f))
            most = maxOf(most, MotionFeel.stretch(MotionFeel.CARTOON, p, 1f))
        }
        assertTrue("squash $least", least < 0.94f)
        assertTrue("stretch $most", most > 1.07f)
        assertEquals(1f, MotionFeel.stretch(MotionFeel.CARTOON, 1f, 1f), 0f)
        assertEquals(1f, MotionFeel.stretch(MotionFeel.CARTOON, 0.4f, 0f), 0f)
    }

    @Test
    fun anEventCanAskForAFeelAndItCarriesForward() {
        val script = AnimScript(events = listOf(
            ScriptEvent(timeSec = 0f, pose = "stand_straight", duration = 0.1f),
            ScriptEvent(timeSec = 1f, pose = "explain", duration = 1f, motion = "cartoon"),
            ScriptEvent(timeSec = 3f, pose = "wave", duration = 1f),
            ScriptEvent(timeSec = 5f, pose = "shrug", duration = 1f, motion = "nonsense")
        ))
        val kfs = EngineHarness.compile(script)
        assertEquals(listOf(null, MotionFeel.CARTOON, MotionFeel.CARTOON, MotionFeel.CARTOON), kfs.map { it.feel })
        val e = EngineHarness.create(script, TestEnvelopes.silence(8f), AmplitudeSettings(enabled = false), kfs)
        val arm = StickFigureRig.BONE_INDEX.getValue("upper_arm_r")
        e.seekTo(1.1f)
        assertTrue("wind-up goes the other way", e.currentAngles[arm] > StickFigureRig.BONES[arm].defaultAngleDegrees)
        assertTrue("squashed during the wind-up", e.currentStretch < 1f)
        e.seekTo(2.5f)
        assertEquals("no stretch once the move is over", 1f, e.currentStretch, 0f)
    }
}
