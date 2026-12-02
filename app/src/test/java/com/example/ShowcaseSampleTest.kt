package com.example

import com.example.data.AmplitudeSettings
import com.example.engine.Expression
import com.example.engine.ScriptValidator
import com.example.engine.StickFigureRig
import com.example.engine.acting.ActVocabulary
import com.example.engine.acting.ActingContext
import com.example.engine.acting.ActingIntensity
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WP2.7: `docs/samples/v2_showcase.json` is the one script John pastes to see everything V2 added so far. It must keep parsing
 * and validating cleanly, must keep exercising every new field (all ten act verbs, all nine emotes, all six expressions, walk
 * cycles, events without a pose, a layer to look at), and must run through the engine at every acting level without a fault.
 */
class ShowcaseSampleTest {

    private val script = Fixtures.scriptFromText(Fixtures.docSample("v2_showcase"))

    @Test
    fun itParsesAndTheValidatorHasNothingToSay() {
        assertTrue("events: ${script.events.size}", script.events.size >= 50)
        assertEquals(script.events.map { it.timeSec }.sorted(), script.events.map { it.timeSec })
        assertEquals(emptyList<String>(), ScriptValidator.validate(script, emptySet()))
    }

    @Test
    fun theReportHasNoWarningsAndOneNoteAboutTheStaticFraming() {
        // WP3.5: the showcase shows acting, not framing: it never moves the figure or the camera, so the validator notes that (INFO, not
        // listed in the editor) and says nothing else. A new rule that fires on the showcase must be a conscious change.
        val report = ScriptValidator.report(script, emptySet())
        assertEquals(emptyList<String>(), report.warnings.map { it.message })
        assertEquals(listOf("static-framing"), report.notes.map { it.rule })
    }

    @Test
    fun itExercisesEveryNewField() {
        val acts = script.events.mapNotNull { it.act }.toSet()
        val emotes = script.events.mapNotNull { it.emote }.toSet()
        assertEquals("every act verb", ActVocabulary.VERBS.toSet(), acts)
        assertEquals("every emote", ActVocabulary.EMOTES.toSet(), emotes)
        val expressions = script.events.mapNotNull { it.expression }.map { Expression.fromString(it) }.toSet()
        assertEquals("every expression", setOf(0, 1, 2, 3, 4, 5), expressions)
        val poses = script.events.mapNotNull { it.pose }.toSet()
        assertTrue("walk cycle", "walk_a" in poses && "walk_b" in poses)
        assertTrue("events without a pose", script.events.any { it.pose == null })
        assertTrue("a layer to look at", script.overlayLayers.any { it.id == "logo" })
        assertTrue("captions say what to look at", script.events.count { it.caption != null } >= 8)
    }

    @Test
    fun itExercisesNamedBeats() {
        // WP3.3: a markers table, references with and without an offset in events, a blink and an overlay window. They resolve to the times
        // the sample always had (5.0, 10.5, 13.0, the logo window 84.0..101.0), plus one blink at 10.9.
        val text = Fixtures.docSample("v2_showcase")
        assertTrue("markers table", text.contains("\"markers\""))
        for (ref in listOf("\"@settle\"", "\"@wave\"", "\"@wave+2.5\"", "\"@wave+0.4\"", "\"@logo\"", "\"@logo+17\"")) assertTrue("uses $ref", text.contains(ref))
        assertEquals(mapOf("settle" to 5.0f, "wave" to 10.5f, "logo" to 84.0f), script.markers)
        assertEquals(emptyList<String>(), script.markerWarnings)
        val times = script.events.map { it.timeSec }
        assertTrue("@settle", 5.0f in times)
        assertTrue("@wave", 10.5f in times)
        assertTrue("@wave+2.5", 13.0f in times)
        assertEquals(1, script.blinkEvents.size)
        assertEquals(10.9f, script.blinkEvents[0], 1e-4f)
        val logo = script.overlayLayers.first { it.id == "logo" }
        assertEquals(84.0f, logo.startSec, 0f)
        assertEquals(101.0f, logo.endSec, 0f)
    }

