package com.example

import com.example.data.ProjectDef
import com.example.engine.doc.AiPatch
import com.example.engine.doc.DocState
import com.example.engine.doc.DocStore
import com.example.engine.doc.DocValidation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** V3 L1.5: the AI's patch as one change of the document: one apply, one undo step, no new validator warning, the script rules. */
class AiPatchTest {
    private val codec = Fixtures.docCodec()

    private val script = """{"version":"1.0","markers":{"turn":6},
        "events":[{"timeSec":0,"pose":"stand_straight"},{"timeSec":3,"pose":"explain","duration":0.6},{"timeSec":8,"pose":"celebrate"}],
        "blinkEvents":[2.5,7],
        "overlayLayers":[{"id":"t1","type":"text","text":"HELLO","startSec":1,"endSec":3,"slot":"upper"}]}"""

    private fun store() = DocStore(DocState(ProjectDef(id = "p-1", projectName = "First", script = Fixtures.scriptFromText(script), lastModifiedMs = 1L)), codec)

    private fun run(s: DocStore, patch: String) = AiPatch.apply(s, patch, DocValidation::warnings)

    private fun refused(o: AiPatch.Outcome): List<String> {
        assertTrue("expected Refused", o is AiPatch.Outcome.Refused)
        return (o as AiPatch.Outcome.Refused).errors
    }

    @Test
    fun aPatchIsOneChangeAndOneUndoStep() {
        val s = store()
        val o = run(s, """[
            {"op":"replace","path":"/events/1/pose","value":"point_right"},
            {"op":"add","path":"/events/-","value":{"timeSec":9.5,"pose":"wave"}},
            {"op":"add","path":"/markers/end","value":9}]""")
        assertTrue(o is AiPatch.Outcome.Applied)
        assertEquals(3, (o as AiPatch.Outcome.Applied).opCount)
        assertEquals(1L, s.revision)
        assertEquals(1, s.undoDepth)
        assertEquals("point_right", s.state.project.script.events[1].pose)
        assertEquals(4, s.state.project.script.events.size)
        assertEquals(9f, s.state.project.script.markers["end"]!!, 0.0001f)
        s.undo()
        assertEquals("explain", s.state.project.script.events[1].pose)
        assertEquals(3, s.state.project.script.events.size)
        s.redo()
        assertEquals(4, s.state.project.script.events.size)
    }

    @Test
    fun aPatchThatAddsAValidatorWarningChangesNothing() {
        val s = store()
        val e = refused(run(s, """[{"op":"replace","path":"/events/1/pose","value":"no_such_pose"}]"""))
        assertTrue(e.toString(), e[0].contains("would add") && e.size >= 2)
        assertEquals(0L, s.revision)
        assertEquals("explain", s.state.project.script.events[1].pose)
        assertEquals(0, s.undoDepth)
    }

    @Test
    fun aWarningThatWasAlreadyThereIsNotNew() {
        val s = DocStore(DocState(ProjectDef(id = "p-1", projectName = "First", lastModifiedMs = 1L,
            script = Fixtures.scriptFromText("""{"events":[{"timeSec":0,"pose":"no_such_pose"},{"timeSec":3,"pose":"explain"}]}"""))), codec)
        assertTrue(DocValidation.warnings(s.state).isNotEmpty())
        val o = run(s, """[{"op":"replace","path":"/events/1/pose","value":"wave"}]""")
        assertTrue(o.toString(), o is AiPatch.Outcome.Applied)
        assertTrue((o as AiPatch.Outcome.Applied).warningsAfter >= 1)
    }

    @Test
    fun theScriptRulesStillHold() {
        val s = store()
        assertTrue(refused(run(s, """[{"op":"replace","path":"/events","value":[]}]"""))[0].contains("not the whole list"))
        assertTrue(refused(run(s, """[{"op":"add","path":"/events/9","value":{"timeSec":1}}]"""))[0].contains("out of range"))
        assertTrue(refused(run(s, "not a patch"))[0].contains("not valid JSON"))
        assertEquals(0L, s.revision)
    }

    @Test
    fun aMergeObjectAndAPatchThatChangesNothing() {
        val s = store()
        val m = run(s, """{"markers":{"turn":7}}""")
        assertTrue(m.toString(), m is AiPatch.Outcome.Applied)
        assertEquals(7f, s.state.project.script.markers["turn"]!!, 0.0001f)
        val same = run(s, """[{"op":"replace","path":"/events/1/pose","value":"explain"}]""")
        assertTrue(same.toString(), same is AiPatch.Outcome.Unchanged)
        assertEquals(1L, s.revision)
    }

    @Test
    fun aPatchMayAddressTheDocumentPathsToo() {
        val s = store()
        val o = run(s, """[{"op":"replace","path":"/appearance/boneColor","value":4294901760}]""")
        assertTrue(o.toString(), o is AiPatch.Outcome.Applied)
        assertEquals(4294901760L, s.state.project.appearance.boneColor)
        assertTrue(refused(run(s, """[{"op":"replace","path":"/project/id","value":"x"}]"""))[0].contains("read-only"))
    }
}
