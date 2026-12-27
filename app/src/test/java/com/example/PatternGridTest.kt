package com.example

import com.example.engine.audio.PatternGrid
import com.example.engine.audio.SynthBank
import com.example.engine.audio.SynthMusic
import com.example.engine.audio.SynthRecipe
import com.example.engine.audio.SynthSongs
import com.example.engine.audio.SynthTrack
import com.example.engine.audio.SynthVoice
import com.example.engine.doc.SoundItems
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** L4.7c: the step grid as a view of a track's pattern text. */
class PatternGridTest {
    private fun row(note: String, pattern: String = "", octave: Int = 4) =
        PatternGrid.rows(pattern, octave).first { it.note == note }

    @Test
    fun aTapAddsAndRemovesOnlyItsOwnToken() {
        val written = "C4 .  E4+G4 . | C4 .\n. ."
        assertEquals("C4 .  E4+G4 . | C4 C4\n. .", PatternGrid.toggle(written, 5, row("C4")))
        assertEquals("C4 .  E4+G4+C4 . | C4 .\n. .", PatternGrid.toggle(written, 2, row("C4")))
        assertEquals("C4 .  E4 . | C4 .\n. .", PatternGrid.toggle(written, 2, row("G4")))
        assertEquals(". .  E4+G4 . | C4 .\n. .", PatternGrid.toggle(written, 0, row("C4")))
        assertEquals(written, PatternGrid.toggle(PatternGrid.toggle(written, 7, row("A#4")), 7, row("A#4")))
        assertEquals(written, PatternGrid.toggle(written, -1, row("C4")))
    }

    @Test
    fun oneNameOfAPitchTogglesAnother() {
        assertEquals(".", PatternGrid.toggle("Db4", 0, row("C#4")))
        assertEquals(".", PatternGrid.toggle("440", 0, row("A4")))
        // a token that is no note is kept
        assertEquals("boom+C4", PatternGrid.toggle("boom", 0, row("C4")))
    }

    @Test
    fun thePatternGrowsAndShrinksByWholeBars() {
        assertEquals(". . C4 . . . . .", PatternGrid.toggle("", 2, row("C4")))
        assertEquals("C4 . E4 . . . . . . C4 . . . . . .", PatternGrid.toggle("C4 . E4", 9, row("C4")))
        assertEquals(1, PatternGrid.bars(""))
        assertEquals(". . . . . . . .", PatternGrid.addBar(""))
        assertEquals("C4 . . . . . . . . . . . . . . .", PatternGrid.addBar("C4"))
        assertEquals(3, PatternGrid.bars(PatternGrid.addBar(PatternGrid.addBar("C4"))))
        assertEquals("C4 . . . . . . .", PatternGrid.removeBar(PatternGrid.addBar("C4 . . . . . . .")))
        assertEquals("C4 . .", PatternGrid.removeBar("C4 . ."))
    }

    @Test
    fun theRowsShowTheOctaveAndEveryUsedPitch() {
        val rows = PatternGrid.rows("C2 . G5+Db4 .", 4)
        assertEquals(14, rows.size)
        assertEquals("G5", rows.first().note)
        assertEquals("C2", rows.last().note)
        assertTrue("Db4 is the C#4 row", rows.none { it.note == "Db4" })
        assertTrue(PatternGrid.has(PatternGrid.steps("C2 . G5+Db4 ."), 2, rows.first { it.note == "C#4" }))
        assertEquals(2, PatternGrid.octaveOf(". C2 E4"))
        assertEquals(4, PatternGrid.octaveOf(". . ."))
    }

    @Test
    fun theGridAndTheRendererReadTheSamePattern() {
        val recipe = SynthRecipe("p", voices = listOf(SynthVoice(note = "C4", dur = 0.05, gain = 0.5)))
        fun render(pattern: String) = SynthSongs.render(
            SynthMusic("m", bpm = 120.0, bars = 1, tracks = listOf(SynthTrack("p", pattern))), mapOf("p" to recipe)
        ).samples
        val made = PatternGrid.toggle("", 4, row("E4"))
        val samples = render(made)
        val stepFrames = 44100 / 4
        fun loud(step: Int) = (0 until 500).any { samples[(step * stepFrames + it) * 2].toInt() != 0 }
        assertTrue("step 4 sounds", loud(4) && !loud(0) && !loud(5))
        // the track row the grid writes through is the text box's own
        val def = SoundItems.track(0, 0, listOf("p")).first { it.pointer.endsWith("/pattern") }
        assertEquals("/audio/music/0/tracks/0/pattern", def.pointer)
        assertEquals(1, SoundItems.addMusic(SynthBank()).music.size)
    }
}
