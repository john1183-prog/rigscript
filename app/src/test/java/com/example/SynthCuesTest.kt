package com.example

import com.example.engine.SoundEffectCue
import com.example.engine.audio.CueTime
import com.example.engine.audio.SynthBank
import com.example.engine.audio.SynthCache
import com.example.engine.audio.SynthCue
import com.example.engine.audio.SynthCues
import com.example.engine.audio.SynthMusic
import com.example.engine.audio.SynthRecipe
import com.example.engine.audio.SynthRender
import com.example.engine.audio.SynthSongs
import com.example.engine.audio.SynthTrack
import com.example.engine.audio.SynthVoice
import com.example.engine.doc.DocJson
import com.example.engine.doc.DocState
import com.example.engine.doc.Sections
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** V3 L4.2b: cues by name. */
class SynthCuesTest {
    private val beep = SynthRecipe("beep", voices = listOf(SynthVoice("square", "A4", dur = 0.1)))
    private val bed = SynthMusic("bed", bpm = 120.0, bars = 1, tracks = listOf(SynthTrack("beep", "C4 . E4 .")))
    private val bank = SynthBank(
        listOf(beep), listOf(bed),
        listOf(SynthCue(music = "bed", at = CueTime(ref = "@intro+0.5")), SynthCue("beep", at = CueTime(3.5), gain = 9.0))
    )
    private val markers = mapOf("intro" to 1.0f)

    @Test
    fun anImportedClipWinsOverARecipeAndUnknownNamesStayForTheOldWarning() {
        val cues = listOf(SoundEffectCue(1f, "beep", 0.5f), SoundEffectCue(2f, "nothing", 1f))
        val plan = SynthCues.plan(cues, emptySet(), SynthBank(listOf(beep)), emptyMap())
        assertEquals(listOf("nothing"), plan.clipCues.map { it.clipId })
        assertEquals(1, plan.placements.size)
        assertEquals(0.5f.toString(), plan.placements[0].volume.toString())
        val owned = SynthCues.plan(cues, setOf("beep"), SynthBank(listOf(beep)), emptyMap())
        assertEquals(2, owned.clipCues.size)
        assertEquals(0, owned.placements.size)
    }

    @Test
    fun documentCuesResolveMarkersAndSayWhatCannotPlay() {
        val plan = SynthCues.plan(emptyList(), emptySet(), bank, markers)
        assertEquals(listOf("bed", "beep"), plan.placements.map { it.id })
        assertEquals(1.5f.toString(), plan.placements[0].timeSec.toString())
        assertEquals("gain is clamped", 1f.toString(), plan.placements[1].volume.toString())
        assertTrue(plan.warnings.isEmpty())
        val bad = bank.copy(cues = listOf(SynthCue("ghost"), SynthCue(), SynthCue("beep", at = CueTime(ref = "@none"))))
        val refused = SynthCues.plan(emptyList(), emptySet(), bad, markers)
        assertEquals(0, refused.placements.size)
        assertEquals(3, refused.warnings.size)
    }

    @Test
    fun theRenderIsTheSameSamplesAtTheRightPlaceAndSharedBetweenRepeats() {
        val twice = bank.copy(cues = bank.cues + SynthCue("beep", at = CueTime(4.0)))
        val plan = SynthCues.plan(emptyList(), emptySet(), twice, markers)
        val warnings = ArrayList<String>()
        val out = SynthCues.render(plan.placements, twice, SynthCache(), warnings)
        assertEquals(3, out.size)
        assertEquals(66150 * 2, out[0].startSample)
        assertTrue(out[0].samples.contentEquals(SynthSongs.render(bed, mapOf("beep" to beep)).samples))
        assertTrue(out[1].samples.contentEquals(SynthRender.render(beep).samples))
        assertTrue("one render for both", out[1].samples === out[2].samples)
        assertTrue(warnings.isEmpty())
    }

    @Test
    fun cueTimesReadBackFromTheDocumentExactlyAsWritten() {
        val codec = Fixtures.docCodec()
        val start = DocState(com.example.data.ProjectDef(id = "cue", projectName = "cues", lastModifiedMs = 1L))
        val tree = DocJson.parse("""{"cues":[{"recipe":"a","at":2.5},{"music":"b","at":"@intro"}]}""")
        val state = codec.decode(start, Sections.AUDIO, tree)
        assertEquals(listOf(CueTime(2.5), CueTime(ref = "@intro")), state.project.audio.cues.map { it.at })
        assertTrue(DocJson.equal(tree, codec.encode(state, Sections.AUDIO, true)))
    }
}
