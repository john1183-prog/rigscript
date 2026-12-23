package com.example.engine.audio

import com.example.engine.AudioMath

/** Music cues: note patterns played with recipes, mixed once and limited once. */
object SynthSongs {
    private const val SR = SynthLimits.SAMPLE_RATE

    fun render(music: SynthMusic, recipes: Map<String, SynthRecipe>): SynthPcm {
        val warnings = ArrayList<String>()
        val name = "music '${music.id}'"
        val bpm = (if (music.bpm.isNaN()) 100.0 else music.bpm).coerceIn(20.0, 400.0)
        val step = 30.0 / bpm
        var seconds = music.bars.coerceAtLeast(0) * 8.0 * step
        if (seconds > SynthLimits.MAX_MUSIC_SEC) {
            warnings.add("$name: cut at ${SynthLimits.MAX_MUSIC_SEC.toInt()} s")
            seconds = SynthLimits.MAX_MUSIC_SEC
        }
        val steps = (seconds / step + 1e-9).toInt()
        val frames = (seconds * SR).toInt()
        val out = DoubleArray(frames * 2)
        // How many notes are still ringing, for the voices-at-once guard across tracks.
        val ringing = java.util.PriorityQueue<Int>()
        class Hit(val start: Int, val track: Int, val note: String)
        val hits = ArrayList<Hit>()
        for ((t, track) in music.tracks.withIndex()) {
            if (recipes[track.recipe] == null) { warnings.add("$name: no recipe '${track.recipe}', track skipped"); continue }
            val tokens = track.pattern.split(' ', '\n', '\t', '|').filter { it.isNotEmpty() }
            if (tokens.isEmpty()) continue
            for (i in 0 until steps) {
                val token = tokens[i % tokens.size]
                if (token == ".") continue
                for (note in token.split('+')) hits.add(Hit((i * step * SR).toInt(), t, note))
            }
        }
        hits.sortWith(compareBy<Hit> { it.start }.thenBy { it.track })
        // One render per (track, note): a pattern repeats the same few notes. A track's cache is its own because
        // its noise is seeded by the song's seed and the track.
        val cache = HashMap<Pair<Int, String>, DoubleArray?>()
        var cached = 0L
        for (hit in hits) {
            val track = music.tracks[hit.track]
            val recipe = recipes.getValue(track.recipe)
            val key = hit.track to hit.note
            var clip = cache[key]
            if (clip == null && key !in cache) {
                val hz = SynthNotes.hz(hit.note)
                val base = recipe.voices.firstOrNull()?.let { SynthNotes.hz(it.note) }
                if (hz == null) warnings.add("$name: unknown note '${hit.note}', skipped")
                if (hz != null && base != null) {
                    clip = SynthRender.sum(
                        recipe.copy(seed = SynthRender.noiseSeed(music.seed, hit.track)), hz / base, warnings
                    )
                }
                // Beyond this many samples (about 80 MB) a note is rendered again instead of kept.
                if (clip == null || cached + clip.size <= 10_000_000L) {
                    cache[key] = clip
                    cached += clip?.size ?: 0
                }
            }
            if (clip == null) continue
            while (ringing.isNotEmpty() && ringing.peek()!! <= hit.start) ringing.poll()
            val voices = recipe.voices.size.coerceIn(1, SynthLimits.MAX_VOICES_AT_ONCE)
            if (ringing.size + voices > SynthLimits.MAX_VOICES_AT_ONCE) {
                warnings.add("$name: more than ${SynthLimits.MAX_VOICES_AT_ONCE} voices at once, some notes are silent")
                continue
            }
            repeat(voices) { ringing.add(hit.start + clip.size / 2) }
            val gain = if (track.gain.isNaN()) 0.0 else track.gain.coerceIn(0.0, 8.0)
            val pan = if (track.pan.isNaN()) 0.0 else track.pan.coerceIn(-1.0, 1.0)
            val left = gain * minOf(1.0, 1.0 - pan)
            val right = gain * minOf(1.0, 1.0 + pan)
            val from = hit.start * 2
            var j = 0
            while (j + 1 < clip.size && from + j + 1 < out.size) {
                out[from + j] += clip[j] * left
                out[from + j + 1] += clip[j + 1] * right
                j += 2
            }
        }
        val pcm = ShortArray(out.size) { AudioMath.limitToShort(SynthRender.toInt(out[it])) }
        return SynthPcm(pcm, warnings.distinct())
    }
}

/** Rendered recipes kept by value (equal recipes share one render), least recently used dropped beyond the budget. */
class SynthCache(private val budgetBytes: Long = 20L * 1024 * 1024) {
    private val entries = LinkedHashMap<Any, SynthPcm>(16, 0.75f, true)
    var bytes = 0L
        private set

    @Synchronized
    fun get(recipe: SynthRecipe): SynthPcm = keep(recipe) { SynthRender.render(recipe) }

    /** A song depends on itself and on the recipes its tracks name, nothing else. */
    @Synchronized
    fun music(song: SynthMusic, recipes: Map<String, SynthRecipe>): SynthPcm =
        keep(song to song.tracks.map { recipes[it.recipe] }) { SynthSongs.render(song, recipes) }

    private fun keep(key: Any, render: () -> SynthPcm): SynthPcm {
        entries[key]?.let { return it }
        val pcm = render()
        val size = pcm.samples.size * 2L
        if (size <= budgetBytes) {
            entries[key] = pcm
            bytes += size
            val oldest = entries.values.iterator()
            while (bytes > budgetBytes && oldest.hasNext()) {
                bytes -= oldest.next().samples.size * 2L
                oldest.remove()
            }
        }
        return pcm
    }
}
