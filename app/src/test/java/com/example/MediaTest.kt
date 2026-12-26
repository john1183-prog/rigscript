package com.example

import com.example.data.MediaItem
import com.example.data.OverlayAnimKeyframe
import com.example.data.OverlayLayer
import com.example.data.ProjectDef
import com.example.engine.AudioMath
import com.example.engine.OverlayResolver
import com.example.engine.PromptPack
import com.example.engine.doc.DocState
import com.example.engine.doc.DocStore
import com.example.engine.doc.DocValidation
import com.example.engine.doc.MediaItems
import com.example.engine.doc.Origin
import com.example.engine.media.MediaCues
import com.example.engine.media.MediaGeometry
import com.example.engine.media.MediaRect
import com.example.engine.media.MediaRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** L4.4: imported pictures and sounds on the timeline, the pure part. */
class MediaTest {
    private val picture = MediaItem("map", MediaItem.IMAGE, "map.png", "/p/map.png", 400, 200)
    private val sound = MediaItem("hit", MediaItem.AUDIO, "hit.wav", "/p/hit.wav", durationSec = 2f)
    private val library = listOf(picture, sound)

    private fun layer(media: String, start: Float = 1f, end: Float = 3f) =
        OverlayLayer(id = "l", type = "media", media = media, startSec = start, endSec = end)

    private fun near(label: String, expected: Float, actual: Float, tolerance: Float = 0.01f) =
        assertTrue("$label: expected $expected, got $actual", kotlin.math.abs(expected - actual) <= tolerance)

    private fun rect(label: String, r: MediaRect?, halfW: Float, halfH: Float, u0: Float, v0: Float) {
        assertTrue(label, r != null)
        near("$label halfW", halfW, r!!.halfW); near("$label halfH", halfH, r.halfH)
        near("$label u0", u0, r.u0); near("$label v0", v0, r.v0)
        near("$label u1", 1f - u0, r.u1); near("$label v1", 1f - v0, r.v1)
    }

    @Test
    fun aPictureKeepsItsShapeAndFitsItsBox() {
        // a 400x200 picture on a 1000x2000 frame
        rect("no size: within 0.8 of the frame", MediaGeometry.place(1000, 2000, null, null, 400, 200, "contain"), 400f, 200f, 0f, 0f)
        rect("width only", MediaGeometry.place(1000, 2000, 0.5f, null, 400, 200, "contain"), 250f, 125f, 0f, 0f)
        rect("height only", MediaGeometry.place(1000, 2000, null, 0.1f, 400, 200, "contain"), 200f, 100f, 0f, 0f)
        rect("contain", MediaGeometry.place(1000, 2000, 1f, 1f, 400, 200, "contain"), 500f, 250f, 0f, 0f)
        rect("stretch", MediaGeometry.place(1000, 2000, 1f, 1f, 400, 200, "stretch"), 500f, 1000f, 0f, 0f)
        // cover: the picture is scaled by 10 to 4000x2000, of which the middle quarter of its width shows
        rect("cover", MediaGeometry.place(1000, 2000, 1f, 1f, 400, 200, "cover"), 500f, 1000f, 0.375f, 0f)
        rect("an unknown fit is contain", MediaGeometry.place(1000, 2000, 1f, 1f, 400, 200, "zoom"), 500f, 250f, 0f, 0f)
        assertTrue("no size, nothing", MediaGeometry.place(1000, 2000, 0f, null, 400, 200, "contain") == null)
    }

