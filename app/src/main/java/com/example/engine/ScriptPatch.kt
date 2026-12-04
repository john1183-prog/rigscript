package com.example.engine

import com.example.data.AnimScript
import java.io.File

/**
 * WP4.6: applies a patch written by the AI after it reviewed a render (an RFC 6902 subset: `add`, `replace`, `remove`) to the
 * script text. Pure Kotlin with its own small JSON model, so the same code runs in the app and in the local harness, and so the
 * script's `"@name"` times are still plain strings when the patch touches them (the decode afterwards resolves them).
 *
 * Paths are JSON pointers into the document: `/events/N/field`, `/overlayLayers/N/field`, `/blinkEvents/N`, `/markers/name`
 * (and `/cameraReact/N/field`). Ops apply in order, so an index refers to the list as the earlier ops left it; `/events/-` appends.
 * Two leniencies for an author that cannot see which defaults the text omits: `replace` of a member that is not there sets it,
 * and `add` to a missing top-level list creates it. A whole list or the whole document cannot be replaced (address the items).
 *
 * The result is checked on a COPY: every op must apply, the patched text must decode, and it must not add a validator warning
 * the script did not already have; otherwise nothing is applied and [Outcome.Refused] lists why. [PatchUndo] keeps one step back.
 */
object ScriptPatch {
    const val MAX_PATCH_CHARS = 60_000
    const val MAX_OPS = 200
    val ROOTS: List<String> = listOf("events", "overlayLayers", "blinkEvents", "markers", "cameraReact")
    private val OPS = listOf("add", "replace", "remove")

    // ------------------------------------------------------------------------------------------ a small JSON model

    sealed class J {
        class Obj(val members: LinkedHashMap<String, J> = LinkedHashMap()) : J()
        class Arr(val items: MutableList<J> = ArrayList()) : J()
        class Str(val value: String) : J()
        class Num(val raw: String) : J()
        class Bool(val value: Boolean) : J()
        object Null : J()
    }

    class ParseError(message: String) : Exception(message)

