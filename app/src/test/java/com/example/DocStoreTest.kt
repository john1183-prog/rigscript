package com.example

import com.example.data.BackgroundMusicSettings
import com.example.data.ProjectDef
import com.example.data.SoundEffectClip
import com.example.engine.doc.ApplyResult
import com.example.engine.ScriptPatch
import com.example.engine.doc.Change
import com.example.engine.doc.DocEvent
import com.example.engine.doc.DocJson
import com.example.engine.doc.DocState
import com.example.engine.doc.DocStore
import com.example.engine.doc.J
import com.example.engine.doc.Op
import com.example.engine.doc.Origin
import com.example.engine.doc.PatchCaps
import com.example.engine.doc.ProjectDoc
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList

/**
 * V3 L1.3 (gates G4 and G6): the live document. Atomic and fail-soft changes, revision and origin on every event, undo and redo 200
 * steps deep with coalescing, a change that changes nothing is no change (the echo guard), and one writer at a time.
 */
class DocStoreTest {
    private val codec = Fixtures.docCodec()

    private val script = """{"events":[{"timeSec":0,"pose":"stand_straight"},{"timeSec":3,"pose":"explain"},{"timeSec":6,"pose":"celebrate"}],"markers":{"turn":6}}"""

    private fun base() = DocState(
        ProjectDef(
            id = "p-1", projectName = "First", script = Fixtures.scriptFromText(script), lastModifiedMs = 1_700_000_000_000L,
            backgroundMusic = BackgroundMusicSettings(musicFilePath = "/data/music.mp3"),
            soundEffects = listOf(SoundEffectClip("whoosh", "/data/whoosh.wav", 0.8f))
        )
    )

    private fun store(state: DocState = base(), caps: PatchCaps = PatchCaps.DEFAULT, maxUndo: Int = 200) = DocStore(state, codec, caps, maxUndo)

    private fun ops(text: String): Change = (com.example.engine.doc.PatchText.parse(text).also { assertNotNull(it.errors.toString(), it.change) }.change)!!

    private fun applied(r: ApplyResult): DocEvent {
        assertTrue("expected Applied but got ${(r as? ApplyResult.Refused)?.errors ?: r::class.java.simpleName}", r is ApplyResult.Applied)
        return (r as ApplyResult.Applied).event
    }

    private fun refused(r: ApplyResult): List<String> {
        assertTrue("expected Refused but got ${r::class.java.simpleName}", r is ApplyResult.Refused)
        return (r as ApplyResult.Refused).errors
    }

    // ------------------------------------------------------------------------------------------------ one change

    @Test
    fun aControlChangeUpdatesTheStateAndTellsTheListeners() {
        val s = store()
        val seen = ArrayList<DocEvent>()
        s.addListener { seen += it }
        val e = applied(s.set("/appearance/boneColor", J.num(255L)))
        assertEquals(255L, s.state.project.appearance.boneColor)
        assertEquals(1L, s.revision)
        assertEquals(1, seen.size)
        assertEquals(Origin.CONTROL, e.origin)
        assertEquals(1L, e.revision)
        assertEquals(setOf("appearance"), e.sections)
        assertEquals("appearance/boneColor", e.label)
        assertTrue(e.touches(listOf("appearance", "boneColor")))
        assertTrue("a section contains the field", e.touches(listOf("appearance")))
        assertTrue("a field inside the changed one", e.touches(listOf("appearance", "boneColor", "x")))
        assertFalse(e.touches(listOf("appearance", "headColor")))
        assertFalse(e.touches(listOf("export", "fps")))
        assertEquals("255", ((s.tree("appearance") as J.Obj)["boneColor"] as J.Num).raw)
        assertEquals("255", (s.value(listOf("appearance", "boneColor")) as J.Num).raw)
        assertNull(s.value(listOf("appearance", "nope")))
        assertTrue("the text shows it", s.text().contains("\"boneColor\": 255"))
        assertEquals(255L, s.snapshot.state.project.appearance.boneColor)
        assertEquals(1L, s.snapshot.revision)
    }

