package localjvm

import com.example.data.AmplitudeSettings
import com.example.data.AppSettings
import com.example.data.AppearanceSettings
import com.example.data.BackgroundMusicSettings
import com.example.data.ExportSettings
import com.example.data.MediaItem
import com.example.data.OverlayLayer
import com.example.data.ReferenceOverlay
import com.example.data.ScriptEvent
import com.example.data.SoundEffectClip
import com.example.engine.doc.DocCodec
import com.example.engine.doc.DocDecodeException
import com.example.engine.doc.DocJson
import com.example.engine.doc.DocState
import com.example.engine.doc.J
import com.example.engine.doc.ScriptItems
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
            Sections.AUDIO -> p.audio
            Sections.MEDIA -> p.media
            Sections.AMPLITUDE -> state.amplitude
            Sections.APP -> state.app
            else -> throw DocDecodeException("not a typed section: $section")
        }
        return toJ(value, lean)
    }

    override fun itemLists(section: String): Set<String> = if (section == Sections.SCRIPT) ScriptItems.LISTS.keys else emptySet()

    override fun encodeItem(state: DocState, section: String, list: String, index: Int, lean: Boolean): J? {
        if (section != Sections.SCRIPT) return null
        val s = state.project.script
        val item: Any = when (list) {
            "events" -> s.events.getOrNull(index)
            "overlayLayers" -> s.overlayLayers.getOrNull(index)
            else -> null
        } ?: return null
        return toJ(item, lean)
    }

    override fun decodeItems(state: DocState, section: String, list: String, trees: Map<Int, J>): DocState? {
        if (section != Sections.SCRIPT || trees.isEmpty()) return null
        val p = state.project
        val s = p.script
        if (!ScriptItems.markersClean(s.markers)) return null
        for ((_, t) in trees) if (!ScriptItems.readableAlone(list, t)) return null
        return try {
            val script = when (list) {
                "events" -> s.copy(
                    events = ScriptItems.swap(s.events, trees.mapValues { LocalJson.decode(ScriptEvent::class, plain(it.value)) }),
                    markerWarnings = emptyList()
                )
                "overlayLayers" -> s.copy(
                    overlayLayers = ScriptItems.swap(s.overlayLayers, trees.mapValues { LocalJson.decode(OverlayLayer::class, plain(it.value)) }),
                    markerWarnings = emptyList()
                )
                else -> return null
            }
            state.copy(project = p.copy(script = script))
        } catch (e: Exception) {
            null
        }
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
                Sections.AUDIO -> state.copy(project = p.copy(audio = LocalJson.decode(com.example.engine.audio.SynthBank::class, plain(tree))))
                Sections.MEDIA -> {
                    val list = plain(tree) as? List<*> ?: error("media must be a list")
                    state.copy(project = p.copy(media = list.map { LocalJson.decode(MediaItem::class, it) }))
                }
                Sections.AMPLITUDE -> state.copy(amplitude = LocalJson.decode(AmplitudeSettings::class, plain(tree)))
                Sections.APP -> state.copy(app = LocalJson.decode(AppSettings::class, plain(tree)))
                else -> throw DocDecodeException("not a typed section: $section")
            }
        } catch (e: DocDecodeException) {
            throw e
        } catch (e: Exception) {
            throw DocDecodeException("$section cannot be read: ${detail(e)}")
        }
    }

    /**
     * HotSpot drops the message of an implicit exception (a cast, a null, an index) once a hot site keeps throwing it, so the same
     * bad input would read differently from one call to the next. The harness names the class alone for those; every other message
     * is built by the code that throws it and stays as it is.
     */
    private fun detail(e: Exception): String =
        if (e is ClassCastException || e is NullPointerException || e is ArrayIndexOutOfBoundsException || e is ArithmeticException) e::class.java.simpleName
        else e.message?.take(160) ?: e::class.java.simpleName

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
        is com.example.engine.audio.CueTime -> value.ref?.let { J.Str(it) } ?: J.num(value.sec)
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
