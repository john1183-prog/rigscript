package com.example

import com.example.engine.PatchUndo
import com.example.engine.PatchUndoStore
import com.example.engine.ScriptPatch
import com.example.engine.ScriptValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** WP4.6: the patch applier (valid, invalid path, out-of-range index, validator failure, decode failure) and the one-step undo. */
class ScriptPatchTest {
    private val base = """{"version":"1.0","markers":{"turn":6},
        "events":[{"timeSec":0,"pose":"stand_straight"},{"timeSec":3,"pose":"explain","duration":0.6},{"timeSec":8,"pose":"celebrate"}],
        "blinkEvents":[2.5,7],
        "overlayLayers":[{"id":"t1","type":"text","text":"HELLO","startSec":1,"endSec":3,"slot":"upper"}]}"""

    private fun apply(patch: String, text: String = base) = ScriptPatch.apply(
        text, patch,
        decode = { Fixtures.scriptFromText(it) },
        warnings = { s -> ScriptValidator.report(s, emptySet()).warnings.map { it.message } }
    )

    private fun applied(patch: String): ScriptPatch.Outcome.Applied {
        val o = apply(patch)
        assertTrue("expected Applied, got ${(o as? ScriptPatch.Outcome.Refused)?.errors}", o is ScriptPatch.Outcome.Applied)
        return o as ScriptPatch.Outcome.Applied
    }

    private fun refused(patch: String, text: String = base): List<String> {
        val o = apply(patch, text)
        assertTrue("expected Refused", o is ScriptPatch.Outcome.Refused)
        return (o as ScriptPatch.Outcome.Refused).errors
    }

    @Test
    fun aValidPatchChangesTheScript() {
        val a = applied("""[
            {"op":"replace","path":"/events/1/pose","value":"point_right"},
            {"op":"add","path":"/events/-","value":{"timeSec":9.5,"pose":"wave"}},
            {"op":"add","path":"/events/0/expression","value":"happy"},
            {"op":"remove","path":"/blinkEvents/0"},
            {"op":"add","path":"/blinkEvents/-","value":"@turn"},
            {"op":"add","path":"/markers/end","value":9},
            {"op":"replace","path":"/overlayLayers/0/text","value":"BYE"},
            {"op":"add","path":"/overlayLayers/-","value":{"id":"t2","type":"text","text":"TWO","startSec":4,"endSec":5.5,"slot":"center"}}
        ]""")
        assertEquals(8, a.opCount)
        val s = Fixtures.scriptFromText(a.text)
        assertEquals("point_right", s.events[1].pose)
        assertEquals(4, s.events.size)
        assertEquals("wave", s.events[3].pose)
        assertEquals("happy", s.events[0].expression)
        assertEquals(listOf(7f, 6f), s.blinkEvents)
        assertEquals(9f, s.markers["end"])
        assertEquals("BYE", s.overlayLayers[0].text)
        assertEquals(2, s.overlayLayers.size)
        assertEquals(3f, s.events[1].timeSec)
    }

    @Test
    fun opsApplyInOrderSoIndexesFollowEarlierOps() {
        val s = Fixtures.scriptFromText(applied("""[{"op":"remove","path":"/events/0"},{"op":"replace","path":"/events/0/pose","value":"think"}]""").text)
        assertEquals(2, s.events.size)
        assertEquals("think", s.events[0].pose)
    }

    @Test
    fun anAtNameTimeInAPatchIsResolvedByTheDecode() {
        val s = Fixtures.scriptFromText(applied("""[{"op":"replace","path":"/events/2/timeSec","value":"@turn+1.5"}]""").text)
        assertEquals(7.5f, s.events[2].timeSec, 1e-4f)
    }

    @Test
    fun aFencedOrWrappedPatchIsAccepted() {
        applied("```json\n[{\"op\":\"replace\",\"path\":\"/events/0/pose\",\"value\":\"wave\"}]\n```")
        applied("""{"ops":[{"op":"replace","path":"/events/0/pose","value":"wave"}]}""")
        applied("""{"op":"replace","path":"/events/0/pose","value":"wave"}""")
    }

