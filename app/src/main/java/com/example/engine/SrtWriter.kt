package com.example.engine

/**
 * WP5.1: the script's captions as a SubRip (.srt) file, so the same words can be uploaded as subtitles next to the video.
 *
 * Rules, all pinned by tests: cues are sorted by start; a cue that would still be showing when the next one starts ends there
 * instead (players handle overlapping cues badly), and a cue left shorter than [MIN_CUE_SEC] by that is dropped; empty text is
 * dropped; times are `HH:MM:SS,mmm` rounded to the nearest millisecond; lines are wrapped at [MAX_LINE] characters at spaces
 * (a word longer than the limit stays whole), text newlines are kept as line breaks, and a blank line inside a cue (which would
 * end the block in SRT) is removed. Output uses LF line endings and ends with a newline; no cues gives an empty string.
 */
object SrtWriter {
    const val MAX_LINE = 42
    const val MIN_CUE_SEC = 0.05f

    /** `HH:MM:SS,mmm` for [sec] (negative counts as 0). */
    fun timestamp(sec: Float): String {
        val ms = Math.round(sec.coerceAtLeast(0f).toDouble() * 1000.0)
        val h = ms / 3_600_000
        val m = (ms / 60_000) % 60
        val s = (ms / 1000) % 60
        val milli = ms % 1000
        return two(h) + ":" + two(m) + ":" + two(s) + "," + (if (milli < 10) "00$milli" else if (milli < 100) "0$milli" else "$milli")
    }

    private fun two(v: Long): String = if (v < 10) "0$v" else "$v"

    /** Wraps [text] into lines of at most [width] characters, breaking at spaces; existing line breaks are kept. */
    fun wrap(text: String, width: Int = MAX_LINE): List<String> {
        val out = ArrayList<String>()
        for (raw in text.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
            val words = raw.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (words.isEmpty()) continue
            val line = StringBuilder()
            for (w in words) {
                if (line.isEmpty()) line.append(w)
                else if (line.length + 1 + w.length <= width) line.append(' ').append(w)
                else { out += line.toString(); line.setLength(0); line.append(w) }
            }
            if (line.isNotEmpty()) out += line.toString()
        }
        return out
    }

    fun write(cues: List<CaptionCue>): String {
        val sorted = cues.filter { it.text.isNotBlank() }.sortedBy { it.startSec }
        val sb = StringBuilder()
        var index = 0
        for (i in sorted.indices) {
            val c = sorted[i]
            var end = c.endSec
            val next = sorted.getOrNull(i + 1)
            if (next != null && next.startSec < end) end = next.startSec
            if (end - c.startSec < MIN_CUE_SEC) continue
            val lines = wrap(c.text)
            if (lines.isEmpty()) continue
            index++
            sb.append(index).append('\n')
            sb.append(timestamp(c.startSec)).append(" --> ").append(timestamp(end)).append('\n')
            for (l in lines) sb.append(l).append('\n')
            sb.append('\n')
        }
        return sb.toString()
    }
}