    @Test
    fun onlySoundsAreHeardAndATrimIsAnOffset() {
        val layers = listOf(layer("map"), layer("hit").copy(trimSec = 0.5f, gain = 0.5f), layer("gone"))
        val sounds = MediaCues.plan(layers, library)
        assertEquals(1, sounds.size)
        val s = sounds[0]
        assertEquals("/p/hit.wav", s.path)
        near("start", 1f, s.startSec); near("trim", 0.5f, s.trimSec); near("length", 2f, s.lengthSec)
        // 2 s of file at 100 frames per second, stereo
        val pcm = ShortArray(400) { 1000 }
        var asked = 0
        val unread = LinkedHashSet<String>()
        val fx = MediaCues.render(sounds + sounds, 100, unread) { asked++; pcm }
        assertEquals(2, fx.size)
        assertEquals("the file is read once", 1, asked)
        assertTrue("no copy of the samples", fx[0].samples === pcm)
        assertEquals(200, fx[0].startSample)
        assertEquals(100, fx[0].offset)
        assertEquals(300, fx[0].length)
        val out = ShortArray(800)
        AudioMath.mixChunk(out, IntArray(800), 0, 800, null, 0f, null, 0f, false, listOf(fx[0]))
        assertEquals("before", 0, out[199].toInt())
        assertEquals("playing at half", 500, out[350].toInt())
        assertEquals("after the file ends", 0, out[500].toInt())
    }

    @Test
    fun aMissingSoundIsReportedOnceAndNothingElseFails() {
        val sounds = MediaCues.plan(listOf(layer("hit"), layer("hit", 3f, 4f)), library)
        val unread = LinkedHashSet<String>()
        assertEquals(0, MediaCues.render(sounds, 100, unread) { null }.size)
        assertEquals(listOf("/p/hit.wav"), unread.toList())
    }

    @Test
    fun fadesAndKeyframesShapeTheVolumeTheSameInAnyChunkSize() {
        val l = layer("hit", 0f, 2f).copy(
            fadeIn = 0.5f, fadeOut = 0.5f,
            anim = listOf(OverlayAnimKeyframe(0.5f, gain = 1f), OverlayAnimKeyframe(0.75f, gain = 0.2f))
        )
        val pcm = ShortArray(400) { 10000 }
        val fx = MediaCues.render(MediaCues.plan(listOf(l), library), 100, LinkedHashSet()) { pcm }
        fun mix(chunk: Int): ShortArray {
            val all = ShortArray(400)
            val part = ShortArray(chunk)
            var at = 0
            while (at < 400) {
                AudioMath.mixChunk(part, IntArray(chunk), at, chunk, null, 0f, null, 0f, false, fx)
                part.copyInto(all, at, 0, minOf(chunk, 400 - at))
                at += chunk
            }
            return all
        }
        val whole = mix(400)
        assertEquals(whole.toList(), mix(7 * 2).toList())
        assertEquals("starts silent", 0, whole[0].toInt())
        near("half way up the fade", 5000f, whole[50].toFloat(), 120f)
        near("full", 10000f, whole[150].toFloat(), 120f)
        near("ducked to 0.2 by the second keyframe, then 0.8 of the way through the fade", 1600f, whole[320].toFloat(), 120f)
        assertTrue("fades out", whole[398].toInt() < 100)
    }

    @Test
    fun aTrimAtARealSampleRateOnlyDeclicksItsEdge() {
        val pcm = ShortArray(44100 * 4) { 1000 }
        val l = layer("hit", 0f, 0.5f).copy(trimSec = 0.5f)
        val fx = MediaCues.render(MediaCues.plan(listOf(l), library), 44100, LinkedHashSet()) { pcm }
        val out = ShortArray(44100)
        AudioMath.mixChunk(out, IntArray(44100), 0, 44100, null, 0f, null, 0f, false, fx)
        assertEquals("starts from silence", 0, out[0].toInt())
        assertEquals("full after 3 ms", 1000, out[2 * 200].toInt())
        near("still full just before the cut", 1000f, out[2 * 21000].toInt().toFloat(), 2f)
        assertTrue("fades into the cut", out[44100 - 2].toInt() < 50)
    }

    @Test
    fun aVolumeAboveOneIsAllowedUpToFour() {
        val s = MediaCues.plan(listOf(layer("hit").copy(gain = 9f)), library)[0]
        near("clamped", 4f, s.gain)
        near("flat", 4f, MediaCues.levelAt(s, 1f))
    }

