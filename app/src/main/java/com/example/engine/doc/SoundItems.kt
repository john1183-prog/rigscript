package com.example.engine.doc

import com.example.engine.audio.SynthBank
import com.example.engine.audio.SynthPresets
import com.example.engine.audio.sounds
import com.example.engine.audio.SynthCue
import com.example.engine.audio.SynthDelay
import com.example.engine.audio.SynthFilter
import com.example.engine.audio.SynthLfo
import com.example.engine.audio.SynthMusic
import com.example.engine.audio.SynthRecipe
import com.example.engine.audio.SynthTrack
import com.example.engine.audio.SynthVoice

/**
 * The item schema of the `audio` section (V3, L4.2c, the one extension the registry needs): the rows of one sound, voice,
 * track or cue, addressed under its list index, so the registry's controls edit them like any setting. Also the list
 * actions of the Sounds tab, pure functions of the bank. Ids are not rows: other items refer to them, so they are
 * changed in the JSON.
 */
object SoundItems {
    private val WAVES = listOf("sine", "triangle", "saw", "square", "noise")
    private val FILTERS = listOf("low", "high", "band")
    private val TARGETS = listOf("pitch", "gain", "cutoff")

    private class Rows<T>(private val base: String, private val group: String, private val item: (SynthBank) -> T?, private val blank: T) {
        val out = ArrayList<SettingDef>()

        private fun add(key: String, type: SettingType, label: String, min: Double?, max: Double?, step: Double?, unit: String?,
                        choices: List<String>?, help: String?, get: (T) -> Any?) {
            out += SettingDef("$base/$key".split("/"), type, label, group, min, max, step, unit, choices, false, true, help) { s ->
                get(item(s.project.audio) ?: blank)
            }
        }

        fun num(key: String, label: String, min: Double, max: Double, step: Double, unit: String? = null, get: (T) -> Double) =
            add(key, SettingType.FLOAT, label, min, max, step, unit, null, null, get)

        fun int(key: String, label: String, min: Int, max: Int, get: (T) -> Int) =
            add(key, SettingType.INT, label, min.toDouble(), max.toDouble(), 1.0, null, null, null, get)

        fun text(key: String, label: String, help: String? = null, get: (T) -> String) =
            add(key, SettingType.TEXT, label, null, null, null, null, null, help, get)

        fun choice(key: String, label: String, choices: List<String>, get: (T) -> String) =
            add(key, SettingType.CHOICE, label, null, null, null, null, choices, null, get)
    }

    fun recipe(i: Int): List<SettingDef> = Rows("audio/recipes/$i", "Sound", { it.recipes.getOrNull(i) }, SynthRecipe()).apply {
        num("len", "Length (0 = as long as the voices)", 0.0, 30.0, 0.05, "s") { it.len }
        int("seed", "Noise seed", 0, 999) { it.seed }
    }.out

    fun delay(i: Int): List<SettingDef> = Rows("audio/recipes/$i/delay", "Echo", { it.recipes.getOrNull(i)?.delay }, SynthDelay()).apply {
        num("time", "Echo time", 0.01, 1.0, 0.01, "s") { it.time }
        num("feedback", "Echo feedback", 0.0, 0.9, 0.01) { it.feedback }
        num("mix", "Echo level", 0.0, 1.0, 0.01) { it.mix }
    }.out

    private fun voiceAt(i: Int, j: Int): (SynthBank) -> SynthVoice? = { it.recipes.getOrNull(i)?.voices?.getOrNull(j) }

