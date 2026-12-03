package com.example.engine

/**
 * Optional timed transcript (WP4.1): the narration as text with times, stored in `ProjectDef.transcript` (raw text, so the JSON
 * blob needs no migration and an old project reads as empty). It never changes rendering. Uses: the prompt pack (WP4.2) gives it to
 * the AI that writes the script, and [uncovered] finds spoken lines where the script does nothing.
 *
 * Accepted input, mixed freely: SRT blocks (`00:00:01,000 --> 00:00:03,500`, optional index line, text over several lines), and
 * simple lines `mm:ss text`, `h:mm:ss text`, `[mm:ss.s] text` (separator `-` or `:` after the time allowed); a line without a time
 * continues the previous cue; text before the first time is counted in `ignored`. A fraction is read as a decimal fraction
 * (`,5` and `.5` are half a second, `,05` is 0.05). Cues are sorted by start; empty text is dropped.
 */
object Transcript {
    const val MAX_CHARS = 200_000
    const val DEFAULT_CUE_SEC = 3f
    const val COVER_LEAD_SEC = 0.5f

    data class Cue(val startSec: Float, val endSec: Float?, val text: String)
    data class Parsed(val cues: List<Cue>, val ignored: Int)

    private const val TS = """(\d{1,3}):(\d{2}):(\d{2})(?:[,.](\d{1,3}))?"""
    private val srtLine = Regex("""^\s*$TS\s*-->\s*$TS""")
    private val simpleLine = Regex("""^\s*\[?\s*(\d{1,3}):(\d{2})(?::(\d{2}))?(?:[.,](\d{1,3}))?\s*\]?\s*[-\u2013\u2014:]?\s*(.*)$""")
    private val indexLine = Regex("""^\s*\d+\s*$""")

    private fun seconds(h: String?, m: String, s: String, frac: String?): Float {
        val f = if (frac.isNullOrEmpty()) 0.0 else ("0.$frac").toDouble()
        return ((h?.toInt() ?: 0) * 3600 + m.toInt() * 60 + s.toInt() + f).toFloat()
    }

    fun parse(raw: String): Parsed {
        val lines = raw.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val starts = ArrayList<Float>(); val ends = ArrayList<Float?>(); val texts = ArrayList<StringBuilder>()
        var ignored = 0
        var inSrt = false
        for (line in lines) {
            val srt = srtLine.find(line)
            if (srt != null) {
                val g = srt.groupValues
                starts += seconds(g[1], g[2], g[3], g[4]); ends += seconds(g[5], g[6], g[7], g[8]); texts += StringBuilder()
                inSrt = true
                continue
            }
            if (line.isBlank()) { inSrt = false; continue }
            if (inSrt) { texts.last().append(if (texts.last().isEmpty()) "" else " ").append(line.trim()); continue }
            if (indexLine.matches(line)) continue // an SRT index line (a bare number)
            val simple = simpleLine.find(line)
            if (simple != null) {
                val g = simple.groupValues
                val third = g[3].isNotEmpty()
                starts += if (third) seconds(g[1], g[2], g[3], g[4]) else seconds(null, g[1], g[2], g[4])
                ends += null; texts += StringBuilder(g[5].trim())
            } else if (texts.isNotEmpty()) {
                texts.last().append(if (texts.last().isEmpty()) "" else " ").append(line.trim())
            } else ignored++
        }
        val cues = starts.indices.map { Cue(starts[it], ends[it], texts[it].toString()) }.filter { it.text.isNotEmpty() }.sortedBy { it.startSec }
        return Parsed(cues, ignored)
    }

    /** `m:ss.s`, tenths of a second, for prompts and the editor. */
    fun time(sec: Float): String {
        val tenths = Math.floor(sec.coerceAtLeast(0f) * 10.0 + 0.5).toLong()
        val m = tenths / 600; val s = (tenths % 600) / 10; val t = tenths % 10
        return "$m:" + (if (s < 10) "0$s" else "$s") + "." + t
    }

    /** One line per cue for the prompt: `m:ss.s text`, or `m:ss.s-m:ss.s text` when the end is known. */
    fun format(cues: List<Cue>): String =
        cues.joinToString("\n") { c -> time(c.startSec) + (c.endSec?.let { "-" + time(it) } ?: "") + " " + c.text }

    /** Cues whose span (its end, else the next cue's start, else [DEFAULT_CUE_SEC]) holds no event time, allowing [COVER_LEAD_SEC] early. */
    fun uncovered(cues: List<Cue>, eventTimes: List<Float>): List<Cue> = cues.mapIndexedNotNull { i, c ->
        val end = c.endSec ?: cues.getOrNull(i + 1)?.startSec ?: (c.startSec + DEFAULT_CUE_SEC)
        if (eventTimes.any { it >= c.startSec - COVER_LEAD_SEC && it < end }) null else c
    }
}
