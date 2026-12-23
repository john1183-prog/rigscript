package localjvm

import com.example.data.AnimScript
import com.example.engine.MarkerPrePass
import com.example.engine.MarkerTree
import com.example.engine.ScriptMarkers
import kotlin.reflect.KClass
import kotlin.reflect.KParameter
import kotlin.reflect.KType
import kotlin.reflect.full.primaryConstructor

/** Local-only: a tiny JSON parser plus reflective data-class decoding (ignore unknown keys, defaults for missing keys). */
object LocalJson {
    class Num(val raw: String)

    /**
     * Decodes a script like the app's ScriptText.decode: a script that cannot use markers is decoded as before; otherwise the
     * marker pre-pass runs on the parsed tree first and its warnings are put on the script (AnimScript.markerWarnings).
     */
    fun decodeScript(text: String): AnimScript {
        val tree = parse(text)
        val warnings = if (ScriptMarkers.mayUse(text)) MarkerPrePass.run(tree, LocalMarkerTree) else emptyList()
        val script = decode(AnimScript::class, tree)
        return if (warnings.isEmpty()) script else script.copy(markerWarnings = warnings)
    }

    fun parse(text: String): Any? {
        val p = Parser(text)
        val v = p.value()
        p.skipWs()
        check(p.pos == text.length) { "trailing data at ${p.pos}" }
        return v
    }

    private class Parser(val s: String) {
        var pos = 0
        fun skipWs() { while (pos < s.length && s[pos].isWhitespace()) pos++ }
        fun expect(word: String) { check(s.startsWith(word, pos)) { "expected $word at $pos" }; pos += word.length }
        fun value(): Any? {
            skipWs()
            return when (s[pos]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> str()
                't' -> { expect("true"); true }
                'f' -> { expect("false"); false }
                'n' -> { expect("null"); null }
                else -> num()
            }
        }
        fun obj(): Map<String, Any?> {
            val m = LinkedHashMap<String, Any?>()
            pos++; skipWs()
            if (s[pos] == '}') { pos++; return m }
            while (true) {
                skipWs(); val k = str(); skipWs(); check(s[pos] == ':'); pos++
                m[k] = value(); skipWs()
                if (s[pos] == ',') { pos++; continue }
                check(s[pos] == '}') { "bad object at $pos" }; pos++; return m
            }
        }
        fun arr(): List<Any?> {
            val l = ArrayList<Any?>()
            pos++; skipWs()
            if (s[pos] == ']') { pos++; return l }
            while (true) {
                l += value(); skipWs()
                if (s[pos] == ',') { pos++; continue }
                check(s[pos] == ']') { "bad array at $pos" }; pos++; return l
            }
        }
        fun str(): String {
            check(s[pos] == '"') { "expected string at $pos" }; pos++
            val sb = StringBuilder()
            while (s[pos] != '"') {
                var c = s[pos++]
                if (c == '\\') {
                    c = s[pos++]
                    when (c) {
                        'n' -> sb.append('\n'); 't' -> sb.append('\t'); 'r' -> sb.append('\r')
                        'b' -> sb.append('\b'); 'f' -> sb.append('\u000c')
                        'u' -> { sb.append(s.substring(pos, pos + 4).toInt(16).toChar()); pos += 4 }
                        else -> sb.append(c)
                    }
                } else sb.append(c)
            }
            pos++
            return sb.toString()
        }
        fun num(): Num {
            val start = pos
            while (pos < s.length && (s[pos].isDigit() || s[pos] in "+-.eE")) pos++
            check(pos > start) { "bad value at $start" }
            return Num(s.substring(start, pos))
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> decode(cls: KClass<T>, v: Any?): T {
        val map = v as? Map<String, Any?> ?: error("expected an object for ${cls.simpleName}")
        val ctor = cls.primaryConstructor ?: error("no primary constructor: ${cls.simpleName}")
        val args = HashMap<KParameter, Any?>()
        for (p in ctor.parameters) {
            if (map.containsKey(p.name)) args[p] = convert(p.type, map[p.name])
            else if (!p.isOptional) error("missing required ${cls.simpleName}.${p.name}")
        }
        return ctor.callBy(args)
    }

    @Suppress("UNCHECKED_CAST")
    private fun convert(type: KType, v: Any?): Any? {
        if (v == null) { check(type.isMarkedNullable) { "null for non-null $type" }; return null }
        return when (val cls = type.classifier as KClass<*>) {
            Float::class -> (v as Num).raw.toFloat()
            Double::class -> (v as Num).raw.toDouble()
            Int::class -> (v as Num).raw.toInt()
            Long::class -> (v as Num).raw.toLong()
            Boolean::class -> v as Boolean
            String::class -> v as String
            List::class -> (v as List<Any?>).map { convert(type.arguments[0].type!!, it) }
            Map::class -> (v as Map<String, Any?>).mapValues { convert(type.arguments[1].type!!, it.value) }
            com.example.engine.audio.CueTime::class -> if (v is String) com.example.engine.audio.CueTime(ref = v)
                else com.example.engine.audio.CueTime((v as Num).raw.toDouble())
            else -> decode(cls, v)
        }
    }
}

/** Local-only twin of the app's JsonMarkerTree: the parser's strings are Strings, its numbers are [LocalJson.Num]; objects and arrays are its mutable containers. */
object LocalMarkerTree : MarkerTree {
    override fun asString(node: Any?): String? = node as? String
    override fun asNumber(node: Any?): Float? = (node as? LocalJson.Num)?.raw?.toFloatOrNull()
    override fun number(value: Float): Any = LocalJson.Num(value.toString())
}