    @Test
    fun replacingAMemberThatIsNotThereSetsItButRemovingOneIsAnError() {
        val s = Fixtures.scriptFromText(applied("""[{"op":"replace","path":"/events/0/expression","value":"wide"}]""").text)
        assertEquals("wide", s.events[0].expression)
        val e = refused("""[{"op":"remove","path":"/events/0/expression"}]""")
        assertTrue(e.toString(), e[0].contains("nothing to remove"))
    }

    @Test
    fun badPathsAreRefusedWithAReason() {
        assertTrue(refused("""[{"op":"replace","path":"events/0/pose","value":"x"}]""")[0].contains("must start with /"))
        assertTrue(refused("""[{"op":"replace","path":"/colors/0","value":1}]""")[0].contains("first part of the path"))
        assertTrue(refused("""[{"op":"replace","path":"/events","value":[]}]""")[0].contains("not the whole list"))
        assertTrue(refused("""[{"op":"replace","path":"/events/0/anim/0/x","value":1}]""")[0].contains("nothing at"))
        assertTrue(refused("""[{"op":"add","path":"/markers/a/b","value":1}]""")[0].contains("one number"))
        assertTrue(refused("""[{"op":"replace","path":"/events/abc/pose","value":"wave"}]""")[0].contains("not an index"))
        assertTrue(refused("""[{"op":"add","path":"/events/1","value":"wave"}]""")[0].contains("must be an object"))
    }

    @Test
    fun outOfRangeIndexesAreRefused() {
        assertTrue(refused("""[{"op":"replace","path":"/events/99/pose","value":"wave"}]""")[0].contains("out of range (events has 3 items)"))
        assertTrue(refused("""[{"op":"add","path":"/events/4","value":{"timeSec":1}}]""")[0].contains("out of range"))
        assertTrue(refused("""[{"op":"remove","path":"/blinkEvents/2"}]""")[0].contains("out of range (blinkEvents has 2 items)"))
        applied("""[{"op":"add","path":"/events/3","value":{"timeSec":10,"pose":"wave"}}]""")
    }

    @Test
    fun aPatchThatAddsAValidatorWarningIsNotApplied() {
        val e = refused("""[{"op":"replace","path":"/events/1/pose","value":"no_such_pose"}]""")
        assertTrue(e.toString(), e[0].contains("would add") && e.size >= 2)
        val m = refused("""[{"op":"replace","path":"/events/2/timeSec","value":"@nowhere"}]""")
        assertTrue(m.toString(), m[0].contains("would add"))
    }

    @Test
    fun aWarningThatWasAlreadyThereDoesNotBlockAPatch() {
        val withWarning = base.replace("\"pose\":\"explain\"", "\"pose\":\"no_such_pose\"")
        val o = apply("""[{"op":"replace","path":"/events/0/expression","value":"happy"}]""", withWarning)
        assertTrue("existing warnings are not the patch's fault", o is ScriptPatch.Outcome.Applied)
    }

    @Test
    fun aPatchThatBreaksTheDecodeIsNotApplied() {
        val e = refused("""[{"op":"replace","path":"/events/0/timeSec","value":"soon"}]""")
        assertTrue(e.toString(), e.isNotEmpty())
    }

    @Test
    fun malformedPatchesAreRefused() {
        assertTrue(refused("not json")[0].contains("not valid JSON"))
        assertTrue(refused("[]")[0].contains("no ops"))
        assertTrue(refused("""[{"op":"frobnicate","path":"/events/0"}]""")[0].contains("not supported"))
        assertTrue(refused("""[{"op":"replace","path":"/events/0/pose"}]""")[0].contains("no \"value\""))
        assertTrue(refused("""{"x":1}""")[0].contains("JSON array of ops"))
    }

    @Test
    fun theJsonModelKeepsNumbersAndEscapes() {
        val text = """{"a":1.0,"b":[1e3,-2,"x\ny\u00e9\"q"],"c":null,"d":true}"""
        val t = ScriptPatch.writeJson(ScriptPatch.parseJson(text))
        assertEquals("{\"a\":1.0,\"b\":[1e3,-2,\"x\\ny\u00e9\\\"q\"],\"c\":null,\"d\":true}", t)
    }

