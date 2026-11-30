package com.example

import com.example.data.AnimScript
import com.example.data.ScriptEvent
import com.example.engine.MarkerPrePass
import com.example.engine.MarkerRef
import com.example.engine.MarkerTree
import com.example.engine.ScriptMarkers
import com.example.engine.ScriptValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WP3.3 named beats: the grammar, the resolver and the pre-pass, on plain Kotlin trees (no JSON text, so it runs the same on CI
 * and in the local JVM harness). The JSON adapters are covered by ShowcaseSampleTest (the sample uses markers) and, on CI only,
 * by ScriptTextJsonTest.
 */
class ScriptMarkersTest {

    /** Plain trees: a String is a string leaf, any Number is a number leaf. */
    private object Plain : MarkerTree {
        override fun asString(node: Any?): String? = node as? String
        override fun asNumber(node: Any?): Float? = (node as? Number)?.toFloat()
        override fun number(value: Float): Any = value
    }

    private fun obj(vararg p: Pair<String, Any?>): MutableMap<String, Any?> = linkedMapOf(*p)
    private fun arr(vararg v: Any?): MutableList<Any?> = mutableListOf(*v)

    @Suppress("UNCHECKED_CAST")
    private fun list(n: Any?): MutableList<Any?> = n as MutableList<Any?>

    @Suppress("UNCHECKED_CAST")
    private fun map(n: Any?): MutableMap<String, Any?> = n as MutableMap<String, Any?>

