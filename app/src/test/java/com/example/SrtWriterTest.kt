package com.example

import com.example.engine.CaptionCue
import com.example.engine.ExportAspect
import com.example.data.ExportSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** WP5.1: the SRT converter and the 1:1 and 4:5 frame sizes. */
class SrtWriterTest {
    @Test
    fun timestampsAreHoursMinutesSecondsMillis() {
        assertEquals("00:00:00,000", com.example.engine.SrtWriter.timestamp(0f))
        assertEquals("00:00:01,500", com.example.engine.SrtWriter.timestamp(1.5f))
        assertEquals("00:01:05,250", com.example.engine.SrtWriter.timestamp(65.25f))
        assertEquals("01:02:03,004", com.example.engine.SrtWriter.timestamp(3723.004f))
        assertEquals("00:00:00,000", com.example.engine.SrtWriter.timestamp(-3f))
    }

    @Test
    fun oneCueIsOneBlock() {
        val out = com.example.engine.SrtWriter.write(listOf(CaptionCue(1f, 3.5f, "Hello there")))
        assertEquals("1\n00:00:01,000 --> 00:00:03,500\nHello there\n\n", out)
    }

    @Test
    fun cuesAreSortedNumberedAndTheOverlapEndsAtTheNextStart() {
        val out = com.example.engine.SrtWriter.write(listOf(CaptionCue(4f, 6f, "second"), CaptionCue(1f, 5f, "first")))
        assertEquals(
            "1\n00:00:01,000 --> 00:00:04,000\nfirst\n\n2\n00:00:04,000 --> 00:00:06,000\nsecond\n\n", out)
    }

    @Test
    fun emptyTextAndTooShortCuesAreDropped() {
        val out = com.example.engine.SrtWriter.write(listOf(
            CaptionCue(0f, 2f, "  "), CaptionCue(1f, 2f, "a"), CaptionCue(1.01f, 2f, "b")))
        // "a" would end at 1.01 (0.01 s long): dropped; "b" stays
        assertEquals("1\n00:00:01,010 --> 00:00:02,000\nb\n\n", out)
    }

    @Test
    fun noCuesGiveAnEmptyString() {
        assertEquals("", com.example.engine.SrtWriter.write(emptyList()))
    }

    @Test
    fun longTextWrapsAtFortyTwoAtSpacesAndKeepsLongWordsWhole() {
        val lines = com.example.engine.SrtWriter.wrap("one two three four five six seven eight nine ten eleven twelve thirteen")
        assertTrue(lines.size >= 2)
        assertTrue(lines.all { it.length <= 42 })
        assertEquals("one two three four five six seven eight nine ten eleven twelve thirteen", lines.joinToString(" "))
        val long = "x".repeat(60)
        assertEquals(listOf("a", long, "b"), com.example.engine.SrtWriter.wrap("a $long b"))
    }

    @Test
    fun newlinesInTheTextAreKeptAndBlankLinesRemoved() {
        assertEquals(listOf("top", "bottom"), com.example.engine.SrtWriter.wrap("top\n\n  \nbottom"))
    }

    @Test
    fun squareAndFeedSizes() {
        assertEquals(1088 to 1088, ExportSettings(resolution = "1080p").dimensions("1:1"))
        assertEquals(1088 to 1360, ExportSettings(resolution = "1080p").dimensions("4:5"))
        assertEquals(720 to 912, ExportSettings(resolution = "720p").dimensions("4:5"))
        assertEquals(368 to 464, ExportSettings(resolution = "360p").dimensions("4:5"))
        assertEquals(ExportSettings(aspectRatio = "4:5").dimensions(), ExportSettings().dimensions("4:5"))
    }

    @Test
    fun aspectFractionsKeepTheLegacyValuesBitEqual() {
        assertEquals((9f / 16f).toBits(), ExportAspect.fraction("9:16").toBits())
        assertEquals((16f / 9f).toBits(), ExportAspect.fraction("16:9").toBits())
        assertEquals((9f / 16f).toBits(), ExportAspect.fraction("nonsense").toBits())
        assertEquals(1f, ExportAspect.fraction("1:1"), 0f)
        assertEquals(0.8f, ExportAspect.fraction("4:5"), 1e-6f)
        // the exporters' old expression, for both legacy settings, single and dual
        for (aspect in listOf("9:16", "16:9")) for (dual in listOf(false, true)) {
            val old = if (!dual && aspect == "16:9") 16f / 9f else 9f / 16f
            assertEquals("$aspect $dual", old.toBits(), ExportAspect.stageFraction(dual, aspect).toBits())
        }
        assertEquals(listOf("9:16", "16:9", "1:1", "4:5"), ExportAspect.CHOICES)
    }
}
