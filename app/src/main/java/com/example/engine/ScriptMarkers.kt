package com.example.engine

/** A reference to a named beat in a time field: `"@name"`, `"@name+0.3"` or `"@name-0.2"` (WP3.3). */
data class MarkerRef(val name: String, val offsetSec: Float)

/**
 * Named beats (WP3.3). The script may carry a top-level `markers` object (name to seconds), and wherever a time in seconds is
 * accepted (event `timeSec`, an entry of `blinkEvents`, overlay `startSec` and `endSec`) it may write `"@name"`, `"@name+0.3"`
 * or `"@name-0.2"` instead of a number. The AI then edits one number to move a beat and everything tied to it follows.
 *
 * Classification (A4): DIRECTION, and the AI's own: the app only resolves what the script names, it never invents a marker.
 * Pure Kotlin, no Android and no serialization types: the grammar and the resolver are here, and [MarkerPrePass] walks a parsed
 * JSON tree through the small [MarkerTree] interface, so the same code runs on kotlinx `JsonElement`s in the app and on the local
 * JVM harness's trees. The data classes stay numeric (`ScriptEvent.timeSec` is still a Float): resolution happens BEFORE decoding.
 */
object ScriptMarkers {
    private val REF = Regex("^@([A-Za-z_][A-Za-z0-9_]*)\\s*(?:([+-])\\s*(\\d+(?:\\.\\d+)?|\\.\\d+))?$")
    private val NAME = Regex("^[A-Za-z_][A-Za-z0-9_]*$")

    /** A marker name is an identifier: a letter or `_`, then letters, digits and `_`. Anything else could never be referenced. */
    fun isValidName(name: String): Boolean = NAME.matches(name)

    /** Parses `@name`, `@name+0.3`, `@name-0.2` (blanks around the sign are allowed); null when [text] is not a reference. */
    fun parseRef(text: String): MarkerRef? {
        val m = REF.matchEntire(text.trim()) ?: return null
        val digits = m.groupValues[3]
        val offset = if (digits.isEmpty()) 0f else (digits.toFloatOrNull() ?: return null)
        return MarkerRef(m.groupValues[1], if (m.groupValues[2] == "-") -offset else offset)
    }

    /** The time a reference stands for (the marker's seconds plus the offset), or null when the marker is not in [table]. */
    fun resolve(ref: MarkerRef, table: Map<String, Float>): Float? {
        val base = table[ref.name] ?: return null
        val t = base + ref.offsetSec
        return if (t.isFinite()) t else null
    }

    /**
     * Cheap test on the raw script text: false means the script cannot use markers (no `@` anywhere, no `markers` key), so the
     * caller decodes it exactly as before this feature existed (I1: a legacy script never takes the new path).
     */
    fun mayUse(text: String): Boolean = text.indexOf('@') >= 0 || text.contains("\"markers\"")
}

/**
 * The minimal view of a parsed JSON tree that [MarkerPrePass] needs. Objects must be mutable maps and arrays mutable lists (the
 * pre-pass replaces and removes in place); leaves are whatever the adapter keeps: it tells strings and numbers apart and makes a
 * number leaf. Untouched leaves are never rewritten, so a legacy numeric value survives bit for bit.
 */
interface MarkerTree {
    @Suppress("UNCHECKED_CAST")
    fun asObject(node: Any?): MutableMap<String, Any?>? = node as? MutableMap<String, Any?>

    @Suppress("UNCHECKED_CAST")
    fun asArray(node: Any?): MutableList<Any?>? = node as? MutableList<Any?>

    /** The text of a string leaf, null for anything else (numbers included). */
    fun asString(node: Any?): String?

    /** The value of a number leaf, null for anything else (strings included). */
    fun asNumber(node: Any?): Float?

    /** A number leaf holding [value]. */
    fun number(value: Float): Any
}

/**
 * The marker pre-pass: resolves every `@name` reference in the explicit list of time fields to a number, in place, and returns
 * the warnings. Nothing throws (I4, I11): an item with a reference that cannot be resolved (the marker is not defined, or the
 * text is neither a number nor a reference) is DROPPED and a warning says which; a marker entry that is not a number, or whose
 * name could never be referenced, is removed with a warning so that it cannot make the whole script fail to decode.
 */
object MarkerPrePass {

    /** The time fields of an event and of an overlay layer that may hold a reference (the one list the pre-pass and the document core share). */
    val EVENT_FIELDS: List<String> = listOf("timeSec")
    val LAYER_FIELDS: List<String> = listOf("startSec", "endSec")

    private class Res(val value: Float?, val problem: String?, val note: String? = null)

