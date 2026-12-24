package com.example.engine.audio

import com.example.engine.AudioMath
import com.example.engine.MarkerPrePass
import com.example.engine.ScriptMarkers
import com.example.engine.SoundEffectCue

/** One synthesized sound on the timeline; [music] says which list [id] belongs to. */
data class SynthPlacement(val timeSec: Float, val id: String, val music: Boolean, val volume: Float)

/**
 * [clipCues] are the script's cues that are not synthesized (imported clips, and unknown names, which the export
 * reports as before); [placements] are the synthesized ones; [warnings] say what will not play.
 */
data class SynthPlan(val clipCues: List<SoundEffectCue>, val placements: List<SynthPlacement>, val warnings: List<String>)

/** Every sound a name can reach: the presets, then the project's own recipes, which win over a preset of the same id. */
fun SynthBank.sounds(): Map<String, SynthRecipe> = LinkedHashMap<String, SynthRecipe>().also { all ->
    for (r in SynthPresets.ALL) all[r.id] = r
    for (r in recipes) all[r.id] = r
}

/**
 * Cues by name (L4.2b), shared by preview and export. A script event's `soundEffect` names an imported clip first,
 * then a recipe of the project, then a
 * preset (L4.3). The document's `audio.cues` place recipes and music by seconds or by marker.
 */
object SynthCues {

    fun plan(cues: List<SoundEffectCue>, clipIds: Set<String>, bank: SynthBank, markers: Map<String, Float>): SynthPlan {
        val recipes = bank.sounds()
        val music = bank.music.associateBy { it.id }
        val clipCues = ArrayList<SoundEffectCue>()
        val placements = ArrayList<SynthPlacement>()
        val warnings = LinkedHashSet<String>()
        for (cue in cues) {
            if (cue.clipId !in clipIds && cue.clipId in recipes) {
                placements.add(SynthPlacement(cue.timeSec, cue.clipId, false, volume(cue.volumeMultiplier.toDouble())))
            } else {
                clipCues.add(cue)
            }
        }
        for ((i, cue) in bank.cues.withIndex()) {
            val where = "audio cue ${i + 1}"
            val isMusic = cue.recipe.isBlank()
            val id = if (isMusic) cue.music else cue.recipe
            if (id.isBlank()) { warnings.add("$where: names no recipe and no music, skipped"); continue }
            if (if (isMusic) id !in music else id !in recipes) {
                warnings.add("$where: no ${if (isMusic) "music" else "recipe"} '$id', skipped")
                continue
            }
            val time = seconds(cue.at, markers)
            if (time == null) { warnings.add("$where: cannot read the time '${cue.at.ref}' (a number or a defined @marker), skipped"); continue }
            placements.add(SynthPlacement(time, id, isMusic, volume(cue.gain)))
        }
        placements.sortBy { it.timeSec }
        return SynthPlan(clipCues, placements, warnings.toList())
    }

    /** The cue's time in seconds (never below 0), or null when it cannot be read. */
    fun seconds(at: CueTime, markers: Map<String, Float>): Float? {
        val ref = at.ref
        val t = if (ref == null) at.sec.toFloat()
        else ref.trim().toFloatOrNull() ?: ScriptMarkers.parseRef(ref)?.let { ScriptMarkers.resolve(it, markers) }
        return if (t == null || !t.isFinite()) null else maxOf(0f, t)
    }

    private fun volume(v: Double): Float = if (v.isNaN()) 0f else v.coerceIn(0.0, 1.0).toFloat()

    /**
     * The placements as mixer effects (interleaved stereo at 44.1 kHz), each sound rendered once however often it is
     * placed. Renderer warnings (unknown note or wave, a guard hit) are added to [warnings].
     */
    fun render(
        placements: List<SynthPlacement>, bank: SynthBank, cache: SynthCache, warnings: MutableList<String>
    ): List<AudioMath.PlacedEffect> {
        val recipes = bank.sounds()
        val music = bank.music.associateBy { it.id }
        val songs = HashMap<String, SynthPcm?>()
        val out = ArrayList<AudioMath.PlacedEffect>(placements.size)
        val said = LinkedHashSet<String>()
        for (p in placements) {
            val pcm = if (p.music) {
                songs.getOrPut(p.id) { music[p.id]?.let { cache.music(it, recipes) } }
            } else {
                recipes[p.id]?.let { cache.get(it) }
            } ?: continue
            said.addAll(pcm.warnings)
            val start = (p.timeSec.toDouble() * SynthLimits.SAMPLE_RATE).toInt().coerceAtLeast(0) * 2
            out.add(AudioMath.PlacedEffect(start, pcm.samples, p.volume))
        }
        warnings.addAll(said)
        return out
    }
}