    fun voice(i: Int, j: Int): List<SettingDef> = Rows("audio/recipes/$i/voices/$j", "Voice", voiceAt(i, j), SynthVoice()).apply {
        choice("wave", "Wave", WAVES) { it.wave }
        text("note", "Note", "A name like C4 or F#3, or a number of Hz") { it.note }
        num("at", "Starts at", 0.0, 10.0, 0.01, "s") { it.at }
        num("dur", "Duration", 0.01, 10.0, 0.01, "s") { it.dur }
        num("adsr/0", "Attack", 0.001, 2.0, 0.001, "s") { it.adsr.getOrElse(0) { 0.005 } }
        num("adsr/1", "Decay", 0.001, 2.0, 0.001, "s") { it.adsr.getOrElse(1) { 0.1 } }
        num("adsr/2", "Sustain level", 0.0, 1.0, 0.01) { it.adsr.getOrElse(2) { 0.7 } }
        num("adsr/3", "Release", 0.001, 4.0, 0.001, "s") { it.adsr.getOrElse(3) { 0.1 } }
        num("gain", "Level", 0.0, 1.0, 0.01) { it.gain }
        num("pan", "Left or right", -1.0, 1.0, 0.05) { it.pan }
        text("slideTo", "Slide to note", "Empty for no slide") { it.slideTo ?: "" }
    }.out

    fun filter(i: Int, j: Int): List<SettingDef> =
        Rows("audio/recipes/$i/voices/$j/filter", "Filter", { voiceAt(i, j)(it)?.filter }, SynthFilter()).apply {
            choice("type", "Filter", FILTERS) { it.type }
            num("hz", "Cutoff", 40.0, 16000.0, 10.0, "Hz") { it.hz }
            num("q", "Resonance", 0.1, 20.0, 0.1) { it.q }
        }.out

    fun lfo(i: Int, j: Int): List<SettingDef> =
        Rows("audio/recipes/$i/voices/$j/lfo", "Wobble", { voiceAt(i, j)(it)?.lfo }, SynthLfo()).apply {
            choice("target", "Wobble moves", TARGETS) { it.target }
            num("hz", "Wobble speed", 0.1, 40.0, 0.1, "Hz") { it.hz }
            num("depth", "Wobble depth", 0.0, 12.0, 0.05) { it.depth }
        }.out

    fun music(i: Int): List<SettingDef> = Rows("audio/music/$i", "Music", { it.music.getOrNull(i) }, SynthMusic()).apply {
        num("bpm", "Tempo", 40.0, 240.0, 1.0, "bpm") { it.bpm }
        int("bars", "Bars", 1, 64) { it.bars }
        int("seed", "Noise seed", 0, 999) { it.seed }
    }.out

    fun track(i: Int, j: Int, recipeIds: List<String>): List<SettingDef> =
        Rows("audio/music/$i/tracks/$j", "Track", { it.music.getOrNull(i)?.tracks?.getOrNull(j) }, SynthTrack()).apply {
            choice("recipe", "Instrument", recipeIds) { it.recipe }
            text("pattern", "Pattern", "One token per eighth note: C4, C4+E4, or a dot for a rest") { it.pattern }
            num("gain", "Level", 0.0, 2.0, 0.01) { it.gain }
            num("pan", "Left or right", -1.0, 1.0, 0.05) { it.pan }
        }.out

    /** A cue names a sound or a piece of music; the row offered is the one in use. */
    fun cue(i: Int, bank: SynthBank): List<SettingDef> = Rows("audio/cues/$i", "Cue", { it.cues.getOrNull(i) }, SynthCue()).apply {
        val c = bank.cues.getOrNull(i) ?: SynthCue()
        if (c.recipe.isBlank()) choice("music", "Music", bank.music.map { it.id }) { it.music }
        else choice("recipe", "Sound", bank.sounds().keys.toList()) { it.recipe }
        text("at", "Plays at", "Seconds, or a marker like @intro") { it.at.ref ?: it.at.sec.toString().removeSuffix(".0") }
        num("gain", "Level", 0.0, 1.0, 0.01) { it.gain }
    }.out

    // ---------------------------------------------------------------------------------------------------- list actions

    /** [stem], or stem2, stem3 ... so that no sound and no music has it already. */
    fun freshId(bank: SynthBank, stem: String): String {
        val used = (bank.recipes.map { it.id } + bank.music.map { it.id }).toSet()
        if (stem !in used) return stem
        var n = 2
        while ("$stem$n" in used) n++
        return "$stem$n"
    }

