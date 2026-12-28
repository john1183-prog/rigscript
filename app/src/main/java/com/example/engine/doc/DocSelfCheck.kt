package com.example.engine.doc

import com.example.engine.audio.SynthDelay
import com.example.engine.audio.SynthFilter
import com.example.engine.audio.SynthLfo
import com.example.engine.audio.SynthPresets
import com.example.engine.audio.SynthRecipe
import com.example.engine.audio.SynthRender
import com.example.engine.audio.SynthVoice
import com.example.data.AnimScript
import com.example.data.OverlayLayer
import com.example.data.ProjectDef

/**
 * The document group of the Self-test (V3, L1.5), the one device gate for the document core. The same checks run as a unit test on
 * the JVM; on the phone they run on the build that is installed (the staging build with R8 included), so a serialization class
 * that the shrinker broke, a codec that differs on a real device or a history that does not survive shows up as a failed check
 * with a name. Pure Kotlin over a [DocCodec]; it never touches the app's own project.
 */
object DocSelfCheck {
    class Result(val total: Int, val failures: List<String>) {
        val ok: Boolean get() = failures.isEmpty()
        val summary: String
            get() = if (ok) "DOCUMENT GROUP: all $total checks passed (settings, text, history, patch)"
            else "DOCUMENT GROUP: ${failures.size} of $total checks FAILED: " + failures.take(4).joinToString("; ")
    }

    /** The codec with its item path hidden: every change is read as a whole section (what the store did before L2.0). */
    private class WholeSection(private val inner: DocCodec) : DocCodec {
        override fun encode(state: DocState, section: String, lean: Boolean): J = inner.encode(state, section, lean)
        override fun decode(state: DocState, section: String, tree: J): DocState = inner.decode(state, section, tree)
    }

    /** A value for [d] that differs from its default (the same rule the registry tests use). */
    fun sampleValue(d: SettingDef): J {
        val def = d.default
        return when (d.type) {
            SettingType.BOOL -> J.Bool.of(!(def as J.Bool).value)
            SettingType.INT -> {
                if (d.choices != null) J.Num(d.choices.first { it != (def as J.Num).raw })
                else J.num(if ((def as J.Num).raw.toInt() != d.max!!.toInt()) d.max.toInt() else d.min!!.toInt())
            }
            SettingType.FLOAT -> {
                val atMax = def is J.Num && Math.abs(def.raw.toDouble() - d.max!!) < 1e-9
                J.num((if (atMax) d.min!! else d.max!!).toFloat())
            }
            SettingType.COLOR -> J.num(if ((def as J.Num).raw.toLong() == 0xFF123456L) 0xFF654321L else 0xFF123456L)
            SettingType.TEXT -> J.Str("/data/sample.bin")
            SettingType.CHOICE -> J.Str(d.choices!!.first { it != (def as J.Str).value })
        }
    }

    private const val SYNTH_CRC = 3474387809L

