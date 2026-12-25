package com.example

import com.example.data.ProjectDef
import com.example.data.SoundEffectClip
import com.example.engine.doc.ApplyResult
import com.example.engine.doc.Change
import com.example.engine.doc.DocEvent
import com.example.engine.doc.DocState
import com.example.engine.doc.DocStore
import com.example.engine.doc.GestureClock
import com.example.engine.doc.J
import com.example.engine.doc.Op
import com.example.engine.doc.Origin
import com.example.engine.doc.PatchCaps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * V3 L1.5: the typed change (`update`), the text of one section (`applySectionText`) and the gesture clock. A typed change must
 * become the smallest change, one apply, one undo step; the text of one section is read as that section whatever its keys are.
 */
class DocStoreUpdateTest {
    private val codec = Fixtures.docCodec()

    private val script = """{"events":[{"timeSec":0,"pose":"stand_straight"},{"timeSec":3,"pose":"explain"},{"timeSec":6,"pose":"celebrate"}],"markers":{"turn":6}}"""

    private fun base() = DocState(
        ProjectDef(
            id = "p-1", projectName = "First", script = Fixtures.scriptFromText(script), lastModifiedMs = 1_700_000_000_000L,
            soundEffects = listOf(SoundEffectClip("whoosh", "/data/whoosh.wav", 0.8f))
        )
    )

    private fun store(caps: PatchCaps = PatchCaps.DEFAULT) = DocStore(base(), codec, caps)

    private fun applied(r: ApplyResult): DocEvent {
        assertTrue("expected Applied but got ${(r as? ApplyResult.Refused)?.errors ?: r::class.java.simpleName}", r is ApplyResult.Applied)
        return (r as ApplyResult.Applied).event
    }

    private fun bone(s: DocState, n: Long): DocState = s.copy(project = s.project.copy(appearance = s.project.appearance.copy(boneColor = n)))

    // ------------------------------------------------------------------------------------------------ update

    @Test
    fun aTypedChangeBecomesTheSmallestChange() {
        val s = store()
        val seen = ArrayList<DocEvent>()
        s.addListener { seen += it }
        val e = applied(s.update { bone(it, 255L) })
        assertEquals(255L, s.state.project.appearance.boneColor)
        assertEquals(1, e.forward.size)
        assertEquals(listOf("appearance", "boneColor"), e.forward[0].path)
        assertEquals(setOf("appearance"), e.sections)
        assertEquals(Origin.CONTROL, e.origin)
        assertEquals(1, seen.size)
        assertEquals(1, s.undoDepth)
        s.undo()
        assertEquals(base().project.appearance.boneColor, s.state.project.appearance.boneColor)
    }

    @Test
    fun aTypedChangeThatChangesNothingIsNoChange() {
        val s = store()
        val seen = ArrayList<DocEvent>()
        s.addListener { seen += it }
        assertTrue(s.update { it } is ApplyResult.Unchanged)
        assertTrue(s.update { it.copy(project = it.project.copy(appearance = it.project.appearance.copy())) } is ApplyResult.Unchanged)
        assertEquals(0L, s.revision)
        assertEquals(0, s.undoDepth)
        assertEquals(0, seen.size)
    }

    @Test
    fun aTypedChangeToOneScriptEventTouchesOnlyThatField() {
        val s = store()
        val e = applied(s.update { st ->
            st.copy(project = st.project.copy(script = st.project.script.copy(
                events = st.project.script.events.mapIndexed { i, ev -> if (i == 1) ev.copy(pose = "wave") else ev })))
        })
        assertEquals(1, e.forward.size)
        assertEquals(listOf("script", "events", "1", "pose"), e.forward[0].path)
        assertEquals("wave", s.state.project.script.events[1].pose)
        assertEquals("stand_straight", s.state.project.script.events[0].pose)
    }

    @Test
    fun aTypedChangeToSeveralSectionsIsOneStep() {
        val s = store()
        val e = applied(s.update { st ->
            bone(st, 7L).copy(project = bone(st, 7L).project.copy(transcript = "hello", soundEffects = emptyList()))
        })
        assertEquals(setOf("appearance", "transcript", "sfx"), e.sections)
        assertEquals(1, s.undoDepth)
        s.undo()
        assertEquals("", s.state.project.transcript)
        assertEquals(1, s.state.project.soundEffects.size)
    }

    @Test
    fun aControlMayWriteWhatTheAppSetsButTheAiMayNot() {
        val s = store()
        applied(s.update { it.copy(project = it.project.copy(audioFilePath = "/data/a.wav", audioDurationSec = 12.5f)) })
        assertEquals("/data/a.wav", s.state.project.audioFilePath)
        val r = s.apply(Change.Ops(listOf(Op.set("/project/audioFilePath", J.Str("/etc/x")))), Origin.AI_PATCH)
        assertTrue(r is ApplyResult.Refused)
        assertTrue((r as ApplyResult.Refused).errors.toString(), r.errors[0].contains("read-only"))
        assertEquals("/data/a.wav", s.state.project.audioFilePath)
    }

