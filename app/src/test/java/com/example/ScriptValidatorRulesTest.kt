package com.example

import com.example.data.AnimScript
import com.example.data.OverlayAnimKeyframe
import com.example.data.OverlayBehavior
import com.example.data.OverlayLayer
import com.example.data.ScriptEvent
import com.example.engine.ScriptValidator
import com.example.engine.Severity
import com.example.engine.StickFigureRig
import com.example.engine.ValidationReport
import com.example.engine.acting.ActVocabulary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WP3.5: every finding has a rule id and a repair hint; the new rules (reads density, text box overlap, text outside the safe
 * area, static framing, crowded screen) each have a positive and a negative fixture; the order is stable; the repair prompt is
 * paste-ready; and every OLDER rule's message is classified (none falls back to rule "other").
 */
class ScriptValidatorRulesTest {

    private fun ev(t: Float, pose: String? = "stand_straight", caption: String? = null) = ScriptEvent(timeSec = t, pose = pose, caption = caption)
    private fun script(events: List<ScriptEvent> = listOf(ev(0f)), layers: List<OverlayLayer> = emptyList(), warnings: List<String> = emptyList()) =
        AnimScript(events = events, overlayLayers = layers, markerWarnings = warnings)

    private fun report(s: AnimScript, ids: Set<String> = emptySet()): ValidationReport = ScriptValidator.report(s, ids)
    private fun rules(s: AnimScript, ids: Set<String> = emptySet()) = report(s, ids).findings.map { it.rule }

    private fun text(id: String, start: Float, end: Float, slot: String? = null, x: Float = 0.5f, y: Float = 0.5f, text: String = "Hello world", align: String = "center") =
        OverlayLayer(id = id, type = "text", startSec = start, endSec = end, slot = slot, x = x, y = y, text = text, align = align)

    private fun shape(id: String, start: Float = 0f, end: Float = 10f, x: Float = 0.1f, y: Float = 0.1f) =
        OverlayLayer(id = id, type = "shape", shape = "circle", startSec = start, endSec = end, x = x, y = y, slot = null)

