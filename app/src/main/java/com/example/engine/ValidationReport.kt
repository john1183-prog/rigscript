package com.example.engine

/** How serious a [Finding] is: a WARNING is something that will not do what the script says; an INFO is a suggestion about how the video will read. */
enum class Severity { WARNING, INFO }

/**
 * One thing the validator found (WP3.5): which [rule] (a stable id), how serious, the [message] the editor lists, and a
 * [repairHint]: ONE imperative sentence the AI can act on ("Give every event its own timeSec ...").
 */
data class Finding(val rule: String, val severity: Severity, val message: String, val repairHint: String)

/**
 * What [ScriptValidator.report] returns: the findings in a STABLE order (the marker pre-pass warnings, the older rules in the order
 * they always ran, then the WP3.5 rules in a fixed order; inside a rule by time, then layer order).
 *
 * The editor lists only the WARNINGs (that is what [ScriptValidator.validate] returns, unchanged); INFO findings do not nag there,
 * they travel in [toRepairPrompt] as optional suggestions.
 */
data class ValidationReport(val findings: List<Finding>) {
    val warnings: List<Finding> get() = findings.filter { it.severity == Severity.WARNING }
    val notes: List<Finding> get() = findings.filter { it.severity == Severity.INFO }
    val isEmpty: Boolean get() = findings.isEmpty()

    /**
     * Paste-ready text for the AI that wrote the script. With warnings: "Your JSON had these problems; return the full corrected
     * JSON only:" and a numbered list, each with its "Fix:" sentence; the INFO findings follow as optional suggestions. With only
     * INFO findings the opening says the JSON is valid. Empty when there is nothing to report.
     */
    fun toRepairPrompt(): String = problemsText()

    /**
     * P0.5c: the same prompt with the script itself under it, so a fresh chat can answer it. Included when [scriptText] is not
     * blank and at most [maxScriptBytes] (UTF-8) long, 20 KB by default; otherwise a one-line note says it was left out. Empty
     * when there is nothing to report.
     */
    fun toRepairPrompt(scriptText: String?, maxScriptBytes: Int = DEFAULT_MAX_SCRIPT_BYTES): String {
        val base = problemsText()
        if (base.isEmpty() || scriptText.isNullOrBlank()) return base
        val bytes = scriptText.toByteArray(Charsets.UTF_8).size
        return if (bytes <= maxScriptBytes) {
            base + "\n\nHere is the JSON to correct:\n```json\n" + scriptText.trim() + "\n```"
        } else {
            base + "\n\n(The script is ${(bytes + 1023) / 1024} KB, over the ${maxScriptBytes / 1024} KB limit for sending it along, " +
                "so it is not included. Paste it into this chat yourself.)"
        }
    }

    private fun problemsText(): String {
        if (findings.isEmpty()) return ""
        val sb = StringBuilder()
        val w = warnings
        val n = notes
        if (w.isNotEmpty()) {
            sb.append("Your JSON had these problems; return the full corrected JSON only:\n")
            appendList(sb, w)
            if (n.isNotEmpty()) {
                sb.append("\nOptional suggestions (apply only the ones that improve the video):\n")
                appendList(sb, n)
            }
        } else {
            sb.append("Your JSON is valid; these optional suggestions could improve it. Return the full JSON with the ones you agree with applied:\n")
            appendList(sb, n)
        }
        return sb.toString().trimEnd()
    }

    companion object {
        /** The script goes into the repair prompt up to this size (20 KB). */
        const val DEFAULT_MAX_SCRIPT_BYTES = 20 * 1024

        /** One merged item names at most this many layers, events or pairs; the rest are counted (L3.3). */
        const val MAX_NAMED = 200
        /** The numbered problems stop here: the prompt goes to the clipboard, which fails near 1 MB (L3.3). */
        const val MAX_LIST_CHARS = 100_000
    }

    private fun appendList(sb: StringBuilder, list: List<Finding>) {
        val items = groupedItems(list)
        val from = sb.length
        for ((i, item) in items.withIndex()) {
            if (sb.length - from >= MAX_LIST_CHARS) {
                sb.append("(${items.size - i} more problems are not listed; correct these first and check again.)\n")
                break
            }
            sb.append(i + 1).append(". ").append(item.first).append('\n')
            sb.append("   Fix: ").append(item.second).append('\n')
        }
    }

    /**
     * P0.8: findings that share a rule and a fix sentence and say the same thing about different layers, events or pairs (seven
     * layers "may overlap the figure") become ONE item that lists the ids, placed where the first of them was. Only the rules in
     * [GROUPABLE] merge, and only when every message of the group has the usual shape; anything else is listed as before. The
     * editor's warning list is not grouped (it shows one line per layer, where the reader needs to find each).
     */
    private fun groupedItems(list: List<Finding>): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        val done = HashSet<Int>()
        for ((i, f) in list.withIndex()) {
            if (i in done) continue
            val g = GROUPABLE[f.rule]
            if (g != null) {
                val idx = list.indices.filter { j -> j !in done && list[j].rule == f.rule && list[j].repairHint == f.repairHint }
                val parts = idx.map { j -> g.pattern.find(list[j].message)?.groupValues?.drop(1) }
                if (idx.size > 1 && parts.all { it != null }) {
                    done.addAll(idx)
                    out += g.merge(parts.map { it!! }) to f.repairHint
                    continue
                }
            }
            done.add(i)
            out += f.message to f.repairHint
        }
        return out
    }

    private class Groupable(val pattern: Regex, val merge: (List<List<String>>) -> String)

    private fun <T> named(all: List<T>, separator: String = ", ", one: (T) -> String): String =
        if (all.size <= MAX_NAMED) all.joinToString(separator, transform = one)
        else all.take(MAX_NAMED).joinToString(separator, transform = one) + " and ${all.size - MAX_NAMED} more like these"

    private fun quoted(ids: List<String>) = named(ids) { "'$it'" }

    private val GROUPABLE: Map<String, Groupable> = mapOf(
        "overlay-over-figure" to Groupable(Regex("^Overlay layer '(.*)' may overlap the figure")) { p ->
            "Overlay layers ${quoted(p.map { it[0] })} may overlap the figure during their active windows (approximate check)."
        },
        "figure-off-screen" to Groupable(Regex("^Event at (.+)s: figureX")) { p ->
            "Events at ${named(p) { it[0] + "s" }}: figureX/figureY/figureScale combination will likely crop the figure off-screen (approximate check, not exact)."
        },
        "parent-cycle" to Groupable(Regex("^Overlay layer '(.*)' has a parentLayer cycle")) { p ->
            "Overlay layers ${quoted(p.map { it[0] })} have a parentLayer cycle (directly or through a chain), treated as unparented to avoid an infinite loop."
        },
        "overlay-collision" to Groupable(Regex("^Overlay layers '(.*?)' and '(.*?)' overlap in both time and position")) { p ->
            "These overlay layer pairs overlap in both time and position, so they may visually collide on screen: " +
                named(p, "; ") { "'${it[0]}' and '${it[1]}'" } + "."
        },
        "text-box-overlap" to Groupable(Regex("^Text layers '(.*?)' and '(.*?)' overlap by about (\\d+)% of the smaller box")) { p ->
            "These text layer pairs overlap while both are visible (approximate check): " +
                named(p, "; ") { "'${it[0]}' and '${it[1]}' (about ${it[2]}%)" } + "."
        }
    )
}
