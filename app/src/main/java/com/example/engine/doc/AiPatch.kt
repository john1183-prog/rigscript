package com.example.engine.doc

import com.example.engine.ScriptPatch

/**
 * The AI's patch as ONE change of the document (V3, L1.5): the text is read as a patch, checked against the script rules
 * ([ScriptPatch.docPolicy]) and applied only when it adds no validator warning the document did not already have. One call is one
 * `apply`, so one undo step; a refused patch changes nothing.
 */
object AiPatch {
    sealed class Outcome {
        /** [opCount] operations were applied, and the document now has [warningsAfter] validator warnings. */
        class Applied(val opCount: Int, val warningsAfter: Int, val revision: Long) : Outcome()

        /** The patch was valid and changed nothing. */
        class Unchanged(val warningsAfter: Int) : Outcome()

        /** [onlyWarnings] is true when the new validator warnings were the one thing in the way (the Live console can allow them). */
        class Refused(val errors: List<String>, val onlyWarnings: Boolean = false) : Outcome()
    }

    /** Refuses a state that has a warning the state before did not (a warning that was already there is not new). */
    fun noNewWarnings(warnings: (DocState) -> List<String>, seen: (List<String>) -> Unit = {}): DocStore.Guard =
        DocStore.Guard { before, after, _ ->
            val was = try { warnings(before) } catch (e: Exception) { emptyList() }
            val now = warnings(after)
            seen(now)
            val remaining = was.toMutableList()
            val added = now.filter { !remaining.remove(it) }
            if (added.isEmpty()) emptyList()
            else listOf("the patch would add ${added.size} validator warning${if (added.size == 1) "" else "s"}, so nothing was applied:") + added.take(8)
        }

    /** [strict] false (the Live console's "Allow new warnings") applies a patch that adds warnings; every other rule stays. */
    fun apply(store: DocStore, patchText: String, warnings: (DocState) -> List<String>, source: Any? = null, strict: Boolean = true): Outcome {
        val parsed = ScriptPatch.parseChange(patchText)
        val change = parsed.change ?: return Outcome.Refused(parsed.errors)
        var after = -1
        var warned = false
        val rule = if (strict) noNewWarnings(warnings) { after = it.size } else null
        val guard = rule?.let { g -> DocStore.Guard { b, a, o -> g.check(b, a, o).also { warned = it.isNotEmpty() } } }
        val count = if (change is Change.Ops) change.ops.size else -1
        return when (val r = store.apply(change, Origin.AI_PATCH, label = "patch", source = source, guard = guard, policy = ScriptPatch.docPolicy)) {
            is ApplyResult.Refused -> Outcome.Refused(r.errors, warned)
            is ApplyResult.Unchanged -> Outcome.Unchanged(if (after >= 0) after else warnings(store.state).size)
            is ApplyResult.Applied -> Outcome.Applied(if (count >= 0) count else r.event.forward.size, if (after >= 0) after else warnings(r.event.state).size, r.event.revision)
        }
    }
}
