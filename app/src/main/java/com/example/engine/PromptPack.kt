package com.example.engine

import com.example.data.MediaItem
import com.example.engine.audio.SynthPresets

/**
 * The prompt pack (WP4.2): everything the AI that writes the script should be given, as one clipboard text. Pure code: the view
 * model reads the assets, the envelope and the project and hands the pieces here.
 *
 * Order: the base prompt (`assets/prompt/system_prompt.txt`), an optional dialect (WP4.3: the tools and anti-patterns of one style),
 * this project's sound effect library (the text of the old "Prompt" button, unchanged), suggested beats from [OnsetDetector], the
 * transcript, short output rules. A section with nothing to say is left out; with every option off the result equals the old
 * "Prompt" button's text. Suggested beats are only suggestions: the AI may declare any of them in `markers` and use "@name" as a time.
 */
object PromptPack {
    const val MAX_SUGGESTED_MARKERS = 16
    const val MAX_TRANSCRIPT_CHARS = 100_000

    data class Dialect(val id: String, val text: String) { val title: String get() = id.replace('_', ' ') }

    data class Options(
        val dialect: Dialect? = null,
        val includeMarkers: Boolean = true,
        val includeTranscript: Boolean = true,
        val includeReminders: Boolean = true,
        /** L2.5: append the Settings Sheet so the AI may change settings, and say how to reply. Off by default. */
        val appControl: Boolean = false
    )

    /**
     * The sounds `soundEffect` may name: imported clips and the project's own recipes (L4.2c). Leading blank line
     * included: this is appended to the base prompt.
     */
    fun sfxSection(ids: List<String>, recipeIds: List<String> = emptyList(), musicIds: List<String> = emptyList()): String {
        val all = (ids + recipeIds).filter { it.isNotBlank() }.distinct()
        val builtIn = "\n\nBUILT-IN SOUNDS (valid for soundEffect and audio cues in every project): " + SynthPresets.IDS.joinToString()
        val library = builtIn +
            if (all.isEmpty()) "\n\nTHIS PROJECT'S SOUND EFFECT LIBRARY: nothing beyond the built-in sounds and recipes you define yourself."
            else "\n\nTHIS PROJECT'S SOUND EFFECT LIBRARY (valid for soundEffect, as are built-in sounds and recipes you define yourself): " + all.joinToString()
        val songs = musicIds.filter { it.isNotBlank() }.distinct()
        return if (songs.isEmpty()) library else library + "\nMUSIC this project already has (for audio cues): " + songs.joinToString()
    }

    /** The imported pictures and sounds a `media` layer may name (L4.4); empty when there are none. */
    fun mediaSection(library: List<MediaItem>): String {
        val items = library.filter { it.id.isNotBlank() }
        if (items.isEmpty()) return ""
        return "\n\nPICTURES, SOUNDS AND VIDEOS imported in this project (place one with an overlay layer of type \"media\", media = its id): " +
            items.joinToString(", ") {
                val seconds = Math.round(it.durationSec * 10f) / 10f
                if (it.kind == MediaItem.AUDIO) "${it.id} (sound, $seconds s)"
                else if (it.kind == MediaItem.VIDEO)
                    "${it.id} (video, ${it.width}x${it.height}, $seconds s, ${if (it.hasSound) "with sound" else "silent"})"
                else "${it.id} (picture, ${it.width}x${it.height})"
            }
    }

    /** The strongest [MAX_SUGGESTED_MARKERS] onsets in time order, named b1, b2, ... */
    fun markerSuggestions(onsets: List<Onset>): List<Pair<String, Float>> =
        onsets.sortedByDescending { it.strength }.take(MAX_SUGGESTED_MARKERS).sortedBy { it.timeSec }
            .mapIndexed { i, o -> "b${i + 1}" to o.timeSec }

    fun markersSection(onsets: List<Onset>): String {
        val s = markerSuggestions(onsets)
        if (s.isEmpty()) return ""
        return "\n\nSUGGESTED BEATS (optional): moments where the narration has a strong onset, found by the app. You may declare any of them " +
            "in the top-level \"markers\" object, for example {\"b1\": 3.2}, and then write \"@b1\" instead of a number for a time. " +
            "Skip the ones that do not fit the text. Seconds: " + s.joinToString(", ") { (n, t) -> n + " " + Transcript.time(t) }
    }

    fun transcriptSection(cues: List<Transcript.Cue>): String {
        if (cues.isEmpty()) return ""
        val lines = ArrayList<String>(); var used = 0
        for (c in cues) {
            val line = Transcript.format(listOf(c))
            if (used + line.length > MAX_TRANSCRIPT_CHARS) break
            lines += line; used += line.length + 1
        }
        val omitted = cues.size - lines.size
        return "\n\nTRANSCRIPT (the narration with times as minutes:seconds; time the script to it and keep every event and overlay inside the narration):\n" +
            lines.joinToString("\n") + if (omitted > 0) "\n(... $omitted more lines omitted)" else ""
    }

    fun appControlSection(settingsSheet: String): String =
        if (settingsSheet.isBlank()) "" else "\n\nAPP CONTROL: you may also change the app settings listed in the sheet below, and only those. " +
            "Change what the request needs and nothing else. Send settings as a merge object holding only the values you change, " +
            "never as a whole document.\n\n" + settingsSheet.trim()

    fun reminders(appControl: Boolean = false): String {
        val shape = if (!appControl) "reply with ONE JSON object only (no markdown fence, no comments, no text around it)"
        else "for a new video reply with the script JSON object; if you also set app settings, add ONE separate merge object after it, " +
            "such as {\"appearance\":{\"characterScale\":0.8}}, each of the two in its own code block (the script goes into the script " +
            "editor and the settings into the Live tab). To change an existing project reply with one patch. No comments and no other text"
        val sounds = "; sounds you define yourself go in the audio merge object, in its own code block after the script"
        return "\n\nOUTPUT RULES: $shape$sounds; use only the fields, ids and values defined above; times are seconds from the start of the " +
            "audio and events stay in time order; use only built-in sounds, ids listed for this project or recipes you define."
    }

    fun build(
        basePrompt: String,
        sfxIds: List<String>,
        onsets: List<Onset>,
        cues: List<Transcript.Cue>,
        options: Options = Options(),
        settingsSheet: String = "",
        recipeIds: List<String> = emptyList(),
        musicIds: List<String> = emptyList(),
        media: List<MediaItem> = emptyList()
    ): String {
        val sb = StringBuilder(basePrompt)
        options.dialect?.let { sb.append("\n\n").append(it.text.trim()) }
        sb.append(sfxSection(sfxIds, recipeIds, musicIds))
        sb.append(mediaSection(media))
        if (options.includeMarkers) sb.append(markersSection(onsets))
        if (options.includeTranscript) sb.append(transcriptSection(cues))
        val control = options.appControl && settingsSheet.isNotBlank()
        if (control) sb.append(appControlSection(settingsSheet))
        if (options.includeReminders) sb.append(reminders(control))
        return sb.toString()
    }
}