    @Test
    fun itExercisesKineticText() {
        // WP3.1: a block layer for comparison, word layers with three enter styles (one with glow, one with a gradient) and a letter-by-letter reveal.
        val byId = script.overlayLayers.associateBy { it.id }
        assertEquals("block", byId.getValue("kin_block").textMode)
        assertEquals(setOf("fade", "pop", "slideup"), listOf("kin_fade", "kin_pop", "kin_slide").map { byId.getValue(it).enterStyle }.toSet())
        assertTrue(listOf("kin_fade", "kin_pop", "kin_slide").all { byId.getValue(it).textMode == "word" })
        assertEquals("char", byId.getValue("kin_type").textMode)
        assertTrue(byId.getValue("kin_pop").glow && byId.getValue("kin_slide").gradientColor != null)
        for (id in listOf("kin_fade", "kin_pop", "kin_slide", "kin_type")) {
            val layer = byId.getValue(id)
            val mid = (layer.startSec + layer.endSec) / 2f
            val resolved = com.example.engine.OverlayResolver.resolveTimeBased(listOf(layer), mid).single()
            val units = resolved.textUnits
            assertTrue("$id has units", units != null && units.size >= 2)
            assertTrue("$id is fully shown mid-window", units!!.all { it.opacity == 1f })
            val early = com.example.engine.OverlayResolver.resolveTimeBased(listOf(layer), layer.startSec + 0.05f).single().textUnits!!
            assertTrue("$id reveals unit by unit", early.last().opacity == 0f)
        }
        assertTrue("block text has no units", com.example.engine.OverlayResolver.resolveTimeBased(listOf(byId.getValue("kin_block")), 126f).single().textUnits == null)
    }

    @Test
    fun itExercisesBehaviors() {
        // WP3.2: a swing, a spin and a pulse; an orbiting child, a drift and a two-link follow chain after a moving lead (a wave down the right edge).
        val byId = script.overlayLayers.associateBy { it.id }
        val types = script.overlayLayers.mapNotNull { it.behavior?.type }.toSet()
        assertEquals("every behavior type", com.example.engine.OverlayBehaviors.TYPES, types)
        assertEquals("y", byId.getValue("beh_swing").behavior!!.prop)
        assertEquals("rotationDeg", byId.getValue("beh_spin").behavior!!.prop)
        assertEquals("scale", byId.getValue("beh_pulse").behavior!!.prop)
        assertEquals("the orbit circles its parent", "beh_hub", byId.getValue("beh_sat").parentLayer)
        assertEquals("beh_lead", byId.getValue("beh_tail").behavior!!.target)
        assertEquals("a chain of two follows", "beh_tail", byId.getValue("beh_tail2").behavior!!.target)
        for (id in listOf("beh_swing", "beh_spin", "beh_pulse", "beh_sat", "beh_drift", "beh_tail", "beh_tail2")) {
            val layer = byId.getValue(id)
            val t = layer.startSec + 3.7f
            val withIt = com.example.engine.OverlayResolver.resolveTimeBased(script.overlayLayers, t).first { it.id == id }
            val without = com.example.engine.OverlayResolver.resolveTimeBased(script.overlayLayers.map { l -> if (l.id == id) l.copy(behavior = null) else l }, t).first { it.id == id }
            val moved = abs(withIt.localX - without.localX) + abs(withIt.localY - without.localY) + abs(withIt.localScale - without.localScale) + abs(withIt.localRotationDeg - without.localRotationDeg)
            assertTrue("$id moves at $t (moved $moved)", moved > 1e-3f)
        }
        // the chain is a travelling wave down the right edge: each follower repeats the lead's swing one lag later, and a
        // follower of a follower two lags later (copying the lead's movement since its start, so the swing's phase at the
        // start is shared by all three)
        fun x(id: String, time: Float) = com.example.engine.OverlayResolver.resolveTimeBased(script.overlayLayers, time).first { it.id == id }.localX
        for (time in listOf(165.0f, 167.3f, 170.1f)) {
            assertEquals("tail repeats the lead 0.4 s later at $time", x("beh_lead", time - 0.4f), x("beh_tail", time), 2e-5f)
            assertEquals("tail2 repeats it 0.8 s later at $time", x("beh_lead", time - 0.8f), x("beh_tail2", time), 2e-5f)
        }
    }

