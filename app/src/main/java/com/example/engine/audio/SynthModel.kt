package com.example.engine.audio

import kotlinx.serialization.Serializable

/**
 * Sound and music as data (docs/L4_DESIGN.md section 2). Every field has a default. Values outside what the maths
 * can use are clamped by the renderer; unknown words degrade with a warning (I4).
 */
@Serializable
data class SynthRecipe(
    val id: String = "",
    /** Seconds of output; 0 or less means "as long as the voices". */
    val len: Double = 0.0,
    val seed: Int = 1,
    val voices: List<SynthVoice> = emptyList(),
    val delay: SynthDelay? = null
)

@Serializable
data class SynthVoice(
    /** sine, triangle, saw, square or noise. */
    val wave: String = "sine",
    /** A note name (C4, F#3, Bb2) or a frequency in Hz written as a number. */
    val note: String = "A4",
    val at: Double = 0.0,
    val dur: Double = 0.5,
    /** Attack seconds, decay seconds, sustain level 0..1, release seconds (the last part of [dur]). */
    val adsr: List<Double> = listOf(0.005, 0.1, 0.7, 0.1),
    val gain: Double = 0.5,
    /** -1 left, 0 centre, 1 right. The centre plays both sides at full level, like a mono imported clip. */
    val pan: Double = 0.0,
    val slideTo: String? = null,
    val filter: SynthFilter? = null,
    val lfo: SynthLfo? = null
)

/** type: low, high or band. */
@Serializable
data class SynthFilter(val type: String = "low", val hz: Double = 2000.0, val q: Double = 0.707)

/** target: pitch (depth in semitones), gain (depth 0..1) or cutoff (depth in octaves). */
@Serializable
data class SynthLfo(val target: String = "pitch", val hz: Double = 5.0, val depth: Double = 0.3)

@Serializable
data class SynthDelay(val time: Double = 0.25, val feedback: Double = 0.35, val mix: Double = 0.35)

@Serializable
data class SynthMusic(
    val id: String = "",
    val bpm: Double = 100.0,
    val bars: Int = 4,
    val seed: Int = 1,
    val tracks: List<SynthTrack> = emptyList()
)

/**
 * [pattern] is one token per eighth note: a note, a chord joined by + (C4+E4+G4) or a dot for a rest. The pattern
 * repeats until the bars are full. The note replaces the pitch of the recipe's first voice; the other voices keep
 * their interval to it.
 */
@Serializable
data class SynthTrack(val recipe: String = "", val pattern: String = "", val gain: Double = 1.0, val pan: Double = 0.0)

/**
 * When a cue plays: a number of seconds, or any text the writer used ("@intro", "@intro+0.5"). The text is kept
 * as written, so the document reads back exactly; [SynthCues] resolves it against the script's markers. In JSON this
 * is a bare number or a string (CueTimeSerializer).
 */
@Serializable(with = CueTimeSerializer::class)
data class CueTime(val sec: Double = 0.0, val ref: String? = null)

/** One placement on the timeline: a recipe id or a music id (recipe wins when both are written). [gain] is 0 to 1. */
@Serializable
data class SynthCue(val recipe: String = "", val music: String = "", val at: CueTime = CueTime(), val gain: Double = 1.0)

/** The `audio` section of the document: the project's own sounds and music by id, and when they play. */
@Serializable
data class SynthBank(
    val recipes: List<SynthRecipe> = emptyList(),
    val music: List<SynthMusic> = emptyList(),
    val cues: List<SynthCue> = emptyList()
)

/** Guards, not creative limits: each is named in a warning when it is hit. */
object SynthLimits {
    const val SAMPLE_RATE = 44100
    const val MAX_VOICES_AT_ONCE = 32
    const val MAX_VOICES_PER_RECIPE = 512
    const val MAX_RECIPE_SEC = 30.0
    const val MAX_MUSIC_SEC = 600.0
}

object SynthNotes {
    private val SEMITONE = mapOf('C' to 0, 'D' to 2, 'E' to 4, 'F' to 5, 'G' to 7, 'A' to 9, 'B' to 11)

    /** Hz of a note name or a plain number; null when it is neither. A4 = 440, equal temperament. */
    fun hz(note: String): Double? {
        val s = note.trim()
        if (s.isEmpty()) return null
        if (s[0].isDigit()) return s.toDoubleOrNull()?.takeIf { it > 0.0 && it < 1e9 }
        var semi = SEMITONE[s[0].uppercaseChar()] ?: return null
        var i = 1
        while (i < s.length && (s[i] == '#' || s[i] == 'b')) {
            semi += if (s[i] == '#') 1 else -1
            i++
        }
        val octave = s.substring(i).toIntOrNull() ?: return null
        if (octave < -1 || octave > 10) return null
        return 440.0 * StrictMath.pow(2.0, ((octave - 4) * 12 + semi - 9) / 12.0)
    }
}
