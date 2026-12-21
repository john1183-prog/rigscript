package com.example.engine.doc

/**
 * The document's JSON tree (V3, L1.1). Pure Kotlin with no Android and no serialization types, so the same code runs in the app and in
 * the local JVM harness.
 *
 * A tree is IMMUTABLE once it is built: the maps and lists inside are never changed afterwards. An edit builds new containers along the
 * changed path and shares everything else, so a snapshot is cheap to keep, compare and diff (the patch engine and the undo stack rely on
 * this). Numbers keep the text they were written with (`raw`), so 1.0 stays 1.0 and a long integer is never rounded; two numbers are
 * equal when they are equal as numbers ([DocJson.equal]). Objects keep the order of their members.
 */
sealed class J {
    class Obj(val members: Map<String, J>) : J() {
        operator fun get(key: String): J? = members[key]
        val size: Int get() = members.size
    }

    class Arr(val items: List<J>) : J() {
        operator fun get(index: Int): J = items[index]
        val size: Int get() = items.size
    }

    class Str(val value: String) : J()

    class Num(val raw: String) : J()

    class Bool private constructor(val value: Boolean) : J() {
        companion object {
            val TRUE = Bool(true)
            val FALSE = Bool(false)
            fun of(value: Boolean): Bool = if (value) TRUE else FALSE
        }
    }

    object Null : J()

    /** A bounded preview (for messages and test failures); never builds the whole text of a big tree. */
    override fun toString(): String = DocJson.preview(this, 160)

    companion object {
        val EMPTY_OBJ = Obj(emptyMap())
        val EMPTY_ARR = Arr(emptyList())

        fun num(v: Int): Num = Num(v.toString())
        fun num(v: Long): Num = Num(v.toString())
        fun num(v: Float): Num {
            require(v.isFinite()) { "a JSON number must be finite" }
            return Num(v.toString())
        }

        fun num(v: Double): Num {
            require(v.isFinite()) { "a JSON number must be finite" }
            return Num(v.toString())
        }

        fun obj(vararg pairs: Pair<String, J>): Obj = Obj(LinkedHashMap<String, J>().also { m -> for ((k, v) in pairs) m[k] = v })
        fun arr(vararg items: J): Arr = Arr(items.toList())
    }
}

/** The text could not be read as JSON. [line] and [column] start at 1 and point at the place that stopped the reader (I15). */
class JsonParseException(val reason: String, val offset: Int, val line: Int, val column: Int) :
    Exception("$reason (line $line, column $column)")

object DocJson {
    /** Deepest nesting the reader accepts (a document is about 6 deep; this only stops runaway text). */
    const val MAX_DEPTH = 64

    // ---------------------------------------------------------------------------------------------------------- reading

    /** Reads [text] as one JSON value; throws [JsonParseException] with the line and column. A leading byte order mark is ignored. */
    fun parse(text: String): J = Parser(text).document()

    /** 1-based line and column of [offset] in [text] (a column counts characters). */
    fun lineColumn(text: String, offset: Int): Pair<Int, Int> {
        var line = 1
        var lineStart = 0
        val end = offset.coerceIn(0, text.length)
        for (i in 0 until end) if (text[i] == '\n') { line++; lineStart = i + 1 }
        return line to (end - lineStart + 1)
    }

    private class Parser(private val s: String) {
        var i = if (s.startsWith("\uFEFF")) 1 else 0

        fun fail(msg: String, at: Int = i): Nothing {
            val (line, col) = lineColumn(s, at)
            throw JsonParseException(msg, at, line, col)
        }

        fun document(): J {
            val v = value(0)
            ws()
            if (i != s.length) fail("unexpected text after the JSON value")
            return v
        }

        fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }

        fun value(depth: Int): J {
            if (depth > MAX_DEPTH) fail("nesting is deeper than $MAX_DEPTH")
            ws()
            if (i >= s.length) fail("unexpected end of text")
            val c = s[i]
            return when {
                c == '{' -> obj(depth)
                c == '[' -> arr(depth)
                c == '"' -> J.Str(str())
                c == 't' -> lit("true", J.Bool.TRUE)
                c == 'f' -> lit("false", J.Bool.FALSE)
                c == 'n' -> lit("null", J.Null)
                c == '-' || c.isDigit() -> num()
                else -> fail("unexpected '$c'")
            }
        }

        fun lit(word: String, v: J): J {
            if (!s.startsWith(word, i)) fail("unexpected text")
            i += word.length
            return v
        }

