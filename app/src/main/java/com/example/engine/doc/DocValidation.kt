package com.example.engine.doc

import com.example.engine.ScriptValidator
import com.example.engine.ValidationReport

/**
 * What the validator says about a document state (V3, L1.5). The one place that decides which facts the validator is given (the
 * sound effect ids, whether narration and music exist, the transcript): the editor, the import and the AI patch used to carry
 * three copies of this call.
 */
object DocValidation {
    fun report(state: DocState): ValidationReport {
        val p = state.project
        return ScriptValidator.report(
            p.script, p.soundEffects.map { it.id }.toSet(),
            p.audioFilePath != null, p.backgroundMusic.musicFilePath != null, p.transcript
        )
    }

    fun warnings(state: DocState): List<String> = report(state).warnings.map { it.message }
}
