package com.example.data

import com.example.engine.audio.SynthBank
import com.example.engine.doc.DocCodec
import com.example.engine.doc.DocDecodeException
import com.example.engine.doc.DocJson
import com.example.engine.doc.DocState
import com.example.engine.doc.J
import com.example.engine.doc.ScriptItems
import com.example.engine.doc.Sections
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

/**
 * The app's [DocCodec] (V3, L1.1): the typed classes of a document section to its JSON tree and back, through the TEXT of the
 * existing [AppJson] instances. That makes decoding exactly the call the app already makes (a script goes through [ScriptText], marker
 * references included), and keeps this class free of serialization internals. It costs one text pass each way, which is fine for
 * the settings sections. A script of thousands of layers is read item by item instead when only fields inside existing events or
 * layers changed ([decodeItems], L2.0): the same serializers, applied to one item's text.
 *
 * CI-only: the local JVM harness stubs kotlinx.serialization and uses a reflective twin instead.
 */
object KotlinxDocCodec : DocCodec {

    override fun encode(state: DocState, section: String, lean: Boolean): J {
        val json = if (lean) AppJson.lean else AppJson.storage
        val p = state.project
        val text = when (section) {
            Sections.SCRIPT -> json.encodeToString(p.script)
            Sections.APPEARANCE -> json.encodeToString(p.appearance)
            Sections.EXPORT -> json.encodeToString(p.exportSettings)
            Sections.MUSIC -> json.encodeToString(p.backgroundMusic)
            Sections.REFERENCE -> json.encodeToString(p.referenceOverlay)
            Sections.SFX -> json.encodeToString(p.soundEffects)
            Sections.AUDIO -> json.encodeToString(p.audio)
            Sections.MEDIA -> json.encodeToString(p.media)
            Sections.AMPLITUDE -> json.encodeToString(state.amplitude)
            Sections.APP -> json.encodeToString(state.app)
            else -> throw DocDecodeException("not a typed section: $section")
        }
        return DocJson.parse(text)
    }

    override fun itemLists(section: String): Set<String> = if (section == Sections.SCRIPT) ScriptItems.LISTS.keys else emptySet()

    override fun encodeItem(state: DocState, section: String, list: String, index: Int, lean: Boolean): J? {
        if (section != Sections.SCRIPT) return null
        val s = state.project.script
        val json = if (lean) AppJson.lean else AppJson.storage
        val text = when (list) {
            "events" -> s.events.getOrNull(index)?.let { json.encodeToString(it) }
            "overlayLayers" -> s.overlayLayers.getOrNull(index)?.let { json.encodeToString(it) }
            else -> null
        } ?: return null
        return DocJson.parse(text)
    }

    override fun decodeItems(state: DocState, section: String, list: String, trees: Map<Int, J>): DocState? {
        if (section != Sections.SCRIPT || trees.isEmpty()) return null
        val p = state.project
        val s = p.script
        if (!ScriptItems.markersClean(s.markers)) return null
        for ((_, t) in trees) if (!ScriptItems.readableAlone(list, t)) return null
        return try {
            // markerWarnings is reset like a whole decode of this tree resets it (nothing in it needs the pre-pass)
            val script = when (list) {
                "events" -> s.copy(
                    events = ScriptItems.swap(s.events, trees.mapValues { AppJson.storage.decodeFromString<ScriptEvent>(DocJson.compact(it.value)) }),
                    markerWarnings = emptyList()
                )
                "overlayLayers" -> s.copy(
                    overlayLayers = ScriptItems.swap(s.overlayLayers, trees.mapValues { AppJson.storage.decodeFromString<OverlayLayer>(DocJson.compact(it.value)) }),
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
        val text = DocJson.compact(tree)
        val p = state.project
        try {
            return when (section) {
                Sections.SCRIPT -> state.copy(project = p.copy(script = ScriptText.decode(AppJson.storage, text)))
                Sections.APPEARANCE -> state.copy(project = p.copy(appearance = AppJson.storage.decodeFromString<AppearanceSettings>(text)))
                Sections.EXPORT -> state.copy(project = p.copy(exportSettings = AppJson.storage.decodeFromString<ExportSettings>(text)))
                Sections.MUSIC -> state.copy(project = p.copy(backgroundMusic = AppJson.storage.decodeFromString<BackgroundMusicSettings>(text)))
                Sections.REFERENCE -> state.copy(project = p.copy(referenceOverlay = AppJson.storage.decodeFromString<ReferenceOverlay>(text)))
                Sections.SFX -> state.copy(project = p.copy(soundEffects = AppJson.storage.decodeFromString<List<SoundEffectClip>>(text)))
                Sections.AUDIO -> state.copy(project = p.copy(audio = AppJson.storage.decodeFromString<SynthBank>(text)))
                Sections.MEDIA -> state.copy(project = p.copy(media = AppJson.storage.decodeFromString<List<MediaItem>>(text)))
                Sections.AMPLITUDE -> state.copy(amplitude = AppJson.storage.decodeFromString<AmplitudeSettings>(text))
                Sections.APP -> state.copy(app = AppJson.storage.decodeFromString<AppSettings>(text))
                else -> throw DocDecodeException("not a typed section: $section")
            }
        } catch (e: DocDecodeException) {
            throw e
        } catch (e: Exception) {
            throw DocDecodeException("$section cannot be read: ${e.message?.take(160) ?: e::class.java.simpleName}")
        }
    }
}