        fun num(): J {
            val start = i
            if (s[i] == '-') i++
            while (i < s.length && (s[i].isDigit() || s[i] == '.' || s[i] == 'e' || s[i] == 'E' || s[i] == '+' || s[i] == '-')) i++
            val raw = s.substring(start, i)
            if (raw.toDoubleOrNull() == null) fail("bad number '$raw'", start)
            return J.Num(raw)
        }

        fun str(): String {
            val open = i
            i++ // opening quote
            var sb: StringBuilder? = null
            var runStart = i
            while (true) {
                if (i >= s.length) fail("unterminated string", open)
                val c = s[i]
                if (c == '"') {
                    val out = if (sb == null) s.substring(runStart, i) else sb.append(s, runStart, i).toString()
                    i++
                    return out
                }
                if (c != '\\') { i++; continue }
                if (sb == null) sb = StringBuilder()
                sb.append(s, runStart, i)
                i++
                if (i >= s.length) fail("unterminated string", open)
                when (val e = s[i++]) {
                    '"' -> sb.append('"'); '\\' -> sb.append('\\'); '/' -> sb.append('/')
                    'b' -> sb.append('\b'); 'f' -> sb.append('\u000C'); 'n' -> sb.append('\n')
                    'r' -> sb.append('\r'); 't' -> sb.append('\t')
                    'u' -> {
                        if (i + 4 > s.length) fail("bad \\u escape", i - 2)
                        val code = s.substring(i, i + 4).toIntOrNull(16) ?: fail("bad \\u escape", i - 2)
                        sb.append(code.toChar()); i += 4
                    }
                    else -> fail("bad escape '\\$e'", i - 2)
                }
                runStart = i
            }
        }

        fun arr(depth: Int): J {
            i++
            val items = ArrayList<J>()
            ws()
            if (i < s.length && s[i] == ']') { i++; return J.Arr(items) }
            while (true) {
                items.add(value(depth + 1))
                ws()
                if (i >= s.length) fail("unterminated array")
                if (s[i] == ',') { i++; continue }
                if (s[i] == ']') { i++; return J.Arr(items) }
                fail("expected ',' or ']'")
            }
        }

