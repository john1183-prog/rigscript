package com.example.engine.doc

/**
 * The line that names one history step (V3, L2.3): the field and its new value for a single operation, the places touched for a larger
 * one. A container is named by its size and never written out, so a step that replaced a whole script costs nothing to list.
 */
object HistoryText {
    private const val MAX_VALUE = 24
    private const val MAX_PLACES = 3

    fun line(forward: List<Op>): String {
        if (forward.isEmpty()) return "change"
        val op = forward.singleOrNull() ?: return many(forward)
        val where = name(op.path)
        return when (op.kind) {
            OpKind.ADD -> "added $where${tail(op.value)}"
            OpKind.REMOVE -> "removed $where"
            OpKind.MOVE -> "moved ${name(op.from.orEmpty())} to $where"
            OpKind.COPY -> "copied ${name(op.from.orEmpty())} to $where"
            else -> "$where${tail(op.value)}"
        }
    }

    private fun name(path: List<String>): String = path.joinToString("/")

    private fun tail(value: J?): String = if (value == null) "" else " = " + short(value)

    private fun short(v: J): String = when (v) {
        is J.Obj -> "{...}"
        is J.Arr -> "[${v.items.size} items]"
        is J.Str -> "\"" + cut(v.value) + "\""
        else -> cut(DocJson.compact(v))
    }

    private fun cut(s: String): String {
        val flat = s.take(MAX_VALUE + 1).replace('\n', ' ')
        return if (s.length > MAX_VALUE) flat.take(MAX_VALUE) + "..." else flat
    }

    private fun many(forward: List<Op>): String {
        val places = LinkedHashSet<String>()
        for (op in forward) places += name(op.path.take(2))
        val shown = places.take(MAX_PLACES).joinToString(", ")
        val more = places.size - MAX_PLACES
        return "${forward.size} changes: $shown" + if (more > 0) " and $more more" else ""
    }
}