    private class MemoryStore : PatchUndoStore {
        val m = HashMap<String, String>()
        override fun read(id: String) = m[id]
        override fun write(id: String, text: String) { m[id] = text }
        override fun delete(id: String) { m.remove(id) }
    }

    @Test
    fun undoRestoresThePreviousTextOnceAndOnlyOnce() {
        val undo = PatchUndo(MemoryStore())
        assertTrue(!undo.has("p"))
        val a = applied("""[{"op":"replace","path":"/events/0/pose","value":"wave"}]""")
        undo.push("p", base)
        assertTrue(undo.has("p"))
        assertTrue(a.text != base)
        assertEquals(base, undo.pop("p"))
        assertNull("single level", undo.pop("p"))
        assertTrue(!undo.has("p"))
    }

    // V3 L1.2: the engine behind the adapter is complete RFC 6902 and 7386; the script-relative paths and the guards stay as they were.

    private fun applyQuiet(patch: String, text: String = base) = ScriptPatch.apply(
        text, patch, decode = { Fixtures.scriptFromText(it) }, warnings = { emptyList() }
    )

    @Test
    fun moveCopyAndTestAreSupportedNow() {
        val moved = applyQuiet("""[{"op":"move","from":"/blinkEvents/1","path":"/blinkEvents/0"}]""") as ScriptPatch.Outcome.Applied
        assertEquals(listOf(7f, 2.5f), Fixtures.scriptFromText(moved.text).blinkEvents)
        val copied = applyQuiet("""[{"op":"copy","from":"/events/1/pose","path":"/events/0/pose"}]""") as ScriptPatch.Outcome.Applied
        assertEquals("explain", Fixtures.scriptFromText(copied.text).events[0].pose)
        val tested = applyQuiet("""[{"op":"test","path":"/events/1/pose","value":"explain"},{"op":"replace","path":"/events/1/pose","value":"wave"}]""")
        assertEquals("wave", Fixtures.scriptFromText((tested as ScriptPatch.Outcome.Applied).text).events[1].pose)
        val failed = applyQuiet("""[{"op":"replace","path":"/events/1/pose","value":"wave"},{"op":"test","path":"/events/1/pose","value":"nope"}]""")
        assertTrue(failed is ScriptPatch.Outcome.Refused)
        assertTrue((failed as ScriptPatch.Outcome.Refused).errors[0].contains("test failed"))
        val badFrom = applyQuiet("""[{"op":"copy","from":"/colors/0","path":"/events/0/pose"}]""") as ScriptPatch.Outcome.Refused
        assertTrue(badFrom.errors[0].contains("first part of the path"))
    }

    @Test
    fun aMergeObjectPatchesMarkersAndStillRefusesWholeLists() {
        val merged = applyQuiet("""{"markers":{"end":9,"turn":null}}""") as ScriptPatch.Outcome.Applied
        assertEquals(mapOf("end" to 9f), Fixtures.scriptFromText(merged.text).markers)
        val whole = applyQuiet("""{"events":[]}""") as ScriptPatch.Outcome.Refused
        assertTrue(whole.errors[0].contains("not the whole list"))
        assertTrue((applyQuiet("""{"nonsense":1}""") as ScriptPatch.Outcome.Refused).errors[0].contains("JSON array of ops"))
    }

    @Test
    fun theOldCapsAreReplacedByTheSanityCaps() {
        assertEquals(20_000, ScriptPatch.MAX_OPS)
        assertEquals(4 * 1024 * 1024, ScriptPatch.MAX_PATCH_CHARS)
        val many = (1..201).joinToString(",", "[", "]") { """{"op":"add","path":"/blinkEvents/-","value":$it}""" }
        val a = applyQuiet(many) as ScriptPatch.Outcome.Applied
        assertEquals("201 ops were refused before", 201, a.opCount)
    }
}