    @Test
    fun anUpdateIsAnAtomicReadModifyWrite() {
        val s = store()
        val start = base().project.appearance.boneColor
        val threads = (1..8).map { Thread { repeat(25) { s.update { st -> bone(st, st.project.appearance.boneColor + 1L) } } } }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals(start + 200L, s.state.project.appearance.boneColor)
        assertEquals(200L, s.revision)
    }

    @Test
    fun aGestureIsOneUndoStepAndTheNextGestureIsAnother() {
        val s = store()
        val clock = GestureClock()
        val start = base().project.appearance.boneColor
        for (i in 1..30) s.update(coalesceKey = clock.key("appearance", 1_000L + i * 16L)) { bone(it, start + i) }
        assertEquals(1, s.undoDepth)
        for (i in 1..10) s.update(coalesceKey = clock.key("appearance", 5_000L + i * 16L)) { bone(it, start + 100L + i) }
        assertEquals(2, s.undoDepth)
        s.undo()
        assertEquals(start + 30L, s.state.project.appearance.boneColor)
        s.undo()
        assertEquals(start, s.state.project.appearance.boneColor)
    }

    @Test
    fun theGestureClockKeepsAGestureTogetherAndBasesApart() {
        val c = GestureClock(quietMs = 700L)
        val a1 = c.key("appearance", 1_000L)
        assertEquals(a1, c.key("appearance", 1_016L))
        assertEquals(a1, c.key("appearance", 1_600L))
        val a2 = c.key("appearance", 2_400L)
        assertTrue(a1 != a2)
        assertEquals(a2, c.key("appearance", 2_500L))
        val e1 = c.key("export", 2_500L)
        assertTrue(e1.startsWith("export#"))
        assertEquals(a2, c.key("appearance", 2_600L))
        assertTrue(c.key("appearance", 100L) != a2)
    }

    @Test
    fun aHugeTypedChangeIsSentAsWholeSections() {
        val s = store(PatchCaps(maxOps = 2))
        val e = applied(s.update { st ->
            st.copy(project = st.project.copy(script = st.project.script.copy(
                events = st.project.script.events.map { it.copy(pose = "wave") })))
        })
        assertEquals(1, e.forward.size)
        assertEquals(listOf("script"), e.forward[0].path)
        s.undo()
        assertEquals("explain", s.state.project.script.events[1].pose)
    }

    @Test
    fun everyProjectFieldBelongsToASectionOrIsOnTheShortListOfLeftovers() {
        val covered = setOf(
            "id", "projectName", "audioFilePath", "audioDurationSec", "amplitudeEnvelopePath", "mouthShapeEnvelopePath", "lastModifiedMs",
            "script", "appearance", "exportSettings", "referenceOverlay", "backgroundMusic", "soundEffects", "audio", "media", "transcript"
        )
        val leftovers = setOf("amplitudeEnvelope", "mouthShapeEnvelope") // the old in-JSON envelopes: migrated to files when a project opens
        val names = ProjectDef::class.java.declaredFields
            .filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) && !it.name.contains('$') }
            .map { it.name }
        val loose = names.filter { it !in covered && it !in leftovers }
        assertTrue("a ProjectDef field no section carries (a typed change to it would be lost): $loose", loose.isEmpty())
    }

    // ------------------------------------------------------------------------------------------------ one section as text

    @Test
    fun theTextOfOneSectionIsReadAsThatSectionWhateverItsKeys() {
        val s = store()
        val text = """{"events":[{"timeSec":0,"pose":"stand_straight"},{"timeSec":3,"pose":"wave"},{"timeSec":6,"pose":"celebrate"}],"markers":{"turn":6},"appearance":{"boneColor":5}}"""
        val e = applied(s.applySectionText("script", text))
        assertEquals("wave", s.state.project.script.events[1].pose)
        assertEquals(base().project.appearance, s.state.project.appearance)
        assertEquals(setOf("script"), e.sections)
        assertEquals(1, e.forward.size)
    }

    @Test
    fun theTextOfOtherSectionsWorksToo() {
        val s = store()
        applied(s.applySectionText("transcript", "\"hello there\""))
        assertEquals("hello there", s.state.project.transcript)
        applied(s.applySectionText("sfx", """[{"id":"whoosh","filePath":"/data/whoosh.wav","volume":0.5}]"""))
        assertEquals(0.5f, s.state.project.soundEffects[0].volume, 0.0001f)
        assertTrue(s.applySectionText("transcript", "42") is ApplyResult.Refused)
    }

    @Test
    fun textThatIsNotJsonChangesNothingAndSaysWhere() {
        val s = store()
        val r = s.applySectionText("script", "{\n \"events\": [\n  {oops")
        assertTrue(r is ApplyResult.Refused)
        val refused = r as ApplyResult.Refused
        assertNotNull(refused.line)
        assertNotNull(refused.column)
        assertTrue(refused.errors.toString(), refused.errors[0].contains("line"))
        assertEquals(0L, s.revision)
        assertEquals(0, s.undoDepth)
    }

    @Test
    fun anUnknownSectionAndTheSameTextAreRefusedOrUnchanged() {
        val s = store()
        assertTrue(s.applySectionText("nope", "{}") is ApplyResult.Refused)
        assertTrue(s.applySectionText("script", script) is ApplyResult.Unchanged)
        assertFalse(s.canUndo)
        assertEquals(0L, s.revision)
    }
}