    @Test
    fun settingTheSameValueAgainChangesNothing() {
        val s = store()
        val seen = ArrayList<DocEvent>()
        s.addListener { seen += it }
        applied(s.set("/appearance/boneColor", J.num(255L)))
        val again = s.set("/appearance/boneColor", J.num(255L))
        assertTrue(again is ApplyResult.Unchanged)
        assertEquals(1L, (again as ApplyResult.Unchanged).revision)
        assertEquals(1L, s.revision)
        assertEquals(1, seen.size)
        assertEquals(1, s.undoDepth)
        assertTrue("1 is 1.0", s.set("/appearance/characterScale", J.num(2)) is ApplyResult.Applied)
        assertTrue(s.set("/appearance/characterScale", J.Num("2.0")) is ApplyResult.Unchanged)
    }

    @Test
    fun aChangeTheTypedStateDoesNotShowIsNoChange() {
        val s = store()
        val r = s.apply(Change.Ops(listOf(Op.add(listOf("script", "futureField"), J.num(1)))), Origin.AI_PATCH)
        assertTrue("an unknown field is dropped by the decode: ${r::class.java.simpleName}", r is ApplyResult.Unchanged)
        assertEquals(0L, s.revision)
        assertFalse(s.tree("script").let { DocJson.compact(it).contains("futureField") })
    }

    @Test
    fun aFailingChangeLeavesEverythingAsItWas() {
        val s = store()
        val seen = ArrayList<DocEvent>()
        s.addListener { seen += it }
        val before = s.state
        val e1 = refused(s.apply(ops("""[{"op":"replace","path":"/appearance/boneColor","value":7},{"op":"remove","path":"/appearance/nope"}]"""), Origin.AI_PATCH))
        assertTrue(e1[0], e1[0].startsWith("op 2 (remove /appearance/nope)"))
        val e2 = refused(s.set("/appearance/boneColor", J.Str("red")))
        assertTrue(e2[0], e2[0].contains("appearance"))
        assertEquals(before, s.state)
        assertEquals(0L, s.revision)
        assertTrue(seen.isEmpty())
        assertFalse(s.canUndo)
        // and the store still works afterwards
        applied(s.set("/appearance/boneColor", J.num(9L)))
        assertEquals(9L, s.state.project.appearance.boneColor)
    }

    @Test
    fun aGuardMayRefuseTheNewState() {
        val s = store()
        val no = DocStore.Guard { _, after, _ -> if (after.project.appearance.boneColor == 13L) listOf("unlucky") else emptyList() }
        assertEquals(listOf("unlucky"), refused(s.apply(ops("""[{"op":"replace","path":"/appearance/boneColor","value":13}]"""), Origin.AI_PATCH, guard = no)))
        assertEquals(0L, s.revision)
        applied(s.apply(ops("""[{"op":"replace","path":"/appearance/boneColor","value":14}]"""), Origin.AI_PATCH, guard = no))
        assertEquals(1L, s.revision)
    }

    @Test
    fun theEventCarriesTheSourceSoAViewKnowsItsOwnChange() {
        val s = store()
        val mine = Any()
        val seen = ArrayList<DocEvent>()
        s.addListener { seen += it }
        s.set("/export/fps", J.num(24), source = mine)
        s.set("/export/fps", J.num(25))
        assertTrue(seen[0].source === mine)
        assertNull(seen[1].source)
    }

    // ------------------------------------------------------------------------------------------------ where a change may go