        fun obj(depth: Int): J {
            i++
            val members = LinkedHashMap<String, J>()
            ws()
            if (i < s.length && s[i] == '}') { i++; return J.Obj(members) }
            while (true) {
                ws()
                if (i >= s.length || s[i] != '"') fail("expected a quoted name")
                val k = str()
                ws()
                if (i >= s.length || s[i] != ':') fail("expected ':'")
                i++
                members[k] = value(depth + 1)
                ws()
                if (i >= s.length) fail("unterminated object")
                if (s[i] == ',') { i++; continue }
                if (s[i] == '}') { i++; return J.Obj(members) }
                fail("expected ',' or '}'")
            }
        }
    }

    // ---------------------------------------------------------------------------------------------------------- writing

    /** The compact text of [v] (no blanks). */
    fun compact(v: J): String = StringBuilder().also { write(v, it, Int.MAX_VALUE) }.toString()

    /** At most about [limit] characters of the compact text, then an ellipsis. For messages only. */
    fun preview(v: J, limit: Int): String {
        val sb = StringBuilder()
        return if (write(v, sb, limit)) sb.toString() else sb.append("...").toString()
    }

    /** Appends the compact text; false when [limit] was passed (the text is then cut short). */
    private fun write(v: J, sb: StringBuilder, limit: Int): Boolean {
        if (sb.length > limit) return false
        when (v) {
            is J.Obj -> {
                sb.append('{')
                var first = true
                for ((k, x) in v.members) {
                    if (!first) sb.append(',')
                    first = false
                    quote(k, sb); sb.append(':')
                    if (!write(x, sb, limit)) return false
                }
                sb.append('}')
            }
            is J.Arr -> {
                sb.append('[')
                var n = 0
                for (x in v.items) {
                    if (n++ > 0) sb.append(',')
                    if (!write(x, sb, limit)) return false
                }
                sb.append(']')
            }
            is J.Str -> quote(v.value, sb)
            is J.Num -> sb.append(v.raw)
            is J.Bool -> sb.append(if (v.value) "true" else "false")
            J.Null -> sb.append("null")
        }
        return true
    }

    private fun quote(s: String, sb: StringBuilder) {
        sb.append('"')
        for (c in s) when {
            c == '"' -> sb.append("\\\"")
            c == '\\' -> sb.append("\\\\")
            c == '\n' -> sb.append("\\n")
            c == '\r' -> sb.append("\\r")
            c == '\t' -> sb.append("\\t")
            c < ' ' -> sb.append("\\u").append(c.code.toString(16).padStart(4, '0'))
            else -> sb.append(c)
        }
        sb.append('"')
    }

    /**
     * The readable text of [v]: [indent] blanks per level, one member or item per line, except that a container holding only
     * scalars stays on one line when it is short (at most [inlineMax] characters from its indent). The same tree always gives the same text.
     */
    fun pretty(v: J, indent: Int = 2, inlineMax: Int = 80): String =
        StringBuilder().also { prettyWrite(v, it, 0, indent, inlineMax) }.toString()

    private fun scalar(v: J): Boolean = v !is J.Obj && v !is J.Arr

    /** Length of the one-line form of a container of scalars (`{"a": 1, "b": 2}`), or -1 when it is not all scalars or longer than [max]. */
    private fun inlineLength(v: J, max: Int): Long {
        var n = 2L
        when (v) {
            is J.Obj -> {
                var first = true
                for ((k, x) in v.members) {
                    if (!scalar(x)) return -1
                    n += quotedLength(k) + 2 + chars(x) + (if (first) 0 else 2)
                    first = false
                    if (n > max) return -1
                }
            }
            is J.Arr -> {
                var first = true
                for (x in v.items) {
                    if (!scalar(x)) return -1
                    n += chars(x) + (if (first) 0 else 2)
                    first = false
                    if (n > max) return -1
                }
            }
            else -> return -1
        }
        return n
    }

    /**
     * The same text as [pretty], and the places of its parts: [root] gets the span of [v], and every multi-line container at a depth
     * below [maxDepth] gets the spans of its members (an inline container is one span). The text editor's index is built this way (C5).
     */
    fun prettyIndexed(v: J, root: TextNode, maxDepth: Int, indent: Int = 2, inlineMax: Int = 80): String =
        StringBuilder().also { prettyWrite(v, it, 0, indent, inlineMax, root, maxDepth) }.toString()

    /** The text of [v] as it is written at nesting [level] (what a member of a document at that depth looks like), recording spans in [node]. */
    fun prettyAt(v: J, level: Int, node: TextNode?, maxDepth: Int, indent: Int = 2, inlineMax: Int = 80): String =
        StringBuilder().also { prettyWrite(v, it, level, indent, inlineMax, node, maxDepth) }.toString()

    private fun prettyWrite(v: J, sb: StringBuilder, level: Int, indent: Int, inlineMax: Int, node: TextNode? = null, maxDepth: Int = 0) {
        val startPos = sb.length
        prettyBody(v, sb, level, indent, inlineMax, node, maxDepth)
        if (node != null) {
            node.start = startPos
            node.end = sb.length
            node.container = v is J.Obj || v is J.Arr
            node.array = v is J.Arr
        }
    }

    private fun prettyBody(v: J, sb: StringBuilder, level: Int, indent: Int, inlineMax: Int, node: TextNode?, maxDepth: Int) {
        when (v) {
            is J.Obj -> when {
                v.members.isEmpty() -> sb.append("{}")
                inlineLength(v, inlineMax - level * indent) >= 0 -> {
                    node?.inline = true
                    sb.append('{')
                    var first = true
                    for ((k, x) in v.members) {
                        if (!first) sb.append(", ")
                        first = false
                        quote(k, sb); sb.append(": ")
                        write(x, sb, Int.MAX_VALUE)
                    }
                    sb.append('}')
                }
                else -> {
                    sb.append("{\n")
                    var first = true
                    for ((k, x) in v.members) {
                        if (!first) sb.append(",\n")
                        first = false
                        pad(sb, (level + 1) * indent)
                        quote(k, sb); sb.append(": ")
                        val kid = node?.takeIf { it.depth < maxDepth }?.addKid(k)
                        prettyWrite(x, sb, level + 1, indent, inlineMax, kid, maxDepth)
                    }
                    sb.append('\n'); pad(sb, level * indent); sb.append('}')
                }
            }
            is J.Arr -> when {
                v.items.isEmpty() -> sb.append("[]")
                inlineLength(v, inlineMax - level * indent) >= 0 -> {
                    node?.inline = true
                    sb.append('[')
                    var first = true
                    for (x in v.items) {
                        if (!first) sb.append(", ")
                        first = false
                        write(x, sb, Int.MAX_VALUE)
                    }
                    sb.append(']')
                }
                else -> {
                    sb.append("[\n")
                    var first = true
                    for (x in v.items) {
                        if (!first) sb.append(",\n")
                        first = false
                        pad(sb, (level + 1) * indent)
                        val kid = node?.takeIf { it.depth < maxDepth }?.addKid(null)
                        prettyWrite(x, sb, level + 1, indent, inlineMax, kid, maxDepth)
                    }
                    sb.append('\n'); pad(sb, level * indent); sb.append(']')
                }
            }
            else -> write(v, sb, Int.MAX_VALUE)
        }
    }

    private fun pad(sb: StringBuilder, n: Int) { for (k in 0 until n) sb.append(' ') }

    // ---------------------------------------------------------------------------------------------------------- measuring

    /** The number of characters [compact] writes for [s] as a quoted string (escapes counted). */
    fun quotedLength(s: String): Int {
        var n = 2
        for (c in s) n += when {
            c == '"' || c == '\\' || c == '\n' || c == '\r' || c == '\t' -> 2
            c < ' ' -> 6
            else -> 1
        }
        return n
    }

    /** The exact length of `compact(v)`, without building the text. The patch engine keeps the document size with this (the size cap). */
    fun chars(v: J): Long = when (v) {
        is J.Obj -> {
            var n = 2L + maxOf(0, v.members.size - 1)
            for ((k, x) in v.members) n += quotedLength(k) + 1 + chars(x)
            n
        }
        is J.Arr -> {
            var n = 2L + maxOf(0, v.items.size - 1)
            for (x in v.items) n += chars(x)
            n
        }
        is J.Str -> quotedLength(v.value).toLong()
        is J.Num -> v.raw.length.toLong()
        is J.Bool -> if (v.value) 4L else 5L
        J.Null -> 4L
    }

    // ---------------------------------------------------------------------------------------------------------- equality

    /**
     * Value equality for JSON: objects ignore member order, numbers compare as numbers (1 equals 1.0), everything else by value.
     * A shared subtree (the same instance) is equal at once, which is what keeps a diff of two nearly identical snapshots cheap.
     */
    fun equal(a: J?, b: J?): Boolean {
        if (a === b) return true
        if (a == null || b == null) return false
        return when (a) {
            is J.Obj -> {
                if (b !is J.Obj || a.members.size != b.members.size) return false
                for ((k, x) in a.members) {
                    val y = b.members[k] ?: return false
                    if (!equal(x, y)) return false
                }
                true
            }
            is J.Arr -> {
                if (b !is J.Arr || a.items.size != b.items.size) return false
                for (n in a.items.indices) if (!equal(a.items[n], b.items[n])) return false
                true
            }
            is J.Str -> b is J.Str && a.value == b.value
            is J.Num -> b is J.Num && numEqual(a.raw, b.raw)
            is J.Bool -> b is J.Bool && a.value == b.value
            J.Null -> b === J.Null
        }
    }

    private fun numEqual(a: String, b: String): Boolean {
        if (a == b) return true
        val x = a.toBigDecimalOrNull() ?: return false
        val y = b.toBigDecimalOrNull() ?: return false
        return x.compareTo(y) == 0
    }
}

