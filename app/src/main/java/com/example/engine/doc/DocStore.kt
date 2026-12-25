package com.example.engine.doc

import java.util.concurrent.CopyOnWriteArrayList

/** Who made a change (V3, C3). Only the JSON editor and the AI are checked against the read-only paths. */
enum class Origin { JSON_EDITOR, CONTROL, AI_PATCH, UNDO, LOAD }

/** The state and its revision as one consistent pair (a reader never sees a state with the wrong revision). */
class DocSnapshot(val state: DocState, val revision: Long)

/**
 * One applied change, as it is told to the listeners. [forward] is what really happened (plain add, remove and replace operations
 * whose paths start with the section) and [inverse] undoes it. [source] is whatever the caller passed to `apply` to recognise its own
 * change. [reset] is true when the whole state was replaced (a project was loaded): everything is stale then.
 */
class DocEvent(
    val revision: Long,
    val origin: Origin,
    val state: DocState,
    val sections: Set<String>,
    val forward: List<Op>,
    val inverse: List<Op>,
    val source: Any?,
    val label: String?,
    val reset: Boolean
) {
    /**
     * Per-path selection: whether this change may have changed what is at [path] (a section first, like `appearance/boneColor`): the
     * path itself, something inside it, or something that contains it. An item added to or removed from a list also counts for every
     * path inside that list, because the items after it move.
     */
    fun touches(path: List<String>): Boolean {
        if (reset) return true
        for (op in forward) {
            if (related(op.path, path)) return true
            val last = op.path.lastOrNull()
            if ((op.kind == OpKind.ADD || op.kind == OpKind.REMOVE) && last != null && last.isNotEmpty() && last.all { it.isDigit() } &&
                related(op.path.dropLast(1), path)) return true
        }
        return false
    }

    private fun related(a: List<String>, b: List<String>): Boolean {
        for (i in 0 until minOf(a.size, b.size)) if (a[i] != b[i]) return false
        return true
    }
}

sealed class ApplyResult {
    /** The change was made: [event] says what changed. [warnings] are things in a text that were ignored. */
    class Applied(val event: DocEvent, val warnings: List<String> = emptyList()) : ApplyResult()

    /** The change was valid and changes nothing (the value is already there): no revision, no event, no history step. */
    class Unchanged(val revision: Long, val warnings: List<String> = emptyList()) : ApplyResult()

    /** Nothing was changed. [line] and [column] are set when a text is not valid JSON. */
    class Refused(val errors: List<String>, val line: Int? = null, val column: Int? = null) : ApplyResult()
}

/** One step of the undo history. [inverse] undoes the step and [forward] does it again. */
class HistoryEntry(
    val forward: List<Op>,
    val inverse: List<Op>,
    val origin: Origin,
    val coalesceKey: String?,
    val label: String?
)

/** One line of the history as a view shows it: what the step did and who made it. */
class HistoryItem(val text: String, val origin: Origin)

/**
 * The history for a view (L2.3): [done] holds the newest steps, newest first (undo takes the first one back), [undone] the steps that
 * redo would do again, next one first. The depths count every step, also those beyond the listed ones.
 */
class HistoryView(val done: List<HistoryItem>, val undone: List<HistoryItem>, val undoDepth: Int, val redoDepth: Int) {
    companion object { val EMPTY = HistoryView(emptyList(), emptyList(), 0, 0) }
}

/**
 * The one live document (V3, L1.3). The typed state is canonical; JSON trees of its sections are built on demand and cached. Every
 * change, from a control, the JSON editor or the AI, goes through [apply]: atomic (a change that fails in any way leaves everything as
 * it was), fail-soft (it never throws), and serialized (one change at a time, in the order they arrive).
 *
 * A change that changes nothing is [ApplyResult.Unchanged]: no revision, no event, no history step. That is what stops a view that
 * answers a change with the same change from looping.
 *
 * Undo and redo are stacks of inverse changes, [maxUndo] deep. Changes that carry the same coalesce key and replace the same fields
 * (a slider drag) are one step that undoes to where the drag started.
 *
 * Pure Kotlin with no coroutines: the app wraps it in a state flow. Listeners run after the change is committed and the lock is
 * released, in revision order, one event at a time; a listener may call [apply] and its event comes after the current one.
 */