    @Test
    fun readOnlyPathsAreRefusedForTheJsonEditorAndTheAiButNotForControlsOrUndo() {
        val s = store()
        for (origin in listOf(Origin.AI_PATCH, Origin.JSON_EDITOR)) {
            val e = refused(s.apply(ops("""[{"op":"replace","path":"/project/id","value":"x"}]"""), origin))
            assertTrue(e[0], e[0].contains("/project/id is read-only"))
            assertTrue(refused(s.apply(ops("""[{"op":"replace","path":"/music/musicFilePath","value":"/x.mp3"}]"""), origin))[0].contains("read-only"))
            assertTrue(refused(s.apply(ops("""[{"op":"add","path":"/sfx/-","value":{"id":"new","filePath":"/n.wav"}}]"""), origin))[0].contains("/sfx/1/filePath"))
        }
        assertEquals(0L, s.revision)
        // an import is a control: it writes the path
        applied(s.set("/music/musicFilePath", J.Str("/data/new.mp3")))
        assertEquals("/data/new.mp3", s.state.project.backgroundMusic.musicFilePath)
        // undo restores it although it is a read-only path
        applied(s.undo())
        assertEquals("/data/music.mp3", s.state.project.backgroundMusic.musicFilePath)
        // the AI may take a clip out and may change its volume, which are not paths
        applied(s.apply(ops("""[{"op":"replace","path":"/sfx/0/volume","value":0.5}]"""), Origin.AI_PATCH))
        applied(s.apply(ops("""[{"op":"remove","path":"/sfx/0"}]"""), Origin.AI_PATCH))
        assertTrue(s.state.project.soundEffects.isEmpty())
        applied(s.apply(ops("""[{"op":"replace","path":"/project/name","value":"Renamed"}]"""), Origin.AI_PATCH))
        assertEquals("Renamed", s.state.project.projectName)
    }

    @Test
    fun theOldScriptPathsAndMergeObjectsReachTheRightSections() {
        val s = store()
        applied(s.apply(ops("""[{"op":"replace","path":"/events/1/pose","value":"wave"}]"""), Origin.AI_PATCH))
        assertEquals("wave", s.state.project.script.events[1].pose)
        val m = applied(s.apply(ops("""{"markers":{"end":9}}"""), Origin.AI_PATCH))
        assertEquals(setOf("script"), m.sections)
        assertEquals(9f, s.state.project.script.markers["end"])
        val both = applied(s.apply(ops("""{"appearance":{"boneColor":7},"export":{"fps":24}}"""), Origin.AI_PATCH))
        assertEquals(setOf("appearance", "export"), both.sections)
        assertEquals(24, s.state.project.exportSettings.fps)
        // all of that was one step each
        assertEquals(3, s.undoDepth)
        applied(s.undo())
        assertEquals(30, s.state.project.exportSettings.fps)
        val shape = refused(s.apply(ops("""[{"op":"replace","path":"/events/0","value":"wave"}]"""), Origin.AI_PATCH))
        assertTrue("an item of the wrong shape does not decode: $shape", shape[0].contains("script"))
        // the AI patch path adds the script rules of the old applier: whole lists and item shapes get the friendly sentences
        val rules = refused(s.apply(ops("""[{"op":"replace","path":"/script/events","value":[]}]"""), Origin.AI_PATCH, policy = ScriptPatch.docPolicy))
        assertTrue(rules[0], rules[0].contains("not the whole list"))
        val item = refused(s.apply(ops("""[{"op":"replace","path":"/script/events/0","value":"wave"}]"""), Origin.AI_PATCH, policy = ScriptPatch.docPolicy))
        assertTrue(item[0], item[0].contains("must be an object"))
        assertTrue("other sections are not touched by the script rules", s.apply(ops("""[{"op":"replace","path":"/appearance/boneColor","value":3}]"""), Origin.AI_PATCH, policy = ScriptPatch.docPolicy) is ApplyResult.Applied)
    }

