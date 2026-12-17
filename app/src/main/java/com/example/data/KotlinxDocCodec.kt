package com.example.data

import com.example.engine.doc.DocCodec
import com.example.engine.doc.DocDecodeException
import com.example.engine.doc.DocJson
import com.example.engine.doc.DocState
import com.example.engine.doc.J
import com.example.engine.doc.Sections
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

/**
 * The app's [DocCodec] (V3, L1.1): the typed classes of a document section to its JSON tree and back, through the TEXT of the
 * existing [AppJson] instances. That makes decoding exactly the call the app already makes (a script goes through [ScriptText], marker
 * references included), and keeps this class free of serialization internals. It costs one text pass each way, which is fine for
 * the settings sections; a faster element-wise path for a huge script is a later optimisation (Phase L3).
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
            Sections.AMPLITUDE -> json.encodeToString(state.amplitude)
            Sections.APP -> json.encodeToString(state.app)
            else -> throw DocDecodeException("not a typed section: $section")
        }
        return DocJson.parse(text)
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