    @Test
    fun aVideoMadeOfMediaAloneLastsAsLongAsItsLastLayer() {
        near("end", 7.5f, MediaCues.endSec(listOf(layer("map", 0f, 7.5f), OverlayLayer(type = "text", startSec = 0f, endSec = 30f))))
        near("none", 0f, MediaCues.endSec(emptyList()))
    }

    @Test
    fun theResolverCarriesTheIdAndFitAndAppliesTheUsualAnimation() {
        val l = layer("map", 0f, 4f).copy(fit = "cover", width = 1f, height = 1f)
        val at = OverlayResolver.applyParenting(OverlayResolver.resolveTimeBased(listOf(l), 2f), emptyMap())
        assertEquals(1, at.size)
        assertEquals("map", at[0].media)
        assertEquals("cover", at[0].fit)
        near("fully in", 1f, at[0].opacity)
        val entering = OverlayResolver.applyParenting(OverlayResolver.resolveTimeBased(listOf(l), 0.05f), emptyMap())
        assertTrue("fading in", entering[0].opacity < 0.9f)
    }

    @Test
    fun theWarningsNameWhatIsWrong() {
        val layers = listOf(layer("nope"), layer("map").copy(fit = "fill"), layer("hit").copy(trimSec = 5f))
        val messages = MediaRules.findings(layers, library) { it == "/p/map.png" }.map { it.message }
        assertEquals(4, messages.size)
        assertTrue(messages.toString(), messages[0].contains("not in this project"))
        assertTrue(messages.toString(), messages[1].contains("missing from this device") && messages[1].contains("map"))
        assertTrue(messages.toString(), messages[2].contains("fit"))
        assertTrue(messages.toString(), messages[3].contains("trimSec"))
        assertEquals(0, MediaRules.findings(listOf(OverlayLayer(type = "text", startSec = 0f, endSec = 1f)), emptyList()).size)
    }

    private fun store() = DocStore(DocState(ProjectDef(id = "p", lastModifiedMs = 1L, media = library)), Fixtures.docCodec())

    @Test
    fun theLibraryCannotBeWrittenFromTextButLayersCanPlaceFromIt() {
        val s = store()
        val refused = s.applyText("""{"media":[{"id":"evil","filePath":"/etc/x"}]}""")
        assertTrue(refused.toString(), refused is com.example.engine.doc.ApplyResult.Refused)
        assertEquals(library, s.state.project.media)
        val placed = s.applyText("""{"script":{"overlayLayers":[{"type":"media","media":"map","startSec":0,"endSec":2}]}}""")
        assertTrue(placed.toString(), placed is com.example.engine.doc.ApplyResult.Applied)
        assertEquals("a document that leaves media out keeps the library", library, s.state.project.media)
        assertEquals("map", s.state.project.script.overlayLayers[0].media)
        assertEquals(0, DocValidation.report(s.state).findings.count { it.rule == "media" && it.message.contains("not in this project") })
    }

    @Test
    fun aControlEditsOnePlacementAndUndoTakesItBack() {
        val s = store()
        s.update(Origin.CONTROL) { st ->
            st.copy(project = st.project.copy(script = st.project.script.copy(
                overlayLayers = listOf(MediaItems.place(emptyList(), picture, 1f), MediaItems.place(emptyList(), sound, 2f)))))
        }
        val layers = s.state.project.script.overlayLayers
        assertEquals("map1", layers[0].id)
        near("three seconds", 4f, layers[0].endSec)
        near("the sound's length", 4f, layers[1].endSec)
        val pictureRows = MediaItems.rows(0, layers[0], library).map { it.path.last() }
        val soundRows = MediaItems.rows(1, layers[1], library).map { it.path.last() }
        assertTrue(pictureRows.toString(), "width" in pictureRows && "gain" !in pictureRows)
        assertTrue(soundRows.toString(), "gain" in soundRows && "width" !in soundRows)
        for ((i, l) in layers.withIndex()) for (def in MediaItems.rows(i, l, library)) {
            val value = def.valueIn(s.state)
            val result = s.set(def.pointer, value)
            assertTrue("${def.pointer}: $result", result !is com.example.engine.doc.ApplyResult.Refused)
        }
        s.set("/script/overlayLayers/0/width", com.example.engine.doc.J.num(0.9f))
        near("set", 0.9f, s.state.project.script.overlayLayers[0].width!!)
        s.set("/script/overlayLayers/0/width", com.example.engine.doc.J.Null)
        assertTrue("cleared", s.state.project.script.overlayLayers[0].width == null)
        s.undo()
        near("undone", 0.9f, s.state.project.script.overlayLayers[0].width!!)
    }

