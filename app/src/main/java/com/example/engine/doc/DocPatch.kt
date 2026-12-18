package com.example.engine.doc

/**
 * Patch model and patch text (V3, L1.2): RFC 6902 operations (`add`, `remove`, `replace`, `move`, `copy`, `test`) and RFC 7386 merge
 * objects, as one pure Kotlin layer shared by the AI patch path, the JSON editor and the history. The engine that applies them is
 * [PatchEngine]; [DocDiff] makes the operations that turn one tree into another.
 */
enum class OpKind(val wire: String) {
    ADD("add"), REMOVE("remove"), REPLACE("replace"), MOVE("move"), COPY("copy"), TEST("test");

    companion object {
        fun of(wire: String): OpKind? = values().firstOrNull { it.wire == wire }
    }
}

/**
 * One operation. [path] is the decoded JSON pointer (segments; empty means the document itself); [pathText] is the path as it was
 * written, for messages. [value] is set for add, replace and test; [from] for move and copy.
 */
class Op(
    val kind: OpKind,
    val path: List<String>,
    val value: J? = null,
    val from: List<String>? = null,
    val pathText: String = Pointer.format(path)
) {
    /** The operation as JSON: `{"op":"replace","path":"/a/b","value":1}`. */
    fun toJ(): J.Obj {
        val m = LinkedHashMap<String, J>()
        m["op"] = J.Str(kind.wire)
        m["path"] = J.Str(Pointer.format(path))
        if (from != null) m["from"] = J.Str(Pointer.format(from))
        if (value != null) m["value"] = value
        return J.Obj(m)
    }

    override fun toString(): String = DocJson.preview(toJ(), 200)

    companion object {
        fun add(path: List<String>, value: J) = Op(OpKind.ADD, path, value)
        fun remove(path: List<String>) = Op(OpKind.REMOVE, path)
        fun replace(path: List<String>, value: J) = Op(OpKind.REPLACE, path, value)
        fun move(from: List<String>, path: List<String>) = Op(OpKind.MOVE, path, from = from)
        fun copy(from: List<String>, path: List<String>) = Op(OpKind.COPY, path, from = from)
        fun test(path: List<String>, value: J) = Op(OpKind.TEST, path, value)

        /** A control's change: set the value at [pointer] (an RFC 6901 pointer text such as "/appearance/boneColor"). */
        fun set(pointer: String, value: J): Op = replace(Pointer.parse(pointer) ?: error("bad pointer $pointer"), value)
    }
}

/** What a caller hands to the store: operations, or a merge object. */
sealed class Change {
    class Ops(val ops: List<Op>) : Change()

    /** An RFC 7386 merge object: members are merged in, a null removes. Its top level must be an object. */
    class Merge(val patch: J.Obj) : Change()
}

/** RFC 6901 JSON pointers as lists of segments. */
object Pointer {
    /**
     * Segments of [text], or null when it is not a usable pointer: it must be empty (the whole document) or start with a slash and name
     * a field. A lone slash (a member with an empty name) is refused, as it always has been. `~1` stands for a slash and `~0` for `~`.
     */
    fun parse(text: String): List<String>? {
        if (text.isEmpty()) return emptyList()
        if (!text.startsWith("/") || text.length == 1) return null
        return text.substring(1).split("/").map { it.replace("~1", "/").replace("~0", "~") }
    }

    /** The pointer text of [segs] (empty for the document itself), escaped. */
    fun format(segs: List<String>): String =
        if (segs.isEmpty()) "" else segs.joinToString("") { "/" + it.replace("~", "~0").replace("/", "~1") }
}

/**
 * Sanity limits (V3, L1.2). They stop runaway input, not creativity: a patch of this size is already far beyond what an author writes.
 * Each refusal names its cap.
 */
class PatchCaps(
    val maxOps: Int = DEFAULT_MAX_OPS,
    val maxPatchChars: Int = DEFAULT_MAX_PATCH_CHARS,
    val maxDocChars: Long = DEFAULT_MAX_DOC_CHARS
) {
    companion object {
        const val DEFAULT_MAX_OPS = 20_000
        const val DEFAULT_MAX_PATCH_CHARS = 4 * 1024 * 1024
        const val DEFAULT_MAX_DOC_CHARS = 32L * 1024 * 1024
        val DEFAULT = PatchCaps()
    }
}

/** The result of reading patch text: a [change], or the [errors] that say why there is none. */
class PatchParse(val change: Change?, val errors: List<String>)