    @Test
    fun badPathsAreRefusedWithAHint() {
        val s = store()
        assertTrue(refused(s.apply(ops("""[{"op":"replace","path":"/appearence/boneColor","value":1}]"""), Origin.AI_PATCH))[0]
            .contains("first part of the path must be one of project, script, appearance"))
        assertTrue(refused(s.apply(ops("""[{"op":"remove","path":"/appearance"}]"""), Origin.AI_PATCH))[0].contains("a section cannot be removed"))
        assertTrue(refused(s.apply(ops("""[{"op":"replace","path":"","value":{}}]"""), Origin.AI_PATCH))[0].contains("not the whole document"))
        assertTrue(refused(s.apply(ops("""{"events":[],"appearance":{}}"""), Origin.AI_PATCH).let { it })[0].contains("merge object"))
        assertTrue(refused(s.apply(ops("""[{"op":"move","from":"/appearance","path":"/export/x"}]"""), Origin.AI_PATCH))[0].contains("cannot be moved"))
        assertEquals(0L, s.revision)
    }

    // ------------------------------------------------------------------------------------------------ undo and redo

    @Test
    fun undoAndRedoWalkBackAndForward() {
        val s = store()
        val seen = ArrayList<DocEvent>()
        s.addListener { seen += it }
        val start = s.state
        applied(s.set("/appearance/boneColor", J.num(1L)))
        applied(s.set("/export/fps", J.num(24)))
        val afterTwo = s.state
        assertEquals("export/fps", s.undoLabel)
        val u = applied(s.undo())
        assertEquals(Origin.UNDO, u.origin)
        assertEquals(30, s.state.project.exportSettings.fps)
        assertEquals(3L, s.revision)
        assertEquals(1, s.redoDepth)
        applied(s.undo())
        assertEquals(start, s.state.copy(project = s.state.project.copy(lastModifiedMs = start.project.lastModifiedMs)))
        assertFalse(s.canUndo)
        assertTrue(s.undo() is ApplyResult.Refused)
        applied(s.redo()); applied(s.redo())
        assertEquals(afterTwo, s.state)
        assertTrue(s.redo() is ApplyResult.Refused)
        assertEquals(listOf(Origin.CONTROL, Origin.CONTROL, Origin.UNDO, Origin.UNDO, Origin.UNDO, Origin.UNDO), seen.map { it.origin })
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 6L), seen.map { it.revision })
    }

    @Test
    fun aNewChangeAfterUndoEndsTheRedo() {
        val s = store()
        applied(s.set("/appearance/boneColor", J.num(1L)))
        applied(s.undo())
        assertTrue(s.canRedo)
        applied(s.set("/appearance/boneColor", J.num(2L)))
        assertFalse(s.canRedo)
        assertEquals(1, s.undoDepth)
    }

    @Test
    fun aSliderDragIsOneStepThatUndoesToWhereItStarted() {
        val s = store()
        val original = s.state.project.appearance.characterScale
        for (i in 1..30) applied(s.set("/appearance/characterScale", J.num(1f + i / 10f), coalesceKey = "drag-1"))
        assertEquals("a drag is one step", 1, s.undoDepth)
        assertEquals(4.0f, s.state.project.appearance.characterScale, 1e-6f)
        applied(s.undo())
        assertEquals(original, s.state.project.appearance.characterScale, 0f)
        applied(s.redo())
        assertEquals("redo goes to where the drag ended", 4.0f, s.state.project.appearance.characterScale, 1e-6f)
        // another drag is another step, as is a change without a key, and a drag of another field
        applied(s.set("/appearance/characterScale", J.num(5f), coalesceKey = "drag-2"))
        applied(s.set("/appearance/characterScale", J.num(6f), coalesceKey = "drag-2"))
        applied(s.set("/appearance/characterScale", J.num(7f)))
        applied(s.set("/appearance/headScaleMultiplier", J.num(2f), coalesceKey = "drag-2"))
        assertEquals(1 + 1 + 1 + 1, s.undoDepth)
        // a change that is not a plain replace is never merged into a drag
        applied(s.apply(ops("""[{"op":"replace","path":"/appearance/headScaleMultiplier","value":3},{"op":"replace","path":"/export/fps","value":24}]"""), Origin.CONTROL, coalesceKey = "drag-2"))
        assertEquals(5, s.undoDepth)
    }

    @Test
    fun twoHundredStepsOfUndoAndRedo() {
        val s = store()
        val after = ArrayList<DocState>()
        for (i in 1..250) { applied(s.set("/transcript", J.Str("t$i"))); after += s.state }
        assertEquals(250L, s.revision)
        assertEquals("the history is 200 deep", 200, s.undoDepth)
        for (i in 250 downTo 51) {
            assertEquals("before undo of $i", after[i - 1], s.state)
            applied(s.undo())
        }
        assertEquals("t50", s.state.project.transcript)
        assertFalse(s.canUndo)
        assertEquals(after[49], s.state)
        for (i in 51..250) { applied(s.redo()); assertEquals(after[i - 1], s.state) }
        assertEquals("t250", s.state.project.transcript)
        assertEquals(650L, s.revision)
    }

    @Test
    fun theHistoryCanBeKeptAndPutBack() {
        val s = store()
        val start = s.state
        applied(s.set("/appearance/boneColor", J.num(1L)))
        applied(s.set("/export/fps", J.num(24)))
        applied(s.apply(ops("""[{"op":"add","path":"/script/events/-","value":{"timeSec":9,"pose":"wave"}}]"""), Origin.AI_PATCH))
        val text = s.exportHistory()
        val t = store(s.state)
        assertTrue(t.importHistory(text))
        assertEquals(3, t.undoDepth)
        assertEquals("script/events/3", t.undoLabel)
        repeat(3) { applied(t.undo()) }
        assertEquals(start, t.state.copy(project = t.state.project.copy(lastModifiedMs = start.project.lastModifiedMs)))
        assertFalse("garbage is refused and changes nothing", t.importHistory("not json"))
        assertFalse(t.importHistory("""[{"f":1}]"""))
        assertEquals(0, t.undoDepth)
        // a short budget keeps only the newest steps
        val short = DocStore(s.state, codec).also { it.importHistory(s.exportHistory(maxEntries = 2)) }
        assertEquals(2, short.undoDepth)
    }

    // ------------------------------------------------------------------------------------------------ listeners, echoes, writers

    @Test
    fun listenersAreToldInOrderAndMayApplyMoreAndMayFail() {
        val s = store()
        val order = ArrayList<String>()
        s.addListener { throw IllegalStateException("a failing listener") }
        s.addListener { e ->
            order += "A${e.revision}"
            if (e.revision == 1L) applied(s.set("/export/fps", J.num(24)))
        }
        s.addListener { e -> order += "B${e.revision}" }
        applied(s.set("/appearance/boneColor", J.num(1L)))
        assertEquals("the event of a change made by a listener comes after the one it answers", listOf("A1", "B1", "A2", "B2"), order)
        assertEquals(2L, s.revision)
    }

    @Test
    fun aRemovedListenerHearsNothing() {
        val s = store()
        val seen = ArrayList<DocEvent>()
        val off = s.addListener { seen += it }
        s.set("/export/fps", J.num(24))
        off()
        s.set("/export/fps", J.num(25))
        assertEquals(1, seen.size)
    }

    @Test
    fun aViewThatAnswersAChangeWithTheSameDocumentLoopsNever() {
        // the editor view: whenever something else changes the document it shows the new text, and a valid text it sends is applied
        val s = store()
        val answers = ArrayList<ApplyResult>()
        s.addListener { e -> if (e.origin != Origin.JSON_EDITOR) answers += s.applyText(s.text(), Origin.JSON_EDITOR) }
        applied(s.set("/appearance/boneColor", J.num(255L)))
        assertEquals(1, answers.size)
        assertTrue(answers[0] is ApplyResult.Unchanged)
        assertEquals(1L, s.revision)
        applied(s.undo())
        assertEquals(2, answers.size)
        assertEquals(2L, s.revision)
    }

    @Test
    fun concurrentWritersAreSerialized() {
        val s = store()
        val seen = CopyOnWriteArrayList<DocEvent>()
        s.addListener { seen += it }
        val threads = 8
        val each = 100
        val go = CountDownLatch(1)
        val done = CountDownLatch(threads)
        val failures = CopyOnWriteArrayList<String>()
        for (t in 0 until threads) Thread {
            go.await()
            for (i in 1..each) {
                val r = s.set("/appearance/characterScale", J.num((10 + t * 1000 + i).toFloat()))
                if (r !is ApplyResult.Applied) failures += "thread $t step $i: ${r::class.java.simpleName}"
            }
            done.countDown()
        }.start()
        go.countDown()
        done.await()
        assertTrue(failures.toString(), failures.isEmpty())
        assertEquals((threads * each).toLong(), s.revision)
        assertEquals(threads * each, seen.size)
        assertEquals("events arrive in revision order", (1L..(threads * each).toLong()).toList(), seen.map { it.revision })
        assertEquals("the state is the last event's state", seen.last().state, s.state)
        assertEquals(200, s.undoDepth)
        var n = 0
        while (s.canUndo) { applied(s.undo()); n++ }
        assertEquals(200, n)
    }

    // ------------------------------------------------------------------------------------------------ the whole document as text

    private fun leanTree(s: DocStore) = ProjectDoc.tree(s.state, codec, lean = true)

    private fun textWith(s: DocStore, section: String, value: J): String = DocJson.pretty(J.Obj(leanTree(s).members + (section to value)))

    @Test
    fun textChangesOnlyWhatDiffersAsOneStep() {
        val s = store()
        val seen = ArrayList<DocEvent>()
        s.addListener { seen += it }
        val e = applied(s.applyText(textWith(s, "appearance", J.obj("boneColor" to J.num(123L), "showHands" to J.Bool.TRUE))))
        assertEquals(123L, s.state.project.appearance.boneColor)
        assertTrue(s.state.project.appearance.showHands)
        assertEquals(Origin.JSON_EDITOR, e.origin)
        assertEquals(setOf("appearance"), e.sections)
        assertTrue(e.forward.all { it.path[0] == "appearance" })
        assertEquals(1, s.undoDepth)
        applied(s.undo())
        assertEquals(AppearanceDefaults.boneColor, s.state.project.appearance.boneColor)
        // the same text again is no change
        val same = s.text()
        assertTrue(s.applyText(same) is ApplyResult.Unchanged)
        assertEquals(2, seen.size)
    }

    @Test
    fun textThatIsNotValidChangesNothingAndSaysWhere() {
        val s = store()
        val before = s.state
        val r = s.applyText("{\n  \"appearance\": {\n    \"boneColor\": [1,,2]\n  }\n}") as ApplyResult.Refused
        assertEquals(3, r.line)
        assertTrue(r.errors[0].contains("not valid JSON"))
        assertEquals(before, s.state)
        val bad = s.applyText("""{"appearance":{"boneColor":"red"}}""") as ApplyResult.Refused
        assertTrue(bad.errors[0].contains("appearance"))
        assertNull(bad.line)
        assertEquals(0L, s.revision)
    }

    @Test
    fun aScriptWrittenOnItsOwnReplacesOnlyTheScript() {
        val s = store()
        applied(s.set("/appearance/boneColor", J.num(5L)))
        val e = applied(s.applyText("""{"events":[{"timeSec":0,"pose":"wave"}]}"""))
        assertEquals(setOf("script"), e.sections)
        assertEquals(1, s.state.project.script.events.size)
        assertEquals(5L, s.state.project.appearance.boneColor)
        assertEquals("/data/music.mp3", s.state.project.backgroundMusic.musicFilePath)
    }

    @Test
    fun textMayRenameTheProjectButNotChangeItsIdentity() {
        val s = store()
        val project = (leanTree(s)["project"] as J.Obj)
        applied(s.applyText(textWith(s, "project", J.Obj(project.members + ("name" to J.Str("Renamed"))))))
        assertEquals("Renamed", s.state.project.projectName)
        val e = refused(s.applyText(textWith(s, "project", J.Obj(project.members + ("id" to J.Str("other"))))))
        assertTrue(e[0], e[0].contains("/project/id is read-only"))
        assertEquals("p-1", s.state.project.id)
        val noMusicPath = refused(s.applyText(textWith(s, "music", J.EMPTY_OBJ)))
        assertTrue(noMusicPath[0], noMusicPath[0].contains("/music/musicFilePath is read-only"))
    }

    @Test
    fun ignoredKeysComeBackAsWarnings() {
        val s = store()
        val r = s.applyText(DocJson.pretty(J.Obj(leanTree(s).members + ("zzzzzzzz" to J.num(1)))))
        assertTrue(r is ApplyResult.Unchanged)
        assertEquals(1, (r as ApplyResult.Unchanged).warnings.size)
        val r2 = s.applyText(DocJson.pretty(J.Obj(leanTree(s).members + ("zzzzzzzz" to J.num(1)) + ("appearance" to J.obj("boneColor" to J.num(8L))))))
        assertEquals(1, applied(r2).let { (r2 as ApplyResult.Applied).warnings.size })
    }

    @Test
    fun aHugeEditIsSentAsWholeSections() {
        val s = store(caps = PatchCaps(maxOps = 5))
        val events = (0 until 12).joinToString(",") { """{"timeSec":${it * 2},"pose":"wave"}""" }
        val e = applied(s.applyText("""{"events":[$events]}"""))
        assertEquals(12, s.state.project.script.events.size)
        assertEquals(1, e.forward.size)
        assertEquals(listOf("script"), e.forward[0].path)
        applied(s.undo())
        assertEquals(3, s.state.project.script.events.size)
    }

    @Test
    fun loadingReplacesEverythingAndStartsTheHistoryAgain() {
        val s = store()
        val seen = ArrayList<DocEvent>()
        s.addListener { seen += it }
        applied(s.set("/appearance/boneColor", J.num(1L)))
        val other = base().let { it.copy(project = it.project.copy(id = "p-2", projectName = "Second", transcript = "hello")) }
        s.load(other)
        assertEquals(other, s.state)
        assertEquals(2L, s.revision)
        assertFalse(s.canUndo)
        assertFalse(s.canRedo)
        val e = seen.last()
        assertTrue(e.reset)
        assertEquals(Origin.LOAD, e.origin)
        assertTrue(e.touches(listOf("anything", "at", "all")))
        assertEquals(setOf("project", "script", "appearance", "export", "music", "reference", "sfx", "audio", "media", "amplitude", "app", "transcript"), e.sections)
        assertEquals("the trees were rebuilt", "\"hello\"", DocJson.compact(s.tree("transcript")))
        assertTrue(s.undo() is ApplyResult.Refused)
    }

    // ------------------------------------------------------------------------------------------------ per-path selection and the size cap

    @Test
    fun anItemAddedToAListMovesTheOnesAfterIt() {
        val s = store()
        val e = applied(s.apply(ops("""[{"op":"add","path":"/script/events/1","value":{"timeSec":1,"pose":"wave"}}]"""), Origin.AI_PATCH))
        assertTrue(e.touches(listOf("script", "events", "2", "pose")))
        assertTrue(e.touches(listOf("script", "events")))
        assertFalse(e.touches(listOf("script", "markers")))
        assertFalse(e.touches(listOf("appearance", "boneColor")))
    }

    @Test
    fun theDocumentSizeCapIsMeasuredOnTheSectionsAChangeTouches() {
        val s = store(caps = PatchCaps(maxDocChars = 300))
        // the transcript section alone is {"transcript":"..."}: 2 + 12 + 1 + (n + 2) characters
        applied(s.set("/transcript", J.Str("x".repeat(283))))
        val over = refused(s.set("/transcript", J.Str("x".repeat(284))))
        assertTrue(over[0], over[0].contains("301 characters") && over[0].contains("MAX_DOC_CHARS"))
        assertEquals(283, s.state.project.transcript.length)
    }
}

/** The defaults the tests compare with (so a test does not repeat the number). */
private object AppearanceDefaults {
    val boneColor: Long = com.example.data.AppearanceSettings().boneColor
}