    @Test
    fun aVideoIsPlacedLikeAPictureAndHeardLikeASound() {
        val clip = MediaItem("clip", MediaItem.VIDEO, "c.mp4", "/p/c.mp4", 640, 360, 5f, hasSound = true)
        val silent = clip.copy(id = "mute", hasSound = false)
        val all = library + clip + silent
        // sound: the video with a track, not the silent one, not the picture
        val sounds = MediaCues.plan(listOf(layer("clip"), layer("mute"), layer("map")), all)
        assertEquals(1, sounds.size)
        assertEquals("/p/c.mp4", sounds[0].path)
        // rows: both where it is and how it sounds
        val rows = MediaItems.rows(0, layer("clip"), all).map { it.path.last() }
        assertTrue(rows.toString(), "width" in rows && "trimSec" in rows && "gain" in rows)
        val placed = MediaItems.place(emptyList(), clip, 2f)
        near("the whole file", 7f, placed.endSec)
        assertTrue("shown", placed.width != null)
        val text = PromptPack.mediaSection(listOf(clip, silent))
        assertTrue(text, text.contains("clip (video, 640x360, 5.0 s, with sound)") && text.contains("mute (video, 640x360, 5.0 s, silent)"))
    }

    @Test
    fun tooManyVideosAtOnceAndATrimPastTheEndAreSaid() {
        val clip = MediaItem("clip", MediaItem.VIDEO, "c.mp4", "", 640, 360, 5f)
        fun at(start: Float, trim: Float = 0f) = layer("clip", start, start + 2f).copy(trimSec = trim)
        assertEquals(1, MediaRules.videosAtOnce(listOf(at(0f), at(2f), at(4f))))            // one after another
        assertEquals(2, MediaRules.videosAtOnce(listOf(at(0f), at(1f), at(3f))))
        assertEquals(1, MediaRules.videosAtOnce(listOf(at(0f), at(0f))))                    // the same moment of one file
        val five = (0 until 5).map { at(0f, it.toFloat() / 10f) }
        assertTrue(MediaRules.findings(five, listOf(clip)).any { "5 videos" in it.message })
        assertTrue(MediaRules.findings(five.take(4), listOf(clip)).isEmpty())
        assertTrue(MediaRules.findings(listOf(at(0f, trim = 5f)), listOf(clip)).any { "trimSec" in it.message })
    }

    @Test
    fun idsComeFromFileNamesAndThePackListsThem() {
        assertEquals("my_map", MediaItems.freshId(emptyList(), "My Map!.PNG"))
        assertEquals("map_2", MediaItems.freshId(library, "map.jpg"))
        assertEquals("media", MediaItems.freshId(library, "???.jpg"))
        val text = PromptPack.mediaSection(library)
        assertTrue(text, text.contains("map (picture, 400x200)") && text.contains("hit (sound, 2.0 s)"))
        assertEquals("", PromptPack.mediaSection(emptyList()))
        assertTrue(PromptPack.build("BASE", emptyList(), emptyList(), emptyList(), media = library).contains("PICTURES, SOUNDS AND VIDEOS"))
    }
}
