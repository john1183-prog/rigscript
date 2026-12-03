package com.example

import com.example.engine.Transcript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** WP4.1: the transcript parser (SRT and simple formats), the time format and the coverage helper. Pure code. */
class TranscriptTest {
    private fun near(a: Float, b: Float) = assertTrue("$a vs $b", Math.abs(a - b) < 1e-3f)

    @Test
    fun srtBlocksWithIndexesAndMultiLineText() {
        val p = Transcript.parse("1\n00:00:01,000 --> 00:00:03,500\nHello there\nsecond line\n\n2\n00:00:04,250 --> 00:00:06,000\nBye\n")
        assertEquals(2, p.cues.size); assertEquals(0, p.ignored)
        near(p.cues[0].startSec, 1f); near(p.cues[0].endSec!!, 3.5f); assertEquals("Hello there second line", p.cues[0].text)
        near(p.cues[1].startSec, 4.25f); assertEquals("Bye", p.cues[1].text)
    }

    @Test
    fun simpleLinesInEveryShape() {
        val p = Transcript.parse("0:05 first\n01:30 - second\n[2:03.5] third\n1:02:03 fourth\n00:10: fifth")
        assertEquals(listOf("first", "fifth", "second", "third", "fourth"), p.cues.map { it.text })
        near(p.cues[0].startSec, 5f); near(p.cues[1].startSec, 10f); near(p.cues[2].startSec, 90f); near(p.cues[3].startSec, 123.5f); near(p.cues[4].startSec, 3723f)
        assertTrue("simple lines have no end", p.cues.all { it.endSec == null })
    }

    @Test
    fun continuationLinesIgnoredPrefixBomCrlfAndFractions() {
        val p = Transcript.parse("\uFEFFintro words\r\n0:01 start of a line\r\nand it goes on\r\n0:04,05 next")
        assertEquals(1, p.ignored)
        assertEquals("start of a line and it goes on", p.cues[0].text)
        near(p.cues[1].startSec, 4.05f)
        assertTrue(Transcript.parse("").cues.isEmpty() && Transcript.parse("   \n\n").cues.isEmpty())
        assertTrue("a time with no text is dropped", Transcript.parse("0:03").cues.isEmpty())
    }

    @Test
    fun timeAndFormatForPrompts() {
        assertEquals("0:05.0", Transcript.time(5f)); assertEquals("1:05.3", Transcript.time(65.26f)); assertEquals("61:01.0", Transcript.time(3661f))
        val cues = Transcript.parse("0:01 a\n00:00:02,000 --> 00:00:03,500\nb").cues
        assertEquals("0:01.0 a\n0:02.0-0:03.5 b", Transcript.format(cues))
    }

    @Test
    fun uncoveredFindsSpokenLinesWithNoEvent() {
        val cues = Transcript.parse("0:00 a\n0:05 b\n0:10 c").cues
        val gaps = Transcript.uncovered(cues, listOf(0.2f, 10.2f))
        assertEquals(listOf("b"), gaps.map { it.text })
        assertEquals("the last cue spans 3 s", listOf("c"), Transcript.uncovered(cues, listOf(0.1f, 5.5f, 13.6f)).map { it.text })
    }
}
