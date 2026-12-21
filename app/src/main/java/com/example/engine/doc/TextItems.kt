package com.example.engine.doc

/**
 * The text half of the incremental read (V3, C2, L2.1): a script section arriving as TEXT is compared with the script the app
 * already holds, and only the items that differ are read. An item counts as unchanged when it is written exactly like the current
 * item, either with every field (the canonical tree) or in the lean form the editor shows. "Exactly" is stricter than
 * [DocJson.equal]: a number must be written with the same characters, so `12.0` for a whole number still reaches the decoder and
 * gets the answer the whole read gives.
 *
 * [read] answers null whenever it cannot be sure (an item added or removed, anything outside the two lists changed, a marker
 * reference, an unusable marker table, a decode error, most of the script rewritten): the caller then reads the whole section,
 * which also gives every error message.
 */
object TextItems {

    /** [state] with the changed items swapped in, and which ones they are (list name to indexes; empty when the text says nothing new). */
    class Read(val state: DocState, val changed: Map<String, Set<Int>>)

    /** Below this many changed items the item read is always used; above it only while they are under a quarter of the items. */
    private const val MANY = 256

    fun read(state: DocState, node: J, canonical: J, codec: DocCodec): Read? = try {
        readOrThrow(state, node, canonical, codec)
    } catch (e: Exception) {
        null // fail-soft (I11): the whole-section read decides
    }

    private fun readOrThrow(state: DocState, node: J, canonical: J, codec: DocCodec): Read? {
        val lists = codec.itemLists(Sections.SCRIPT)
        if (lists.isEmpty()) return null
        val text = node as? J.Obj ?: return null
        val full = canonical as? J.Obj ?: return null
        // an empty or foreign object means "replace with defaults" or is an error: not a question about items
        if (text.members.isEmpty() || text.members.keys.any { it !in full.members }) return null
        // a whole read would clean an unusable marker table, which is a change the items cannot show
        if (!ScriptItems.markersClean(state.project.script.markers)) return null
        val lean by lazy { codec.encode(state, Sections.SCRIPT, lean = true) as J.Obj }

        for ((key, value) in full.members) {
            if (key in lists) continue
            val given = text.members[key]
            if (given == null) {
                if (key in lean.members) return null // left out of the text, but not the default now
            } else if (!same(given, value) && !same(given, lean.members[key])) return null
        }

        val changed = LinkedHashMap<String, LinkedHashMap<Int, J>>()
        var count = 0
        var total = 0
        for (list in lists) {
            val current = (full.members[list] as? J.Arr)?.items ?: return null
            val given = when (val g = text.members[list]) {
                null -> emptyList()
                is J.Arr -> g.items
                else -> return null
            }
            if (given.size != current.size) return null
            total += current.size
            val leanItems by lazy { (lean.members[list] as? J.Arr)?.items }
            for (i in given.indices) {
                if (same(given[i], current[i]) || same(given[i], leanItems?.getOrNull(i))) continue
                changed.getOrPut(list) { LinkedHashMap() }[i] = given[i]
                count++
            }
        }
        if (count > MANY && count * 4 > total) return null

        var next = state
        for ((list, trees) in changed) next = codec.decodeItems(next, Sections.SCRIPT, list, trees) ?: return null
        return Read(next, changed.mapValues { it.value.keys })
    }

    /** Equal values written the same way: like [DocJson.equal], but numbers must have the same characters. */
    private fun same(a: J, b: J?): Boolean {
        if (a === b) return true
        return when (a) {
            is J.Obj -> b is J.Obj && a.members.size == b.members.size && a.members.all { (k, v) -> same(v, b.members[k]) }
            is J.Arr -> b is J.Arr && a.items.size == b.items.size && a.items.indices.all { same(a.items[it], b.items[it]) }
            is J.Str -> b is J.Str && a.value == b.value
            is J.Num -> b is J.Num && a.raw == b.raw
            is J.Bool -> b is J.Bool && a.value == b.value
            J.Null -> b === J.Null
        }
    }
}
