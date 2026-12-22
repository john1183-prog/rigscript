package com.example

import com.example.engine.doc.TextEdit
import com.example.engine.doc.TextPager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextPagerTest {

    private fun lines(n: Int) = (0 until n).joinToString("\n") { "line $it of the text" }

    private fun pager(s: String) = TextPager(s, limit = 200, part = 100)

    @Test
    fun aShortTextIsShownWhole() {
        val p = pager("abc\ndef")
        assertEquals("abc\ndef", p.window)
        assertTrue(!p.partial)
        p.type("abc\ndefg")
        assertEquals("abc\ndefg", p.text)
    }

    @Test
    fun thePartsCoverTheTextAndBeginAtLines() {
        val s = lines(500)
        val p = pager(s)
        val seen = StringBuilder(p.window)
        while (p.end < s.length) {
            val before = p.start
            p.next()
            assertTrue(p.start > before && s[p.start - 1] == '\n' && p.window.length <= 100)
            seen.append(p.window)
        }
        assertEquals(s, seen.toString())
        while (p.start > 0) { val before = p.start; p.previous(); assertEquals(before, p.end) }
    }

    @Test
    fun typingInAPartChangesOnlyThatPlace() {
        val s = lines(500)
        val p = pager(s)
        p.show(s.length / 2)
        val a = p.start
        val b = p.end
        val typed = "X" + p.window
        p.type(typed)
        assertEquals(s.substring(0, a) + typed + s.substring(b), p.text)
    }

    @Test
    fun aBigPasteIsCutAgainAroundTheCursor() {
        val p = pager("start")
        val pasted = "start\n" + lines(100)
        p.type(pasted)
        val cursor = p.refit(pasted.length)
        assertEquals(pasted, p.text)
        assertTrue(p.partial && p.window.length <= 100)
        assertEquals(pasted.length, p.start + cursor)
    }

    @Test
    fun aTextThatBecameShortIsWholeAgain() {
        val p = pager(lines(500))
        p.type("")
        while (p.text.length > 100) { p.next(); p.type(""); if (p.window.isEmpty()) p.previous() }
        p.refit(0)
        assertTrue(!p.partial)
        assertEquals(p.text, p.window)
    }

    @Test
    fun aChangeElsewhereKeepsTheWindowOnItsPlace() {
        val s = lines(500)
        val p = pager(s)
        p.show(4000)
        val head = p.window.take(40)
        p.replaced("NEW\n" + s, listOf(TextEdit(0, 0, "NEW\n")))
        assertEquals(head, p.window.take(40))
    }

    @Test
    fun linesAndSurrogates() {
        val p = pager("a\nbb\nccc")
        assertEquals(0, p.offsetOfLine(1))
        assertEquals(5, p.offsetOfLine(3))
        assertEquals(5, p.offsetOfLine(9))
        val emoji = "\uD83D\uDE00".repeat(300)
        val q = TextPager("x$emoji", limit = 200, part = 100)
        assertTrue(!Character.isHighSurrogate(q.window.last()))
    }

    @Test
    fun aPreviewIsCut() {
        assertEquals("ab", TextPager.preview("ab", 5))
        assertEquals("abcde\n…", TextPager.preview("abcdefgh", 5))
    }
}
