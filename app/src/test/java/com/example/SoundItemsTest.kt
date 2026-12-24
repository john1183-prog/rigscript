package com.example

import com.example.data.ProjectDef
import com.example.engine.audio.SynthBank
import com.example.engine.audio.SynthCues
import com.example.engine.audio.SynthDelay
import com.example.engine.audio.SynthFilter
import com.example.engine.audio.SynthLfo
import com.example.engine.audio.SynthMusic
import com.example.engine.audio.SynthRecipe
import com.example.engine.audio.SynthTrack
import com.example.engine.audio.SynthVoice
import com.example.engine.doc.ApplyResult
import com.example.engine.doc.DocJson
import com.example.engine.doc.DocState
import com.example.engine.doc.DocStore
import com.example.engine.doc.J
import com.example.engine.doc.SettingDef
import com.example.engine.doc.SettingType
import com.example.engine.doc.SoundItems
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier

/** L4.2c: the rows of the Sounds tab and its list actions. */
class SoundItemsTest {
    private val codec = Fixtures.docCodec()

    /** Every optional part present, so every row has something to write into. */
    private fun full(): SynthBank {
        var b = SoundItems.addMusic(SynthBank())
        b = SoundItems.toggleDelay(b, 0)
        b = SoundItems.toggleFilter(b, 0, 0)
        b = SoundItems.toggleLfo(b, 0, 0)
        b = SoundItems.addCue(b, "sound", false, 1.5f)
        return SoundItems.addCue(b, "music", true, 0f)
    }

    private fun rows(b: SynthBank): List<SettingDef> =
        SoundItems.recipe(0) + SoundItems.delay(0) + SoundItems.voice(0, 0) + SoundItems.filter(0, 0) + SoundItems.lfo(0, 0) +
            SoundItems.music(0) + SoundItems.track(0, 0, b.recipes.map { it.id }) + SoundItems.cue(0, b) + SoundItems.cue(1, b)

    private fun store(b: SynthBank) = DocStore(DocState(ProjectDef(id = "p", lastModifiedMs = 1L, audio = b)), codec)

    @Test
    fun everyRowWritesItsValueAndOneUndoPutsItBack() {
        val bank = full()
        for (d in rows(bank)) {
            val s = store(bank)
            val before = d.valueIn(s.state)
            val v: J = when {
                d.choices != null -> J.Str(d.choices!!.last())
                d.type == SettingType.TEXT -> J.Str("7")
                d.type == SettingType.INT -> J.num(3)
                else -> J.num((d.min!! + d.step!!).toFloat())
            }
            if (DocJson.equal(v, before)) continue
            val r = s.set(d.pointer, v)
            assertTrue("${d.pointer}: ${(r as? ApplyResult.Refused)?.errors}", r is ApplyResult.Applied)
            val now = d.valueIn(s.state)
            val same = DocJson.equal(v, now) || (v is J.Num && now is J.Num && Math.abs(v.raw.toDouble() - now.raw.toDouble()) < 1e-6)
            assertTrue("${d.pointer}: wrote $v, reads $now", same)
            s.undo()
            assertTrue(d.pointer, DocJson.equal(before, d.valueIn(s.state)))
        }
    }

    @Test
    fun everyFieldOfTheAudioSectionHasARow() {
        fun fields(c: Class<*>) = c.declaredFields.filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic }.map { it.name }.toSet()
        val bank = full()
        val keys = rows(bank).map { it.path.last() }.toSet() + setOf("0", "1", "2", "3").let { "adsr" }
        // ids are changed in the JSON; lists and optional parts have their own rows and buttons
        val elsewhere = setOf("id", "voices", "delay", "filter", "lfo", "tracks", "recipes", "cues")
        for (c in listOf(SynthRecipe::class, SynthDelay::class, SynthVoice::class, SynthFilter::class, SynthLfo::class, SynthMusic::class, SynthTrack::class)) {
            val missing = fields(c.java) - keys - elsewhere
            assertTrue("${c.java.simpleName} has no row for $missing", missing.isEmpty())
        }
    }

    @Test
    fun listActionsKeepIdsApartAndTheCuesPlay() {
        var b = full()
        b = SoundItems.copyRecipe(SoundItems.addRecipe(b), 0)
        assertEquals(listOf("sound", "sound2", "sound3"), b.recipes.map { it.id })
        assertEquals(2, SynthCues.plan(emptyList(), emptySet(), b, emptyMap()).placements.size)
        b = SoundItems.addVoice(SoundItems.removeVoice(b, 1, 0), 1)
        assertEquals(1, b.recipes[1].voices.size)
        b = SoundItems.removeTrack(SoundItems.addTrack(b, 0), 0, 1)
        assertEquals(1, b.music[0].tracks.size)
        assertEquals(b, SoundItems.removeCue(SoundItems.removeRecipe(b, 9), -1))
        assertEquals(0, SoundItems.removeMusic(b, 0).music.size)
    }

    @Test
    fun aListActionIsOneUndoStep() {
        val s = store(SynthBank())
        val r = s.update { it.copy(project = it.project.copy(audio = SoundItems.addMusic(it.project.audio))) }
        assertTrue(r is ApplyResult.Applied)
        assertEquals(1, s.undoDepth)
        s.undo()
        assertEquals(SynthBank(), s.state.project.audio)
    }
}
