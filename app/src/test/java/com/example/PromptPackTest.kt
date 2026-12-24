package com.example

import com.example.engine.Onset
import com.example.engine.PromptPack
import com.example.engine.ScriptValidator
import com.example.engine.Transcript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** WP4.2 prompt pack assembly (pure code) and WP4.3 dialects: every EXAMPLE line in a dialect must decode and validate clean. */
class PromptPackTest {
    private val base = "BASE PROMPT"
    private val allOff = PromptPack.Options(includeMarkers = false, includeTranscript = false, includeReminders = false)

    private val builtIn = "\n\nBUILT-IN SOUNDS (valid for soundEffect and audio cues in every project): " +
        "click, confirm, error, glitch, drop, tick, toggle, bong, switch, pluck, question, select, open, close"

    @Test
    fun withEveryOptionOffItIsTheOldPromptButtonText() {
        assertEquals(base + builtIn + "\n\nTHIS PROJECT'S SOUND EFFECT LIBRARY: nothing beyond the built-in sounds and recipes you define yourself.",
            PromptPack.build(base, emptyList(), emptyList(), emptyList(), allOff))
        assertEquals(base + builtIn + "\n\nTHIS PROJECT'S SOUND EFFECT LIBRARY (valid for soundEffect, as are built-in sounds and recipes you define yourself): ding, whoosh",
            PromptPack.build(base, listOf("ding", "whoosh"), emptyList(), emptyList(), allOff))
    }

    @Test
    fun sectionsComeInOrderAndEmptyOnesAreLeftOut() {
        val onsets = listOf(Onset(2.0f, 0.5f), Onset(9.25f, 0.9f))
        val cues = Transcript.parse("0:01 hello\n0:05 world").cues
        val d = PromptPack.Dialect("story_host", "DIALECT: story host\nbody")
        val t = PromptPack.build(base, listOf("ding"), onsets, cues, PromptPack.Options(dialect = d))
        val order = listOf(base, "DIALECT: story host", "SOUND EFFECT LIBRARY", "SUGGESTED BEATS", "TRANSCRIPT", "OUTPUT RULES").map { t.indexOf(it) }
        assertTrue("order $order", order.all { it >= 0 } && order == order.sorted())
        assertTrue(t.contains("b1 0:02.0, b2 0:09.3") && t.contains("0:01.0 hello\n0:05.0 world"))
        val bare = PromptPack.build(base, emptyList(), emptyList(), emptyList())
        assertTrue("no beats, no transcript, no dialect", !bare.contains("SUGGESTED BEATS") && !bare.contains("TRANSCRIPT") && bare.contains("OUTPUT RULES"))
    }

    @Test
    fun beatSuggestionsAreTheStrongestInTimeOrderAndCapped() {
        val onsets = (0 until 40).map { Onset(it.toFloat(), (it % 7) / 7f + it / 1000f) }
        val s = PromptPack.markerSuggestions(onsets)
        assertEquals(PromptPack.MAX_SUGGESTED_MARKERS, s.size)
        assertTrue("time order and names", s.map { it.second } == s.map { it.second }.sorted() && s.first().first == "b1" && s.last().first == "b16")
        val floor = onsets.sortedByDescending { it.strength }[PromptPack.MAX_SUGGESTED_MARKERS - 1].strength
        assertTrue("only strong ones", s.all { (_, t) -> onsets.first { it.timeSec == t }.strength >= floor })
    }

    @Test
    fun aLongTranscriptIsCutWithANote() {
        val cues = (0 until 6000).map { Transcript.Cue(it.toFloat(), null, "a line of narration number $it") }
        val sec = PromptPack.transcriptSection(cues)
        assertTrue("size ${sec.length}", sec.length < PromptPack.MAX_TRANSCRIPT_CHARS + 400 && sec.contains("more lines omitted"))
    }

    private fun dialectDir(): File {
        val roots = listOfNotNull(System.getProperty("repo.root")?.let { File(it) }, File("."), File(".."), File("../.."))
        return roots.flatMap { r -> listOf(File(r, "app/src/main/assets/prompt/dialects"), File(r, "src/main/assets/prompt/dialects")) }.first { it.isDirectory }
    }

    @Test
    fun everyDialectExampleDecodesAndValidatesWithoutAWarning() {
        val files = dialectDir().listFiles { f -> f.name.endsWith(".txt") }!!.sortedBy { it.name }
        assertTrue("3 to 5 dialects, got ${files.size}", files.size in 3..5)
        for (f in files) {
            val text = f.readText()
            assertTrue("${f.name} starts with DIALECT:", text.startsWith("DIALECT:"))
            assertTrue("${f.name} is short", text.length < 2600)
            val examples = text.lines().filter { it.startsWith("EXAMPLE: ") }.map { it.removePrefix("EXAMPLE: ") }
            assertTrue("${f.name} has an example", examples.isNotEmpty())
            val (layerLines, eventLines) = examples.partition { it.contains("\"type\"") }
            val json = "{\"events\":[" + eventLines.joinToString(",") + "],\"overlayLayers\":[" + layerLines.joinToString(",") + "]}"
            val script = Fixtures.scriptFromText(json)
            assertEquals("${f.name}: every example decoded", examples.size, script.events.size + script.overlayLayers.size)
            val report = ScriptValidator.report(script, emptySet())
            assertTrue("${f.name}: ${report.warnings.map { it.rule + ": " + it.message }}", report.warnings.isEmpty())
        }
    }

    @Test
    fun theLibraryListsClipsAndRecipesOnceAndNamesTheMusic() {
        val t = PromptPack.build("base", listOf("ding"), emptyList(), emptyList(), recipeIds = listOf("chime", "ding"), musicIds = listOf("bed"))
        assertTrue(t, t.contains("yourself): ding, chime\nMUSIC this project already has (for audio cues): bed"))
    }

    @Test
    fun appControlAppendsTheSheetBeforeTheRulesAndChangesTheReplyShape() {
        val on = PromptPack.build("base", emptyList(), emptyList(), emptyList(), PromptPack.Options(appControl = true), "SHEET-TEXT")
        assertTrue(on.indexOf("APP CONTROL") in 0 until on.indexOf("SHEET-TEXT"))
        assertTrue(on.indexOf("SHEET-TEXT") < on.indexOf("OUTPUT RULES"))
        assertTrue(on.contains("separate merge object"))
        val off = PromptPack.build("base", emptyList(), emptyList(), emptyList(), PromptPack.Options(), "SHEET-TEXT")
        assertTrue(!off.contains("SHEET-TEXT") && off.contains("ONE JSON object only"))
        val noSheet = PromptPack.build("base", emptyList(), emptyList(), emptyList(), PromptPack.Options(appControl = true))
        assertEquals(off, noSheet)
    }
}
