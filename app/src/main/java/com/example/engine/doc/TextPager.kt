package com.example.engine.doc

/**
 * The part of a long text that the editor shows (V3 L3.3). One text field cannot lay out megabytes without freezing, so above
 * [LIMIT] characters the editor edits one part at a time: [text] stays the whole draft, [window] is text[start, end), and what
 * is typed into the window is spliced back. Parts begin at line breaks where one is near. A text of up to [LIMIT] characters is
 * shown whole, so small scripts behave as before.
 */
class TextPager(initial: String, private val limit: Int = LIMIT, private val part: Int = PART) {
    var text: String = initial
        private set
    var start: Int = 0
        private set
    var end: Int = initial.length
        private set

    init { if (initial.length > limit) show(0) }

    val window: String get() = text.substring(start, end)

    /** True when only a part of the text is shown. */
    val partial: Boolean get() = start > 0 || end < text.length

    /** [pos] moved back to the start of its line when that is near, and never into the middle of a surrogate pair. */
    private fun cut(pos: Int): Int {
        if (pos <= 0) return 0
        if (pos >= text.length) return text.length
        val nl = text.lastIndexOf('\n', pos - 1)
        if (nl >= 0 && pos - (nl + 1) <= part / 2) return nl + 1
        return if (Character.isLowSurrogate(text[pos]) && Character.isHighSurrogate(text[pos - 1])) pos - 1 else pos
    }

    private fun partFrom(from: Int) {
        start = from
        end = if (text.length - from <= part) text.length else cut(from + part).let { if (it > from) it else from + part }
    }

    /** Shows the part around [offset] of the whole text (the whole text when it is short). */
    fun show(offset: Int) {
        if (text.length <= part || (!partial && text.length <= limit)) { start = 0; end = text.length; return }
        val at = offset.coerceIn(0, text.length)
        partFrom(cut(minOf(at - part / 4, text.length - part / 2).coerceAtLeast(0)))
        if (at > end) partFrom(cut(at))
    }

    fun next() { if (end < text.length) partFrom(end) }

    fun previous() {
        if (start == 0) return
        val old = start
        start = cut((old - part).coerceAtLeast(0))
        end = old
    }

    /** The user changed the window. */
    fun type(newWindow: String) {
        text = StringBuilder(text.length - (end - start) + newWindow.length)
            .append(text, 0, start).append(newWindow).append(text, end, text.length).toString()
        end = start + newWindow.length
    }

    /**
     * After typing: a window that grew too large (a big paste) or a text that became short is cut again around [cursor], an
     * offset in the window. Returns the cursor's offset in the new window.
     */
    fun refit(cursor: Int): Int {
        val at = start + cursor.coerceIn(0, end - start)
        val tooBig = end - start > maxOf(limit, part * 2)
        val shortAgain = partial && text.length <= part
        if (tooBig || shortAgain) {
            if (text.length <= part) { start = 0; end = text.length } else { start = 0; end = 0; show(at) }
        }
        return (at - start).coerceIn(0, end - start)
    }

    /** The text was replaced from elsewhere; [edits] (offsets of the old text) keep the window on the same place. */
    fun replaced(newText: String, edits: List<TextEdit>?) {
        val wasPartial = partial
        val from = if (edits != null) TextEdits.map(start, edits) else start
        text = newText
        if (!wasPartial && newText.length <= limit) { start = 0; end = newText.length; return }
        if (newText.length <= part) { start = 0; end = newText.length; return }
        partFrom(cut(from.coerceIn(0, newText.length - 1)))
    }

    /** The offset where line [line] (from 1) begins. */
    fun offsetOfLine(line: Int): Int {
        var at = 0
        var n = 1
        while (n < line) {
            val nl = text.indexOf('\n', at)
            if (nl < 0) return at
            at = nl + 1
            n++
        }
        return at
    }

    companion object {
        /** Up to this many characters the text is shown whole. */
        const val LIMIT = 48_000
        /** The size of one part of a longer text. */
        const val PART = 24_000
        /** The most that one clipboard entry is asked to hold (the system's transaction limit is about 1 MB of UTF-16). */
        const val CLIPBOARD_MAX = 400_000

        /** The beginning of a text for a read-only preview. */
        fun preview(text: String, max: Int = 4_000): String =
            if (text.length <= max) text else text.substring(0, max) + "\n…"
    }
}
