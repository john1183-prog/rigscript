package com.example.engine

import com.example.data.AnimScript
import com.example.engine.doc.ApplyOptions
import com.example.engine.doc.Change
import com.example.engine.doc.DocJson
import com.example.engine.doc.J
import com.example.engine.doc.JsonParseException
import com.example.engine.doc.Op
import com.example.engine.doc.OpKind
import com.example.engine.doc.PatchCaps
import com.example.engine.doc.PatchParse
import com.example.engine.doc.PatchEngine
import com.example.engine.doc.PatchResult
import com.example.engine.doc.PatchText
import com.example.engine.doc.PathPolicy
import java.io.File

/**
 * Applies a patch written by the AI after it reviewed a render to the SCRIPT text. Since V3 (L1.2) this is a thin adapter over the
 * document patch engine (`engine/doc/`): RFC 6902 (`add`, `remove`, `replace`, `move`, `copy`, `test`) and RFC 7386 merge objects, with
 * the script-relative paths every prompt so far has used.
 *
 * Paths are JSON pointers into the script: `/events/N/field`, `/overlayLayers/N/field`, `/blinkEvents/N`, `/markers/name` (and
 * `/cameraReact/N/field`). Ops apply in order, so an index refers to the list as the earlier ops left it; `/events/-` appends.
 * Leniencies for an author that cannot see which defaults the text omits: `replace` of a member that is not there sets it, and `add`
 * to a missing top-level list creates it. A whole list or the whole document cannot be replaced here (address the items); the script
 * text is still read as plain JSON, so its `"@name"` times are still strings when the patch touches them (the decode resolves them).
 *
 * The result is checked on a COPY: every op must apply, the patched text must decode, and it must not add a validator warning
 * the script did not already have; otherwise nothing is applied and [Outcome.Refused] lists why. [PatchUndo] keeps one step back.
 */
object ScriptPatch {
    /** The limits are the engine's sanity caps (20,000 ops, 4 MB of patch text); the old 200 ops and 60,000 characters are gone. */
    const val MAX_PATCH_CHARS = PatchCaps.DEFAULT_MAX_PATCH_CHARS
    const val MAX_OPS = PatchCaps.DEFAULT_MAX_OPS
    val ROOTS: List<String> = listOf("events", "overlayLayers", "blinkEvents", "markers", "cameraReact")
    private const val EXAMPLE = "{\"op\":\"replace\",\"path\":\"/events/3/pose\",\"value\":\"explain\"}"

    // ------------------------------------------------------------------------------------------ JSON text (the engine's tree)

    class ParseError(message: String) : Exception(message)

    fun parseJson(text: String): J = try { DocJson.parse(text) } catch (e: JsonParseException) { throw ParseError(e.message ?: "not valid JSON") }

    fun writeJson(v: J): String = DocJson.compact(v)

    // ------------------------------------------------------------------------------------------ the patch

    class Parsed(val ops: List<Op>, val errors: List<String>)

    /** Reads patch text that holds operations (an array, an object with an "ops" or "patch" array, or one op); markdown fences are ignored. */
    fun parsePatch(text: String): Parsed {
        val r = PatchText.parse(text, mergeKeys = ROOTS.toSet(), example = EXAMPLE)
        return when (val c = r.change) {
            is Change.Ops -> Parsed(c.ops, emptyList())
            is Change.Merge -> Parsed(emptyList(), listOf("a merge object has to be applied to a script, not read on its own"))
            null -> Parsed(emptyList(), r.errors)
        }
    }

    /** The AI's patch text as a change on the document (the script roots may be merge keys); the errors say why there is none. */
    fun parseChange(patchText: String): PatchParse = PatchText.parse(patchText, mergeKeys = ROOTS.toSet(), example = EXAMPLE)

    /** What may be written where: the five roots, an item or a field (not a whole list), one number per marker or blink, and the item shapes. */
    private object Policy : PathPolicy {
        override fun check(op: Op): String? {
            checkPath(op.path)?.let { return it }
            op.from?.let { f -> checkPath(f)?.let { return it } }
            if (op.path.size == 2 && (op.kind == OpKind.ADD || op.kind == OpKind.REPLACE)) typeGuard(op.path[0], op.value)?.let { return it }
            return null
        }

        private fun checkPath(path: List<String>): String? {
            val top = path.firstOrNull() ?: return "the path must start with / and name a field, like /events/3/pose"
            if (top !in ROOTS) return "the first part of the path must be one of ${ROOTS.joinToString()}"
            if (path.size < 2) return "address an item or a field of $top, not the whole list"
            if (top == "markers" && path.size > 2) return "a marker is one number: /markers/<name>"
            if (top == "blinkEvents" && path.size > 2) return "a blink is one number: /blinkEvents/N"
            return null
        }
    }

    /**
     * The same rules for a document path that starts with the script section (`/script/events/3/pose`): the AI patch path gives
     * this to `DocStore.apply`. Other sections are not its business.
     */
    val docPolicy: PathPolicy = PathPolicy { op ->
        val inScript = op.path.firstOrNull() == "script" && (op.from == null || op.from.firstOrNull() == "script")
        if (!inScript) null else Policy.check(Op(op.kind, op.path.drop(1), op.value, op.from?.drop(1), op.pathText))
    }

    /** The shape of a whole item: an event or layer is an object, a blink or marker is a number (or an "@name" time for a blink). */
    private fun typeGuard(top: String, value: J?): String? {
        if (value == null) return null
        return when (top) {
            "events", "overlayLayers", "cameraReact" -> if (value is J.Obj) null else "a ${top.removeSuffix("s")} item must be an object"
            "blinkEvents" -> if (value is J.Num || (value is J.Str && value.value.startsWith("@"))) null else "a blink is a number of seconds or an \"@name\" time"
            "markers" -> if (value is J.Num) null else "a marker value is a number of seconds"
            else -> null
        }
    }

    /** A script text that leaves out a list gets it (empty) when an `add` writes into it, as the old applier did. */
    private fun withMissingLists(doc: J.Obj, change: Change): J.Obj {
        val ops = (change as? Change.Ops)?.ops ?: return doc
        val missing = ops.filter { it.kind == OpKind.ADD && it.path.size >= 2 && it.path[0] in ROOTS && doc.members[it.path[0]] == null }
            .map { it.path[0] }.distinct()
        if (missing.isEmpty()) return doc
        val m = LinkedHashMap(doc.members)
        for (top in missing) m[top] = if (top == "markers") J.EMPTY_OBJ else J.EMPTY_ARR
        return J.Obj(m)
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
        val parsed = PatchText.parse(patchText, mergeKeys = ROOTS.toSet(), example = EXAMPLE)
        val change = parsed.change ?: return Outcome.Refused(parsed.errors)
        val doc = try { DocJson.parse(scriptText) } catch (e: JsonParseException) {
            return Outcome.Refused(listOf("the script text is not valid JSON: ${e.message}"))
        }
        if (doc !is J.Obj) return Outcome.Refused(listOf("the script text is not a JSON object"))
        val prepared = withMissingLists(doc, change)
        val result = PatchEngine.apply(prepared, change, ApplyOptions(policy = Policy, startChars = DocJson.chars(prepared)))
        val applied = when (result) {
            is PatchResult.Refused -> return Outcome.Refused(result.errors)
            is PatchResult.Ok -> result.applied
        }
        val newText = DocJson.compact(applied.root)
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
        val count = if (change is Change.Ops) change.ops.size else applied.forward.size
        return Outcome.Applied(newText, count, afterWarnings.size)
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
