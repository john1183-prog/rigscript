package com.example

import com.example.data.ProjectDef
import com.example.engine.doc.ApplyResult
import com.example.engine.doc.DocState
import com.example.engine.doc.DocStore
import com.example.engine.doc.ProjectDoc
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * V3 gate G8 (launch safety), L1.5: a project that an older version stored, or one that says nothing at all, opens in the document
 * store and every view of it works (the full text, the lean text, a typed change, undo). No Room change is involved: the store sits
 * above the same projectJson, and a field that a stored project lacks takes its default.
 */
class DocLaunchSafetyTest {
    private val codec = Fixtures.docCodec()

    private fun opened(project: ProjectDef): DocStore {
        val s = DocStore(DocState(ProjectDef(id = "none", lastModifiedMs = 0L)), codec)
        s.load(DocState(project))
        return s
    }

    private fun everyViewWorks(project: ProjectDef) {
        val s = opened(project)
        assertEquals(project, s.state.project)
        assertTrue(s.applyText(ProjectDoc.text(s.state, codec, lean = false)) is ApplyResult.Unchanged)
        assertTrue(s.applyText(ProjectDoc.text(s.state, codec, lean = true)) is ApplyResult.Unchanged)
        val before = s.state.project.appearance.boneColor
        val r = s.update { it.copy(project = it.project.copy(appearance = it.project.appearance.copy(boneColor = before + 1L))) }
        assertTrue(r is ApplyResult.Applied)
        assertTrue(s.undo() is ApplyResult.Applied)
        assertEquals(before, s.state.project.appearance.boneColor)
        assertEquals(project, s.state.project)
    }

    @Test
    fun anOldStoredProjectOpensAndEveryViewOfItWorks() = everyViewWorks(Fixtures.projectDef(Fixtures.legacyJson("project_def")))

    @Test
    fun aProjectThatSaysNothingIsAllDefaultsAndWorks() = everyViewWorks(Fixtures.projectDef("{}"))
}