    @Test
    fun itExercisesAudioReactions() {
        // WP3.7: section 8 uses every property, band, smoothing preset and source an audioReact entry can name; each reacting layer
        // moves under a loud signal, and without audio every one of them resolves exactly as if the field were not there.
        val rx = script.overlayLayers.filter { it.id.startsWith("rx_") }
        val entries = rx.flatMap { it.audioReact!! }
        assertEquals("every prop", com.example.engine.AudioReactions.PROPS.toSet(), entries.map { it.prop }.toSet())
        assertEquals("every band", com.example.engine.BandIds.NAMES.toSet(), entries.map { it.band }.toSet())
        assertEquals("every smoothing preset", com.example.engine.SmoothIds.NAMES.toSet(), entries.map { it.smooth }.toSet())
        assertEquals("both sources", com.example.engine.AudioReactSource.SOURCE_NAMES.toSet(), entries.map { it.source }.toSet())
        assertEquals(setOf(0, 1), com.example.engine.AudioReactions.sourcesUsed(script.overlayLayers))
        val loud = object : com.example.engine.AudioReactSource {
            override fun level(source: Int, band: Int, preset: Int, timeSec: Double) = 1f
        }
        for (layer in rx) {
            val t = layer.startSec + 3f
            val with = com.example.engine.OverlayResolver.resolveTimeBased(script.overlayLayers, t, loud).first { it.id == layer.id }
            val without = com.example.engine.OverlayResolver.resolveTimeBased(script.overlayLayers, t).first { it.id == layer.id }
            val bare = com.example.engine.OverlayResolver.resolveTimeBased(script.overlayLayers.map { l -> if (l.id == layer.id) l.copy(audioReact = null) else l }, t).first { it.id == layer.id }
            val moved = abs(with.localX - without.localX) + abs(with.localY - without.localY) + abs(with.localScale - without.localScale) +
                abs(with.localRotationDeg - without.localRotationDeg) + abs(with.opacity - without.opacity) + abs(with.glowRadius - without.glowRadius) +
                abs((with.width ?: 0f) - (without.width ?: 0f)) + abs((with.height ?: 0f) - (without.height ?: 0f)) + abs((with.radius ?: 0f) - (without.radius ?: 0f))
            assertTrue("${layer.id} moves under a loud signal (moved $moved)", moved > 1e-3f)
            assertEquals("${layer.id} without audio is the same as without the field", bare, without)
        }
        assertTrue("a layer with a music entry names the music", rx.single { it.id == "rx_music" }.audioReact!!.all { it.source == "music" })
    }

    @Test
    fun itExercisesCameraReactions() {
        // WP3.7 (camera part): section 10 uses both props and both sources; under a loud signal the zoom grows in the zoom window and the
        // shake rises in the shake window, and outside them the camera is the scripted one.
        val windows = script.cameraReact!!
        assertEquals("every prop", com.example.engine.CameraReactions.PROPS.toSet(), windows.map { it.prop }.toSet())
        assertEquals("both sources", setOf("narration", "music"), windows.map { it.source }.toSet())
        assertEquals(setOf(0, 1), com.example.engine.AudioReactions.sourcesUsed(script))
        val kfs = EngineHarness.compile(script)
        val envelope = TestEnvelopes.speechLike(EngineHarness.totalSec(kfs, 0f))
        val loud = object : com.example.engine.AudioReactSource {
            override fun level(source: Int, band: Int, preset: Int, timeSec: Double) = 1f
        }
        fun at(t: Float, react: Boolean) = EngineHarness.create(script, envelope, AmplitudeSettings(), kfs).also {
            if (react) { it.audioBands = loud; it.loadCameraReact(script.cameraReact) }
            EngineHarness.seekFrame(it, envelope, t)
        }
        assertTrue("zoom grows in its window", at(203.5f, true).currentCameraZoom > at(203.5f, false).currentCameraZoom + 0.1f)
        assertTrue("shake rises in its window", at(209f, true).currentShakeIntensity > at(209f, false).currentShakeIntensity + 0.3f)
        assertEquals("the camera is the scripted one between the windows", at(206.25f, false).currentCameraZoom, at(206.25f, true).currentCameraZoom, 0f)
    }

    @Test
    fun itExercisesTransitionsAndEmitters() {
        // WP3.4: section 9 uses every transition style once (each is a full-frame rectangle in the middle of its run, and its endSec is
        // start plus duration) and two emitters, rising sparks and falling flakes, each with a steady stream alive mid-window.
        val tr = script.overlayLayers.filter { it.type == "transition" }
        assertEquals("every style", com.example.engine.OverlayTransitions.STYLES.toSet(), tr.mapNotNull { it.style }.toSet())
        for (l in tr) {
            val d = com.example.engine.OverlayTransitions.duration(l)
            val mid = com.example.engine.OverlayResolver.resolveTimeBased(listOf(l), l.startSec + d * 0.5f).single()
            assertTrue("${l.id} is a full-frame screen-space rectangle in the middle", mid.screenSpace && mid.width!! > 1f && mid.height!! > 1f)
            assertTrue("${l.id} ends at start plus duration", abs(l.endSec - (l.startSec + d)) < 1e-4f)
        }
        val em = script.overlayLayers.filter { it.emit }
        assertEquals(setOf("emit_sparks", "emit_snow"), em.map { it.id }.toSet())
        for (l in em) {
            val n = com.example.engine.OverlayResolver.resolveTimeBased(listOf(l), (l.startSec + l.endSec) / 2f).size
            assertTrue("${l.id} streams ($n alive)", n in 5..com.example.engine.OverlayEmitters.CAP_ALIVE)
        }
    }

