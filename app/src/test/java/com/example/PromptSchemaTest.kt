package com.example

import com.example.data.AnimScript
import com.example.data.AudioReactEntry
import com.example.data.ProjectDef
import com.example.data.CameraReactWindow
import com.example.data.OverlayAnimKeyframe
import com.example.data.OverlayBehavior
import com.example.data.OverlayLayer
import com.example.data.ScriptEvent
import com.example.engine.OverlayCounters
import com.example.engine.OverlayTransitions
import com.example.engine.ScriptValidator
import com.example.engine.acting.ActVocabulary
import com.example.engine.audio.SynthBank
import com.example.engine.audio.SynthCache
import com.example.engine.doc.AiPatch
import com.example.engine.doc.DocState
import com.example.engine.doc.DocStore
import com.example.engine.doc.DocValidation
import com.example.engine.audio.SynthCue
import com.example.engine.audio.SynthCues
import com.example.engine.audio.SynthDelay
import com.example.engine.audio.SynthFilter
import com.example.engine.audio.SynthLfo
import com.example.engine.audio.SynthMusic
import com.example.engine.audio.SynthRecipe
import com.example.engine.audio.SynthTrack
import com.example.engine.audio.SynthVoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Modifier

/** WP4.4: the AI prompt documents exactly the schema the code has (I5), stays small, matches its mirror, and its example is valid. */
class PromptSchemaTest {
    private fun repoRoot(): File {
        val roots = listOfNotNull(System.getProperty("repo.root")?.let { File(it) }, File("."), File(".."), File("../.."))
        return roots.first { File(it, "app/src/main/assets/prompt/system_prompt.txt").isFile }
    }

    private val prompt: String by lazy { File(repoRoot(), "app/src/main/assets/prompt/system_prompt.txt").readText(Charsets.UTF_8) }

    private val classes: List<Class<*>> = listOf(
        ScriptEvent::class.java, com.example.data.WalkOrder::class.java, OverlayLayer::class.java, AnimScript::class.java, OverlayBehavior::class.java,
        AudioReactEntry::class.java, CameraReactWindow::class.java, OverlayAnimKeyframe::class.java,
        SynthBank::class.java, SynthRecipe::class.java, SynthVoice::class.java, SynthFilter::class.java, SynthLfo::class.java,
        SynthDelay::class.java, SynthMusic::class.java, SynthTrack::class.java, SynthCue::class.java
    )

    private fun fieldNames(c: Class<*>): List<String> =
        c.declaredFields.filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic }.map { it.name }.filter { it != "markerWarnings" }

    @Test
    fun everyFieldOfTheSchemaIsDocumented() {
        val missing = classes.flatMap { c -> fieldNames(c).filter { !Regex("\\b" + it + "\\b").containsMatchIn(prompt) }.map { c.simpleName + "." + it } }
        assertTrue("fields the prompt never names: $missing", missing.isEmpty())
    }

    @Test
    fun everyFieldNamedInThePromptExistsInCode() {
        val known = classes.flatMap { fieldNames(it) }.toSet()
        val camel = Regex("\\b[a-z]+(?:[A-Z][a-z0-9]*)+\\b").findAll(prompt).map { it.value }.toSet()
        assertTrue("camelCase names that are no field: ${camel - known}", (camel - known).isEmpty())
        // L2.5: the patch example's keys and the document's section names are not script fields
        val documentWords = setOf("op", "path", "value") + com.example.engine.doc.Sections.ALL
        val plain = Regex("\"([A-Za-z]+)\"\\s*:").findAll(prompt).map { it.groupValues[1] }.toSet()
        val others = plain - known - documentWords - setOf("hook", "problem", "turn")
        assertTrue("quoted keys that are no field: $others", others.isEmpty())
    }

    @Test
    fun everyClosedVocabularyValueIsListed() {
        val values = ActVocabulary.VERBS + ActVocabulary.EMOTES + OverlayCounters.FORMATS + OverlayTransitions.STYLES +
            listOf("block", "word", "char", "counter", "oscillate", "orbit", "drift", "pulse", "follow", "narration", "music", "bass", "mid", "treble", "tight", "medium", "slow", "zoom", "shake")
        val missing = values.filter { !Regex("\\b" + it + "\\b").containsMatchIn(prompt) }
        assertTrue("vocabulary values the prompt never names: $missing", missing.isEmpty())
    }

    @Test
    fun theBasePromptIsSmallerThanBefore() {
        val bytes = prompt.toByteArray(Charsets.UTF_8).size
        assertTrue("size $bytes bytes", bytes <= 49152)
    }

    @Test
    fun theMirrorInPromptConsiderationsIsByteIdentical() {
        val doc = File(repoRoot(), "PROMPT_CONSIDERATIONS.md").readText(Charsets.UTF_8).split("\n")
        val fences = doc.indices.filter { doc[it] == "```" }
        val open = fences[0]
        val close = fences[1]
        val block = doc.subList(open + 1, close).joinToString("\n")
        assertEquals(prompt.trimEnd('\n'), block)
    }

    @Test
    fun theExamplePatchOfTheDocumentSectionIsAPatchTheLiveTabTakes() {
        val line = prompt.substringAfter("== CHANGING AN EXISTING PROJECT").substringAfter("for example ").substringBefore(" (op is")
        val parsed = com.example.engine.ScriptPatch.parseChange(line)
        assertTrue(parsed.errors.toString(), parsed.change != null)
    }

    @Test
    fun theExampleSoundsOfThePromptApplyInTheLiveTabAndPlay() {
        val line = prompt.substringAfter("== YOUR OWN SOUNDS AND MUSIC").lines().first { it.startsWith("{\"audio\"") }
        val store = DocStore(DocState(ProjectDef(id = "p", lastModifiedMs = 1L)), Fixtures.docCodec())
        val outcome = AiPatch.apply(store, line, DocValidation::warnings)
        assertTrue((outcome as? AiPatch.Outcome.Refused)?.errors.toString(), outcome is AiPatch.Outcome.Applied)
        val bank = store.state.project.audio
        val plan = SynthCues.plan(emptyList(), emptySet(), bank, emptyMap())
        assertEquals(2, plan.placements.size)
        val warnings = ArrayList<String>()
        assertEquals(2, SynthCues.render(plan.placements, bank, SynthCache(), warnings).size)
        assertTrue(warnings.toString(), warnings.isEmpty())
    }

    @Test
    fun theExampleDecodesAndValidatesWithoutAWarning() {
        val json = prompt.substringAfter("== EXAMPLE").substringAfter("\n").trim()
        val script = Fixtures.scriptFromText(json)
        assertEquals(4, script.events.size)
        assertEquals(3, script.overlayLayers.size)
        assertTrue("markers resolved: ${script.markerWarnings}", script.markerWarnings.isEmpty())
        val report = ScriptValidator.report(script, emptySet())
        assertTrue(report.warnings.map { it.rule + ": " + it.message }.toString(), report.warnings.isEmpty())
    }
}
