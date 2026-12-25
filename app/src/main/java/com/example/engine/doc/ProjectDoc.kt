package com.example.engine.doc

import com.example.data.AmplitudeSettings
import com.example.data.AppSettings
import com.example.data.ProjectDef
import com.example.engine.NearestName

/**
 * The state the document describes (V3, C1 and C2): the project the user is editing, plus the two app-wide settings classes that the
 * document also shows ([AmplitudeSettings] lives in shared preferences, [AppSettings] too). The typed classes stay the canonical state;
 * the JSON tree is a projection of them.
 */
data class DocState(
    val project: ProjectDef,
    val amplitude: AmplitudeSettings = AmplitudeSettings(),
    val app: AppSettings = AppSettings()
)

/** A section tree cannot become typed state. The message is short and names the field, so it can go straight to the author. */
class DocDecodeException(message: String) : Exception(message)

/**
 * The seam between this pure core and kotlinx.serialization (which the local JVM harness stubs): the typed classes of a section to its
 * tree and back. The app's implementation is `KotlinxDocCodec`; the harness has a reflective twin. [Sections.PROJECT] and
 * [Sections.TRANSCRIPT] never reach a codec ([ProjectDoc] maps them itself).
 */
interface DocCodec {
    /** The tree of [section]: every field when [lean] is false, only the fields that differ from their default when it is true. */
    fun encode(state: DocState, section: String, lean: Boolean): J

    /** [state] with [section] replaced by what [tree] says; a field the tree leaves out takes its default. Throws [DocDecodeException]. */
    fun decode(state: DocState, section: String, tree: J): DocState

    /**
     * The lists of [section] that this codec can read one item at a time (C2, L2.0): [decodeItems] and [encodeItem] work for them.
     * The default is none, and then every change is read as a whole section.
     */
    fun itemLists(section: String): Set<String> = emptySet()

    /**
     * The tree of item [index] of [list] in [section] of [state] (what [encode] holds at that place, with the same [lean]); null when
     * it cannot say. The editor text uses the lean form to replace one item without encoding the whole list.
     */
    fun encodeItem(state: DocState, section: String, list: String, index: Int, lean: Boolean = false): J? = null

    /**
     * [state] with the items of [list] that [trees] names (index to tree) read from their trees and swapped in. Every other item stays
     * the very same object, and nothing else changes except what a whole [decode] of the section would also reset. Null when the
     * items cannot be read alone, whatever the reason (the caller then reads the whole section, which also gives the error message).
     * Never throws.
     */
    fun decodeItems(state: DocState, section: String, list: String, trees: Map<Int, J>): DocState? = null
}

/** The sections of a document, in the order they are written. */
object Sections {
    const val PROJECT = "project"
    const val SCRIPT = "script"
    const val APPEARANCE = "appearance"
    const val EXPORT = "export"
    const val MUSIC = "music"
    const val REFERENCE = "reference"
    const val SFX = "sfx"
    const val AUDIO = "audio"
    const val MEDIA = "media"
    const val AMPLITUDE = "amplitude"
    const val APP = "app"
    const val TRANSCRIPT = "transcript"

    val ORDER: List<String> = listOf(PROJECT, SCRIPT, APPEARANCE, EXPORT, MUSIC, REFERENCE, SFX, AUDIO, MEDIA, AMPLITUDE, APP, TRANSCRIPT)
    val ALL: Set<String> = ORDER.toSet()

    /** The sections a [DocCodec] handles (the typed classes); the other two are plain fields of [ProjectDef]. */
    val TYPED: Set<String> = setOf(SCRIPT, APPEARANCE, EXPORT, MUSIC, REFERENCE, SFX, AUDIO, MEDIA, AMPLITUDE, APP)

    /** The top-level keys of a script written on its own (the legacy form): the fields of the script class. */
    val SCRIPT_KEYS: Set<String> = setOf("version", "events", "blinkEvents", "overlayLayers", "markers", "cameraReact")

    /** The tree of a section with nothing in it: decoding it gives the section's defaults. */
    fun emptyNode(section: String): J = when (section) {
        SFX, MEDIA -> J.EMPTY_ARR
        TRANSCRIPT -> J.Str("")
        else -> J.EMPTY_OBJ
    }