    @Test
    fun itExercisesCountersAndCharts() {
        // WP3.6: section 11 has one counter (comma format, a template) and one bar chart (labels, labelColor, compact value labels).
        val counter = script.overlayLayers.single { it.id == "count_views" }
        assertEquals("counter mode", "counter", counter.textMode)
        assertEquals("1,200,000 views", com.example.engine.OverlayResolver.resolveTimeBased(listOf(counter), counter.startSec + 3f).single().text)
        val chart = script.overlayLayers.single { it.id == "chart_week" }
        assertTrue("one label per value and a label colour", chart.labels!!.size == chart.values!!.size && chart.labelColor != null)
        val mid = com.example.engine.OverlayResolver.resolveTimeBased(listOf(chart), chart.startSec + 2.5f)
        assertTrue("a baseline, bars, labels and values (${mid.size})", mid.size >= 1 + 3 * chart.values!!.size)
    }

    @Test
    fun itRunsAtEveryActingLevelWithoutAFaultAndOffIsTheLegacyFrame() {
        val kfs = EngineHarness.compile(script)
        val total = EngineHarness.totalSec(kfs, 0f)
        val envelope = TestEnvelopes.speechLike(total)
        val legacy = EngineHarness.create(script, envelope, AmplitudeSettings(), kfs)
        val engines = ActingIntensity.values().associateWith {
            EngineHarness.create(script, envelope, AmplitudeSettings(), kfs).also { e -> e.actingContext = ActingContext.create(it.name, "showcase") }
        }
        val bones = StickFigureRig.BONES
        val firstVerbSec = script.events.first { it.act != null }.timeSec - 0.1f
        var angryMoodShows = 0.0
        for (i in 0..(total * EngineHarness.ENV_FPS).toInt()) {
            val t = i.toFloat() / EngineHarness.ENV_FPS
            EngineHarness.seekFrame(legacy, envelope, t)
            for ((level, e) in engines) {
                EngineHarness.seekFrame(e, envelope, t)
                assertTrue("$level t=$t fault", e.actingFault.count == 0)
                for (k in e.renderAngles.indices) {
                    val v = e.renderAngles[k]
                    assertTrue("$level t=$t bone $k not finite", v.isFinite())
                    // The layer's own guarantee: inside the joint limits, widened to include the legacy value (every stage uses this rule).
                    val bone = bones[k]
                    val lo = bone.minAngleDegrees
                    val hi = bone.maxAngleDegrees
                    if (lo != null && hi != null) {
                        val b = legacy.currentAngles[k]
                        assertTrue("$level t=$t bone ${bone.id}: $v outside [${minOf(bone.defaultAngleDegrees + lo, b)}, ${maxOf(bone.defaultAngleDegrees + hi, b)}]",
                            v >= minOf(bone.defaultAngleDegrees + lo, b) - 1e-3f && v <= maxOf(bone.defaultAngleDegrees + hi, b) + 1e-3f)
                    }
                    // WP2.5: act verbs are Direction and run at every level, OFF included, so OFF is the legacy frame only until the first verb.
                    if (level == ActingIntensity.OFF && t < firstVerbSec) assertEquals("OFF t=$t bone $k", legacy.currentAngles[k], v, 0f)
                }
            }
            // The 25 to 33 s hold is angry on a still pose: at Bold the torso differs from the legacy engine's by the mood idles.
            if (t in 28f..32f) angryMoodShows = maxOf(angryMoodShows, abs(engines[ActingIntensity.BOLD]!!.renderAngles[bones.indexOfFirst { it.id == "torso" }] - legacy.currentAngles[bones.indexOfFirst { it.id == "torso" }]).toDouble())
        }
        assertTrue("the angry hold shows the mood: $angryMoodShows", angryMoodShows > 0.3)
    }
}
