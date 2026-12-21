package com.example.engine.doc

/**
 * The JSON editor's half of "two views, one truth" (V3, C5), pure Kotlin so the rules can be tested without a screen. It keeps a
 * local draft of the text, applies the draft to the document after the user pauses ([commit]), and keeps the draft in step with
 * changes that come from elsewhere:
 *
 * - I15, last good state: a draft that cannot be applied changes nothing, is never replaced, and says why (with line and column).
 * - I14, echo safety: the change this editor makes comes back as an event; it is told by its source and not shown again, so the
 *   text the user typed (its spacing, its order) stays as it is.
 * - A change from another origin (a control, the AI, undo, a load) that touches what the editor shows replaces the text when the
 *   draft has no unapplied edits. When it has, the draft is kept and [View.changedElsewhere] is raised ("changed elsewhere, tap to
 *   reload"); [reload] takes the document's text.
 *
 * [section] is what the text stands for: one section (the script editor) or null for the whole document. [render] writes the
 * text of a state. With a [splicer] a change from elsewhere replaces only the changed spans of the text (while the draft is still
 * the text that the splicer wrote) and the [View] says which ([View.edits]), so a view can keep the cursor where it was; otherwise,
 * or when the splicer cannot say, the text is written again whole. The listener of [setListener] is told the new [View] after every
 * change of it, outside any lock.
 */
class EditorPresenter(
    private val store: DocStore,
    private val section: String?,
    private val render: (DocState) -> String,
    private val guard: DocStore.Guard? = null,
    private val splicer: TextSplicer? = null
) {
    /** What the editor shows. [error] is a sentence about the draft (it also names the line and column when it is not valid JSON). */
    class View(
        val text: String,
        val dirty: Boolean,
        val error: String?,
        val line: Int?,
        val column: Int?,
        val changedElsewhere: Boolean,
        /** What the last replacement of the text changed, in the offsets of the text before it; null when the text was written whole. */
        val edits: List<TextEdit>? = null,
        /** Counts the replacements of the text that did not come from typing, so a view knows [edits] is new. */
        val serial: Long = 0L
    )

    private val lock = Any()
    private var draft: String = render(store.state)
    private var dirty = false
    private var error: String? = null
    private var line: Int? = null
    private var column: Int? = null
    private var stale = false
    private var inSync = true          // the draft is exactly the text the splicer wrote
    private var edits: List<TextEdit>? = null
    private var serial = 0L
    @Volatile private var listener: ((View) -> Unit)? = null
    private val detach: () -> Unit = store.addListener { onEvent(it) }

    private fun viewLocked() = View(draft, dirty, error, line, column, stale, edits, serial)

    val view: View get() = synchronized(lock) { viewLocked() }

    fun setListener(l: ((View) -> Unit)?) { listener = l }

    private fun tell(v: View) { try { listener?.invoke(v) } catch (e: Exception) { /* a failing view must not break the document (I11) */ } }

    /** The user typed: the text becomes the draft. Nothing is applied yet. */
    fun edit(text: String): View {
        val v = synchronized(lock) {
            if (text != draft) { draft = text; dirty = true; inSync = false }
            viewLocked()
        }
        tell(v)
        return v
    }

    /** Takes the document's text as the draft ("changed elsewhere, tap to reload"). */
    fun reload(): View {
        val v = synchronized(lock) { replaceLocked(store.state); viewLocked() }
        tell(v)
        return v
    }

    private fun replaceLocked(state: DocState) {
        draft = render(state); dirty = false; error = null; line = null; column = null; stale = false
        inSync = true; edits = null; serial++
    }

    /**
     * Applies the draft to the document, as one change of origin JSON_EDITOR. Null when there is nothing to apply. A refused draft
     * stays as it is, with [View.error] (and line and column) set.
     */
    fun commit(): ApplyResult? {
        val text = synchronized(lock) { if (!dirty) return null else draft }
        val r = if (section != null) store.applySectionText(section, text, Origin.JSON_EDITOR, source = this, guard = guard)
        else store.applyText(text, Origin.JSON_EDITOR, source = this, guard = guard)
        val v = synchronized(lock) {
            if (draft == text) {
                when (r) {
                    is ApplyResult.Refused -> { error = r.errors.firstOrNull() ?: "the text cannot be applied"; line = r.line; column = r.column }
                    else -> { dirty = false; error = null; line = null; column = null; stale = false }
                }
            }
            // typed on while the change was applied: the newer draft keeps its own commit, and the old verdict is not about it
            viewLocked()
        }
        tell(v)
        return r
    }

    private fun onEvent(e: DocEvent) {
        if (e.source === this) return
        val shown = e.reset || section == null || section in e.sections
        if (!shown) return
        val v = synchronized(lock) {
            if (e.reset) replaceLocked(e.state)
            else if (!dirty) {
                val sp = if (inSync && splicer != null) splicer.splice(e, draft) else null
                if (sp != null) {
                    if (sp.edits.isNotEmpty()) { draft = sp.text; edits = sp.edits; serial++ }
                    error = null; line = null; column = null; stale = false
                } else replaceLocked(e.state)
            } else stale = true
            viewLocked()
        }
        tell(v)
    }

    fun close() { detach(); listener = null }
}
