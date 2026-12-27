package com.example

import com.example.data.MediaItem
import com.example.data.OverlayLayer
import com.example.engine.AudioReactSource
import com.example.engine.EnvelopeMath
import com.example.engine.MouthShape
import com.example.engine.doc.MediaItems
import com.example.engine.media.MediaCues
import com.example.engine.media.MediaRules
import com.example.engine.media.SoundDrive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** L4.7b: imported sounds that drive the mouth and the audio reactions, the pure part. */
class SoundDriveTest {
    private val rate = 44100
    private val voice = MediaItem("say", MediaItem.AUDIO, "say.wav", "/p/say.wav", durationSec = 1f)
    private val picture = MediaItem("map", MediaItem.IMAGE, "map.png", "/p/map.png", 400, 200)
    private val silent = MediaItem("mute", MediaItem.VIDEO, "m.mp4", "/p/m.mp4", 640, 360, 5f, false)
    private val library = listOf(voice, picture, silent)

    /** One second of a 220 Hz tone as interleaved stereo. */
    private val tone = ShortArray(rate * 2) { (8000 * Math.sin(2 * Math.PI * 220 * (it / 2) / rate)).toInt().toShort() }

    private fun layer(start: Float, drives: String = "narration", end: Float = start + 1f) =
        OverlayLayer(id = "v", type = "media", media = "say", startSec = start, endSec = end, drives = drives)

    private fun analyze(vararg layers: OverlayLayer, react: Set<Int> = emptySet(), pcm: ShortArray = tone): SoundDrive.Result? =
        SoundDrive.analyze(SoundDrive.wanted(MediaCues.plan(layers.toList(), library), react), rate, react) { pcm }

    private fun near(label: String, expected: Float, actual: Float, tolerance: Float = 0.02f) =
        assertTrue("$label: expected $expected, got $actual", kotlin.math.abs(expected - actual) <= tolerance)

    @Test
    fun theFramerSeparatesSilenceVowelsAndHiss() {
        val framer = EnvelopeMath.Framer(3000)
        repeat(1500) { framer.add(0.0) }
        repeat(1500) { framer.add(0.5 * Math.sin(2 * Math.PI * 50 * it / 3000.0)) }
        repeat(1500) { framer.add(if (it % 2 == 0) 0.5 else -0.5) }
        val r = framer.finish()
        assertEquals(45, r.envelope.size)
        near("silent", 0f, r.envelope[5])
        near("the tone, scaled by the louder hiss", 0.84f, r.envelope[22])
        assertEquals(MouthShape.CLOSED, r.mouthShapes[5])
        assertEquals(MouthShape.WIDE, r.mouthShapes[22])
        assertEquals(MouthShape.NARROW, r.mouthShapes[37])
        near("seconds", 1.5f, r.durationSec)
    }

    @Test
    fun aVoiceIsHeardOnlyInItsWindowOnTheTimelinesOwnFrames() {
        val r = analyze(layer(1.015f))!!
        near("before", 0f, r.amplitudeAt(0.9f))
        near("inside", 1f, r.amplitudeAt(1.5f))
        near("after", 0f, r.amplitudeAt(2.2f))
        assertEquals(MouthShape.WIDE, r.shapeAt(1.5f))
        assertEquals(MouthShape.CLOSED, r.shapeAt(0.5f))
        // frame 30 covers 1.0 to 1.033 s: silent for its first 15 ms, so quieter than a full one
        assertTrue("part frame ${r.envelope[30]} < ${r.envelope[33]}", r.envelope[30] < r.envelope[33])
        near("ends in silence", 0f, r.envelope.last())
    }

    @Test
    fun aQuietRecordingMovesTheMouthAsFarAndAMutedOneNotAtAll() {
        near("quiet", 1f, analyze(layer(0f).copy(gain = 0.2f))!!.amplitudeAt(0.5f))
        near("muted", 0f, analyze(layer(0f).copy(gain = 0f))!!.amplitudeAt(0.5f))
    }