    fun addRecipe(b: SynthBank) = b.copy(recipes = b.recipes + SynthRecipe(freshId(b, "sound"), voices = listOf(SynthVoice(dur = 0.4, gain = 0.3))))

    fun copyRecipe(b: SynthBank, i: Int) =
        b.recipes.getOrNull(i)?.let { b.copy(recipes = b.recipes + it.copy(id = freshId(b, it.id.ifBlank { "sound" }))) } ?: b

    /** A preset copied into the project keeps its name, so the copy is what that name plays from then on. */
    fun copyPreset(b: SynthBank, id: String): SynthBank {
        val preset = SynthPresets.ALL.firstOrNull { it.id == id }
        return if (preset == null || b.recipes.any { it.id == id }) b else b.copy(recipes = b.recipes + preset)
    }

    fun removeRecipe(b: SynthBank, i: Int) = b.copy(recipes = b.recipes.without(i))

    private fun SynthBank.withRecipe(i: Int, change: (SynthRecipe) -> SynthRecipe) =
        recipes.getOrNull(i)?.let { r -> copy(recipes = recipes.toMutableList().also { it[i] = change(r) }) } ?: this

    private fun SynthBank.withVoice(i: Int, j: Int, change: (SynthVoice) -> SynthVoice) = withRecipe(i) { r ->
        r.voices.getOrNull(j)?.let { v -> r.copy(voices = r.voices.toMutableList().also { it[j] = change(v) }) } ?: r
    }

    fun addVoice(b: SynthBank, i: Int) = b.withRecipe(i) { it.copy(voices = it.voices + (it.voices.lastOrNull() ?: SynthVoice(gain = 0.3))) }
    fun removeVoice(b: SynthBank, i: Int, j: Int) = b.withRecipe(i) { it.copy(voices = it.voices.without(j)) }
    fun toggleDelay(b: SynthBank, i: Int) = b.withRecipe(i) { it.copy(delay = if (it.delay == null) SynthDelay() else null) }
    fun toggleFilter(b: SynthBank, i: Int, j: Int) = b.withVoice(i, j) { it.copy(filter = if (it.filter == null) SynthFilter() else null) }
    fun toggleLfo(b: SynthBank, i: Int, j: Int) = b.withVoice(i, j) { it.copy(lfo = if (it.lfo == null) SynthLfo() else null) }

    /** A new piece plays the first sound; with no sound yet, one is made for it. */
    fun addMusic(b: SynthBank): SynthBank {
        val base = if (b.recipes.isEmpty()) addRecipe(b) else b
        val song = SynthMusic(freshId(base, "music"), tracks = listOf(SynthTrack(base.recipes.first().id, "C4 . E4 . G4 . E4 .")))
        return base.copy(music = base.music + song)
    }

    fun removeMusic(b: SynthBank, i: Int) = b.copy(music = b.music.without(i))

    private fun SynthBank.withMusic(i: Int, change: (SynthMusic) -> SynthMusic) =
        music.getOrNull(i)?.let { m -> copy(music = music.toMutableList().also { it[i] = change(m) }) } ?: this

    fun addTrack(b: SynthBank, i: Int) =
        b.withMusic(i) { it.copy(tracks = it.tracks + SynthTrack(b.recipes.firstOrNull()?.id ?: "pluck", "C3 . . . G3 . . .")) }

    fun removeTrack(b: SynthBank, i: Int, j: Int) = b.withMusic(i) { it.copy(tracks = it.tracks.without(j)) }

    fun addCue(b: SynthBank, id: String, music: Boolean, atSec: Float): SynthBank {
        val at = com.example.engine.audio.CueTime(Math.round(atSec.coerceAtLeast(0f) * 100f) / 100.0)
        val cue = if (music) SynthCue(music = id, at = at, gain = 0.3) else SynthCue(recipe = id, at = at)
        return b.copy(cues = b.cues + cue)
    }

    fun removeCue(b: SynthBank, i: Int) = b.copy(cues = b.cues.without(i))

    private fun <T> List<T>.without(i: Int) = if (i in indices) filterIndexed { k, _ -> k != i } else this
}
