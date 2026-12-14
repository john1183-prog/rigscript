package com.example

import com.example.engine.CaptionFit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P0.3: one caption breaks the same way at every export size. A fake text measurer with integer-rounded glyph advances
 * stands in for StaticLayout: its widths are not linear in the text size, which is what made one caption wrap differently
 * at 1088x1920 and at 720x1280 on the phone. Pure.
 */
class CaptionBreaksTest {

    private class Fake(val lines: List<String>, val heightPx: Int)

    private fun advance(c: Char, size: Float): Float = kotlin.math.round((0.42f + (c.code % 7) * 0.035f) * size)

    private fun widthOf(s: String, size: Float): Float = s.fold(0f) { acc, c -> acc + advance(c, size) }

    /** Greedy word wrap with a line limit whose last line gets an ellipsis, like StaticLayout with TruncateAt.END. */
    private fun greedy(text: String, size: Float, maxLines: Int, width: Int): Fake {
        val lines = ArrayList<String>()
        var cur = ""
        for (word in text.split(' ')) {
            val next = if (cur.isEmpty()) word else "$cur $word"
            if (cur.isNotEmpty() && widthOf(next, size) > width) { lines += cur; cur = word } else cur = next
        }
        if (cur.isNotEmpty()) lines += cur
        val shown = if (maxLines in 1 until lines.size) {
            lines.take(maxLines).toMutableList().also { it[maxLines - 1] = it[maxLines - 1] + "\u2026" }
        } else lines
        return Fake(shown, (shown.size * size * 1.1f).toInt())
    }

    private fun planAt(text: String, w: Int, h: Int, maxLines: Int = 0) = CaptionFit.plan(
        w, h, 0.045f, 0.88f, 0.06f, 0.02f, 0.5f, maxLines,
        build = { size, lines, width -> greedy(text, size, lines, width) },
        heightOf = { it.heightPx }, linesOf = { it.lines.size }, lineTexts = { it.lines }
    )

    /** What each size did before: breaks decided at its own pixel size and width. */
    private fun naiveLines(text: String, w: Int, h: Int): List<String> = CaptionFit.fit(
        initialTextSize = h * 0.045f, minTextSize = (h * 0.01f).coerceAtLeast(1f),
        maxLayoutHeight = h * 0.5f, configuredMaxLines = 0,
        build = { size, lines -> greedy(text, size, lines, (w * 0.88f).toInt()) },
        heightOf = { it.heightPx }, linesOf = { it.lines.size }
    ).layout.lines

    private val sizes = listOf(
        203 to 360, 405 to 720, 612 to 1088, 1080 to 1920,   // 9:16 at heights 360, 720, 1088 and 1920
        360 to 640, 720 to 1280, 1088 to 1920                 // the exported sizes, including the encoder-aligned one
    )

    private val captions = listOf(
        "Two particle streams drift across the water in different styles, two particle streams, one calm sky",
        "In many styles, two particle streams meet where the river bends and the long light falls",
        "Come, all things are ready, and the table is set for every guest who will walk through the open door",
        "He said unto them, go ye into all the world and preach the good news to every creature under heaven"
    )

    @Test
    fun theBreaksAreTheSameAtEverySize() {
        for (text in captions) {
            val first = planAt(text, sizes[0].first, sizes[0].second)
            for ((w, h) in sizes) {
                val p = planAt(text, w, h)
                assertEquals("${w}x$h: $text", first.lines, p.lines)
                assertEquals("${w}x$h text size", first.referenceTextSize, p.referenceTextSize, 0f)
            }
        }
    }

    @Test
    fun breakingAtEachSizeUsedToDisagree() {
        // The cause on the phone: widths are not linear in the size. With rounded advances some caption breaks
        // differently at some size, so deciding once is needed, not just tidy.
        val differs = captions.any { text -> sizes.map { (w, h) -> naiveLines(text, w, h) }.distinct().size > 1 }
        assertTrue("expected the per-size breaks to disagree for at least one caption", differs)
    }

    @Test
    fun aTruncatedCaptionIsCutAtTheSamePlaceAtEverySize() {
        val text = captions[0] + " " + captions[1] + " " + captions[2]
        val first = planAt(text, 1080, 1920, maxLines = 2)
        assertEquals(2, first.lines.size)
        assertTrue(first.lines.last(), first.lines.last().endsWith("\u2026"))
        for ((w, h) in sizes) assertEquals("${w}x$h", first.lines, planAt(text, w, h, maxLines = 2).lines)
    }

    @Test
    fun anAlignedEncoderWidthCountsAsTheStandardAspect() {
        assertEquals(1080, CaptionFit.referenceWidth(1088, 1920))
        assertEquals(1080, CaptionFit.referenceWidth(1080, 1920))
        assertEquals(1080, CaptionFit.referenceWidth(720, 1280))
        assertEquals(1080, CaptionFit.referenceWidth(360, 640))
        assertEquals(3413, CaptionFit.referenceWidth(1920, 1080))
        assertEquals(1920, CaptionFit.referenceWidth(1080, 1080))
        assertEquals(1536, CaptionFit.referenceWidth(1080, 1350))
        assertEquals(800, CaptionFit.referenceWidth(1000, 2400))
        assertEquals(CaptionFit.REFERENCE_HEIGHT, CaptionFit.referenceWidth(0, 0))
    }

    @Test
    fun theTextSizeScalesWithTheCanvasHeight() {
        val p = planAt(captions[3], 1080, 1920)
        assertEquals(86.4f, p.referenceTextSize, 0.01f)
        assertEquals(86.4f, CaptionFit.textSizeFor(p, 1920), 0.01f)
        assertEquals(57.6f, CaptionFit.textSizeFor(p, 1280), 0.01f)
        assertEquals(16.2f, CaptionFit.textSizeFor(p, 360), 0.01f)
    }
}