    fun run(codec: DocCodec): Result {
        val failures = ArrayList<String>()
        var total = 0
        fun check(name: String, test: () -> Boolean) {
            total++
            try {
                if (!test()) failures += name
            } catch (e: Exception) {
                failures += "$name: ${e.javaClass.simpleName} ${e.message?.take(60)}"
            }
        }
        val base = DocState(ProjectDef(id = "self-test", projectName = "Self-test", script = AnimScript.DEMO, lastModifiedMs = 1L))

        // every setting of the registry can be set by a control and is put back by one undo
        for (d in SettingsRegistry.all) check(d.pointer) {
            val v = sampleValue(d)
            val s = DocStore(base, codec)
            s.set(d.pointer, v) is ApplyResult.Applied && DocJson.equal(v, d.valueIn(s.state)) &&
                s.undo() is ApplyResult.Applied && DocJson.equal(d.default, d.valueIn(s.state))
        }

        check("a synthesized sound renders the reference samples on this device") {
            val recipe = SynthRecipe(
                "check", seed = 7,
                voices = listOf(
                    SynthVoice("saw", "C3", dur = 0.3, filter = SynthFilter("low", 1200.0), lfo = SynthLfo("cutoff", 4.0, 1.0)),
                    SynthVoice("noise", "A4", at = 0.1, dur = 0.2, gain = 0.2), SynthVoice("sine", "C5", dur = 0.3, slideTo = "C6")
                ),
                delay = SynthDelay(0.1, 0.4, 0.3)
            )
            val crc = java.util.zip.CRC32()
            for (s in SynthRender.render(recipe).samples) { crc.update(s.toInt() and 0xFF); crc.update((s.toInt() shr 8) and 0xFF) }
            if (crc.value != SYNTH_CRC) println("CAPTURE|selfcheck:crc|${crc.value}")
            crc.value == SYNTH_CRC
        }
        check("every built-in sound renders on this device without a warning") {
            SynthPresets.ALL.size == 14 && SynthPresets.ALL.all { recipe ->
                val pcm = SynthRender.render(recipe)
                pcm.warnings.isEmpty() && pcm.samples.any { it.toInt() > 3000 }
            }
        }
        check("an audio cue reads back as written") {
            val tree = DocJson.parse("{\"cues\":[{\"recipe\":\"a\",\"at\":2.5},{\"music\":\"b\",\"at\":\"@intro\"}]}")
            val s = DocStore(base, codec)
            s.applySectionText(Sections.AUDIO, DocJson.compact(tree)) is ApplyResult.Applied &&
                DocJson.equal(tree, codec.encode(s.state, Sections.AUDIO, true))
        }

        check("the Sounds tab makes a piece of music and one of its rows edits it") {
            val s = DocStore(base, codec)
            val made = s.update { it.copy(project = it.project.copy(audio = SoundItems.addMusic(it.project.audio))) }
            made is ApplyResult.Applied && s.set("/audio/music/0/bpm", J.num(120f)) is ApplyResult.Applied &&
                s.state.project.audio.music[0].bpm == 120.0 && s.undoDepth == 2
        }
        check("the full document text reads back as no change") {
            DocStore(base, codec).applyText(ProjectDoc.text(base, codec, lean = false)) is ApplyResult.Unchanged
        }
        check("the lean document text reads back as no change") {
            DocStore(base, codec).applyText(ProjectDoc.text(base, codec, lean = true)) is ApplyResult.Unchanged
        }
        check("the script on its own reads back as no change") {
            val text = DocJson.compact(ProjectDoc.encodeSection(base, Sections.SCRIPT, codec))
            DocStore(base, codec).applySectionText(Sections.SCRIPT, text) is ApplyResult.Unchanged
        }
        check("a typed change is one small change and undoes") {
            val s = DocStore(base, codec)
            val r = s.update { it.copy(project = it.project.copy(projectName = "Renamed")) }
            r is ApplyResult.Applied && r.event.forward.size == 1 && s.state.project.projectName == "Renamed" &&
                s.undo() is ApplyResult.Applied && s.state.project.projectName == "Self-test"
        }
        check("the text of a section applies and undoes") {
            val s = DocStore(base, codec)
            s.applySectionText(Sections.TRANSCRIPT, "\"hello\"") is ApplyResult.Applied && s.state.project.transcript == "hello" &&
                s.undo() is ApplyResult.Applied && s.state.project.transcript.isEmpty()
        }
        check("the AI patch applies as one step and undoes") {
            val s = DocStore(base, codec)
            val o = AiPatch.apply(s, """[{"op":"replace","path":"/markers/probe","value":1.5}]""", DocValidation::warnings)
            o is AiPatch.Outcome.Applied && s.state.project.script.markers["probe"] == 1.5f && s.undoDepth == 1 &&
                s.undo() is ApplyResult.Applied && s.state.project.script.markers["probe"] == null
        }
        check("text that is not JSON changes nothing and names a line") {
            val s = DocStore(base, codec)
            val r = s.applyText("{ not json")
            r is ApplyResult.Refused && r.line != null && s.revision == 0L
        }
        check("a field of one overlay layer is read alone and gives the whole read's answer") {
            val layers = base.project.script.overlayLayers
            if (layers.isEmpty()) return@check true
            val path = "/script/overlayLayers/${layers.size - 1}/startSec"
            val value = J.num(layers.last().startSec + 0.5f)
            val a = DocStore(base, codec)
            val b = DocStore(base, WholeSection(codec))
            a.set(path, value) is ApplyResult.Applied && b.set(path, value) is ApplyResult.Applied && a.state == b.state &&
                DocJson.equal(a.tree(Sections.SCRIPT), ProjectDoc.encodeSection(a.state, Sections.SCRIPT, codec)) &&
                a.undo() is ApplyResult.Applied && a.state == base
        }
        check("the text of one changed overlay layer is read alone and gives the whole read's answer") {
            val layers = List(6) { OverlayLayer(id = "tx$it", type = "text", text = "Line $it", startSec = it.toFloat(), endSec = it + 1f) }
            val start = base.copy(project = base.project.copy(script = base.project.script.copy(overlayLayers = layers)))
            val text = DocJson.compact(ProjectDoc.encodeSection(start, Sections.SCRIPT, codec, lean = true)).replace("Line 3", "Changed")
            val a = DocStore(start, codec)
            val b = DocStore(start, WholeSection(codec))
            a.applySectionText(Sections.SCRIPT, text) is ApplyResult.Applied && b.applySectionText(Sections.SCRIPT, text) is ApplyResult.Applied &&
                a.state == b.state && a.state.project.script.overlayLayers[3].text == "Changed" &&
                DocJson.equal(a.tree(Sections.SCRIPT), ProjectDoc.encodeSection(a.state, Sections.SCRIPT, codec))
        }
        check("the editor's text follows a change in place and equals the text written whole") {
            val layers = List(60) { OverlayLayer(id = "st$it", type = "text", text = "Line $it", startSec = it.toFloat(), endSec = it + 1f) }
            val s = DocStore(base.copy(project = base.project.copy(script = base.project.script.copy(overlayLayers = layers))), codec)
            val text = DocTextView(codec, null)
            val editor = EditorPresenter(s, null, { text.render(it) }, null, text)
            s.set("/script/overlayLayers/30/startSec", J.num(12.5f))
            s.set("/script/overlayLayers/31/x", J.num(0.25f))
            s.set("/script/overlayLayers/31/x", J.num(0.5f))   // back to its default: it leaves the lean text
            val same = editor.view.text == DocTextView(codec, null).render(s.state)
            editor.close()
            same && text.splices == 3
        }
        check("the history is kept as text and put back") {
            val s = DocStore(base, codec)
            s.update { it.copy(project = it.project.copy(projectName = "Renamed")) }
            val b = DocStore(s.state, codec)
            b.importHistory(s.exportHistory()) && b.canUndo && b.undo() is ApplyResult.Applied && b.state.project.projectName == "Self-test"
        }
        check("the history is listed and jumps both ways") {
            val s = DocStore(base, codec)
            s.update { it.copy(project = it.project.copy(projectName = "One")) }
            val o = AiPatch.apply(s, """{"markers":{"probe":1.5}}""", DocValidation::warnings)
            val v = s.historyView()
            o is AiPatch.Outcome.Applied && v.done.size == 2 && v.done[0].origin == Origin.AI_PATCH && v.done[1].text == "project/name = \"One\"" &&
                s.stepTo(0) is ApplyResult.Applied && s.state == base && s.historyView().undone.size == 2 &&
                s.stepTo(2) is ApplyResult.Applied && s.state.project.script.markers["probe"] == 1.5f && s.state.project.projectName == "One"
        }
        check("a long text is edited one part at a time and stays whole") {
            val s = (0 until 4000).joinToString("\n") { "line $it of a long script" }
            val p = TextPager(s)
            p.show(s.length / 2)
            val before = p.text.length
            p.type("X" + p.window)
            p.partial && p.window.length <= TextPager.PART + 1 && p.text.length == before + 1 && p.text.replaceFirst("X", "") == s
        }
        check("a project text longer than the database window is joined from its slices") {
            val s = "abcdefghij".repeat(100)
            com.example.engine.ChunkedText.read(s.length, 64) { a, n -> s.substring(a - 1, minOf(a - 1 + n, s.length)) } == s
        }
        val picture = com.example.data.MediaItem("map", com.example.data.MediaItem.IMAGE, "map.png", "/p/map.png", 400, 200)
        val sound = com.example.data.MediaItem("hit", com.example.data.MediaItem.AUDIO, "hit.wav", "/p/hit.wav", durationSec = 2f)
        check("imported media is kept, placed from text and never written by it") {
            val s = DocStore(base.copy(project = base.project.copy(media = listOf(picture, sound))), codec)
            val forged = s.applyText("{\"media\":[{\"id\":\"x\",\"filePath\":\"/x\"}]}")
            val placed = s.applyText("{\"script\":{\"overlayLayers\":[{\"type\":\"media\",\"media\":\"map\",\"startSec\":0,\"endSec\":2}]}}")
            forged is ApplyResult.Refused && placed is ApplyResult.Applied && s.state.project.media == listOf(picture, sound) &&
                s.state.project.script.overlayLayers.single().media == "map"
        }
        check("a picture covers its box by cutting its edges") {
            val r = com.example.engine.media.MediaGeometry.place(1000, 2000, 1f, 1f, 400, 200, "cover")
            r != null && r.halfW == 500f && r.halfH == 1000f && Math.abs(r.u0 - 0.375f) < 1e-4f && r.v0 == 0f
        }
        check("an imported sound is trimmed and mixed without a copy") {
            val layer = OverlayLayer(type = "media", media = "hit", startSec = 1f, endSec = 2f, trimSec = 0.5f, gain = 0.5f)
            val pcm = ShortArray(400) { 1000 }
            val fx = com.example.engine.media.MediaCues.render(
                com.example.engine.media.MediaCues.plan(listOf(layer), listOf(picture, sound)), 100, HashSet()) { pcm }.single()
            val out = ShortArray(600)
            com.example.engine.AudioMath.mixChunk(out, IntArray(600), 0, 600, null, 0f, null, 0f, false, listOf(fx))
            fx.samples === pcm && fx.offset == 100 && fx.length == 200 && out[199].toInt() == 0 && out[300].toInt() == 500 && out[402].toInt() == 0
        }
        check("an imported voice drives the mouth only inside its window") {
            val layer = OverlayLayer(type = "media", media = "hit", startSec = 1f, endSec = 2f, drives = "narration")
            val drive = com.example.engine.media.SoundDrive
            val sounds = drive.wanted(com.example.engine.media.MediaCues.plan(listOf(layer), listOf(sound)), emptySet())
            val pcm = ShortArray(12000) { if ((it / 2) % 10 < 5) 8000 else -8000 }
            val heard = drive.analyze(sounds, 3000, emptySet()) { pcm }
            heard != null && heard.amplitudeAt(1.5f) > 0.9f && heard.amplitudeAt(0.5f) == 0f && heard.amplitudeAt(2.5f) == 0f
        }
        check("the step grid rewrites only the token it touches") {
            val grid = com.example.engine.audio.PatternGrid
            val c4 = grid.rows("", 4).first { it.note == "C4" }
            val put = grid.toggle("E4 . | . .", 2, c4)
            put == "E4 . | C4 ." && grid.toggle(put, 2, c4) == "E4 . | . ." && grid.toggle("", 1, c4) == ". C4 . . . . . ."
        }
        check("a video frame is chosen by time and a seek only when it helps") {
            val index = com.example.engine.media.VideoFrameIndex.of(
                longArrayOf(0, 100_100, 33_367, 66_733, 133_467, 166_833), booleanArrayOf(true, false, false, false, true, false))
            index.indexAt(1f / 30f) == 1 && index.indexAt(9f) == 5 && index.seekFrom(1, 2) == -1 &&
                index.seekFrom(0, 5) == 4 && index.seekFrom(4, 2) == 0
        }
        check("a video's sound plays like an imported sound and a silent one does not") {
            val clip = com.example.data.MediaItem("clip", com.example.data.MediaItem.VIDEO, "c.mp4", "/p/c.mp4", 640, 360, 5f, true)
            val layer = OverlayLayer(type = "media", media = "clip", startSec = 1f, endSec = 3f, trimSec = 0.5f)
            val sounds = com.example.engine.media.MediaCues.plan(listOf(layer), listOf(clip))
            sounds.size == 1 && sounds[0].trimSec == 0.5f && sounds[0].lengthSec == 2f &&
                com.example.engine.media.MediaCues.plan(listOf(layer), listOf(clip.copy(hasSound = false))).isEmpty()
        }
        check("a sound plays faster and backwards, and colour is left alone until asked") {
            val ramp = ShortArray(2000) { (it / 2).toShort() }
            val back = com.example.engine.media.SoundShaping.shape(ramp, 1000, 0.2f, 0.3f, 1f, true, 0f, 0f)
            val fast = com.example.engine.media.SoundShaping.shape(ramp, 1000, 0f, 0.4f, 2f, false, 0f, 0f)
            back.size == 600 && back[0].toInt() == 499 && back[598].toInt() == 200 && fast.size == 800 &&
                com.example.engine.media.ColorAdjust.of(0f, 1f, 1f) == null &&
                com.example.engine.media.ColorAdjust.of(0f, 1f, 0f)!!.rows()[0] == 0.2126f
        }
        check("a drawing is added from text and its rows edit it") {
            val s = DocStore(base, codec)
            val placed = s.applyText("{\"script\":{\"overlayLayers\":[{\"type\":\"path\",\"d\":\"M0.2 0.5 L0.8 0.5\",\"startSec\":0,\"endSec\":2,\"repeat\":{\"count\":3,\"dy\":0.1}}]}}")
            val layer = s.state.project.script.overlayLayers.singleOrNull()
            placed is ApplyResult.Applied && layer != null && layer.repeat?.count == 3 &&
                DrawingItems.rows(0, layer).any { it.path.last() == "strokeWidth" && it.valueIn(s.state) is J.Num }
        }
        check("a drawing's geometry fills, strokes and reveals") {
            val flat = com.example.engine.draw.PathGeometry.flatten("M0.1 0.1 L0.9 0.1 L0.9 0.9 L0.1 0.9 Z", null, 100, 100)
            val mesh = com.example.engine.draw.PathGeometry.mesh(flat, 2f, true, 0.25f)
            flat.length > 319f && flat.length < 321f && mesh.fillTriangles.size == 12 && mesh.strokeContours.isNotEmpty() &&
                com.example.engine.draw.PathGeometry.parse("M0 0 X").error != null
        }
        check("erasing part of a drawing is one undo step") {
            val s = DocStore(base, codec)
            s.applyText("{\"script\":{\"overlayLayers\":[{\"type\":\"path\",\"d\":\"M0.1 0.5 L0.9 0.5\",\"startSec\":0,\"endSec\":2}]}}")
            val before = s.state.project.script.overlayLayers.single()
            val cut = com.example.engine.draw.PathEdit.erase(before, floatArrayOf(500f, 1000f), 30f, 1000f, 2000f)!!
            val applied = s.update { st ->
                st.copy(project = st.project.copy(script = st.project.script.copy(overlayLayers = listOf(cut))))
            }
            val after = s.state.project.script.overlayLayers.single().d
            applied is ApplyResult.Applied && com.example.engine.draw.PathGeometry.parse(after!!).subs.size == 2 &&
                s.undo() is ApplyResult.Applied && s.state.project.script.overlayLayers.single().d == before.d
        }
        return Result(total, failures)
    }
}