    /** True for a section tree that says nothing (the lean text leaves such a section out). */
    fun isEmpty(tree: J): Boolean = when (tree) {
        is J.Obj -> tree.members.isEmpty()
        is J.Arr -> tree.items.isEmpty()
        is J.Str -> tree.value.isEmpty()
        else -> false
    }
}

/** What reading a document text gave. */
sealed class DocParse {
    /** [kind] says whether the text was a whole document or a script written on its own; [warnings] are things that were ignored. */
    class Ok(val state: DocState, val kind: DocKind, val warnings: List<String>) : DocParse()

    /** Nothing was read. [line] and [column] (from 1) are set when the text is not valid JSON. */
    class Failed(val errors: List<String>, val line: Int? = null, val column: Int? = null) : DocParse()
}

enum class DocKind { DOCUMENT, LEGACY_SCRIPT }

/**
 * The document (C1): one JSON object whose top-level keys are the sections [Sections.ORDER]. This object projects a [DocState] to that
 * tree (full or lean), writes it as text, and reads a text back. A script written on its own (top-level `events`, `overlayLayers` and
 * so on, the form every script has had so far) is accepted wherever a document is and stands for the `script` section alone; the other
 * sections are then left as they were.
 */
object ProjectDoc {

    // ---------------------------------------------------------------------------------------------------------- writing

    /** One section as a tree. */
    fun encodeSection(state: DocState, section: String, codec: DocCodec, lean: Boolean = false): J = when (section) {
        Sections.PROJECT -> encodeProject(state.project, lean)
        Sections.TRANSCRIPT -> J.Str(state.project.transcript)
        in Sections.TYPED -> codec.encode(state, section, lean)
        else -> throw DocDecodeException("unknown section \"$section\"")
    }

    /** The whole document as a tree. Lean leaves out every section that says nothing (not [Sections.PROJECT]) and every default field. */
    fun tree(state: DocState, codec: DocCodec, lean: Boolean = false): J.Obj {
        val m = LinkedHashMap<String, J>()
        for (section in Sections.ORDER) {
            val t = encodeSection(state, section, codec, lean)
            if (lean && section != Sections.PROJECT && Sections.isEmpty(t)) continue
            m[section] = t
        }
        return J.Obj(m)
    }

    /** The document as readable text: the lean form is what the editor shows, the full form lists every field. */
    fun text(state: DocState, codec: DocCodec, lean: Boolean = true, indent: Int = 2): String =
        DocJson.pretty(tree(state, codec, lean), indent)

    // ---------------------------------------------------------------------------------------------------------- reading

    /** [section] of [state] replaced by what [tree] says. Throws [DocDecodeException]. */
    fun decodeSection(state: DocState, section: String, tree: J, codec: DocCodec): DocState = when (section) {
        Sections.PROJECT -> state.copy(project = decodeProject(state.project, tree))
        Sections.TRANSCRIPT -> state.copy(project = state.project.copy(transcript = (tree as? J.Str)?.value
            ?: throw DocDecodeException("transcript must be text")))
        in Sections.TYPED -> codec.decode(state, section, tree)
        else -> throw DocDecodeException("unknown section \"$section\"")
    }

    /** Reads document text on top of [base]. Invalid JSON gives [DocParse.Failed] with its line and column and changes nothing (I15). */
    fun parse(text: String, base: DocState, codec: DocCodec): DocParse {
        val tree = try { DocJson.parse(text) } catch (e: JsonParseException) {
            return DocParse.Failed(listOf("not valid JSON: ${e.message}"), e.line, e.column)
        }
        return fromTree(tree, base, codec)
    }

