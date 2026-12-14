package com.example

import com.example.data.AnimScript
import com.example.data.ScriptEvent
import com.example.engine.NearestName
import com.example.engine.ScriptValidator
import com.example.engine.ValidationReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** P0.5: the repair prompt names the nearest marker and pose, and can carry the script. Pure. */
class RepairHintsTest {

    private fun ev(t: Float, pose: String? = "stand_straight") = ScriptEvent(timeSec = t, pose = pose)

    private fun report(
        events: List<ScriptEvent> = listOf(ev(0f)),
        markers: Map<String, Float> = emptyMap(),
        warnings: List<String> = emptyList()
    ): ValidationReport = ScriptValidator.report(AnimScript(events = events, markers = markers, markerWarnings = warnings), emptySet())

    private fun markerHint(name: String, markers: Map<String, Float>): String = report(
        markers = markers,
        warnings = listOf("events[1] (pose \"wave\"): marker \"$name\" is not defined, so the event was dropped.")
    ).findings.single { it.rule == "marker" }.repairHint

    // ── a: the marker ────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun anUndefinedMarkerNamesTheNearestDefinedOneWithItsTime() {
        val hint = markerHint("wavee", mapOf("wave" to 3.0f))
        assertTrue(hint, hint.startsWith("Did you mean @wave, 3.0 s? "))
        assertTrue(hint, hint.contains("Write \"@wave\"") && hint.contains("add \"wavee\" to \"markers\""))
        assertTrue(hint, hint.endsWith("."))
        assertEquals("Did you mean @intro, 0.5 s? ", markerHint("intr", mapOf("intro" to 0.5f, "wave" to 3.0f)).substring(0, 28))
        assertTrue(markerHint("wavee", mapOf("wave" to 3.25f)).startsWith("Did you mean @wave, 3.25 s?"))
    }

    @Test
    fun whenNothingIsCloseTheDefinedMarkersAreListed() {
        val hint = markerHint("zzzzzz", mapOf("wave" to 3.0f, "intro" to 0.0f))
        assertTrue(hint, hint.startsWith("The defined markers are @intro (0.0 s), @wave (3.0 s). "))
        assertTrue(hint, hint.endsWith("."))
    }

    @Test
    fun withNoMarkersTheHintNamesTheMissingOne() {
        assertEquals("Add \"wavee\" to \"markers\", or write the time as a number of seconds.", markerHint("wavee", emptyMap()))
    }

    @Test
    fun theWarningTextItselfIsUnchanged() {
        val w = "events[1] (pose \"wave\"): marker \"wavee\" is not defined, so the event was dropped."
        assertEquals(w, report(markers = mapOf("wave" to 3.0f), warnings = listOf(w)).warnings.single().message)
    }

    // ── b: the pose ──────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun anUnknownPoseGivesTheEventIndexTheTimeAndTheNearestId() {
        val r = report(events = listOf(ev(0f), ev(2f), ev(4.5f, pose = "waveee"), ev(6f, pose = "waveee")))
        val m = r.findings.single { it.rule == "unknown-pose" }.message
        assertTrue(m, m.startsWith("Unknown pose id(s) — those events keep their other fields but HOLD the current pose: waveee"))
        assertTrue(m, m.contains("\"waveee\" at events[2] (4.50 s), events[3] (6.00 s), nearest built-in id \"wave\""))
    }

    @Test
    fun anUnknownPoseWithNothingCloseSaysSo() {
        val m = report(events = listOf(ev(0f, pose = "qqqqqqqqqqqq"))).findings.single { it.rule == "unknown-pose" }.message
        assertTrue(m, m.contains("\"qqqqqqqqqqqq\" at events[0] (0.00 s), no close built-in id"))
    }

    // ── c: the script in the prompt ──────────────────────────────────────────────────────────────────────────────────

    private val broken = report(events = listOf(ev(0f, pose = "waveee")))

    @Test
    fun theDefaultPromptIsUnchangedAndCarriesNoScript() {
        assertEquals(broken.toRepairPrompt(), broken.toRepairPrompt(null))
        assertFalse(broken.toRepairPrompt().contains("```"))
    }

    @Test
    fun theScriptIsAppendedUpToTwentyKilobytes() {
        val json = "{\"events\":[{\"timeSec\":0,\"pose\":\"waveee\"}]}"
        val p = broken.toRepairPrompt(json)
        assertTrue(p, p.startsWith(broken.toRepairPrompt()))
        assertTrue(p, p.endsWith("\n\nHere is the JSON to correct:\n```json\n$json\n```"))
        val atLimit = "x".repeat(ValidationReport.DEFAULT_MAX_SCRIPT_BYTES)
        assertTrue(broken.toRepairPrompt(atLimit).contains("Here is the JSON to correct"))
    }

    @Test
    fun aBiggerScriptIsLeftOutWithANote() {
        val big = "x".repeat(ValidationReport.DEFAULT_MAX_SCRIPT_BYTES + 1)
        val p = broken.toRepairPrompt(big)
        assertFalse(p, p.contains("```"))
        assertTrue(p, p.endsWith("The script is 21 KB, over the 20 KB limit for sending it along, so it is not included. Paste it into this chat yourself.)"))
        // The limit counts UTF-8 bytes, not characters.
        val wide = "é".repeat(ValidationReport.DEFAULT_MAX_SCRIPT_BYTES / 2 + 1)
        assertFalse(broken.toRepairPrompt(wide).contains("```"))
    }

    @Test
    fun withNothingToReportThereIsNoPromptEvenWithAScript() {
        val clean = report()
        assertEquals("", clean.toRepairPrompt("{}"))
        assertEquals("", clean.toRepairPrompt(null))
        assertEquals(broken.toRepairPrompt(), broken.toRepairPrompt("   "))
    }

    // ── the name matcher ─────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun theNearestNameIsStableAndOnlyWhenClose() {
        assertEquals(0, NearestName.distance("Wave", "wave"))
        assertEquals(1, NearestName.distance("wavee", "wave"))
        assertEquals(2, NearestName.distance("waveee", "wave"))
        assertEquals("wave", NearestName.closest("waveee", listOf("point", "wave", "waves_big")))
        assertEquals("wave", NearestName.closest("wavee", listOf("wavf", "wave")))   // a tie goes to the name that sorts first
        assertNull(NearestName.closest("x", listOf("wave", "intro")))
        assertNull(NearestName.closest("", listOf("wave")))
        assertNull(NearestName.closest("wave", emptyList()))
    }
}
