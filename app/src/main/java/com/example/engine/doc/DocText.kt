package com.example.engine.doc

/** One replacement in a text: the characters [start] until [end] of the OLD text became [replacement]. */
class TextEdit(val start: Int, val end: Int, val replacement: String) {
    val delta: Int get() = replacement.length - (end - start)
}

/** Working with a list of [TextEdit] that are sorted by start and do not overlap, all in the offsets of the old text. */
object TextEdits {
    fun apply(text: String, edits: List<TextEdit>): String {
        if (edits.isEmpty()) return text
        val sb = StringBuilder(text.length + edits.sumOf { it.delta }.coerceAtLeast(0))
        var at = 0
        for (e in edits) {
            sb.append(text, at, e.start).append(e.replacement)
            at = e.end
        }
        return sb.append(text, at, text.length).toString()
    }

    /**
     * Where a position of the old text is in the new one (the cursor, a selection end). A position before an edit stays, after it
     * moves by the edit's growth, and inside it goes to the end of the replacement (the changed value is behind the cursor then).
     */
    fun map(offset: Int, edits: List<TextEdit>): Int {
        var shift = 0
        for (e in edits) {
            if (offset <= e.start) break
            if (offset < e.end) return e.start + shift + e.replacement.length
            shift += e.delta
        }
        return offset + shift
    }
}

/** The new text and what changed in it. [edits] are in the offsets of the text before. */
class Splice(val text: String, val edits: List<TextEdit>)

/**
 * How an editor keeps its text in step with the document without writing all of it again (V3, C5). [render] writes the whole text;
 * [splice] answers a change of the document with the same text changed only where it differs, or null when it cannot say that safely
 * (the caller then uses [render]). The text handed to [splice] must be the very text the last [render] or [splice] returned.
 */
interface TextSplicer {
    fun render(state: DocState): String
    fun splice(event: DocEvent, text: String): Splice?
}

/**
 * The document text of the JSON editor with a path-to-offset index (C5). It writes the readable text of the lean document
 * ([DocJson.pretty] of the lean tree, so the same tree always gives the same text) and keeps the places of the values down to a depth
 * (the sections, their lists and members, and the items of the script's lists), so a change of one value replaces only the span of that
 * value, not the whole text. Pure Kotlin.
 *
 * [section] is what the text stands for: null for the whole document, or one section (the script editor), whose own tree is then the
 * text's root. [leanOf] says whether a state is written lean (only the fields that differ from their default) or with every field; when
 * that changes, the whole text is written again.
 *
 * WHY a span can be replaced alone. A value's text depends on its own tree and its nesting level, and on its container only through
 * one decision: whether the container is written on one line (a short container of scalars) or one member per line. So the span of a
 * changed value is replaced when its container stays multi-line, and the container's span is replaced instead when that cannot be
 * sure: the container is small (under [BIG_PARENT] characters, which covers every one-line container), the value is missing from the
 * lean text or from the lean tree (a field going to or coming from its default), or the value changes from a scalar to a container
 * or back. A container of that size cannot become one-line through the at most [MAX_OPS] operations of one event, and a value of
 * one kind keeps its container's kind. A list gaining or losing an item is the list's own change. Anything else gives null.
 */