/**
 * The place of one value in the text the editor shows: [start] to [end] (the value only, never the comma after it or the blanks before
 * it). A multi-line container keeps the places of its members down to the depth the index is built for; an inline container, a scalar
 * and a member at that depth are leaves. Built by [DocJson.prettyIndexed] and [DocJson.prettyAt], kept up to date by [DocTextView].
 */
class TextNode(val depth: Int) {
    var start = 0
    var end = 0
    var inline = false
    var container = false
    var array = false
    var keys: ArrayList<String>? = null
    var kids: ArrayList<TextNode>? = null

    val length: Int get() = end - start

    internal fun addKid(key: String?): TextNode {
        val kid = TextNode(depth + 1)
        if (key != null) (keys ?: ArrayList<String>().also { keys = it }).add(key)
        (kids ?: ArrayList<TextNode>().also { kids = it }).add(kid)
        return kid
    }

    /** The member [key] of an object, or null. */
    fun kid(key: String): TextNode? {
        val k = keys ?: return null
        val i = k.indexOf(key)
        return if (i < 0) null else kids?.get(i)
    }

    /** Item [index] of an array, or null. */
    fun kid(index: Int): TextNode? = if (keys == null) kids?.getOrNull(index) else null

    /** Moves this span and every span below it by [by] characters. */
    fun shiftAll(by: Int) {
        start += by; end += by
        kids?.forEach { it.shiftAll(by) }
    }
}