    fun run(root: Any?, tree: MarkerTree): List<String> {
        val warnings = ArrayList<String>()
        val obj = tree.asObject(root) ?: return warnings
        val table = readTable(obj, tree, warnings)
        resolveList(tree.asArray(obj["events"]), "events", EVENT_FIELDS, tree, table, warnings, "event") { describeEvent(it, tree) }
        resolveBlinks(tree.asArray(obj["blinkEvents"]), tree, table, warnings)
        resolveList(tree.asArray(obj["overlayLayers"]), "overlayLayers", LAYER_FIELDS, tree, table, warnings, "layer") { describeLayer(it, tree) }
        tree.asArray(obj["overlayLayers"])?.forEachIndexed { i, raw ->
            val layer = tree.asObject(raw) ?: return@forEachIndexed
            resolveList(tree.asArray(layer["events"]), "overlayLayers[$i].events", EVENT_FIELDS, tree, table, warnings, "event") { describeEvent(it, tree) }
            tree.asArray(layer["talk"])?.forEach { pair ->
                val times = tree.asArray(pair) ?: return@forEach
                for (k in times.indices) {
                    val text = tree.asString(times[k]) ?: continue
                    val r = resolveOne(text, table)
                    r.value?.let { times[k] = tree.number(it) } ?: run { warnings += "overlayLayers[$i].talk: ${r.problem}." }
                }
            }
        }
        return warnings
    }

    /** Reads the `markers` object into a name-to-seconds table; entries that are not numbers or have unusable names are removed. */
    private fun readTable(root: MutableMap<String, Any?>, tree: MarkerTree, warnings: MutableList<String>): Map<String, Float> {
        if (!root.containsKey("markers")) return emptyMap()
        val raw = root["markers"]
        val obj = tree.asObject(raw)
        if (obj == null) {
            if (raw != null) warnings += "markers must be an object of name: seconds, so it was ignored."
            root.remove("markers")
            return emptyMap()
        }
        val table = LinkedHashMap<String, Float>()
        val bad = ArrayList<String>()
        for ((name, value) in obj.entries.toList()) {
            val seconds = tree.asNumber(value)
            if (!ScriptMarkers.isValidName(name)) {
                warnings += "Marker \"$name\" was dropped: a marker name uses letters, digits and _ and does not start with a digit, or it cannot be written as @name."
                bad.add(name)
            } else if (seconds == null || !seconds.isFinite()) {
                warnings += "Marker \"$name\" was dropped: it must be a number of seconds."
                bad.add(name)
            } else if (seconds < 0f) {
                warnings += "Marker \"$name\" was dropped: ${"%.2f".format(seconds)} s is before the start."
                bad.add(name)
            } else table[name] = seconds
        }
        for (name in bad) obj.remove(name)
        return table
    }

    private fun resolveOne(text: String, table: Map<String, Float>): Res {
        val ref = ScriptMarkers.parseRef(text)
            ?: return Res(null, "\"$text\" is neither a number nor a marker reference like \"@name+0.5\"")
        val t = ScriptMarkers.resolve(ref, table) ?: return Res(null, "marker \"${ref.name}\" is not defined")
        return if (t < 0f) Res(0f, null, "\"$text\" is before the start, so it was set to 0") else Res(t, null)
    }

    private fun resolveList(
        list: MutableList<Any?>?, label: String, fields: List<String>, tree: MarkerTree, table: Map<String, Float>,
        warnings: MutableList<String>, noun: String, describe: (Map<String, Any?>) -> String
    ) {
        if (list == null) return
        val drop = ArrayList<Int>()
        for (i in list.indices) {
            val item = tree.asObject(list[i]) ?: continue
            for (f in fields) {
                val text = tree.asString(item[f]) ?: continue
                val r = resolveOne(text, table)
                val v = r.value
                if (v == null) {
                    warnings += "$label[$i]${describe(item)}: ${r.problem}, so the $noun was dropped."
                    drop.add(i)
                    break
                }
                if (r.note != null) warnings += "$label[$i]${describe(item)}: ${f}: ${r.note}."
                item[f] = tree.number(v)
            }
        }
        for (i in drop.asReversed()) list.removeAt(i)
    }

    private fun resolveBlinks(list: MutableList<Any?>?, tree: MarkerTree, table: Map<String, Float>, warnings: MutableList<String>) {
        if (list == null) return
        val drop = ArrayList<Int>()
        for (i in list.indices) {
            val text = tree.asString(list[i]) ?: continue
            val r = resolveOne(text, table)
            val v = r.value
            if (v == null) {
                warnings += "blinkEvents[$i]: ${r.problem}, so the blink was dropped."
                drop.add(i)
                continue
            }
            if (r.note != null) warnings += "blinkEvents[$i]: ${r.note}."
            list[i] = tree.number(v)
        }
        for (i in drop.asReversed()) list.removeAt(i)
    }

    private fun describeEvent(item: Map<String, Any?>, tree: MarkerTree): String {
        val pose = tree.asString(item["pose"])
        if (!pose.isNullOrBlank()) return " (pose \"$pose\")"
        val caption = tree.asString(item["caption"])
        if (!caption.isNullOrBlank()) return " (caption \"${caption.take(24)}\")"
        return ""
    }

    private fun describeLayer(item: Map<String, Any?>, tree: MarkerTree): String {
        val id = tree.asString(item["id"])
        return if (!id.isNullOrBlank()) " (id \"$id\")" else ""
    }
}
