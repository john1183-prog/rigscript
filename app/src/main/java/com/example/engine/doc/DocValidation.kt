package com.example.engine.doc

import com.example.engine.Finding
import com.example.engine.ScriptValidator
import com.example.engine.Severity
import com.example.engine.audio.SynthCues
import com.example.engine.audio.sounds
import com.example.engine.ValidationReport

/**
 * What the validator says about a document state (V3, L1.5). The one place that decides which facts the validator is given (the
 * sound effect ids, whether narration and music exist, the transcript): the editor, the import and the AI patch used to carry
 * three copies of this call.
 */
object DocValidation {
    fun report(state: DocState): ValidationReport {
        val p = state.project
        val clips = p.soundEffects.map { it.id }.toSet()
        val report = ScriptValidator.report(
            p.script, clips + p.audio.sounds().keys,
            p.audioFilePath != null, p.backgroundMusic.musicFilePath != null, p.transcript, p.media
        )
        val cueWarnings = SynthCues.plan(emptyList(), clips, p.audio, p.script.markers).warnings
        if (cueWarnings.isEmpty()) return report
        return ValidationReport(report.findings + cueWarnings.map {
            Finding("audio-cue", Severity.WARNING, it, "Give every audio cue an existing recipe or music id and a time in seconds or a defined @marker.")
        })
    }

    fun warnings(state: DocState): List<String> = report(state).warnings.map { it.message }
}
