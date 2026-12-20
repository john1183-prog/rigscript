package com.example

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * V3 L1.5, invariant I13: the document store is the only writer of project, amplitude and app state. The view model's flows are
 * projections that one listener fills; every control, the editor, the AI patch, undo and the imports go through the store. This
 * reads the source and fails when a second writer appears, so the next change cannot quietly bring back a second source of truth.
 */
class DocSingleWriterTest {
    private fun source(relative: String): File {
        val roots = listOfNotNull(System.getProperty("repo.root")?.let { File(it) }, File("."), File(".."), File("../.."))
        for (r in roots) for (prefix in listOf("app/", "")) {
            val f = File(r, prefix + relative)
            if (f.isFile) return f
        }
        throw AssertionError("source not found: $relative")
    }

    private val viewModel: String by lazy { source("src/main/java/com/example/viewmodel/MainViewModel.kt").readText(Charsets.UTF_8) }

    private fun count(text: String, needle: String): Int {
        var n = 0
        var i = text.indexOf(needle)
        while (i >= 0) { n++; i = text.indexOf(needle, i + needle.length) }
        return n
    }

    private fun only(needle: String, expected: Int, why: String) =
        assertEquals("\"$needle\" must appear $expected time(s) in MainViewModel: $why", expected, count(viewModel, needle))

    @Test
    fun theFlowsAreWrittenByTheStoresListenerAlone() {
        val how = "route the change through docStore (updateActive, docStore.update, applyPatch, applySectionText)"
        only("_activeProject.value =", 1, how)
        only("_activeProject.update", 0, how)
        only("_amplitudeSettings.value =", 1, how)
        only("_amplitudeSettings.update", 0, how)
        only("_appSettings.value =", 1, how)
        only("_scriptText.value =", 1, "the editor draft belongs to the EditorPresenter, whose listener publishes it")
        only("_scriptText.update", 0, "the editor draft belongs to the EditorPresenter")
    }

    @Test
    fun aProjectIsSavedFromTheStoreAndNewProjectsAreCreatedBesideIt() {
        // persistNow (the store's project), createProject (a new project, not yet open) and the one-time envelope migration of loadProject
        only("repo.saveProject(", 3, "save docStore.state.project in persistNow, never a copy of the project that a screen holds")
        assertTrue(viewModel.contains("val project = docStore.state.project"))
    }

    @Test
    fun noScreenWritesAProject() {
        val ui = source("src/main/java/com/example/ui/editor/EditorScreen.kt").parentFile.parentFile
        assertNotNull(ui)
        val offenders = ui.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { f -> val t = f.readText(Charsets.UTF_8); t.contains("saveProject(") || t.contains("projectDao") || t.contains("DocStore(") }
            .map { it.name }.toList()
        assertTrue("a screen writes a project or builds its own store: $offenders", offenders.isEmpty())
    }
}
