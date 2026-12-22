package com.example

import com.example.engine.ChunkedText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChunkedTextTest {

    /** SQLite's substr on text: a 1-based start and a count in code points. */
    private fun substr(s: String, start: Int, count: Int): String {
        val total = s.codePointCount(0, s.length)
        val from = s.offsetByCodePoints(0, minOf(start - 1, total))
        val to = s.offsetByCodePoints(from, minOf(count, total - minOf(start - 1, total)))
        return s.substring(from, to)
    }

    private fun length(s: String) = s.codePointCount(0, s.length)

    @Test
    fun slicesJoinToTheWholeTextAtEveryLength() {
        val unit = "a\u00e9\uD83D\uDE00{}"
        for (n in 0..12) {
            val text = unit.repeat(n)
            for (chunk in 1..9) assertEquals(text, ChunkedText.read(length(text), chunk) { a, b -> substr(text, a, b) })
        }
    }

    @Test
    fun aShortTextIsOneSliceAndAMissingSliceIsNull() {
        var calls = 0
        assertEquals("abc", ChunkedText.read(3, 10) { a, b -> calls++; substr("abc", a, b) })
        assertEquals(1, calls)
        val gone = ChunkedText.read(10, 4) { a, _ -> if (a == 1) "abcd" else null }
        assertTrue("a row that went away", gone == null)
    }

    @Test
    fun aSliceFitsTheCursorWindow() {
        assertTrue(ChunkedText.CHUNK * 4 < 2 * 1024 * 1024)
    }
}
