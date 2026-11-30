package com.example.data

import com.example.engine.MarkerPrePass
import com.example.engine.MarkerTree
import com.example.engine.ScriptMarkers
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement

/**
 * The one way script TEXT becomes an [AnimScript] (WP3.3): the editor's paste path and the file import both call this.
 *
 * A text that cannot use markers (see [ScriptMarkers.mayUse]: no `@` anywhere and no `markers` key) is decoded by exactly the call
 * that existed before this feature, so every legacy script is decoded the way it always was (I1). Any other text is parsed to a
 * JSON tree, the marker pre-pass resolves `"@name"` references in the explicit list of time fields in place (untouched numbers
 * stay the very same JSON values), and the tree is decoded; the pre-pass warnings go on [AnimScript.markerWarnings], which
 * [com.example.engine.ScriptValidator] reports first. The data classes stay numeric.
 */
object ScriptText {

    fun decode(json: Json, text: String): AnimScript {
        if (!ScriptMarkers.mayUse(text)) return json.decodeFromString<AnimScript>(text)
        val root = toPlain(json.parseToJsonElement(text))
        val warnings = MarkerPrePass.run(root, JsonMarkerTree)
        val script = json.decodeFromJsonElement<AnimScript>(fromPlain(root))
        return if (warnings.isEmpty()) script else script.copy(markerWarnings = warnings)
    }

    /** The pre-pass's view of a kotlinx tree: leaves are the original [JsonPrimitive]s; only a replaced time becomes a new number. */
    internal object JsonMarkerTree : MarkerTree {
        override fun asString(node: Any?): String? = (node as? JsonPrimitive)?.takeIf { it.isString }?.content
        override fun asNumber(node: Any?): Float? = (node as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.content?.toFloatOrNull()
        override fun number(value: Float): Any = JsonPrimitive(value)
    }

    /** Objects become [LinkedHashMap]s and arrays [ArrayList]s (mutable, order kept); every primitive is kept as it is. */
    internal fun toPlain(e: JsonElement): Any? = when (e) {
        is JsonObject -> LinkedHashMap<String, Any?>(e.size).also { m -> for ((k, v) in e) m[k] = toPlain(v) }
        is JsonArray -> ArrayList<Any?>(e.size).also { l -> for (v in e) l.add(toPlain(v)) }
        else -> e
    }

    internal fun fromPlain(n: Any?): JsonElement = when (n) {
        is JsonElement -> n
        is Map<*, *> -> JsonObject(LinkedHashMap<String, JsonElement>(n.size).also { m -> for ((k, v) in n) m[k as String] = fromPlain(v) })
        is List<*> -> JsonArray(n.map { fromPlain(it) })
        else -> JsonNull
    }
}