    private class Parser(private val s: String) {
        var i = 0
        fun fail(msg: String): Nothing = throw ParseError("$msg (character $i)")
        fun document(): J {
            val v = value(0)
            ws()
            if (i != s.length) fail("unexpected text after the JSON value")
            return v
        }
        fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }
        fun value(depth: Int): J {
            if (depth > 64) fail("nesting too deep")
            ws()
            if (i >= s.length) fail("unexpected end of text")
            val c = s[i]
            return when {
                c == '{' -> obj(depth)
                c == '[' -> arr(depth)
                c == '"' -> J.Str(str())
                c == 't' -> lit("true", J.Bool(true))
                c == 'f' -> lit("false", J.Bool(false))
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
            if (raw.toDoubleOrNull() == null) fail("bad number '$raw'")
            return J.Num(raw)
        }
        fun str(): String {
            i++ // opening quote
            val sb = StringBuilder()
            while (true) {
                if (i >= s.length) fail("unterminated string")
                val c = s[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (i >= s.length) fail("unterminated string")
                        when (val e = s[i++]) {
                            '"' -> sb.append('"'); '\\' -> sb.append('\\'); '/' -> sb.append('/')
                            'b' -> sb.append('\b'); 'f' -> sb.append('\u000C'); 'n' -> sb.append('\n')
                            'r' -> sb.append('\r'); 't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) fail("bad \\u escape")
                                val code = s.substring(i, i + 4).toIntOrNull(16) ?: fail("bad \\u escape")
                                sb.append(code.toChar()); i += 4
                            }
                            else -> fail("bad escape '\\$e'")
                        }
                    }
                    else -> sb.append(c)
                }
            }
        }
        fun arr(depth: Int): J {
            i++
            val a = J.Arr()
            ws()
            if (i < s.length && s[i] == ']') { i++; return a }
            while (true) {
                a.items.add(value(depth + 1))
                ws()
                if (i >= s.length) fail("unterminated array")
                if (s[i] == ',') { i++; continue }
                if (s[i] == ']') { i++; return a }
                fail("expected ',' or ']'")
            }
        }
        fun obj(depth: Int): J {
            i++
            val o = J.Obj()
            ws()
            if (i < s.length && s[i] == '}') { i++; return o }
            while (true) {
                ws()
                if (i >= s.length || s[i] != '"') fail("expected a quoted name")
                val k = str()
                ws()
                if (i >= s.length || s[i] != ':') fail("expected ':'")
                i++
                o.members[k] = value(depth + 1)
                ws()
                if (i >= s.length) fail("unterminated object")
                if (s[i] == ',') { i++; continue }
                if (s[i] == '}') { i++; return o }
                fail("expected ',' or '}'")
            }
        }
    }

    fun parseJson(text: String): J = Parser(text).document()

    fun writeJson(v: J): String = StringBuilder().also { write(v, it) }.toString()

    private fun write(v: J, sb: StringBuilder) {
        when (v) {
            is J.Obj -> {
                sb.append('{')
                var first = true
                for ((k, x) in v.members) { if (!first) sb.append(','); first = false; quote(k, sb); sb.append(':'); write(x, sb) }
                sb.append('}')
            }
            is J.Arr -> {
                sb.append('[')
                v.items.forEachIndexed { n, x -> if (n > 0) sb.append(','); write(x, sb) }
                sb.append(']')
            }
            is J.Str -> quote(v.value, sb)
            is J.Num -> sb.append(v.raw)
            is J.Bool -> sb.append(v.value)
            J.Null -> sb.append("null")
        }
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

    private fun copy(v: J): J = when (v) {
        is J.Obj -> J.Obj(LinkedHashMap<String, J>().also { m -> for ((k, x) in v.members) m[k] = copy(x) })
        is J.Arr -> J.Arr(v.items.mapTo(ArrayList()) { copy(it) })
        else -> v
    }

    // ------------------------------------------------------------------------------------------ the patch

    class Op(val op: String, val path: String, val value: J?)
    class Parsed(val ops: List<Op>, val errors: List<String>)

    /** Reads the patch text: a JSON array of ops, or an object with an "ops" / "patch" array, or one op; markdown fences are ignored. */
    fun parsePatch(text: String): Parsed {
        var t = text.trim()
        if (t.startsWith("```")) {
            t = t.removePrefix("```").trimStart()
            if (t.startsWith("json", ignoreCase = true)) t = t.substring(4)
            t = t.trim().removeSuffix("```").trim()
        }
        if (t.isEmpty()) return Parsed(emptyList(), listOf("the patch is empty"))
        if (t.length > MAX_PATCH_CHARS) return Parsed(emptyList(), listOf("the patch is longer than $MAX_PATCH_CHARS characters"))
        val root = try { parseJson(t) } catch (e: ParseError) { return Parsed(emptyList(), listOf("the patch is not valid JSON: ${e.message}")) }
        val list: List<J> = when {
            root is J.Arr -> root.items
            root is J.Obj && root.members["ops"] is J.Arr -> (root.members["ops"] as J.Arr).items
            root is J.Obj && root.members["patch"] is J.Arr -> (root.members["patch"] as J.Arr).items
            root is J.Obj && root.members.containsKey("op") -> listOf(root)
            else -> return Parsed(emptyList(), listOf("the patch must be a JSON array of ops like {\"op\":\"replace\",\"path\":\"/events/3/pose\",\"value\":\"explain\"}"))
        }
        if (list.isEmpty()) return Parsed(emptyList(), listOf("the patch has no ops"))
        if (list.size > MAX_OPS) return Parsed(emptyList(), listOf("the patch has ${list.size} ops, at most $MAX_OPS are accepted"))
        val ops = ArrayList<Op>()
        val errors = ArrayList<String>()
        list.forEachIndexed { n, item ->
            val label = "op ${n + 1}"
            val o = item as? J.Obj
            val name = (o?.members?.get("op") as? J.Str)?.value
            val path = (o?.members?.get("path") as? J.Str)?.value
            when {
                o == null -> errors += "$label is not an object"
                name == null -> errors += "$label has no \"op\""
                name !in OPS -> errors += "$label: op \"$name\" is not supported (use add, replace or remove)"
                path == null -> errors += "$label has no \"path\""
                name != "remove" && !o.members.containsKey("value") -> errors += "$label ($name $path) has no \"value\""
                else -> ops += Op(name, path, o.members["value"])
            }
        }
        return Parsed(ops, errors)
    }

    class ApplyResult(val tree: J?, val errors: List<String>)

    private fun pointer(path: String): List<String>? =
        if (!path.startsWith("/") || path.length == 1) null else path.substring(1).split("/").map { it.replace("~1", "/").replace("~0", "~") }

    private fun index(seg: String, size: Int, allowEnd: Boolean, what: String): Pair<Int?, String?> {
        if (seg.isEmpty() || !seg.all { it.isDigit() }) return null to "\"$seg\" is not an index into $what"
        val n = seg.toIntOrNull() ?: return null to "index $seg is out of range ($what has $size items)"
        val max = if (allowEnd) size else size - 1
        return if (n in 0..max) n to null else null to "index $n is out of range ($what has $size item${if (size == 1) "" else "s"})"
    }

    /** Applies [ops] to a COPY of [doc]; the first failing op stops it and is the one error returned. */
    fun applyOps(doc: J, ops: List<Op>): ApplyResult {
        val root = copy(doc) as? J.Obj ?: return ApplyResult(null, listOf("the script text is not a JSON object"))
        ops.forEachIndexed { n, op ->
            val err = applyOne(root, op)
            if (err != null) return ApplyResult(null, listOf("op ${n + 1} (${op.op} ${op.path}): $err"))
        }
        return ApplyResult(root, emptyList())
    }

    private fun applyOne(root: J.Obj, op: Op): String? {
        val seg = pointer(op.path) ?: return "the path must start with / and name a field, like /events/3/pose"
        val top = seg[0]
        if (top !in ROOTS) return "the first part of the path must be one of ${ROOTS.joinToString()}"
        if (seg.size < 2) return "address an item or a field of $top, not the whole list"
        if (top == "markers" && seg.size > 2) return "a marker is one number: /markers/<name>"
        if (top == "blinkEvents" && seg.size > 2) return "a blink is one number: /blinkEvents/N"
        var container: J? = root.members[top]
        if (container == null) {
            if (op.op != "add") return "$top is not in the script"
            container = if (top == "markers") J.Obj() else J.Arr()
            root.members[top] = container
        }
        var what = top
        for (k in 1 until seg.size - 1) {
            val s = seg[k]
            container = when (container) {
                is J.Obj -> container.members[s] ?: return "there is nothing at $what/$s"
                is J.Arr -> {
                    val (n, e) = index(s, container.items.size, false, what)
                    if (e != null) return e
                    container.items[n!!]
                }
                else -> return "$what is not an object or a list"
            }
            what = "$what/$s"
        }
        val last = seg.last()
        val value = op.value
        if (seg.size == 2) typeGuard(top, value, op.op)?.let { return it }
        when (container) {
            is J.Arr -> when (op.op) {
                "add" -> {
                    if (last == "-") container.items.add(value!!)
                    else {
                        val (n, e) = index(last, container.items.size, true, what)
                        if (e != null) return e
                        container.items.add(n!!, value!!)
                    }
                }
                "replace" -> {
                    val (n, e) = index(last, container.items.size, false, what)
                    if (e != null) return e
                    container.items[n!!] = value!!
                }
                else -> {
                    val (n, e) = index(last, container.items.size, false, what)
                    if (e != null) return e
                    container.items.removeAt(n!!)
                }
            }
            is J.Obj -> when (op.op) {
                "remove" -> if (container.members.remove(last) == null) return "there is nothing to remove at $what/$last"
                else -> container.members[last] = value!!
            }
            else -> return "$what is not an object or a list"
        }
        return null
    }

    /** The shape of a whole item: an event or layer is an object, a blink or marker is a number (or an "@name" time for a blink). */
    private fun typeGuard(top: String, value: J?, op: String): String? {
        if (op == "remove" || value == null) return null
        return when (top) {
            "events", "overlayLayers", "cameraReact" -> if (value is J.Obj) null else "a ${top.removeSuffix("s")} item must be an object"
            "blinkEvents" -> if (value is J.Num || (value is J.Str && value.value.startsWith("@"))) null else "a blink is a number of seconds or an \"@name\" time"
            "markers" -> if (value is J.Num) null else "a marker value is a number of seconds"
            else -> null
        }
    }

    // ------------------------------------------------------------------------------------------ the whole step

    sealed class Outcome {
        class Applied(val text: String, val opCount: Int, val warningsAfter: Int) : Outcome()
        class Refused(val errors: List<String>) : Outcome()
    }

    /**
     * Patches [scriptText] with [patchText]. [decode] turns script text into an [AnimScript] (it may throw); [warnings] are the
     * validator's sentences for a script. Nothing is applied (Refused) when an op fails, the patched text does not decode, or the
     * patch adds a warning the script did not have before.
     */
    fun apply(scriptText: String, patchText: String, decode: (String) -> AnimScript, warnings: (AnimScript) -> List<String>): Outcome {
        val parsed = parsePatch(patchText)
        if (parsed.errors.isNotEmpty()) return Outcome.Refused(parsed.errors)
        val doc = try { parseJson(scriptText) } catch (e: ParseError) { return Outcome.Refused(listOf("the script text is not valid JSON: ${e.message}")) }
        val applied = applyOps(doc, parsed.ops)
        val tree = applied.tree ?: return Outcome.Refused(applied.errors)
        val newText = writeJson(tree)
        val before = try { warnings(decode(scriptText)) } catch (e: Exception) { emptyList() }
        val after = try { decode(newText) } catch (e: Exception) {
            return Outcome.Refused(listOf("the patched script does not decode: ${e.message?.take(160)}"))
        }
        val afterWarnings = warnings(after)
        val remaining = before.toMutableList()
        val added = afterWarnings.filter { !remaining.remove(it) }
        if (added.isNotEmpty()) {
            return Outcome.Refused(listOf("the patch would add ${added.size} validator warning${if (added.size == 1) "" else "s"}, so nothing was applied:") + added.take(8))
        }
        return Outcome.Applied(newText, parsed.ops.size, afterWarnings.size)
    }
}

/** Where [PatchUndo] keeps the script text from before the last patch (one text per project, no Room schema change). */
interface PatchUndoStore {
    fun read(id: String): String?
    fun write(id: String, text: String)
    fun delete(id: String)
}

/** One level of undo for applied patches: [push] before applying, [pop] to get the previous text back (and forget it). */
class PatchUndo(private val store: PatchUndoStore) {
    fun push(projectId: String, previousText: String) = store.write(projectId, previousText)
    fun has(projectId: String): Boolean = store.read(projectId) != null
    fun pop(projectId: String): String? = store.read(projectId)?.also { store.delete(projectId) }
}

/** The app's store: one file per project under [dir]. The id is reduced to safe characters for the file name. */
class FilePatchUndoStore(private val dir: File) : PatchUndoStore {
    private fun file(id: String) = File(dir, id.filter { it.isLetterOrDigit() || it == '-' || it == '_' } + ".json")
    override fun read(id: String): String? = file(id).takeIf { it.isFile }?.readText(Charsets.UTF_8)
    override fun write(id: String, text: String) { dir.mkdirs(); file(id).writeText(text, Charsets.UTF_8) }
    override fun delete(id: String) { file(id).delete() }
}