    /**
     * Reads a document tree on top of [base]:
     * - A tree with no section key and at least one script key (or an empty tree) is a script on its own: it becomes the script
     *   section and every other section stays as it is in [base].
     * - A tree with section keys is a whole document: a section it leaves out takes its defaults (the lean text leaves defaults
     *   out), except [Sections.PROJECT], whose missing members keep their value from [base], and [Sections.MEDIA], the
     *   imported files, which only an explicit list changes. A key that is not a section is
     *   ignored with a warning (a script key at the top level is said to belong inside the script section; closed vocabulary, I4).
     * - A tree with keys of neither kind is refused rather than read as an empty script.
     */
    fun fromTree(
        tree: J,
        base: DocState,
        codec: DocCodec,
        script: (DocState, J) -> DocState = { state, node -> decodeSection(state, Sections.SCRIPT, node, codec) }
    ): DocParse {
        val root = tree as? J.Obj ?: return DocParse.Failed(listOf("the document must be a JSON object"))
        val keys = root.members.keys
        try {
            if (keys.none { it in Sections.ALL }) {
                if (keys.isNotEmpty() && keys.none { it in Sections.SCRIPT_KEYS }) {
                    return DocParse.Failed(listOf(
                        "this is neither a document nor a script: a document has sections (${Sections.ORDER.joinToString()}), " +
                            "a script has fields like events or overlayLayers"
                    ))
                }
                return DocParse.Ok(script(base, root), DocKind.LEGACY_SCRIPT, emptyList())
            }
            val warnings = ArrayList<String>()
            var state = base
            for (section in Sections.ORDER) {
                val node = root.members[section]
                state = when {
                    node != null && section == Sections.SCRIPT -> script(state, node)
                    node != null -> decodeSection(state, section, node, codec)
                    section == Sections.PROJECT || section == Sections.MEDIA -> state
                    else -> decodeSection(state, section, Sections.emptyNode(section), codec)
                }
            }
            for (key in keys) {
                if (key in Sections.ALL) continue
                warnings += when {
                    key in Sections.SCRIPT_KEYS -> "\"$key\" belongs inside \"script\" and was ignored here"
                    else -> {
                        val near = NearestName.closest(key, Sections.ORDER)
                        "unknown section \"$key\" ignored" + (if (near != null) " (did you mean \"$near\"?)" else "")
                    }
                }
            }
            return DocParse.Ok(state, DocKind.DOCUMENT, warnings)
        } catch (e: DocDecodeException) {
            return DocParse.Failed(listOf(e.message ?: "the document cannot be read"))
        }
    }

    // ---------------------------------------------------------------------------------------------------------- project section

    private fun encodeProject(p: ProjectDef, lean: Boolean): J.Obj {
        val m = LinkedHashMap<String, J>()
        m["id"] = J.Str(p.id)
        m["name"] = J.Str(p.projectName)
        if (!lean || p.audioFilePath != null) m["audioFilePath"] = p.audioFilePath?.let { J.Str(it) } ?: J.Null
        if (!lean || p.audioDurationSec != 0f) m["audioDurationSec"] = J.num(if (p.audioDurationSec.isFinite()) p.audioDurationSec else 0f)
        if (!lean || p.amplitudeEnvelopePath != null) m["amplitudeEnvelopePath"] = p.amplitudeEnvelopePath?.let { J.Str(it) } ?: J.Null
        if (!lean || p.mouthShapeEnvelopePath != null) m["mouthShapeEnvelopePath"] = p.mouthShapeEnvelopePath?.let { J.Str(it) } ?: J.Null
        m["lastModifiedMs"] = J.num(p.lastModifiedMs)
        return J.Obj(m)
    }

    /** Members the tree names replace those of [base]; members it leaves out keep their value (a project is never reset to defaults). */
    private fun decodeProject(base: ProjectDef, tree: J): ProjectDef {
        val o = tree as? J.Obj ?: throw DocDecodeException("project must be an object")
        var p = base
        o["id"]?.let { p = p.copy(id = asText(it, "project.id")) }
        o["name"]?.let { p = p.copy(projectName = asText(it, "project.name")) }
        o["audioFilePath"]?.let { p = p.copy(audioFilePath = asTextOrNull(it, "project.audioFilePath")) }
        o["audioDurationSec"]?.let { p = p.copy(audioDurationSec = asFloat(it, "project.audioDurationSec")) }
        o["amplitudeEnvelopePath"]?.let { p = p.copy(amplitudeEnvelopePath = asTextOrNull(it, "project.amplitudeEnvelopePath")) }
        o["mouthShapeEnvelopePath"]?.let { p = p.copy(mouthShapeEnvelopePath = asTextOrNull(it, "project.mouthShapeEnvelopePath")) }
        o["lastModifiedMs"]?.let { p = p.copy(lastModifiedMs = asLong(it, "project.lastModifiedMs")) }
        return p
    }

    private fun asText(j: J, what: String): String = (j as? J.Str)?.value ?: throw DocDecodeException("$what must be text")