object PatchText {
    val EXAMPLE = "{\"op\":\"replace\",\"path\":\"/appearance/boneColor\",\"value\":4278190335}"

    /**
     * Reads patch text: a JSON array of operations, an object with an `ops` or `patch` array, one operation, or a merge object
     * (every key one of [mergeKeys]). Markdown code fences around it are ignored. [example] is shown when the shape is not recognised.
     */
    fun parse(
        text: String,
        caps: PatchCaps = PatchCaps.DEFAULT,
        mergeKeys: Set<String> = Sections.ALL + Sections.SCRIPT_KEYS,
        example: String = EXAMPLE
    ): PatchParse {
        var t = text.trim()
        if (t.startsWith("```")) {
            t = t.removePrefix("```").trimStart()
            if (t.startsWith("json", ignoreCase = true)) t = t.substring(4)
            t = t.trim().removeSuffix("```").trim()
        }
        if (t.isEmpty()) return fail("the patch is empty")
        if (t.length > caps.maxPatchChars) {
            return fail("the patch is longer than ${caps.maxPatchChars} characters (the limit MAX_PATCH_CHARS)")
        }
        val root = try { DocJson.parse(t) } catch (e: JsonParseException) { return fail("the patch is not valid JSON: ${e.message}") }
        val list: List<J> = when {
            root is J.Arr -> root.items
            root is J.Obj && root["ops"] is J.Arr -> (root["ops"] as J.Arr).items
            root is J.Obj && root["patch"] is J.Arr -> (root["patch"] as J.Arr).items
            root is J.Obj && root.members.containsKey("op") -> listOf(root)
            root is J.Obj && root.members.isNotEmpty() && root.members.keys.all { it in mergeKeys } ->
                return PatchParse(Change.Merge(root), emptyList())
            else -> return fail("the patch must be a JSON array of ops like $example, or a merge object whose keys are " +
                mergeKeys.filter { it in Sections.ORDER }.ifEmpty { mergeKeys.toList() }.joinToString())
        }
        if (list.isEmpty()) return fail("the patch has no ops")
        if (list.size > caps.maxOps) return fail("the patch has ${list.size} ops, at most ${caps.maxOps} are accepted (the limit MAX_OPS)")
        val ops = ArrayList<Op>(list.size)
        val errors = ArrayList<String>()
        list.forEachIndexed { n, item ->
            val label = "op ${n + 1}"
            val o = item as? J.Obj
            val name = (o?.get("op") as? J.Str)?.value
            val pathText = (o?.get("path") as? J.Str)?.value
            val kind = name?.let { OpKind.of(it) }
            when {
                o == null -> errors += "$label is not an object"
                name == null -> errors += "$label has no \"op\""
                kind == null -> errors += "$label: op \"$name\" is not supported (use add, replace, remove, move, copy or test)"
                pathText == null -> errors += "$label has no \"path\""
                else -> {
                    val path = Pointer.parse(pathText)
                    when {
                        path == null -> errors += "$label ($name $pathText): the path must start with / and name a field, like /events/3/pose"
                        (kind == OpKind.ADD || kind == OpKind.REPLACE || kind == OpKind.TEST) && !o.members.containsKey("value") ->
                            errors += "$label ($name $pathText) has no \"value\""
                        (kind == OpKind.MOVE || kind == OpKind.COPY) && o["from"] !is J.Str ->
                            errors += "$label ($name $pathText) has no \"from\""
                        else -> {
                            val from = if (kind == OpKind.MOVE || kind == OpKind.COPY) Pointer.parse((o["from"] as J.Str).value) else null
                            if ((kind == OpKind.MOVE || kind == OpKind.COPY) && from == null) {
                                errors += "$label ($name $pathText): \"from\" must start with / and name a field"
                            } else {
                                ops += Op(kind, path, o["value"], from, pathText)
                            }
                        }
                    }
                }
            }
        }
        return if (errors.isNotEmpty()) PatchParse(null, errors) else PatchParse(Change.Ops(ops), emptyList())
    }

    private fun fail(message: String) = PatchParse(null, listOf(message))
}

/** Operations as JSON text, for the history that is kept on disk. */
object OpText {
    fun write(ops: List<Op>): String = DocJson.compact(J.Arr(ops.map { it.toJ() }))

    /** The operations written by [write], or null when the text is not such a list. */
    fun read(text: String): List<Op>? {
        val parsed = PatchText.parse(text, PatchCaps(Int.MAX_VALUE, Int.MAX_VALUE, Long.MAX_VALUE))
        return (parsed.change as? Change.Ops)?.ops
    }
}
