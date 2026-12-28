package com.example.engine

import java.util.Locale

/**
 * The export log (P0.2): one JSON line per finished export, so a report from the phone says which renderer, encoder
 * and size really produced each file and how long it took. This object is pure text handling (no Android types) so it
 * is unit-tested on the JVM; [ExportLogFile] and [DiagnosticsShare] are the Android glue.
 */
object ExportLog {

    const val FILE_NAME = "export_log.jsonl"

    /** The file keeps this many lines; older ones are dropped when a new one is appended. */
    const val MAX_LINES = 200

    /** Share summary includes this many of the newest lines. */
    const val SHARE_LINES = 30

    class Entry(
        val at: String,
        val file: String,
        val renderer: String,
        val encoder: String,
        val width: Int,
        val height: Int,
        val fps: Int,
        val seconds: Double,
        /** "none", "auto fallback from GLES after 3.2 s: reason", or "user retry with Canvas after a failed GLES export". */
        val retry: String,
        /** Where the frame loop's time went, per frame (P1); empty when the backend does not report it. */
        val timing: String = ""
    )

    fun baseName(path: String): String = path.substringAfterLast('/').substringAfterLast('\\')

    /** One line of JSON, no newline inside; keys: at, file, renderer, encoder, size, fps, seconds, retry, timing if known. */
    fun jsonLine(e: Entry): String =
        "{\"at\":${quote(e.at)},\"file\":${quote(baseName(e.file))},\"renderer\":${quote(e.renderer)}," +
            "\"encoder\":${quote(e.encoder)},\"size\":${quote("${e.width}x${e.height}")},\"fps\":${e.fps}," +
            "\"seconds\":${secondsText(e.seconds)},\"retry\":${quote(e.retry)}" +
            (if (e.timing.isEmpty()) "" else ",\"timing\":${quote(e.timing)}") + "}"

    private fun secondsText(x: Double): String =
        if (x.isNaN() || x.isInfinite()) "null" else String.format(Locale.ROOT, "%.1f", x)

    private fun quote(s: String): String {
        val sb = StringBuilder("\"")
        for (c in s) when {
            c == '"' -> sb.append("\\\"")
            c == '\\' -> sb.append("\\\\")
            c == '\n' -> sb.append("\\n")
            c == '\r' -> sb.append("\\r")
            c == '\t' -> sb.append("\\t")
            c < ' ' -> sb.append(String.format(Locale.ROOT, "\\u%04x", c.code))
            else -> sb.append(c)
        }
        return sb.append('"').toString()
    }

    /** [existing] file text plus [lines], newest last, cut to the last [maxLines] lines; ends with a newline. */
    fun appendCapped(existing: String, lines: List<String>, maxLines: Int = MAX_LINES): String {
        val all = existing.lines().filter { it.isNotBlank() } + lines.filter { it.isNotBlank() }
        return all.takeLast(maxLines.coerceAtLeast(1)).joinToString("\n") + "\n"
    }

    /** The newest [maxLines] non-blank lines of [text], oldest first. */
    fun tail(text: String, maxLines: Int): List<String> =
        text.lines().filter { it.isNotBlank() }.takeLast(maxLines.coerceAtLeast(0))

    /** The self-test summary with the export log under it, as it goes into the share sheet. */
    fun shareText(summary: String, logLines: List<String>): String =
        if (logLines.isEmpty()) summary + "\n\nEXPORT LOG: no export has been logged on this phone yet."
        else summary + "\n\nEXPORT LOG (newest " + logLines.size + " exports, one JSON line each)\n" + logLines.joinToString("\n")

    private val PNG_NAME = Regex("""\[(diag_(?:parity|sharp)_\d+_\d+\.png)]""")

    /** The parity and sharpness PNGs a self-test summary names in brackets, in order, without repeats. */
    fun pngNamesIn(summary: String): List<String> =
        PNG_NAME.findAll(summary).map { it.groupValues[1] }.distinct().toList()
}