    private fun asTextOrNull(j: J, what: String): String? = when (j) {
        is J.Str -> j.value
        J.Null -> null
        else -> throw DocDecodeException("$what must be text or null")
    }

    private fun asFloat(j: J, what: String): Float =
        ((j as? J.Num)?.raw?.toFloatOrNull())?.takeIf { it.isFinite() } ?: throw DocDecodeException("$what must be a number")

    private fun asLong(j: J, what: String): Long {
        val raw = (j as? J.Num)?.raw ?: throw DocDecodeException("$what must be a whole number")
        raw.toLongOrNull()?.let { return it }
        val d = raw.toDoubleOrNull()
        if (d != null && d == Math.floor(d) && Math.abs(d) < 9.0e18) return d.toLong()
        throw DocDecodeException("$what must be a whole number")
    }
}

/**
 * The paths the AI and the JSON editor must not write (C1): ids, file paths and the like, which the app sets itself (an import, an
 * analysis). They stay visible in the text. A change from a control, from undo or from loading is not checked: only text edits are.
 *
 * A star in a pattern stands for any list index or member name. Values under a starred pattern may be removed (with their item) or
 * moved, but never introduced or changed; the other values must stay as they are.
 */
object ReadOnly {
    val PATTERNS: List<List<String>> = listOf(
        listOf(Sections.PROJECT, "id"),
        listOf(Sections.PROJECT, "audioFilePath"),
        listOf(Sections.PROJECT, "audioDurationSec"),
        listOf(Sections.PROJECT, "amplitudeEnvelopePath"),
        listOf(Sections.PROJECT, "mouthShapeEnvelopePath"),
        listOf(Sections.PROJECT, "lastModifiedMs"),
        listOf(Sections.MUSIC, "musicFilePath"),
        listOf(Sections.REFERENCE, "imagePath"),
        listOf(Sections.SFX, "*", "filePath"),
        listOf(Sections.MEDIA, "*")
    )

    /** True when [path] (section first, then the path inside it) is a read-only value or lies inside one. */
    fun isReadOnly(path: List<String>): Boolean = PATTERNS.any { p ->
        p.size <= path.size && p.indices.all { p[it] == "*" || p[it] == path[it] }
    }

    /**
     * The read-only values that differ between the two trees of one [section] (the state before and after an edit), as sentences.
     * Empty when nothing read-only changed.
     */
    fun violations(section: String, before: J, after: J): List<String> {
        val out = ArrayList<String>()
        for (pattern in PATTERNS) {
            if (pattern[0] != section) continue
            val rel = pattern.drop(1)
            val was = ArrayList<Pair<List<String>, J>>()
            val now = ArrayList<Pair<List<String>, J>>()
            collect(before, rel, emptyList(), was)
            collect(after, rel, emptyList(), now)
            if (rel.contains("*")) {
                val pool = HashMap<String, Int>()
                for ((_, v) in was) pool.merge(DocJson.compact(v), 1, Int::plus)
                for ((path, v) in now) {
                    val key = DocJson.compact(v)
                    val left = pool[key] ?: 0
                    if (left > 0) pool[key] = left - 1 else out += message(section, path)
                }
            } else {
                val a = was.firstOrNull()?.second?.takeIf { it !== J.Null }
                val b = now.firstOrNull()?.second?.takeIf { it !== J.Null }
                if (!DocJson.equal(a, b)) out += message(section, rel)
            }
        }
        return out
    }

    private fun message(section: String, path: List<String>): String =
        "/$section/${path.joinToString("/")} is read-only: the app sets it (import it in the app), so it cannot be changed from JSON"

    private fun collect(node: J?, rel: List<String>, prefix: List<String>, out: MutableList<Pair<List<String>, J>>) {
        if (node == null) return
        if (rel.isEmpty()) { out += prefix to node; return }
        val seg = rel[0]
        val rest = rel.drop(1)
        if (seg == "*") {
            when (node) {
                is J.Arr -> node.items.forEachIndexed { i, x -> collect(x, rest, prefix + i.toString(), out) }
                is J.Obj -> for ((k, x) in node.members) collect(x, rest, prefix + k, out)
                else -> {}
            }
        } else if (node is J.Obj) {
            collect(node.members[seg], rest, prefix + seg, out)
        }
    }
}
