package com.example

import com.example.data.ProjectDef
import com.example.engine.doc.ApplyResult
import com.example.engine.doc.DocEvent
import com.example.engine.doc.DocJson
import com.example.engine.doc.DocState
import com.example.engine.doc.DocStore
import com.example.engine.doc.EditorPresenter
import com.example.engine.doc.J
import com.example.engine.doc.ProjectDoc
import com.example.engine.doc.Sections
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * V3 L1.5, gate G5 as pure tests of the editor's presenter: one user action is exactly one apply; a control change reaches the
 * JSON text; a JSON edit reaches the control; invalid JSON changes nothing and keeps the draft (I15); the editor's own change is
 * not echoed back (I14); a change from elsewhere never eats unapplied typing.
 */
class EditorPresenterTest {
    private val codec = Fixtures.docCodec()

    private val script = """{"events":[{"timeSec":0,"pose":"stand_straight"},{"timeSec":3,"pose":"explain"},{"timeSec":6,"pose":"celebrate"}],"markers":{"turn":6}}"""

    private fun base() = DocState(ProjectDef(id = "p-1", projectName = "First", script = Fixtures.scriptFromText(script), lastModifiedMs = 1_700_000_000_000L))

    private fun scriptText(st: DocState): String = DocJson.pretty(ProjectDoc.encodeSection(st, Sections.SCRIPT, codec, lean = true), 2)

    private class Rig(val store: DocStore, val presenter: EditorPresenter) {
        val events = ArrayList<DocEvent>()
        val views = ArrayList<EditorPresenter.View>()
        init {
            store.addListener { events += it }
            presenter.setListener { views += it }
        }
    }

    private fun rig(whole: Boolean = false): Rig {
        val s = DocStore(base(), codec)
        val p = if (whole) EditorPresenter(s, null, { ProjectDoc.text(it, codec, true, 2) })
        else EditorPresenter(s, Sections.SCRIPT, { scriptText(it) })
        return Rig(s, p)
    }

    private fun withPose(text: String, from: String, to: String): String {
        assertTrue(text.contains(from))
        return text.replace(from, to)
    }

    // ------------------------------------------------------------------------------------------------ control to text

    @Test
    fun aControlChangeToWhatTheEditorShowsReachesTheText() {
        val r = rig()
        assertTrue(r.presenter.view.text.contains("explain"))
        r.store.set("/script/events/1/pose", J.Str("wave"))
        assertTrue(r.presenter.view.text.contains("wave"))
        assertFalse(r.presenter.view.text.contains("explain"))
        assertFalse(r.presenter.view.dirty)
        assertEquals(scriptText(r.store.state), r.presenter.view.text)
    }

    @Test
    fun aControlChangeElsewhereLeavesTheTextAndTheViewAlone() {
        val r = rig()
        val before = r.presenter.view.text
        r.store.set("/appearance/boneColor", J.num(5L))
        assertEquals(before, r.presenter.view.text)
        assertEquals(0, r.views.size)
    }

    @Test
    fun undoAndLoadReachTheText() {
        val r = rig()
        r.store.set("/script/events/1/pose", J.Str("wave"))
        r.store.undo()
        assertTrue(r.presenter.view.text.contains("explain"))
        val other = DocState(ProjectDef(id = "p-2", projectName = "Other", script = Fixtures.scriptFromText("""{"events":[{"timeSec":1,"pose":"wave"}]}"""), lastModifiedMs = 1L))
        r.presenter.edit("{ typing that the load must drop")
        r.store.load(other)
        assertEquals(scriptText(other), r.presenter.view.text)
        assertFalse(r.presenter.view.dirty)
        assertNull(r.presenter.view.error)
    }

    // ------------------------------------------------------------------------------------------------ text to control

    @Test
    fun aJsonEditReachesTheStateOnlyWhenItIsCommitted() {
        val r = rig()
        r.presenter.edit(withPose(r.presenter.view.text, "explain", "wave"))
        assertTrue(r.presenter.view.dirty)
        assertEquals(0L, r.store.revision)
        assertEquals("explain", r.store.state.project.script.events[1].pose)
        val result = r.presenter.commit()
        assertTrue(result is ApplyResult.Applied)
        assertEquals("wave", r.store.state.project.script.events[1].pose)
        assertFalse(r.presenter.view.dirty)
    }

