package localjvm

import com.example.data.AmplitudeSettings
import com.example.data.AppSettings
import com.example.data.AppearanceSettings
import com.example.data.BackgroundMusicSettings
import com.example.data.ExportSettings
import com.example.data.ReferenceOverlay
import com.example.data.SoundEffectClip
import com.example.engine.doc.DocCodec
import com.example.engine.doc.DocDecodeException
import com.example.engine.doc.DocJson
import com.example.engine.doc.DocState
import com.example.engine.doc.J
import com.example.engine.doc.Sections
import kotlin.reflect.KParameter
import kotlin.reflect.KProperty1
import kotlin.reflect.full.memberProperties
import kotlin.reflect.full.primaryConstructor

/**
 * Local-only twin of the app's KotlinxDocCodec (which needs kotlinx.serialization, stubbed in this harness): the same section trees,
 * made by reflection over the data classes. Encoding writes every constructor parameter (a lean encoding leaves out those equal to
 * their default, a parameter marked Transient is never written), floats and doubles through toString like kotlinx does; decoding goes
 * through [LocalJson] (unknown keys ignored, defaults for missing keys, a script through the marker pre-pass).
 */
object LocalDocCodec : DocCodec {

    override fun encode(state: DocState, section: String, lean: Boolean): J {
        val p = state.project
        val value: Any = when (section) {
            Sections.SCRIPT -> p.script
            Sections.APPEARANCE -> p.appearance
            Sections.EXPORT -> p.exportSettings
            Sections.MUSIC -> p.backgroundMusic
            Sections.REFERENCE -> p.referenceOverlay
            Sections.SFX -> p.soundEffects
            Sections.AMPLITUDE -> state.amplitude
            Sections.APP -> state.app
            else -> throw DocDecodeException("not a typed section: $section")
        }
        return toJ(value, lean)
    }

    override fun decode(state: DocState, section: String, tree: J): DocState {
        val p = state.project
        try {
            return when (section) {
                Sections.SCRIPT -> state.copy(project = p.copy(script = LocalJson.decodeScript(DocJson.compact(tree))))
                Sections.APPEARANCE -> state.copy(project = p.copy(appearance = LocalJson.decode(AppearanceSettings::class, plain(tree))))
                Sections.EXPORT -> state.copy(project = p.copy(exportSettings = LocalJson.decode(ExportSettings::class, plain(tree))))
                Sections.MUSIC -> state.copy(project = p.copy(backgroundMusic = LocalJson.decode(BackgroundMusicSettings::class, plain(tree))))
                Sections.REFERENCE -> state.copy(project = p.copy(referenceOverlay = LocalJson.decode(ReferenceOverlay::class, plain(tree))))
                Sections.SFX -> {
                    val list = plain(tree) as? List<*> ?: error("sfx must be a list")
                    state.copy(project = p.copy(soundEffects = list.map { LocalJson.decode(SoundEffectClip::class, it) }))
                }
                Sections.AMPLITUDE -> state.copy(amplitude = LocalJson.decode(AmplitudeSettings::class, plain(tree)))
                Sections.APP -> state.copy(app = LocalJson.decode(AppSettings::class, plain(tree)))
                else -> throw DocDecodeException("not a typed section: $section")
            }
        } catch (e: DocDecodeException) {
            throw e
        } catch (e: Exception) {
            throw DocDecodeException("$section cannot be read: ${e.message?.take(160) ?: e::class.java.simpleName}")
        }
    }

    // ------------------------------------------------------------------------------------------------ typed to tree

    private fun toJ(value: Any?, lean: Boolean): J = when (value) {
        null -> J.Null
        is Boolean -> J.Bool.of(value)
        is String -> J.Str(value)
        is Int -> J.num(value)
        is Long -> J.num(value)
        is Float -> J.num(value)
        is Double -> J.num(value)
        is List<*> -> J.Arr(value.map { toJ(it, lean) })
        is Map<*, *> -> J.Obj(LinkedHashMap<String, J>().also { m -> for ((k, v) in value) m[k as String] = toJ(v, lean) })
        else -> dataClass(value, lean)
    }

    private fun isTransient(p: KParameter, prop: KProperty1<out Any, *>?): Boolean =
        p.annotations.any { it.annotationClass.simpleName == "Transient" } ||
            (prop?.annotations?.any { it.annotationClass.simpleName == "Transient" } ?: false)

    private fun dataClass(value: Any, lean: Boolean): J {
        val cls = value::class
        val ctor = cls.primaryConstructor ?: error("no primary constructor: ${cls.simpleName}")
        val props = cls.memberProperties.associateBy { it.name }
        // The default instance for the lean form: required parameters take the value's own, optional ones their default.
        val defaults: Any? by lazy {
            ctor.callBy(ctor.parameters.filter { !it.isOptional }.associateWith { p -> props[p.name]!!.getter.call(value) })
        }
        val m = LinkedHashMap<String, J>()
        for (p in ctor.parameters) {
            val prop = props[p.name] ?: continue
            if (isTransient(p, prop)) continue
            val v = prop.getter.call(value)
            if (lean && p.isOptional && v == prop.getter.call(defaults)) continue
            m[p.name!!] = toJ(v, lean)
        }
        return J.Obj(m)
    }

    // ------------------------------------------------------------------------------------------------ tree to LocalJson's plain form

    private fun plain(j: J): Any? = when (j) {
        is J.Obj -> LinkedHashMap<String, Any?>().also { m -> for ((k, v) in j.members) m[k] = plain(v) }
        is J.Arr -> j.items.mapTo(ArrayList()) { plain(it) }
        is J.Str -> j.value
        is J.Num -> LocalJson.Num(j.raw)
        is J.Bool -> j.value
        J.Null -> null
    }
}
