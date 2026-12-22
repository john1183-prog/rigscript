package com.example

import com.example.data.AnimScript
import com.example.data.ProjectDef
import com.example.engine.doc.AiPatch
import com.example.engine.doc.ApplyResult
import com.example.engine.doc.DocStore
import com.example.engine.doc.DocState
import com.example.engine.doc.HistoryText
import com.example.engine.doc.J
import com.example.engine.doc.Op
import com.example.engine.doc.Origin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** V3 L2.3, the pure side of the Live console: the history lines, the jump to a step, and what the console's patches may do. */
class LiveConsoleTest {
    private val base = DocState(ProjectDef(id = "live", projectName = "Live", script = AnimScript.DEMO, lastModifiedMs = 1L))
    private fun store() = DocStore(base, Fixtures.docCodec())
    private fun rename(s: DocStore, name: String) = s.update { it.copy(project = it.project.copy(projectName = name)) }
    private val none: (DocState) -> List<String> = { emptyList() }

    @Test
    fun aLineNamesTheFieldAndItsValue() {
        assertEquals("appearance/x = 2", HistoryText.line(listOf(Op.replace(listOf("appearance", "x"), J.num(2)))))
        assertEquals("removed script/events/1", HistoryText.line(listOf(Op.remove(listOf("script", "events", "1")))))
        assertEquals("added script/events/2 = {...}", HistoryText.line(listOf(Op.add(listOf("script", "events", "2"), J.EMPTY_OBJ))))
        assertEquals("script = [0 items]", HistoryText.line(listOf(Op.replace(listOf("script"), J.EMPTY_ARR))))
        val long = HistoryText.line(listOf(Op.replace(listOf("transcript"), J.Str("a".repeat(100) + "\n"))))
        assertTrue(long, long.length < 50 && long.endsWith("...\""))
    }

    @Test
    fun aLargerStepNamesThePlacesOnce() {
        val ops = (0 until 5).map { Op.replace(listOf("appearance", "f$it"), J.num(it)) } + Op.replace(listOf("appearance", "f0"), J.num(9))
        assertEquals("6 changes: appearance/f0, appearance/f1, appearance/f2 and 2 more", HistoryText.line(ops))
    }

    @Test
    fun theViewListsNewestFirstAndTheNextRedoFirst() {
        val s = store()
        for (n in listOf("a", "b", "c")) rename(s, n)
        s.undo(); s.undo()
        val v = s.historyView()
        assertEquals(1, v.undoDepth)
        assertEquals(2, v.redoDepth)
        assertEquals(listOf("project/name = \"a\""), v.done.map { it.text })
        assertEquals(listOf("project/name = \"b\"", "project/name = \"c\""), v.undone.map { it.text })
        assertEquals(Origin.CONTROL, v.done[0].origin)
    }

    @Test
    fun theViewIsCutAtTheLimitButCountsEveryStep() {
        val s = store()
        for (i in 1..40) rename(s, "n$i")
        val v = s.historyView(limit = 30)
        assertEquals(30, v.done.size)
        assertEquals(40, v.undoDepth)
        assertEquals("project/name = \"n40\"", v.done[0].text)
    }

    @Test
    fun aJumpWalksBothWaysAndStopsAtTheEnds() {
        val s = store()
        for (n in listOf("a", "b", "c", "d")) rename(s, n)
        assertTrue(s.stepTo(1) is ApplyResult.Applied)
        assertEquals("a", s.state.project.projectName)
        assertTrue(s.stepTo(3) is ApplyResult.Applied)
        assertEquals("c", s.state.project.projectName)
        assertTrue(s.stepTo(3) is ApplyResult.Unchanged)
        s.stepTo(99)
        assertEquals("d", s.state.project.projectName)
        s.stepTo(-1)
        assertEquals(base, s.state)
    }

    @Test
    fun aSettingsObjectIsNeverReadAsAnEmptyScript() {
        for (text in listOf("""{"appearance":{"characterScale":0.5}}""", """{"script":{"events":[]}}""", """{"evnts":[]}""")) {
            val s = store()
            assertTrue(text, s.applySectionText("script", text) is ApplyResult.Refused)
            assertEquals(text, base, s.state)
        }
        val s = store()
        assertTrue(s.applySectionText("script", """{"events":[],"note":"x"}""") is ApplyResult.Applied)
        assertTrue(s.applySectionText("script", "{}") !is ApplyResult.Refused)
    }

    @Test
    fun aMergeObjectMayNameSections() {
        val s = store()
        val o = AiPatch.apply(s, """{"appearance":{"characterScale":0.5},"transcript":"hi"}""", none)
        assertTrue(o is AiPatch.Outcome.Applied)
        assertEquals(0.5f, s.state.project.appearance.characterScale)
        assertEquals("hi", s.state.project.transcript)
        assertEquals(1, s.undoDepth)
    }

    @Test
    fun aMergeStillCannotReplaceAWholeScriptListOrRemoveASection() {
        for (patch in listOf("""{"events":[]}""", """{"script":{"events":[]}}""", """{"appearance":null}""")) {
            val s = store()
            assertTrue(patch, AiPatch.apply(s, patch, none) is AiPatch.Outcome.Refused)
            assertEquals(patch, base, s.state)
        }
    }

    @Test
    fun newWarningsRefuseAStrictPatchOnlyAndAreNamedAsTheOneObstacle() {
        val patch = """[{"op":"replace","path":"/markers/probe","value":1}]"""
        val warn: (DocState) -> List<String> = { if (it.project.script.markers.containsKey("probe")) listOf("probe is odd") else emptyList() }
        val s = store()
        val strict = AiPatch.apply(s, patch, warn)
        assertTrue(strict is AiPatch.Outcome.Refused && strict.onlyWarnings)
        assertEquals(base, s.state)
        val loose = AiPatch.apply(s, patch, warn, strict = false)
        assertTrue(loose is AiPatch.Outcome.Applied && loose.warningsAfter == 1)
        val broken = AiPatch.apply(s, "[{", warn, strict = false)
        assertTrue(broken is AiPatch.Outcome.Refused && !broken.onlyWarnings)
    }
}