    // ── reads density ─────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun readDensityFlagsThreeTextsWithinAFifthOfASecond() {
        val s = script(listOf(ev(10f, caption = "a"), ev(10.1f, caption = "b"), ev(10.3f, caption = "c")))
        val f = report(s).findings.single { it.rule == "read-density" }
        assertEquals(Severity.WARNING, f.severity)
        assertTrue(f.message, f.message.contains("10.00s"))
        // a text layer counts as a read too
        val mixed = script(listOf(ev(5f, caption = "a"), ev(5.2f, caption = "b")), listOf(text("t", 5.3f, 8f, slot = "lower")))
        assertTrue(rules(mixed).contains("read-density"))
    }

    @Test
    fun readDensityLeavesSpacedTextsAlone() {
        assertFalse(rules(script(listOf(ev(10f, caption = "a"), ev(10.5f, caption = "b"), ev(11f, caption = "c")))).contains("read-density"))
        assertFalse(rules(script(listOf(ev(10f, caption = "a"), ev(10.1f, caption = "b")))).contains("read-density"))   // two are fine
        assertFalse(rules(script(listOf(ev(10f, caption = "a"), ev(10.2f, caption = "b"), ev(10.45f, caption = "c")))).contains("read-density"))   // 0.45 s for three
    }

    // ── text boxes ────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun overlappingTextBoxesAreFlaggedWhenTheyAreNotInTheSameSlot() {
        val s = script(layers = listOf(text("a", 0f, 5f, slot = "upper"), text("b", 1f, 6f, slot = null, y = 0.24f)))
        val f = report(s).findings.single { it.rule == "text-box-overlap" }
        assertEquals(Severity.WARNING, f.severity)
        assertTrue(f.message, f.message.contains("'a'") && f.message.contains("'b'"))
    }

    @Test
    fun separateTextBoxesDisjointTimesAndAlreadyReportedPairsAreNotFlagged() {
        assertFalse(rules(script(layers = listOf(text("a", 0f, 5f, slot = "upper"), text("b", 0f, 5f, slot = "lower")))).contains("text-box-overlap"))
        assertFalse(rules(script(layers = listOf(text("a", 0f, 5f, slot = "upper"), text("b", 5f, 9f, slot = null, y = 0.24f)))).contains("text-box-overlap"))
        // same slot: the older overlay-collision rule already says it, this one stays quiet
        val same = rules(script(layers = listOf(text("a", 0f, 5f, slot = "upper"), text("b", 1f, 6f, slot = "upper"))))
        assertTrue(same.contains("overlay-collision"))
        assertFalse(same.contains("text-box-overlap"))
    }

    // ── safe area (info) ──────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun textOutsideTheSafeAreaIsAnInfoAndNotInTheEditorList() {
        val s = script(layers = listOf(text("edge", 0f, 5f, x = 0.05f, y = 0.5f)))
        val f = report(s).findings.single { it.rule == "text-outside-safe" }
        assertEquals(Severity.INFO, f.severity)
        assertTrue(f.message, f.message.contains("edge") && f.message.contains("x=0.05"))
        assertEquals(emptyList<String>(), ScriptValidator.validate(s, emptySet()))   // the editor list has warnings only
        assertTrue(report(script(layers = listOf(text("low", 0f, 5f, slot = "lower")))).findings.none { it.rule == "text-outside-safe" })
        assertTrue(report(script(layers = listOf(text("top", 0f, 5f, x = 0.5f, y = 0.95f)))).findings.any { it.rule == "text-outside-safe" })
    }

    // ── static framing (info) ─────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun aLongStretchAtDeadCentreIsAnInfo() {
        val s = script(listOf(ev(0f), ev(60f)))
        val f = report(s).findings.single { it.rule == "static-framing" }
        assertEquals(Severity.INFO, f.severity)
        assertTrue(f.message, f.message.contains("0.00s to 60.00s"))
        assertTrue(rules(script(listOf(ev(0f), ev(45.5f)))).contains("static-framing"))
    }

    @Test
    fun framingThatChangesOrAShortStretchIsFine() {
        assertFalse(rules(script(listOf(ev(0f), ev(20f)))).contains("static-framing"))
        assertFalse(rules(script(listOf(ev(0f), ev(45f)))).contains("static-framing"))            // exactly the limit
        val moved = script(listOf(ev(0f), ScriptEvent(timeSec = 30f, pose = "stand_straight", figureX = 0.3f), ev(60f)))
        assertFalse(rules(moved).contains("static-framing"))
        val zoomed = script(listOf(ev(0f), ScriptEvent(timeSec = 40f, cameraZoom = 1.2f), ev(80f)))
        assertFalse(rules(zoomed).contains("static-framing"))
    }

    // ── crowded screen ────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun moreThanEightOverlaysAtOnceIsFlagged() {
        val nine = (0 until 9).map { shape("s$it", x = 0.1f + it * 0.1f) }
        val f = report(script(layers = nine)).findings.single { it.rule == "too-many-overlays" }
        assertEquals(Severity.WARNING, f.severity)
        assertTrue(f.message, f.message.startsWith("9 overlay layers"))
    }

    @Test
    fun eightAtOnceOrNineSpreadOverTimeIsFine() {
        assertFalse(rules(script(layers = (0 until 8).map { shape("s$it", x = 0.1f + it * 0.1f) })).contains("too-many-overlays"))
        val staggered = (0 until 9).map { shape("s$it", start = it * 2f, end = it * 2f + 3f, x = 0.1f + it * 0.1f) }   // at most two at a time
        assertFalse(rules(script(layers = staggered)).contains("too-many-overlays"))
    }

    // ── ordering, hints, the prompt ───────────────────────────────────────────────────────────────────────────────────

    @Test
    fun theOrderIsStableMarkersThenOlderRulesThenTheNewOnes() {
        val s = script(
            events = listOf(ev(0f, caption = "a"), ev(0.1f, pose = "stand_straight", caption = "b"), ScriptEvent(timeSec = 0.2f, pose = "nope", caption = "c"), ev(70f)),
            layers = listOf(text("edge", 1f, 5f, x = 0.04f)),
            warnings = listOf("events[3]: marker \"x\" is not defined, so the event was dropped.")
        )
        val r = rules(s)
        assertEquals(listOf("marker", "unknown-pose", "read-density", "text-outside-safe", "static-framing"), r)
        assertEquals(report(s), report(s))                                   // deterministic
        assertEquals(r, rules(s.copy(markerWarnings = s.markerWarnings)))
    }

    @Test
    fun everyFindingHasARuleAndAnImperativeHintThatEndsInAFullStop() {
        val s = script(listOf(ev(0f, caption = "a"), ev(0.1f, caption = "b"), ev(0.2f, pose = "nope", caption = "c"), ev(70f)), listOf(text("edge", 0f, 5f, x = 0.04f)), listOf("Marker \"1x\" was dropped: ."))
        for (f in report(s).findings) {
            assertTrue(f.rule, f.rule.isNotBlank() && f.rule != "other")
            assertTrue("${f.rule}: ${f.repairHint}", f.repairHint.endsWith(".") && f.repairHint.length > 10)
        }
    }

    @Test
    fun theRepairPromptIsPasteReady() {
        val s = script(listOf(ev(0f, pose = "nope"), ev(70f)), listOf(text("edge", 0f, 5f, x = 0.04f)))
        val p = report(s).toRepairPrompt()
        assertTrue(p, p.startsWith("Your JSON had these problems; return the full corrected JSON only:\n1. Unknown pose id(s)"))
        assertTrue(p, p.contains("   Fix: Replace each unknown pose id"))
        assertTrue(p, p.contains("Optional suggestions"))
        assertTrue(p, p.indexOf("Unknown pose") < p.indexOf("Optional suggestions") && p.indexOf("Optional suggestions") < p.indexOf("safe area"))
        // only suggestions: the JSON is valid
        val only = report(script(layers = listOf(text("edge", 0f, 5f, x = 0.04f)))).toRepairPrompt()
        assertTrue(only, only.startsWith("Your JSON is valid;"))
        assertEquals("", report(script()).toRepairPrompt())
    }

    @Test
    fun theRepairPromptListsRepeatedRulesOnceWithEveryId() {
        val ids = listOf("a", "b", "c", "d", "e", "f", "g")
        val layers = ids.mapIndexed { i, id -> shape(id, x = 0.2f + 0.1f * i, y = 0.5f) }
        val r = report(script(layers = layers))
        assertEquals(7, r.findings.count { it.rule == "overlay-over-figure" })            // the editor still lists one line per layer
        assertEquals(7, r.warnings.count { it.message.contains("may overlap the figure") })
        val p = r.toRepairPrompt()
        assertEquals(p, 1, Regex("may overlap the figure").findAll(p).count())
        assertEquals(p, 1, Regex("Fix: Move the layer away from the figure").findAll(p).count())
        assertTrue(p, p.contains("Overlay layers " + ids.joinToString { "'$it'" } + " may overlap the figure"))
        assertTrue(p, p.startsWith("Your JSON had these problems; return the full corrected JSON only:\n1. Overlay layers"))
        // pairs merge too, and a single finding keeps its own message
        val three = report(script(layers = listOf(shape("p"), shape("q"), shape("r")).map { it.copy(x = 0.95f, y = 0.95f) })).toRepairPrompt()
        assertEquals(three, 1, Regex("overlap in both time and position").findAll(three).count())
        assertTrue(three, three.contains("'p' and 'q'; 'p' and 'r'; 'q' and 'r'"))
        val one = report(script(layers = listOf(shape("only", x = 0.5f, y = 0.5f)))).toRepairPrompt()
        assertTrue(one, one.contains("Overlay layer 'only' may overlap the figure during its active window"))
    }

    @Test
    fun validateIsTheWarningsOfTheReport() {
        val s = script(listOf(ev(0f, pose = "nope"), ev(70f)), listOf(text("edge", 0f, 5f, x = 0.04f)))
        assertEquals(report(s).warnings.map { it.message }, ScriptValidator.validate(s, emptySet()))
        assertEquals(1, ScriptValidator.validate(s, emptySet()).size)
    }

    // ── every older rule has its id (none falls back to "other") ──────────────────────────────────────────────────────

    private val plainVerb = ActVocabulary.VERBS.first { !ActVocabulary.needsTarget(it) }
    private val targetVerb = ActVocabulary.VERBS.first { ActVocabulary.needsTarget(it) }
    private val bone = StickFigureRig.BONE_INDEX.keys.first()

    private fun layer(id: String, type: String = "shape", start: Float = 0f, end: Float = 5f, slot: String? = "upper", block: (OverlayLayer) -> OverlayLayer = { it }) =
        block(OverlayLayer(id = id, type = type, shape = "circle", startSec = start, endSec = end, slot = slot))

    @Test
    fun everyOlderRuleIsClassified() {
        val cases: List<Triple<String, AnimScript, Set<String>>> = listOf(
            Triple("unknown-pose", script(listOf(ev(0f, "nope"))), emptySet()),
            Triple("empty-event", script(listOf(ev(0f), ScriptEvent(timeSec = 2f))), emptySet()),
            Triple("unknown-act", script(listOf(ScriptEvent(timeSec = 0f, act = "fly"))), emptySet()),
            Triple("unknown-emote", script(listOf(ScriptEvent(timeSec = 0f, emote = "blargh"))), emptySet()),
            Triple("act-stacking", script(listOf(ScriptEvent(timeSec = 0f, act = plainVerb), ScriptEvent(timeSec = 0.5f, act = plainVerb))), emptySet()),
            Triple("act-target", script(listOf(ScriptEvent(timeSec = 0f, act = targetVerb))), emptySet()),
            Triple("act-target-layer", script(listOf(ScriptEvent(timeSec = 0f, act = targetVerb, actTarget = "layer:ghost"))), emptySet()),
            Triple("act-intensity", script(listOf(ScriptEvent(timeSec = 0f, act = plainVerb, actIntensity = 2f))), emptySet()),
            Triple("unknown-ease", script(listOf(ScriptEvent(timeSec = 0f, pose = "stand_straight", ease = "zigzag"))), emptySet()),
            Triple("unknown-scene-shape", script(listOf(ScriptEvent(timeSec = 0f, sceneShape = "moon"))), emptySet()),
            Triple("unknown-atmosphere", script(listOf(ScriptEvent(timeSec = 0f, sceneAtmosphere = "hail"))), emptySet()),
            Triple("no-sound-effects", script(listOf(ScriptEvent(timeSec = 0f, soundEffect = "boom"))), emptySet()),
            Triple("unknown-sound-effect", script(listOf(ScriptEvent(timeSec = 0f, soundEffect = "boom"))), setOf("pop")),
            Triple("unknown-background-style", script(listOf(ScriptEvent(timeSec = 0f, backgroundStyle = "plaid"))), emptySet()),
            Triple("figure-off-screen", script(listOf(ScriptEvent(timeSec = 0f, pose = "stand_straight", figureX = 1.6f))), emptySet()),
            Triple("overlay-over-figure", script(layers = listOf(layer("mid", slot = null) { it.copy(x = 0.5f, y = 0.5f) })), emptySet()),
            Triple("same-timestamp", script(listOf(ev(1f), ev(1f))), emptySet()),
            Triple("unknown-overlay-type", script(layers = listOf(layer("a", type = "blob"))), emptySet()),
            Triple("unknown-overlay-shape", script(layers = listOf(layer("a") { it.copy(shape = "star") })), emptySet()),
            Triple("unknown-enter-style", script(layers = listOf(layer("a") { it.copy(enterStyle = "spin") })), emptySet()),
            Triple("unknown-exit-style", script(layers = listOf(layer("a") { it.copy(exitStyle = "spin") })), emptySet()),
            Triple("unknown-enter-ease", script(layers = listOf(layer("a") { it.copy(enterEase = "zigzag") })), emptySet()),
            Triple("unknown-exit-ease", script(layers = listOf(layer("a") { it.copy(exitEase = "zigzag") })), emptySet()),
            Triple("unknown-keyframe-ease", script(layers = listOf(layer("a") { it.copy(anim = listOf(OverlayAnimKeyframe(t = 0f, ease = "zigzag"))) })), emptySet()),
            Triple("unknown-slot", script(layers = listOf(layer("a", slot = "middle"))), emptySet()),
            Triple("unknown-particle-shape", script(layers = listOf(layer("a", type = "particles") { it.copy(particleShape = "star") })), emptySet()),
            Triple("figure-layer-pose", script(layers = listOf(layer("a", type = "figure") { it.copy(pose = "my_custom") })), emptySet()),
            Triple("unknown-physics", script(layers = listOf(layer("a") { it.copy(physics = "float") })), emptySet()),
            Triple("unknown-text-mode", script(layers = listOf(layer("a", type = "text") { it.copy(text = "one two three", textMode = "line") })), emptySet()),
            Triple("text-mode-units", script(layers = listOf(layer("a", type = "text") { it.copy(text = "single", textMode = "word") })), emptySet()),
            Triple("text-mode-on-non-text", script(layers = listOf(layer("a") { it.copy(textMode = "word") })), emptySet()),
            Triple("unknown-behavior", script(layers = listOf(layer("a") { it.copy(behavior = OverlayBehavior(type = "wobble")) })), emptySet()),
            Triple("unknown-behavior-prop", script(layers = listOf(layer("a") { it.copy(behavior = OverlayBehavior(type = "oscillate", prop = "zzz")) })), emptySet()),
            Triple("behavior-on-particles", script(layers = listOf(layer("a", type = "particles") { it.copy(behavior = OverlayBehavior(type = "oscillate")) })), emptySet()),
            Triple("behavior-period", script(layers = listOf(layer("a") { it.copy(behavior = OverlayBehavior(type = "oscillate", periodSec = 0.001f)) })), emptySet()),
            Triple("follow-target", script(layers = listOf(layer("a") { it.copy(behavior = OverlayBehavior(type = "follow", target = "ghost")) })), emptySet()),
            Triple("follow-lag", script(layers = listOf(layer("a"), layer("b") { it.copy(behavior = OverlayBehavior(type = "follow", target = "a", lagSec = 6f)) })), emptySet()),
            Triple("follow-gain", script(layers = listOf(layer("a"), layer("b") { it.copy(behavior = OverlayBehavior(type = "follow", target = "a", amount = 12f)) })), emptySet()),
            Triple("unknown-parent-bone", script(layers = listOf(layer("a") { it.copy(parentBone = "zzz") })), emptySet()),
            Triple("parent-both", script(layers = listOf(layer("a") { it.copy(parentBone = bone, parentLayer = "b") }, layer("b"))), emptySet()),
            Triple("parent-layer-missing", script(layers = listOf(layer("a") { it.copy(parentLayer = "ghost") })), emptySet()),
            Triple("parent-cycle", script(layers = listOf(layer("a") { it.copy(parentLayer = "b") }, layer("b") { it.copy(parentLayer = "a") })), emptySet()),
            Triple("screen-space-parent", script(layers = listOf(layer("a") { it.copy(screenSpace = true, parentBone = bone) })), emptySet()),
            Triple("anim-opacity-exit", script(layers = listOf(layer("a") { it.copy(anim = listOf(OverlayAnimKeyframe(t = 0f, opacity = 1f), OverlayAnimKeyframe(t = 1f, opacity = 1f)), exitStyle = "fade") })), emptySet()),
            Triple("window-empty", script(layers = listOf(layer("a", start = 5f, end = 5f))), emptySet()),
            Triple("overlay-collision", script(layers = listOf(layer("a", slot = "lower"), layer("b", slot = "lower"))), emptySet())
        )
        for ((rule, s, ids) in cases) {
            val r = report(s, ids)
            assertTrue("$rule is reported: ${r.findings.map { it.rule }}", r.findings.any { it.rule == rule })
            assertTrue("$rule: nothing falls back to other: ${r.findings.filter { it.rule == "other" }.map { it.message }}", r.findings.none { it.rule == "other" })
        }
    }

    // ── WP5.1: transcript coverage (INFO) ─────────────────────────────────────────────────────────────────────────────

    private val transcript = "0:00 one\n0:10 two\n0:20 three\n0:30 four\n0:40 five"

    @Test
    fun transcriptCoverageNamesUncoveredLinesAsAnInfoNote() {
        val s = script(listOf(ev(0.2f), ev(10.2f)))
        val r = ScriptValidator.report(s, emptySet(), transcript = transcript)
        val f = r.findings.single { it.rule == "transcript-coverage" }
        assertEquals(Severity.INFO, f.severity)
        assertTrue(f.message, f.message.startsWith("3 of 5 transcript lines"))
        assertTrue(f.message, f.message.contains("0:20.0 \"three\""))
        assertTrue(r.warnings.none { it.rule == "transcript-coverage" })
        assertTrue(r.toRepairPrompt().contains("transcript lines"))
    }

    @Test
    fun transcriptCoverageIsSilentWhenCoveredEmptyOrNotGiven() {
        val covered = script((0..4).map { ev(it * 10f + 0.1f) })
        assertTrue(ScriptValidator.report(covered, emptySet(), transcript = transcript).findings.none { it.rule == "transcript-coverage" })
        assertTrue(ScriptValidator.report(script(), emptySet()).findings.none { it.rule == "transcript-coverage" })
        assertTrue(ScriptValidator.report(script(), emptySet(), transcript = "   ").findings.none { it.rule == "transcript-coverage" })
        assertTrue(ScriptValidator.report(script(), emptySet(), transcript = "no times here").findings.none { it.rule == "transcript-coverage" })
        // a script with nothing yet is not flagged line by line
        assertTrue(ScriptValidator.report(AnimScript(), emptySet(), transcript = transcript).findings.none { it.rule == "transcript-coverage" })
    }

    @Test
    fun anOverlayLayerCountsAsSomethingHappening() {
        val s = script(listOf(ev(0.1f)), layers = listOf(text("t", 10.5f, 12f)))
        val f = ScriptValidator.report(s, emptySet(), transcript = "0:00 a\n0:10 b").findings
        assertTrue(f.none { it.rule == "transcript-coverage" })
    }
}