    // ── grammar ───────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun theGrammarAcceptsNameOffsetAndBlanks() {
        assertEquals(MarkerRef("beat", 0f), ScriptMarkers.parseRef("@beat"))
        assertEquals(MarkerRef("beat", 0.3f), ScriptMarkers.parseRef("@beat+0.3"))
        assertEquals(MarkerRef("beat", -0.2f), ScriptMarkers.parseRef("@beat-0.2"))
        assertEquals(MarkerRef("beat", 1f), ScriptMarkers.parseRef("@beat + 1"))
        assertEquals(MarkerRef("beat", 0.5f), ScriptMarkers.parseRef("@beat+.5"))
        assertEquals(MarkerRef("a_1", 2f), ScriptMarkers.parseRef("  @a_1+2  "))
        assertEquals(MarkerRef("_x", 0f), ScriptMarkers.parseRef("@_x"))
    }

    @Test
    fun anythingElseIsNotAReference() {
        for (text in listOf("", "beat", "@", "@1abc", "@beat+", "@beat*2", "12.5", "@beat+1+2", "@be at", "@beat-x", "@@beat")) {
            assertNull("not a reference: \"$text\"", ScriptMarkers.parseRef(text))
        }
    }

    @Test
    fun markerNamesAreIdentifiers() {
        assertTrue(ScriptMarkers.isValidName("intro"))
        assertTrue(ScriptMarkers.isValidName("_b2"))
        assertFalse(ScriptMarkers.isValidName("2b"))
        assertFalse(ScriptMarkers.isValidName("a b"))
        assertFalse(ScriptMarkers.isValidName("a-b"))
        assertFalse(ScriptMarkers.isValidName(""))
    }

    @Test
    fun resolveAddsTheOffsetAndKnowsUndefinedMarkers() {
        val table = mapOf("drop" to 4f)
        assertEquals(4.25f, ScriptMarkers.resolve(MarkerRef("drop", 0.25f), table)!!, 1e-6f)
        assertEquals(3.5f, ScriptMarkers.resolve(MarkerRef("drop", -0.5f), table)!!, 1e-6f)
        assertNull(ScriptMarkers.resolve(MarkerRef("nope", 0f), table))
    }

    @Test
    fun aLegacyScriptTextNeverTakesTheMarkerPath() {
        assertFalse(ScriptMarkers.mayUse("""{"events":[{"timeSec":1.5,"pose":"wave"}],"blinkEvents":[2.0]}"""))
        assertTrue(ScriptMarkers.mayUse("""{"events":[{"timeSec":"@a"}]}"""))
        assertTrue(ScriptMarkers.mayUse("""{"markers":{},"events":[]}"""))
    }

    // ── the pre-pass ──────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun everyTimeFieldInTheListResolves() {
        val root = obj(
            "markers" to obj("intro" to 1.5, "drop" to 4.0),
            "events" to arr(obj("timeSec" to "@intro", "pose" to "wave"), obj("timeSec" to 2.0, "pose" to "stand"), obj("timeSec" to "@drop-0.5")),
            "blinkEvents" to arr(0.5, "@drop+0.25", 3),
            "overlayLayers" to arr(obj("id" to "l1", "startSec" to "@intro", "endSec" to "@drop+1"))
        )
        assertEquals(emptyList<String>(), MarkerPrePass.run(root, Plain))
        val events = list(root["events"])
        assertEquals(1.5f, map(events[0])["timeSec"])
        assertEquals(2.0, map(events[1])["timeSec"])        // a number is left exactly as it was
        assertEquals(3.5f, map(events[2])["timeSec"])
        val blinks = list(root["blinkEvents"])
        assertEquals(listOf<Any?>(0.5, 4.25f, 3), blinks)
        val layer = map(list(root["overlayLayers"])[0])
        assertEquals(1.5f, layer["startSec"])
        assertEquals(5.0f, layer["endSec"])
    }

    @Test
    fun anUndefinedMarkerDropsItsItemAndSaysSo() {
        val root = obj(
            "markers" to obj("a" to 1.0),
            "events" to arr(obj("timeSec" to 0.0, "pose" to "stand"), obj("timeSec" to "@nope", "pose" to "wave"), obj("timeSec" to "@a")),
            "blinkEvents" to arr("@nope+1", 2.0),
            "overlayLayers" to arr(obj("id" to "keep", "startSec" to 1.0, "endSec" to 2.0), obj("id" to "gone", "startSec" to "@a", "endSec" to "@missing"))
        )
        val w = MarkerPrePass.run(root, Plain)
        assertEquals(3, w.size)
        assertTrue(w[0], w[0].startsWith("events[1] (pose \"wave\")") && w[0].contains("\"nope\" is not defined") && w[0].contains("dropped"))
        assertTrue(w[1], w[1].startsWith("blinkEvents[0]") && w[1].contains("dropped"))
        assertTrue(w[2], w[2].startsWith("overlayLayers[1] (id \"gone\")") && w[2].contains("\"missing\" is not defined"))
        val events = list(root["events"])
        assertEquals(2, events.size)
        assertEquals(1.0f, map(events[1])["timeSec"])
        assertEquals(listOf<Any?>(2.0), list(root["blinkEvents"]))
        assertEquals(listOf<Any?>("keep"), list(root["overlayLayers"]).map { map(it)["id"] })
    }

    @Test
    fun textThatIsNeitherANumberNorAReferenceDropsItsItem() {
        val root = obj("events" to arr(obj("timeSec" to "soon", "pose" to "wave"), obj("timeSec" to 1.0)))
        val w = MarkerPrePass.run(root, Plain)
        assertEquals(1, w.size)
        assertTrue(w[0], w[0].contains("neither a number nor a marker reference"))
        assertEquals(1, list(root["events"]).size)
    }

    @Test
    fun aTimeBeforeTheStartIsSetToZeroWithAWarning() {
        val root = obj("markers" to obj("a" to 0.2), "events" to arr(obj("timeSec" to "@a-0.5", "pose" to "wave")))
        val w = MarkerPrePass.run(root, Plain)
        assertEquals(1, w.size)
        assertTrue(w[0], w[0].contains("before the start") && w[0].contains("set to 0"))
        assertEquals(0f, map(list(root["events"])[0])["timeSec"])
    }

    @Test
    fun badMarkerEntriesAreRemovedSoTheyCannotBreakTheDecode() {
        val root = obj("markers" to obj("ok" to 1.0, "bad name" to 2.0, "str" to "x", "neg" to -1.0, "chain" to "@ok+1"))
        val w = MarkerPrePass.run(root, Plain)
        assertEquals(4, w.size)
        assertEquals(setOf("ok"), map(root["markers"]).keys)
        val notObject = obj("markers" to arr(1, 2))
        assertEquals(1, MarkerPrePass.run(notObject, Plain).size)
        assertFalse(notObject.containsKey("markers"))
    }

    @Test
    fun aScriptWithoutReferencesIsLeftExactlyAsItWas() {
        fun build() = obj("events" to arr(obj("timeSec" to 1.5, "pose" to "wave"), obj("timeSec" to 3)), "blinkEvents" to arr(2.0, 5.5), "overlayLayers" to arr(obj("id" to "x", "startSec" to 1.0, "endSec" to 2.0)))
        val root = build()
        assertEquals(emptyList<String>(), MarkerPrePass.run(root, Plain))
        assertEquals(build(), root)
    }

    @Test
    fun oddInputNeverThrows() {
        assertEquals(emptyList<String>(), MarkerPrePass.run(null, Plain))
        assertEquals(emptyList<String>(), MarkerPrePass.run("text", Plain))
        assertEquals(emptyList<String>(), MarkerPrePass.run(arr(1, 2), Plain))
        val root = obj("events" to arr(1, "a", null, arr()), "blinkEvents" to arr(null, true), "overlayLayers" to "none", "markers" to null)
        assertEquals(emptyList<String>(), MarkerPrePass.run(root, Plain))
    }

    // ── the validator carries the warnings ────────────────────────────────────────────────────────────────────────────

    @Test
    fun theValidatorReportsThePrePassWarningsFirstEvenForAnEmptyScript() {
        assertEquals(listOf("x"), ScriptValidator.validate(AnimScript(markerWarnings = listOf("x")), emptySet()))
        val withEvent = AnimScript(events = listOf(ScriptEvent(timeSec = 0f, pose = "no_such_pose")), markerWarnings = listOf("x"))
        val w = ScriptValidator.validate(withEvent, emptySet())
        assertEquals("x", w.first())
        assertTrue(w.size > 1)
        assertEquals(emptyList<String>(), ScriptValidator.validate(AnimScript(), emptySet()))
    }
}
