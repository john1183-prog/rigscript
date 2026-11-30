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
    fun toRepairPrompt(): String {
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

    private fun appendList(sb: StringBuilder, list: List<Finding>) {
        for ((i, f) in list.withIndex()) {
            sb.append(i + 1).append(". ").append(f.message).append('\n')
            sb.append("   Fix: ").append(f.repairHint).append('\n')
        }
    }
}
