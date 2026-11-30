package com.example

import com.example.data.AnimScript
import com.example.data.AppJson
import com.example.data.ScriptText
import com.example.engine.ScriptValidator
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WP3.3 named beats through the real kotlinx parser. CI only (the local JVM harness stubs kotlinx.serialization; the pre-pass itself
 * runs there in ScriptMarkersTest, and ShowcaseSampleTest decodes the marker sample through both adapters).
 */
class ScriptTextJsonTest {
    private val json: Json = AppJson.storage

    private val markerScript = """
        {"markers": {"intro": 1.5, "drop": 4.0},
         "events": [
           {"timeSec": "@intro", "pose": "wave", "duration": 0.5},
           {"timeSec": 2.25, "pose": "stand_straight"},
           {"timeSec": "@drop-0.5", "pose": "wave"}],
         "blinkEvents": [0.5, "@drop+0.25"],
         "overlayLayers": [
           {"id": "logo", "type": "shape", "shape": "circle", "startSec": "@intro", "endSec": "@drop+1", "slot": "center"}]}
    """.trimIndent()

    @Test
    fun everyLegacyScriptDecodesExactlyAsBefore() {
        for (name in Fixtures.SCRIPT_NAMES) {
            val text = Fixtures.scriptText(name)
            assertEquals(name, json.decodeFromString<AnimScript>(text), ScriptText.decode(json, text))
        }
    }

    @Test
    fun anAtSignInACaptionAloneChangesNothing() {
        val text = """{"events":[{"timeSec":1.5,"pose":"wave","caption":"mail me @ home"}],"blinkEvents":[2.0]}"""
        assertEquals(json.decodeFromString<AnimScript>(text), ScriptText.decode(json, text))
    }

    @Test
    fun referencesAreResolvedBeforeTheDecode() {
        val s = ScriptText.decode(json, markerScript)
        assertEquals(listOf(1.5f, 2.25f, 3.5f), s.events.map { it.timeSec })
        assertEquals(listOf(0.5f, 4.25f), s.blinkEvents)
        assertEquals(1.5f, s.overlayLayers[0].startSec, 0f)
        assertEquals(5.0f, s.overlayLayers[0].endSec, 0f)
        assertEquals(mapOf("intro" to 1.5f, "drop" to 4.0f), s.markers)
        assertEquals(emptyList<String>(), s.markerWarnings)
        assertTrue(ScriptValidator.validate(s, emptySet()).none { it.contains("marker", ignoreCase = true) })
    }

    @Test
    fun anUnresolvedReferenceDropsItsItemAndTheValidatorSaysSo() {
        val text = """{"markers":{"a":1.0},"events":[{"timeSec":"@a","pose":"wave"},{"timeSec":"@nope","pose":"wave"}],"blinkEvents":["@nope"]}"""
        val s = ScriptText.decode(json, text)
        assertEquals(1, s.events.size)
        assertEquals(emptyList<Float>(), s.blinkEvents)
        val w = ScriptValidator.validate(s, emptySet())
        assertTrue(w.size >= 2)
        assertTrue(w[0], w[0].startsWith("events[1]") && w[0].contains("\"nope\" is not defined"))
        assertTrue(w[1], w[1].startsWith("blinkEvents[0]"))
    }

    @Test
    fun badMarkersNeverMakeTheScriptFailToParse() {
        val a = ScriptText.decode(json, """{"markers":[1,2],"events":[{"timeSec":1.0,"pose":"wave"}]}""")
        assertEquals(emptyMap<String, Float>(), a.markers)
        assertEquals(1, a.markerWarnings.size)
        val b = ScriptText.decode(json, """{"markers":{"x":"soon","ok":2.0},"events":[{"timeSec":"@ok","pose":"wave"}]}""")
        assertEquals(mapOf("ok" to 2.0f), b.markers)
        assertEquals(2.0f, b.events[0].timeSec, 0f)
        assertEquals(1, b.markerWarnings.size)
    }

    @Test
    fun theWarningsAreNotPartOfTheJson() {
        val s = ScriptText.decode(json, """{"events":[{"timeSec":"@nope","pose":"wave"}]}""")
        assertEquals(1, s.markerWarnings.size)
        val out = json.encodeToString(s)
        assertFalse(out, out.contains("markerWarnings"))
        assertEquals(s.copy(markerWarnings = emptyList()), json.decodeFromString<AnimScript>(out))
    }

    @Test
    fun theTreeRoundTripKeepsEveryValue() {
        val el = json.parseToJsonElement(markerScript)
        assertEquals(el, ScriptText.fromPlain(ScriptText.toPlain(el)))
    }
}