class DocStore(
    initial: DocState,
    private val codec: DocCodec,
    private val caps: PatchCaps = PatchCaps.DEFAULT,
    private val maxUndo: Int = 200
) {
    fun interface Listener {
        fun onChange(event: DocEvent)
    }

    /** A last check on the new state (the validator for an AI patch). A non-empty list refuses the change. */
    fun interface Guard {
        fun check(before: DocState, after: DocState, origin: Origin): List<String>
    }

    private val lock = Any()
    @Volatile private var snap = DocSnapshot(initial, 0L)
    private val trees = HashMap<String, J>()
    private val sizes = HashMap<String, Long>()
    private val undoStack = ArrayList<HistoryEntry>()
    private val redoStack = ArrayList<HistoryEntry>()
    private val listeners = CopyOnWriteArrayList<Listener>()
    private val pending = ArrayDeque<DocEvent>()
    private var delivering = false

    val snapshot: DocSnapshot get() = snap
    val state: DocState get() = snap.state
    val revision: Long get() = snap.revision

    // ---------------------------------------------------------------------------------------------------------- listeners

    /** Registers [listener]; the returned function removes it. */
    fun addListener(listener: Listener): () -> Unit {
        listeners.add(listener)
        return { listeners.remove(listener) }
    }

    private fun deliver() {
        while (true) {
            val event: DocEvent
            synchronized(lock) {
                if (delivering) return
                event = pending.removeFirstOrNull() ?: return
                delivering = true
            }
            try {
                for (l in listeners) {
                    try { l.onChange(event) } catch (e: Exception) { /* a failing listener must not stop the others (I11) */ }
                }
            } finally {
                synchronized(lock) { delivering = false }
            }
        }
    }

    // ---------------------------------------------------------------------------------------------------------- reading

    /** The canonical JSON tree of [section] for the current state (every field, defaults included). Cached until the section changes. */
    fun tree(section: String): J = synchronized(lock) { cachedTree(section) }

    /** The compact size of [section]'s canonical tree in characters (what the document size cap counts); cached with the tree. */
    fun chars(section: String): Long = synchronized(lock) { cachedTree(section); sizes[section] ?: 0L }

    /** The value at [path] (a section first) in the current state, or null when nothing is there. */
    fun value(path: List<String>): J? {
        if (path.isEmpty()) return null
        var cur: J = tree(path[0])
        for (seg in path.drop(1)) {
            val c = cur
            cur = when (c) {
                is J.Obj -> c.members[seg] ?: return null
                is J.Arr -> {
                    val i = seg.toIntOrNull() ?: return null
                    if (i < 0 || i >= c.items.size) return null
                    c.items[i]
                }
                else -> return null
            }
        }
        return cur
    }

    /** The document as text: the lean form is what the editor shows. */
    fun text(lean: Boolean = true, indent: Int = 2): String = ProjectDoc.text(state, codec, lean, indent)

    private fun cachedTree(section: String): J = trees.getOrPut(section) {
        ProjectDoc.encodeSection(snap.state, section, codec, lean = false).also { sizes[section] = DocJson.chars(it) }
    }

    // ---------------------------------------------------------------------------------------------------------- changing

    /**
     * Applies [change]. Paths start with a section (`/appearance/boneColor`); a script written the old way (`/events/3/pose`,
     * `/markers/name`) is taken as the script section. [coalesceKey] joins changes of one gesture into one undo step; [label] names
     * the step; [source] is returned in the event so a view can tell its own change; [guard] may refuse the new state; [policy] may
     * refuse single operations before they run (the AI patch path adds the script rules this way).
     */
    fun apply(
        change: Change,
        origin: Origin,
        coalesceKey: String? = null,
        label: String? = null,
        source: Any? = null,
        guard: Guard? = null,
        policy: PathPolicy? = null
    ): ApplyResult {
        val r = synchronized(lock) {
            guarded { applyLocked(change, origin, coalesceKey, label, source, guard, record = origin != Origin.UNDO, history = origin == Origin.UNDO, extra = policy) }
        }
        deliver()
        return r
    }

    /** Sets the value at [pointer] (like `/appearance/boneColor`): what a control does. */
    fun set(pointer: String, value: J, origin: Origin = Origin.CONTROL, coalesceKey: String? = null, source: Any? = null): ApplyResult =
        apply(Change.Ops(listOf(Op.set(pointer, value))), origin, coalesceKey, null, source)

    /**
     * Applies document text (what the JSON editor sends): the text becomes the new state, and only what differs from the current
     * state is changed, as one change. Text that is not valid JSON or cannot be read changes nothing.
     */
    fun applyText(
        text: String,
        origin: Origin = Origin.JSON_EDITOR,
        coalesceKey: String? = null,
        label: String? = null,
        source: Any? = null,
        guard: Guard? = null
    ): ApplyResult {
        val r = synchronized(lock) {
            guarded {
                val tree = try { DocJson.parse(text) } catch (e: JsonParseException) {
                    return@guarded ApplyResult.Refused(listOf("not valid JSON: ${e.message}"), e.line, e.column)
                }
                var items: Map<String, Set<Int>>? = null
                val parsed = ProjectDoc.fromTree(tree, snap.state, codec) { state, node ->
                    val read = readScriptItems(state, node)
                    items = read?.changed
                    read?.state ?: ProjectDoc.decodeSection(state, Sections.SCRIPT, node, codec)
                }
                when (val p = parsed) {
                    is DocParse.Failed -> ApplyResult.Refused(p.errors, p.line, p.column)
                    is DocParse.Ok -> {
                        val only = if (p.kind == DocKind.LEGACY_SCRIPT) listOf(Sections.SCRIPT) else Sections.ORDER
                        when (val r = applyTyped(p.state, only, origin, coalesceKey, label, source, guard, items)) {
                            is ApplyResult.Applied -> ApplyResult.Applied(r.event, p.warnings)
                            is ApplyResult.Unchanged -> ApplyResult.Unchanged(r.revision, p.warnings)
                            is ApplyResult.Refused -> r
                        }
                    }
                }
            }
        }
        deliver()
        return r
    }

    /**
     * Applies the text of ONE section (what a per-section editor sends, such as the script editor): the text is read as that
     * section alone, whatever keys it has, and only what differs from the current section is changed, as one change. Text that is
     * not valid JSON or cannot be read changes nothing and says where it stopped (I15).
     */
    fun applySectionText(
        section: String,
        text: String,
        origin: Origin = Origin.JSON_EDITOR,
        coalesceKey: String? = null,
        label: String? = null,
        source: Any? = null,
        guard: Guard? = null
    ): ApplyResult {
        val r = synchronized(lock) {
            guarded {
                if (section !in Sections.ALL) return@guarded ApplyResult.Refused(listOf("unknown section \"$section\""))
                val tree = try { DocJson.parse(text) } catch (e: JsonParseException) {
                    return@guarded ApplyResult.Refused(listOf("not valid JSON: ${e.message}"), e.line, e.column)
                }
                if (section == Sections.SCRIPT) notAScript(tree)?.let { return@guarded ApplyResult.Refused(listOf(it)) }
                val read = if (section == Sections.SCRIPT) readScriptItems(snap.state, tree) else null
                val next = read?.state ?: try { ProjectDoc.decodeSection(snap.state, section, tree, codec) } catch (e: DocDecodeException) {
                    return@guarded ApplyResult.Refused(listOf(e.message ?: "the $section section cannot be read"))
                }
                applyTyped(next, listOf(section), origin, coalesceKey, label, source, guard, read?.changed)
            }
        }
        deliver()
        return r
    }

    /**
     * Why [tree] must not be read as a script, or null. An object with keys but not one script field (a settings object, a whole
     * document, a typo) would decode as an EMPTY script and replace the real one (I15).
     */
    private fun notAScript(tree: J): String? {
        val keys = (tree as? J.Obj)?.members?.keys ?: return null
        if (keys.isEmpty() || keys.any { it in Sections.SCRIPT_KEYS }) return null
        return if (keys.any { it in Sections.ALL }) "this is a settings patch or a whole document, not a script: paste a patch in the Live tab"
        else "this is not a script: a script has fields like events or overlayLayers"
    }

    /**
     * A typed change (V3, L1.5): [transform] gets the current state and returns the state the caller wants, like a state flow's
     * update, atomically (it runs inside the lock: keep it quick and pure). Only what differs is applied, as one change of plain
     * operations, so the history, the events and the per-path views see a small change however the caller wrote it. A section whose
     * typed value is the very same object is not even encoded: a control change never touches the script.
     */
    fun update(
        origin: Origin = Origin.CONTROL,
        coalesceKey: String? = null,
        label: String? = null,
        source: Any? = null,
        guard: Guard? = null,
        transform: (DocState) -> DocState
    ): ApplyResult {
        val r = synchronized(lock) {
            guarded { applyTyped(transform(snap.state), Sections.ORDER, origin, coalesceKey, label, source, guard) }
        }
        deliver()
        return r
    }

    /** The typed value that stands for [section]: equal values mean equal trees, and comparing costs nothing for the same object. */
    private fun typedPart(s: DocState, section: String): Any? = when (section) {
        Sections.PROJECT -> s.project.let {
            listOf(it.id, it.projectName, it.audioFilePath, it.audioDurationSec, it.amplitudeEnvelopePath, it.mouthShapeEnvelopePath, it.lastModifiedMs)
        }
        Sections.SCRIPT -> s.project.script
        Sections.APPEARANCE -> s.project.appearance
        Sections.EXPORT -> s.project.exportSettings
        Sections.MUSIC -> s.project.backgroundMusic
        Sections.REFERENCE -> s.project.referenceOverlay
        Sections.SFX -> s.project.soundEffects
        Sections.AUDIO -> s.project.audio
        Sections.MEDIA -> s.project.media
        Sections.AMPLITUDE -> s.amplitude
        Sections.APP -> s.app
        Sections.TRANSCRIPT -> s.project.transcript
        else -> null
    }

    /** Makes [next] the state, for the given [sections] only: what differs from the current trees becomes one change. Under the lock. */
    private fun applyTyped(
        next: DocState,
        sections: List<String>,
        origin: Origin,
        coalesceKey: String?,
        label: String?,
        source: Any?,
        guard: Guard?,
        scriptItems: Map<String, Set<Int>>? = null
    ): ApplyResult {
        val before = snap.state
        val ops = ArrayList<Op>()
        val whole = ArrayList<Op>()
        for (section in sections) {
            if (typedPart(before, section) == typedPart(next, section)) continue
            val old = cachedTree(section)
            val new = (if (section == Sections.SCRIPT) scriptItems?.let { withItems(old, next, it) } else null)
                ?: ProjectDoc.encodeSection(next, section, codec, lean = false)
            val d = DocDiff.diff(old, new)
            if (d.isEmpty()) continue
            for (op in d) ops += Op(op.kind, listOf(section) + op.path, op.value, op.from?.let { listOf(section) + it })
            whole += Op.replace(listOf(section), new)
        }
        if (ops.isEmpty()) return ApplyResult.Unchanged(snap.revision)
        // a huge edit (a whole new script pasted) is sent as whole sections instead of thousands of small operations
        val use = if (ops.size > caps.maxOps) whole else ops
        return applyLocked(Change.Ops(use), origin, coalesceKey, label, source, guard, record = true, history = false)
    }

    /** The text read of the script that reads only changed items ([TextItems]); null means read the whole section. Under the lock. */
    private fun readScriptItems(state: DocState, node: J): TextItems.Read? =
        if (codec.itemLists(Sections.SCRIPT).isEmpty()) null else TextItems.read(state, node, cachedTree(Sections.SCRIPT), codec)

    /** [old], the script's canonical tree, with the [changed] items of [next] encoded again; null when the codec cannot say. */
    private fun withItems(old: J, next: DocState, changed: Map<String, Set<Int>>): J? {
        val members = LinkedHashMap((old as? J.Obj)?.members ?: return null)
        for ((list, indexes) in changed) {
            val items = ArrayList((members[list] as? J.Arr)?.items ?: return null)
            for (i in indexes) items[i] = codec.encodeItem(next, Sections.SCRIPT, list, i) ?: return null
            members[list] = J.Arr(items)
        }
        return J.Obj(members)
    }

    /** Replaces the whole state (a project was opened): the history starts again, every view is told to refresh. */
    fun load(newState: DocState) {
        synchronized(lock) {
            trees.clear(); sizes.clear()
            undoStack.clear(); redoStack.clear()
            val rev = snap.revision + 1
            snap = DocSnapshot(newState, rev)
            pending.addLast(DocEvent(rev, Origin.LOAD, newState, Sections.ALL, emptyList(), emptyList(), null, "load", reset = true))
        }
        deliver()
    }

    private inline fun guarded(block: () -> ApplyResult): ApplyResult = try {
        block()
    } catch (e: Exception) {
        ApplyResult.Refused(listOf("the change could not be applied: ${e.message ?: e::class.java.simpleName}"))
    }

    // ---------------------------------------------------------------------------------------------------------- the one pipeline

    private class Routed(val change: Change, val sections: List<String>)

    private fun qualify(path: List<String>): List<String> =
        if (path.isNotEmpty() && path[0] !in Sections.ALL && path[0] in Sections.SCRIPT_KEYS) listOf(Sections.SCRIPT) + path else path

    /** Paths made section-first, and the sections the change reads or writes; or the sentence that says why it cannot be routed. */
    private fun route(change: Change): Pair<Routed?, String?> {
        val wanted = HashSet<String>()
        val badStart = "the first part of the path must be one of ${Sections.ORDER.joinToString()}"
        if (change is Change.Merge) {
            val keys = change.patch.members.keys
            val patch: J.Obj = when {
                keys.all { it in Sections.ALL } -> change.patch
                keys.all { it in Sections.SCRIPT_KEYS && it !in Sections.ALL } -> J.obj(Sections.SCRIPT to change.patch)
                else -> return null to "a merge object's keys must all be sections (${Sections.ORDER.joinToString()}) or all be script fields"
            }
            wanted.addAll(patch.members.keys)
            return Routed(Change.Merge(patch), Sections.ORDER.filter { it in wanted }) to null
        }
        val given = (change as Change.Ops).ops
        val ops = ArrayList<Op>(given.size)
        for ((n, op) in given.withIndex()) {
            val path = qualify(op.path)
            val from = op.from?.let { qualify(it) }
            for (p in listOfNotNull(path, from)) {
                val top = p.firstOrNull()
                    ?: return null to "op ${n + 1} (${op.kind.wire} ${op.pathText}): address a section or a field, not the whole document"
                if (top !in Sections.ALL) return null to "op ${n + 1} (${op.kind.wire} ${op.pathText}): $badStart"
                wanted += top
            }
            ops += if (path == op.path && from == op.from) op else Op(op.kind, path, op.value, from, op.pathText)
        }
        return Routed(Change.Ops(ops), Sections.ORDER.filter { it in wanted }) to null
    }

    private object DocPolicy : PathPolicy {
        override fun check(op: Op): String? {
            if (op.path.size == 1 && op.kind == OpKind.REMOVE) return "a section cannot be removed; change its fields instead"
            if (op.kind == OpKind.MOVE && op.from?.size == 1) return "a section cannot be moved"
            return null
        }
    }

    private fun applyLocked(
        change: Change,
        origin: Origin,
        coalesceKey: String?,
        label: String?,
        source: Any?,
        guard: Guard?,
        record: Boolean,
        history: Boolean,
        extra: PathPolicy? = null
    ): ApplyResult {
        val (routed, routeError) = route(change)
        if (routed == null) return ApplyResult.Refused(listOf(routeError ?: "the change cannot be routed"))
        val sections = routed.sections
        if (sections.isEmpty()) return ApplyResult.Unchanged(snap.revision)

        // the sections the change reads or writes, as one small document of their canonical trees
        val partial = LinkedHashMap<String, J>()
        var startChars = 2L + maxOf(0, sections.size - 1)
        for (s in sections) {
            partial[s] = cachedTree(s)
            startChars += DocJson.quotedLength(s) + 1 + (sizes[s] ?: DocJson.chars(partial[s]!!))
        }
        val root = J.Obj(partial)
        val result = PatchEngine.apply(
            root, routed.change,
            ApplyOptions(policy = if (extra == null) DocPolicy else PathPolicy { op -> DocPolicy.check(op) ?: extra.check(op) }, history = history, caps = caps, startChars = startChars)
        )
        val applied = when (result) {
            is PatchResult.Refused -> return ApplyResult.Refused(result.errors)
            is PatchResult.Ok -> result.applied
        }
        if (!applied.changed) return ApplyResult.Unchanged(snap.revision)
        val newRoot = applied.root as J.Obj

        if (origin == Origin.JSON_EDITOR || origin == Origin.AI_PATCH) {
            val bad = ArrayList<String>()
            for (s in sections) bad += ReadOnly.violations(s, partial[s]!!, newRoot[s]!!)
            if (bad.isNotEmpty()) return ApplyResult.Refused(bad)
        }

        var next = snap.state
        val kept = HashMap<String, Kept>()
        for (s in sections) {
            val inc = incremental(next, s, applied.forward, partial[s]!!, newRoot[s]!!)
            if (inc != null) {
                next = inc.state
                kept[s] = inc.kept
                continue
            }
            next = try {
                ProjectDoc.decodeSection(next, s, newRoot[s]!!, codec)
            } catch (e: DocDecodeException) {
                return ApplyResult.Refused(listOf(e.message ?: "the $s section cannot be read"))
            }
        }
        // a change that the typed state does not show (an unknown field, a value already there) is no change
        if (next == snap.state) return ApplyResult.Unchanged(snap.revision)
        guard?.check(snap.state, next, origin)?.let { if (it.isNotEmpty()) return ApplyResult.Refused(it) }

        // commit
        val rev = snap.revision + 1
        snap = DocSnapshot(next, rev)
        for (s in sections) {
            val k = kept[s]
            if (k != null) { trees[s] = k.tree; sizes[s] = k.chars } else { trees.remove(s); sizes.remove(s) }
        }
        val name = label ?: describe(applied.forward)
        if (record) {
            val entry = HistoryEntry(applied.forward, applied.inverse, origin, coalesceKey, name)
            val top = undoStack.lastOrNull()
            if (top != null && redoStack.isEmpty() && canMerge(top, entry)) {
                undoStack[undoStack.size - 1] = HistoryEntry(entry.forward, top.inverse, origin, coalesceKey, top.label)
            } else {
                undoStack += entry
                while (undoStack.size > maxUndo) undoStack.removeAt(0)
            }
            redoStack.clear()
        }
        val event = DocEvent(rev, origin, next, sections.toSet(), applied.forward, applied.inverse, source, name, reset = false)
        pending.addLast(event)
        return ApplyResult.Applied(event)
    }

    /** The cached tree of a section and its compact size, carried over from one state to the next. */
    private class Kept(val tree: J, val chars: Long)

    private class Incremental(val state: DocState, val kept: Kept)

    /**
     * The incremental read of C2 (L2.0). When every operation of [forward] that touches [section] is a field-level change inside an
     * item that already exists in a list the codec reads item by item (a path like `script/overlayLayers/37/startSec`), only those
     * items are read again, from [patched] (the section's tree after the change), and swapped into the typed state; the cached tree
     * [old] is carried over with just those items replaced by their canonical encoding, and its size is corrected by the difference.
     * The cost follows the touched items, not the size of the section: one field of 10,000 layers is about a millisecond.
     *
     * Null for anything else (an item added, removed or replaced as a whole, another part of the section, a codec that cannot say,
     * an item that cannot be read alone, an error of any kind): the caller reads the whole section, which gives the same answer the
     * store always gave, and every error message. Under the lock.
     */
    private fun incremental(state: DocState, section: String, forward: List<Op>, old: J, patched: J): Incremental? = try {
        incrementalRead(state, section, forward, old, patched)
    } catch (e: Exception) {
        null // fail-soft (I11): the whole-section read decides
    }

    private fun incrementalRead(state: DocState, section: String, forward: List<Op>, old: J, patched: J): Incremental? {
        val lists = codec.itemLists(section)
        if (lists.isEmpty()) return null
        val touched = LinkedHashMap<String, MutableSet<Int>>()
        for (op in forward) {
            val p = op.path
            if (p.isEmpty() || p[0] != section) continue
            if (p.size < 4 || p[1] !in lists) return null
            val i = p[2].toIntOrNull() ?: return null
            touched.getOrPut(p[1]) { LinkedHashSet() } += i
        }
        if (touched.isEmpty()) return null
        val oldObj = old as? J.Obj ?: return null
        val newObj = patched as? J.Obj ?: return null
        var chars = sizes[section] ?: return null
        var next = state
        val members = LinkedHashMap(oldObj.members)
        for ((list, indexes) in touched) {
            val oldList = oldObj.members[list] as? J.Arr ?: return null
            val newList = newObj.members[list] as? J.Arr ?: return null
            if (oldList.items.size != newList.items.size) return null
            val trees = LinkedHashMap<Int, J>()
            for (i in indexes) {
                if (i < 0 || i >= newList.items.size) return null
                trees[i] = newList.items[i]
            }
            next = codec.decodeItems(next, section, list, trees) ?: return null
            val items = ArrayList(oldList.items)
            for (i in indexes) {
                val fresh = codec.encodeItem(next, section, list, i) ?: return null
                chars += DocJson.chars(fresh) - DocJson.chars(oldList.items[i])
                items[i] = fresh
            }
            members[list] = J.Arr(items)
        }
        return Incremental(next, Kept(J.Obj(members), chars))
    }

    /** A slider drag: the same key, the same origin, only replaces, and the same fields. */
    private fun canMerge(a: HistoryEntry, b: HistoryEntry): Boolean {
        val key = b.coalesceKey ?: return false
        if (a.coalesceKey != key || a.origin != b.origin) return false
        if (a.forward.any { it.kind != OpKind.REPLACE } || b.forward.any { it.kind != OpKind.REPLACE }) return false
        return a.forward.map { it.path }.toSet() == b.forward.map { it.path }.toSet()
    }

    private fun describe(forward: List<Op>): String = when {
        forward.isEmpty() -> "change"
        forward.size == 1 -> Pointer.format(forward[0].path).removePrefix("/")
        else -> forward.map { it.path.take(2).joinToString("/") }.distinct().let { if (it.size == 1) it[0] else "${forward.size} changes" }
    }

    // ---------------------------------------------------------------------------------------------------------- history

    val canUndo: Boolean get() = synchronized(lock) { undoStack.isNotEmpty() }
    val canRedo: Boolean get() = synchronized(lock) { redoStack.isNotEmpty() }
    val undoDepth: Int get() = synchronized(lock) { undoStack.size }
    val redoDepth: Int get() = synchronized(lock) { redoStack.size }

    /** The label of the step [undo] would take back, or null. */
    val undoLabel: String? get() = synchronized(lock) { undoStack.lastOrNull()?.label }
    val redoLabel: String? get() = synchronized(lock) { redoStack.lastOrNull()?.label }

    /** The newest [limit] steps each way, as lines a view can show (L2.3). Cheap: a large value is named by its size, never written out. */
    fun historyView(limit: Int = 30): HistoryView = synchronized(lock) {
        fun items(stack: List<HistoryEntry>) = stack.asReversed().take(limit).map { HistoryItem(HistoryText.line(it.forward), it.origin) }
        HistoryView(items(undoStack), items(redoStack), undoStack.size, redoStack.size)
    }

    /**
     * Undoes or redoes until [depth] steps can be undone (a tap on a line of the history, L2.3). Each step is an ordinary change with its
     * own event. A step that is refused stops the walk and is returned; [ApplyResult.Unchanged] when there was nowhere to go.
     */
    fun stepTo(depth: Int): ApplyResult {
        var result: ApplyResult = ApplyResult.Unchanged(revision)
        while (undoDepth != depth) {
            val back = undoDepth > depth
            if (!back && redoDepth == 0) break
            val before = undoDepth
            val r = if (back) undo() else redo()
            if (r is ApplyResult.Refused) return r
            if (r is ApplyResult.Applied) result = r
            if (undoDepth == before) break
        }
        return result
    }

    /** Takes back the last step (skipping any that would change nothing). Refused when there is nothing to undo. */
    fun undo(): ApplyResult = step(fromUndo = true)

    /** Does the step that [undo] took back again. */
    fun redo(): ApplyResult = step(fromUndo = false)

    private fun step(fromUndo: Boolean): ApplyResult {
        val r = synchronized(lock) {
            guarded {
                val from = if (fromUndo) undoStack else redoStack
                val to = if (fromUndo) redoStack else undoStack
                var out: ApplyResult = ApplyResult.Refused(listOf(if (fromUndo) "there is nothing to undo" else "there is nothing to redo"))
                while (from.isNotEmpty()) {
                    val entry = from.removeAt(from.size - 1)
                    val ops = if (fromUndo) entry.inverse else entry.forward
                    val r = applyLocked(Change.Ops(ops), Origin.UNDO, null, entry.label, null, null, record = false, history = true)
                    if (r is ApplyResult.Refused) { from += entry; out = r; break }
                    to += entry
                    while (to.size > maxUndo) to.removeAt(0)
                    out = r
                    if (r is ApplyResult.Applied) break
                }
                out
            }
        }
        deliver()
        return r
    }

    /**
     * The last [maxEntries] undo steps as text, newest last, to keep with the project (J5), within about [maxChars] characters
     * (the oldest steps go first). The redo steps are not kept.
     */
    fun exportHistory(maxEntries: Int = 50, maxChars: Int = 2_000_000): String = synchronized(lock) {
        val chosen = ArrayList<J>()
        var total = 2
        for (e in undoStack.asReversed().take(maxEntries)) {
            val m = LinkedHashMap<String, J>()
            m["f"] = J.Arr(e.forward.map { it.toJ() })
            m["i"] = J.Arr(e.inverse.map { it.toJ() })
            m["o"] = J.Str(e.origin.name)
            e.coalesceKey?.let { m["k"] = J.Str(it) }
            e.label?.let { m["l"] = J.Str(it) }
            val j = J.Obj(m)
            total += DocJson.chars(j).toInt() + 1
            if (total > maxChars) break
            chosen += j
        }
        DocJson.compact(J.Arr(chosen.asReversed()))
    }

    /** Puts steps written by [exportHistory] back as the undo history (after [load]). False when the text is not such a history. */
    fun importHistory(text: String): Boolean {
        val arr = try { DocJson.parse(text) as? J.Arr } catch (e: JsonParseException) { null } ?: return false
        val entries = ArrayList<HistoryEntry>()
        for (item in arr.items) {
            val o = item as? J.Obj ?: return false
            val f = OpText.read(DocJson.compact(o["f"] ?: return false)) ?: return false
            val i = OpText.read(DocJson.compact(o["i"] ?: return false)) ?: return false
            val origin = Origin.values().firstOrNull { it.name == (o["o"] as? J.Str)?.value } ?: Origin.CONTROL
            entries += HistoryEntry(f, i, origin, (o["k"] as? J.Str)?.value, (o["l"] as? J.Str)?.value)
        }
        synchronized(lock) {
            undoStack.clear(); redoStack.clear()
            undoStack.addAll(entries.takeLast(maxUndo))
        }
        return true
    }
}