    @Test
    fun oneUserActionIsExactlyOneApply() {
        val r = rig()
        var text = r.presenter.view.text
        // many keystrokes, one pause: one apply, one event, one undo step
        for (pose in listOf("a", "wa", "wav", "wave")) {
            text = scriptText(r.store.state).replace("explain", pose)
            r.presenter.edit(text)
        }
        assertEquals(0, r.events.size)
        r.presenter.commit()
        assertEquals(1, r.events.size)
        assertEquals(1L, r.store.revision)
        assertEquals(1, r.store.undoDepth)
        assertTrue(r.presenter.commit() == null)
        assertEquals(1, r.events.size)
    }

    @Test
    fun theEditorsOwnChangeIsNotEchoedBackIntoTheText() {
        val r = rig()
        val typed = """{"events":[{"timeSec":0,"pose":"stand_straight"},{"timeSec":3,"pose":"wave"},{"timeSec":6,"pose":"celebrate"}],"markers":{"turn":6}}"""
        r.presenter.edit(typed)
        r.presenter.commit()
        assertEquals(typed, r.presenter.view.text)
        assertEquals(1, r.events.size)
        assertTrue(r.events[0].source === r.presenter)
    }

    // ------------------------------------------------------------------------------------------------ invalid text, changed elsewhere

    @Test
    fun invalidJsonChangesNothingKeepsTheDraftAndNamesTheLine() {
        val r = rig()
        val bad = "{\n \"events\": [\n  {oops"
        r.presenter.edit(bad)
        val result = r.presenter.commit()
        assertTrue(result is ApplyResult.Refused)
        assertEquals(0L, r.store.revision)
        val v = r.presenter.view
        assertEquals(bad, v.text)
        assertTrue(v.dirty)
        assertNotNull(v.error)
        assertNotNull(v.line)
        assertNotNull(v.column)
        assertTrue(v.error.toString(), v.error!!.contains("line"))
        // fixing the text applies it and clears the error
        r.presenter.edit(withPose(scriptText(r.store.state), "explain", "wave"))
        assertTrue(r.presenter.commit() is ApplyResult.Applied)
        assertNull(r.presenter.view.error)
        assertEquals(1L, r.store.revision)
    }

    @Test
    fun aChangeFromElsewhereNeverEatsUnappliedTyping() {
        val r = rig()
        val mine = withPose(scriptText(r.store.state), "celebrate", "wave")
        r.presenter.edit(mine)
        r.store.set("/script/events/0/pose", J.Str("explain"))
        val v = r.presenter.view
        assertTrue(v.changedElsewhere)
        assertEquals(mine, v.text)
        assertTrue(v.dirty)
        // an invalid draft is kept the same way
        r.presenter.edit("{ not json")
        r.store.set("/script/events/0/pose", J.Str("wave"))
        assertEquals("{ not json", r.presenter.view.text)
        assertTrue(r.presenter.view.changedElsewhere)
        // the tap on "reload" takes the document's text
        r.presenter.reload()
        assertFalse(r.presenter.view.changedElsewhere)
        assertFalse(r.presenter.view.dirty)
        assertEquals(scriptText(r.store.state), r.presenter.view.text)
    }

    @Test
    fun committingAfterAChangeElsewhereLetsTheTypedTextWin() {
        val r = rig()
        val mine = withPose(scriptText(r.store.state), "celebrate", "wave")
        r.presenter.edit(mine)
        r.store.set("/script/events/0/pose", J.Str("explain"))
        assertTrue(r.presenter.commit() is ApplyResult.Applied)
        assertEquals("wave", r.store.state.project.script.events[2].pose)
        assertEquals("stand_straight", r.store.state.project.script.events[0].pose)
        assertFalse(r.presenter.view.changedElsewhere)
    }

    // ------------------------------------------------------------------------------------------------ the whole document

    @Test
    fun theWholeDocumentEditorShowsEverySectionAndAppliesWhatItsTextSays() {
        val r = rig(whole = true)
        assertTrue(r.presenter.view.text.contains("\"project\""))
        r.store.set("/appearance/boneColor", J.num(5L))
        assertTrue(r.presenter.view.text.contains("\"boneColor\": 5"))
        r.presenter.edit(r.presenter.view.text.replace("\"boneColor\": 5", "\"boneColor\": 9"))
        assertTrue(r.presenter.commit() is ApplyResult.Applied)
        assertEquals(9L, r.store.state.project.appearance.boneColor)
        assertEquals(2, r.events.size)
    }
}