class DocTextView(
    private val codec: DocCodec,
    private val section: String?,
    private val leanOf: (DocState) -> Boolean = { true },
    private val indent: Int = 2,
    private val inlineMax: Int = 80
) : TextSplicer {

    private val maxDepth = if (section == null) 3 else 2
    private var root: TextNode? = null
    private var rendered: String? = null
    private var renderedLean = true

    /** Counts for tests and the self-test: how many changes were spliced, and how many needed the whole text. */
    var splices = 0
        private set
    var wholeRenders = 0
        private set

    override fun render(state: DocState): String {
        val lean = leanOf(state)
        val tree = if (section == null) ProjectDoc.tree(state, codec, lean) else ProjectDoc.encodeSection(state, section, codec, lean)
        val node = TextNode(0)
        val text = DocJson.prettyIndexed(tree, node, maxDepth, indent, inlineMax)
        root = node; rendered = text; renderedLean = lean
        wholeRenders++
        return text
    }

    /** The index no longer describes the editor's text (the user typed): the next change writes the whole text. */
    fun forget() { root = null; rendered = null }

    /** The index (for tests): the span of the value at [path] in the text, or null when it is not indexed. */
    fun spanOf(path: List<String>): IntRange? = root?.let { locate(it, path) }?.let { it.start until it.end }

    override fun splice(event: DocEvent, text: String): Splice? {
        val result = try { spliceOrNull(event, text) } catch (e: Exception) { null }   // I11: any doubt is the whole text
        if (result == null) { root = null; rendered = null } else splices++
        return result
    }

    private fun spliceOrNull(e: DocEvent, text: String): Splice? {
        val top = root ?: return null
        if (e.reset || text !== rendered) return null
        if (leanOf(e.state) != renderedLean) return null
        if (e.forward.size > MAX_OPS) return null
        val wanted = ArrayList<List<String>>()
        for (op in e.forward) {
            var p: List<String> = if (section == null) op.path else if (op.path.firstOrNull() == section) op.path.drop(1) else continue
            if (op.kind != OpKind.REPLACE) p = p.dropLast(1)
            wanted.add(if (p.size > maxDepth) p.take(maxDepth) else p)
        }
        if (wanted.isEmpty()) return Splice(text, emptyList())
        // each wanted place becomes the smallest span that can be replaced alone
        val units = ArrayList<Pair<List<String>, J>>()
        for (u in wanted) units.add(resolve(top, e.state, u) ?: return null)
        // a unit inside another is covered by it; the rest are in text order
        val kept = units.distinctBy { it.first }.filter { a -> units.none { b -> b.first.size < a.first.size && a.first.subList(0, b.first.size) == b.first } }
        val located = kept.map { (path, fresh) -> Triple(path, fresh, locate(top, path) ?: return null) }.sortedBy { it.third.start }
        val edits = ArrayList<TextEdit>()
        val fresh = ArrayList<TextNode>()
        for ((path, tree, old) in located) {
            val n = TextNode(path.size)
            val written = DocJson.prettyAt(tree, path.size, n, maxDepth, indent, inlineMax)
            fresh.add(n)
            if (written.length == old.length && text.regionMatches(old.start, written, 0, written.length)) continue
            edits.add(TextEdit(old.start, old.end, written))
        }
        val newText = TextEdits.apply(text, edits)
        // the index follows: spans move by what was written before them, the replaced values get their fresh spans
        val starts = located.map { it.third.start + shiftBefore(edits, it.third.start) }
        remap(top, edits)
        for (i in located.indices) {
            val (path, _, _) = located[i]
            fresh[i].shiftAll(starts[i])
            val parent = locate(top, path.dropLast(1)) ?: return null
            val pos = if (parent.keys != null) parent.keys!!.indexOf(path.last()) else path.last().toInt()
            parent.kids!![pos] = fresh[i]
        }
        rendered = newText
        return Splice(newText, edits)
    }

    /** The smallest span that may be replaced alone for a change at [u], with its new lean tree; null when none can be (the whole text). */
    private fun resolve(top: TextNode, state: DocState, u0: List<String>): Pair<List<String>, J>? {
        var u = u0
        while (u.isNotEmpty()) {
            val node = locate(top, u)
            val parent = if (node != null) locate(top, u.dropLast(1)) else null
            if (node != null && parent != null && !parent.inline && parent.length >= BIG_PARENT) {
                val tree = fetch(state, u)
                if (tree != null && sameKind(tree, node)) return u to tree
            }
            u = u.dropLast(1)
        }
        return null
    }

    private fun sameKind(tree: J, node: TextNode): Boolean = when (tree) {
        is J.Obj -> node.container && !node.array
        is J.Arr -> node.container && node.array
        else -> !node.container
    }

    private fun locate(top: TextNode, path: List<String>): TextNode? {
        var n: TextNode = top
        for (seg in path) {
            n = (if (n.keys != null) n.kid(seg) else seg.toIntOrNull()?.let { n.kid(it) }) ?: return null
        }
        return n
    }

    private fun shiftBefore(edits: List<TextEdit>, pos: Int): Int {
        var s = 0
        for (e in edits) if (e.end <= pos) s += e.delta else break
        return s
    }

    private fun remap(n: TextNode, edits: List<TextEdit>) {
        n.start += shiftBefore(edits, n.start)
        n.end += shiftBefore(edits, n.end)
        val k = n.kids ?: return
        for (kid in k) remap(kid, edits)
    }

    /** The lean tree at [u] (a path in the editor's text) for [state]; null when it is not there or costs too much to find. */
    private fun fetch(state: DocState, u: List<String>): J? {
        val lean = renderedLean
        val docPath = if (section == null) u else listOf(section) + u
        val sec = docPath[0]
        if (docPath.size == 1) {
            val t = ProjectDoc.encodeSection(state, sec, codec, lean)
            return if (lean && section == null && sec != Sections.PROJECT && Sections.isEmpty(t)) null else t
        }
        if (sec == Sections.SCRIPT && docPath.size == 3 && docPath[1] in codec.itemLists(sec)) {
            val index = docPath[2].toIntOrNull() ?: return null
            return codec.encodeItem(state, sec, docPath[1], index, lean)
        }
        if (sec == Sections.SCRIPT && bigScript(state)) return null
        var cur: J = ProjectDoc.encodeSection(state, sec, codec, lean)
        for (seg in docPath.drop(1)) {
            cur = when (val c = cur) {
                is J.Obj -> c.members[seg] ?: return null
                is J.Arr -> seg.toIntOrNull()?.let { c.items.getOrNull(it) } ?: return null
                else -> return null
            }
        }
        return cur
    }

    private fun bigScript(state: DocState): Boolean = state.project.script.let { it.events.size + it.overlayLayers.size > BIG_SCRIPT_ITEMS }

    companion object {
        /** A container shorter than this is written again as a whole (one-line containers are all shorter than 80). */
        const val BIG_PARENT = 2000
        /** An event with more operations than this is written again as a whole. */
        const val MAX_OPS = 32
        /** Above this many events and layers, only item-level changes are spliced (a section is not encoded to find one value). */
        const val BIG_SCRIPT_ITEMS = 2000
    }
}