    @Test
    fun theVoiceIsAnalysedAsItIsHeard() {
        val fast = analyze(layer(0f, end = 1f).copy(speed = 2f))!!
        near("playing", 1f, fast.amplitudeAt(0.25f))
        near("the file is used up after half a second", 0f, fast.amplitudeAt(0.75f))
        val faded = analyze(layer(0f).copy(fadeIn = 1f))!!
        assertTrue("fades in", faded.amplitudeAt(0.1f) < faded.amplitudeAt(0.9f) - 0.3f)
    }

    @Test
    fun theNarrationKeepsItsOwnValuesAndTheLouderOneWins() {
        val r = analyze(layer(1f))!!
        val narration = FloatArray(90) { if (it < 30) 0.5f else 0.2f }
        val shapes = IntArray(90) { MouthShape.MID }
        val (envelope, mouth) = r.merge(narration, shapes)
        assertEquals(90, envelope.size)
        near("narration before", 0.5f, envelope[10])
        near("voice over narration", 1f, envelope[45])
        assertEquals(MouthShape.WIDE, mouth[45])
        near("narration after", 0.2f, envelope[75])
        assertEquals(MouthShape.MID, mouth[75])
        // no narration at all: the voice is the whole envelope
        val (alone, aloneShapes) = r.merge(FloatArray(0), IntArray(0))
        assertEquals(r.envelope.size, alone.size)
        assertEquals(MouthShape.CLOSED, aloneShapes[0])
        // an old project with an envelope but no mouth classes
        near("no classes", 0.5f, r.merge(narration, IntArray(0)).first[10])
    }

    @Test
    fun aMusicSoundMovesOnlyTheMusicReactions() {
        val music = AudioReactSource.MUSIC
        assertTrue("nothing reacts to music", analyze(layer(1f, "music")) == null)
        val r = analyze(layer(1f, "music"), react = setOf(music))!!
        assertTrue("no mouth", !r.hasVoice)
        val narration = FloatArray(3) { 0.1f }
        assertTrue("same arrays", r.merge(narration, IntArray(3)).first === narration)
        val bands = r.wrap(null)!!
        near("music inside", 1f, bands.level(music, 0, 1, 1.6), 0.1f)
        near("music before", 0f, bands.level(music, 0, 1, 0.5))
        near("music after", 0f, bands.level(music, 0, 1, 2.5))
        near("not the narration", 0f, bands.level(AudioReactSource.NARRATION, 0, 1, 1.6))
    }

    @Test
    fun theReactionsHearTheLouderOfTheAnalysisAndTheVoice() {
        val narration = AudioReactSource.NARRATION
        val base = object : AudioReactSource {
            override fun level(source: Int, band: Int, preset: Int, timeSec: Double) = 0.3f
        }
        val bands = analyze(layer(1f), react = setOf(narration))!!.wrap(base)!!
        near("base alone", 0.3f, bands.level(narration, 0, 1, 0.5))
        near("voice on top", 1f, bands.level(narration, 0, 1, 1.6), 0.1f)
        assertTrue("no react, no band analysis", analyze(layer(1f))!!.wrap(base) === base)
    }

    @Test
    fun onlyASoundCanDriveAndUnknownValuesMoveNothing() {
        assertTrue("default", analyze(layer(0f, "none")) == null)
        assertTrue("unknown", analyze(layer(0f, "voice")) == null)
        fun warnings(l: OverlayLayer) = MediaRules.findings(listOf(l), library) { false }.map { it.message }
        assertTrue("fine", warnings(layer(0f)).isEmpty())
        assertTrue("unknown", warnings(layer(0f, "voice")).single().startsWith("Unknown media drives"))
        for (id in listOf("map", "mute")) {
            assertTrue(id, warnings(layer(0f).copy(media = id)).single().startsWith("drives needs a sound"))
        }
        fun hasRow(id: String) = MediaItems.rows(0, layer(0f).copy(media = id), library).any { it.path.last() == "drives" }
        assertTrue("rows", hasRow("say") && !hasRow("map") && !hasRow("mute"))
    }
}
