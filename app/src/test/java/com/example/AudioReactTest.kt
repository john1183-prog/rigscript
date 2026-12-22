package com.example

import com.example.data.AnimScript
import com.example.data.AudioReactEntry
import com.example.data.OverlayBehavior
import com.example.data.OverlayLayer
import com.example.engine.AudioReactSource
import com.example.engine.AudioReactions
import com.example.engine.BandAnalyzer
import com.example.engine.BandSources
import com.example.engine.BandTrack
import com.example.engine.OverlayResolver
import com.example.engine.ScriptValidator
import com.example.engine.Severity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * WP3.7 audio-reactive overlays in the shared resolver: the gate and glow rows pinned to `tools/acting_proto/react_proto.py`,
 * every property's offset, bounds for hostile numbers, the presence weighting that keeps a reaction from popping a layer in, the
 * glowRadius quantization rule, unknown values and extra entries, particles, determinism and seek-equals-sequential over a real
 * analysed signal, additivity on top of `behavior`, fault isolation, legacy layers untouched (I1) and the validator rules.
 * How a reaction LOOKS, and the two renderers agreeing, is a device check (TEST_CHECKLIST.md).
 */
class AudioReactTest {

    private class Const(val level: Float) : AudioReactSource {
        override fun level(source: Int, band: Int, preset: Int, timeSec: Double) = level
    }

    private class ByTime(val f: (Double) -> Float) : AudioReactSource {
        override fun level(source: Int, band: Int, preset: Int, timeSec: Double) = f(timeSec)
    }

    private fun e(prop: String, amount: Float? = null, gate: Float = 0f, band: String = "all", smooth: String = "medium", source: String = "narration") =
        AudioReactEntry(prop = prop, band = band, amount = amount, smooth = smooth, source = source, gate = gate)

    /** Base values: x 0.9, y 0.1 (clear of the figure, so the validator says nothing), scale 1, opacity 0.5, a 0.3 x 0.2 rect, radius 0.1. */
    private fun layer(react: List<AudioReactEntry>?, type: String = "shape", id: String = "r") = OverlayLayer(
        id = id, type = type, shape = "rect", startSec = 0f, endSec = 20f, x = 0.9f, y = 0.1f, width = 0.3f, height = 0.2f, radius = 0.1f,
        scale = 1f, opacity = 0.5f, text = if (type == "text") "HELLO" else null, glow = true, glowRadius = 0.02f,
        enterStyle = "none", exitStyle = "none", audioReact = react
    )

    private fun at(l: OverlayLayer, t: Float, src: AudioReactSource? = Const(1f)) = OverlayResolver.resolveTimeBased(listOf(l), t, src).single()

    private fun near(label: String, expected: Double, actual: Double, tol: Double = 1e-6) =
        assertTrue("$label: expected $expected got $actual", Math.abs(expected - actual) <= tol)

    private fun finite(r: com.example.engine.TimeResolvedOverlay) {
        val all = listOf(r.localX, r.localY, r.localScale, r.localRotationDeg, r.opacity, r.glowRadius, r.width ?: 0f, r.height ?: 0f, r.radius ?: 0f)
        assertTrue("finite: $all", all.all { !it.isNaN() && !it.isInfinite() })
    }

    @Test
    fun theGateAndGlowRowsMatchThePythonPrototype() {
        var seen = 0
        for (row in REACT) {
            val f = row.split("|")
            val level = f[1].toFloat()
            val gate = f[2].toFloat()
            val plain = f[4].toDouble()
            val glow = f[5].toDouble()
            near("scale offset at $level gate $gate", plain, (at(layer(listOf(e("scale", 0.2f, gate))), 5f, Const(level)).localScale - 1f).toDouble())
            val out = AudioReactions.Result()
            AudioReactions.accumulate(layer(listOf(e("glowRadius", 0.03f, gate)), type = "text"), 0.5, 5.0, Const(level), out)
            near("glow offset at $level gate $gate (text, presence 0.5)", glow, out.dGlow)
            seen++
        }
        assertEquals(14, seen)
    }

    @Test
    fun everyPropertyGetsItsOwnDefaultAmountAndAnAdditiveOffset() {
        val base = layer(null)
        val cases = listOf(
            "scale" to { r: com.example.engine.TimeResolvedOverlay -> r.localScale - 1f to 0.2f },
            "opacity" to { r -> r.opacity - 0.5f to 0.2f },
            "x" to { r -> r.localX - 0.9f to 0.02f },
            "y" to { r -> r.localY - 0.1f to 0.02f },
            "rotationDeg" to { r -> r.localRotationDeg to 8f },
            "glowRadius" to { r -> r.glowRadius - 0.02f to 0.03f },
            "width" to { r -> r.width!! - 0.3f to 0.05f },
            "height" to { r -> r.height!! - 0.2f to 0.05f },
            "radius" to { r -> r.radius!! - 0.1f to 0.03f }
        )
        for ((prop, read) in cases) {
            val r = at(base.copy(audioReact = listOf(e(prop))), 3f)
            val (got, want) = read(r)
            near("default amount of $prop", want.toDouble(), got.toDouble(), 2e-6)
        }
        val moved = at(base.copy(audioReact = listOf(e("x", 0.1f), e("y", -0.05f), e("rotationDeg", 30f))), 3f)
        near("x", 1.0, moved.localX.toDouble()); near("y", 0.05, moved.localY.toDouble()); near("rotation", 30.0, moved.localRotationDeg.toDouble())
    }

    @Test
    fun theGateIsContinuousAndNothingHappensBelowIt() {
        val l = layer(listOf(e("scale", 1f, gate = 0.3f)))
        near("below the gate", 1.0, at(l, 2f, Const(0.25f)).localScale.toDouble())
        near("at the gate", 1.0, at(l, 2f, Const(0.3f)).localScale.toDouble())
        near("half way", 1.0 + 0.2 / 0.7, at(l, 2f, Const(0.5f)).localScale.toDouble(), 1e-5)
        near("full level", 2.0, at(l, 2f, Const(1f)).localScale.toDouble())
        near("a level above 1 reads as 1", 2.0, at(l, 2f, Const(7f)).localScale.toDouble())
        near("a NaN level reads as 0", 1.0, at(l, 2f, Const(Float.NaN)).localScale.toDouble())
    }

    @Test
    fun hostileNumbersAreClampedAndNothingIsEverNaN() {
        near("opacity stops at 1", 1.0, at(layer(listOf(e("opacity", 1f))), 3f).opacity.toDouble())
        near("opacity stops at 0", 0.0, at(layer(listOf(e("opacity", -1f))), 3f).opacity.toDouble())
        near("scale stops at 0", 0.0, at(layer(listOf(e("scale", -2f))), 3f).localScale.toDouble())
        near("a NaN amount reads as the default", 1.2, at(layer(listOf(e("scale", Float.NaN))), 3f).localScale.toDouble(), 1e-6)
        near("an infinite amount reads as the default", 1.2, at(layer(listOf(e("scale", Float.POSITIVE_INFINITY))), 3f).localScale.toDouble(), 1e-6)
        near("a huge amount is clamped to the limit", 3.0, at(layer(listOf(e("scale", 1e30f))), 3f).localScale.toDouble())
        near("glow stops at the maximum", 0.25, at(layer(listOf(e("glowRadius", 5f))), 3f).glowRadius.toDouble())
        near("a NaN gate reads as the default", 1.2, at(layer(listOf(e("scale", 0.2f, gate = Float.NaN))), 3f).localScale.toDouble(), 1e-6)
        assertTrue("a gate of 5 reads as 0.95", at(layer(listOf(e("scale", 1f, gate = 5f))), 3f, Const(0.99f)).localScale > 1.5f)
        for (prop in AudioReactions.PROPS) for (amount in listOf(Float.NaN, 1e30f, -1e30f, 0f)) for (lv in listOf(0f, 0.5f, 1f, Float.NaN)) {
            finite(at(layer(listOf(e(prop, amount, gate = Float.NaN))), 3f, Const(lv)))
        }
    }

    @Test
    fun aReactionNeverPopsALayerInThroughItsEnterOrExit() {
        val l = layer(listOf(e("scale", 0.2f))).copy(enterStyle = "fade", enterDuration = 1f, enterEase = "linear", exitStyle = "fade", exitDuration = 1f, exitEase = "linear")
        near("first frame: no reaction", 1.0, at(l, 0f).localScale.toDouble())
        near("half way in: half the reaction", 1.1, at(l, 0.5f).localScale.toDouble(), 1e-5)
        near("in: the whole reaction", 1.2, at(l, 5f).localScale.toDouble())
        near("half way out: half the reaction", 1.1, at(l, 19.5f).localScale.toDouble(), 1e-5)
        val none = layer(listOf(e("scale", 0.2f)))
        near("an enterStyle none layer reacts from its first frame", 1.2, at(none, 0f).localScale.toDouble())
    }

    @Test
    fun glowRadiusOnTextMovesInAtMostNineStepsAndOnShapesContinuously() {
        val sweep = ByTime { t -> (t / 10.0).toFloat() }
        val text = layer(listOf(e("glowRadius", 0.04f, gate = 0.05f)), type = "text")
        val shape = layer(listOf(e("glowRadius", 0.04f, gate = 0.05f)))
        val textRadii = HashSet<Float>()
        val shapeRadii = HashSet<Float>()
        var t = 0f
        while (t < 10f) {
            textRadii += at(text, t, sweep).glowRadius
            shapeRadii += at(shape, t, sweep).glowRadius
            t += 0.001f
        }
        assertTrue("text radii: ${textRadii.size}", textRadii.size <= AudioReactions.GLOW_LEVELS + 1)
        assertTrue("shape radii: ${shapeRadii.size}", shapeRadii.size > 50)
        for (r in textRadii) {
            val j = Math.round((r - 0.02f) / 0.04f * AudioReactions.GLOW_LEVELS)
            near("text radius $r is base + amount * j / 8", 0.02 + 0.04 * j / AudioReactions.GLOW_LEVELS, r.toDouble(), 1e-6)
        }
        assertEquals(0.0, AudioReactions.quantize(0.0), 0.0)
        assertEquals(1.0, AudioReactions.quantize(1.0), 0.0)
        assertEquals(0.125, AudioReactions.quantize(0.0625), 0.0)
    }

    @Test
    fun unknownValuesExtraEntriesAndInapplicableSizesDoNothing() {
        val base = at(layer(null), 4f)
        for (bad in listOf(e("nope"), e("scale", band = "bas"), e("scale", smooth = "fast"), e("scale", source = "mic"), e(""))) {
            assertEquals("unknown entry $bad", base, at(layer(listOf(bad)), 4f))
        }
        val filler = List(AudioReactions.MAX_ENTRIES - 1) { e("x", 0.01f) }
        val over = at(layer(filler + e("rotationDeg", 10f) + e("scale", 1f)), 4f)
        near("the entry past the limit is ignored", 1.0, over.localScale.toDouble())
        near("the last one within it is used", 10.0, over.localRotationDeg.toDouble())
        assertEquals("width on a text layer", at(layer(null, type = "text"), 4f), at(layer(listOf(e("width")), type = "text"), 4f))
        assertEquals("width on a figure layer", at(layer(null, type = "figure"), 4f), at(layer(listOf(e("height")), type = "figure"), 4f))
        val noSize = layer(listOf(e("width"), e("height"), e("radius"))).copy(width = null, height = null, radius = null)
        assertEquals("a shape that does not set its size", at(noSize.copy(audioReact = null), 4f), at(noSize, 4f))
        val particles = OverlayLayer(id = "p", type = "particles", startSec = 0f, endSec = 5f, audioReact = listOf(e("scale", 1f)))
        assertEquals("particles ignore audioReact", OverlayResolver.resolveTimeBased(listOf(particles.copy(audioReact = null)), 1f),
            OverlayResolver.resolveTimeBased(listOf(particles), 1f, Const(1f)))
    }

    @Test
    fun legacyLayersAndCallersWithoutAudioResolveExactlyAsBefore() {
        val plain = layer(null)
        val reacting = layer(listOf(e("scale", 0.5f), e("x", 0.1f)))
        for (t in listOf(0f, 1.3f, 7f, 19.9f)) {
            assertEquals("no audioReact, audio present", at(plain, t, null), at(plain, t, Const(1f)))
            assertEquals("audioReact, no audio", at(plain, t, null), at(reacting, t, null))
        }
        val many = (0 until 5).map { layer(null, id = "l$it").copy(x = 0.1f + it * 0.2f) }
        assertEquals(OverlayResolver.resolveTimeBased(many, 3f), OverlayResolver.resolveTimeBased(many, 3f, Const(1f)))
    }

    @Test
    fun aReactionIsAdditiveOnTopOfBehavior() {
        val b = OverlayBehavior(type = "oscillate", prop = "x", amount = 0.05f, periodSec = 2f)
        val onlyBehavior = at(layer(null).copy(behavior = b), 0.5f)
        val both = at(layer(listOf(e("x", 0.1f))).copy(behavior = b), 0.5f)
        near("x", onlyBehavior.localX + 0.1, both.localX.toDouble(), 1e-6)
        near("the behavior part is still there", 0.9 + 0.05 + 0.1, both.localX.toDouble(), 1e-6)
    }

    @Test
    fun aRealAnalysedSignalGivesTheSameResultsSequentiallyAndBySeeking() {
        val sr = 22050
        val x = FloatArray(sr * 3) { i ->
            val t = i.toDouble() / sr
            (0.5 * sin(2.0 * PI * 90.0 * t) * (0.5 - 0.5 * cos(2.0 * PI * 2.0 * t)) + 0.3 * sin(2.0 * PI * 900.0 * t) * (0.5 - 0.5 * cos(2.0 * PI * 1.3 * t))).toFloat()
        }
        val tr = BandTrack(BandAnalyzer.analyze(x, sr))
        val src = BandSources(tr, tr, true)
        val ls = listOf(
            layer(listOf(e("scale", 0.3f, band = "bass"), e("rotationDeg", 10f, band = "mid", smooth = "slow"), e("opacity", 0.2f, source = "music"))),
            layer(listOf(e("glowRadius", 0.03f, band = "all", smooth = "tight")), type = "text", id = "t").copy(x = 0.8f)
        )
        val times = (0..250).map { it * 0.01f }
        val sequential = times.map { OverlayResolver.resolveTimeBased(ls, it, src) }
        val seeked = arrayOfNulls<List<com.example.engine.TimeResolvedOverlay>>(times.size)
        for (i in times.indices.shuffled(java.util.Random(7))) seeked[i] = OverlayResolver.resolveTimeBased(ls, times[i], src)
        for (i in times.indices) assertEquals("time ${times[i]}", sequential[i], seeked[i])
        val scales = sequential.map { it[0].localScale }
        assertTrue("the bass reaction moves the scale (${scales.min()}..${scales.max()})", scales.max() - scales.min() > 0.1f)
        assertTrue("and stays within base..base+amount", scales.all { it >= 1f - 1e-6f && it <= 1.3f + 1e-5f })
        val again = times.map { OverlayResolver.resolveTimeBased(ls, it, src) }
        assertEquals("deterministic", sequential, again)
    }

    @Test
    fun aSourceThatThrowsIsRecordedAndTheLayerIsDrawnWithoutTheReaction() {
        val boom = object : AudioReactSource {
            override fun level(source: Int, band: Int, preset: Int, timeSec: Double): Float = throw IllegalStateException("boom")
        }
        val before = AudioReactions.faultCount
        val l = layer(listOf(e("scale", 1f)))
        assertEquals(at(layer(null), 4f, null), at(l, 4f, boom))
        assertTrue("fault counted", AudioReactions.faultCount > before)
    }

    @Test
    fun theUsedSourcesAreOnlyThoseOfUsableEntries() {
        val ls = listOf(
            layer(listOf(e("scale"), e("x", source = "music"))),
            layer(listOf(e("nope", source = "music"), e("y"), e("y"), e("y"), e("scale", source = "music")), id = "b"),
            OverlayLayer(id = "p", type = "particles", startSec = 0f, endSec = 1f, audioReact = listOf(e("scale", source = "music")))
        )
        assertEquals(setOf(0, 1), AudioReactions.sourcesUsed(ls))
        assertEquals(setOf(0), AudioReactions.sourcesUsed(listOf(layer(listOf(e("scale"))))))
        assertEquals(emptySet<Int>(), AudioReactions.sourcesUsed(listOf(layer(null), layer(listOf(e("zzz"))))))
        assertTrue(AudioReactions.usesAudioReact(ls))
        assertTrue(!AudioReactions.usesAudioReact(emptyList()))
    }

    // ---- validator ----------------------------------------------------------------------------------------------------

    private fun report(vararg ls: OverlayLayer, narration: Boolean? = null, music: Boolean? = null) =
        ScriptValidator.report(AnimScript(overlayLayers = ls.toList()), emptySet(), narration, music)

    private fun rulesOf(l: OverlayLayer) = report(l).findings.map { it.rule }

    @Test
    fun theValidatorNamesEveryWayAnEntryCanDoNothingOrLessThanWritten() {
        assertEquals("a valid layer says nothing", emptyList<String>(), rulesOf(layer(listOf(e("scale", 0.3f), e("width", 0.1f), e("glowRadius", 0.02f, band = "bass")))))
        assertTrue(rulesOf(layer(listOf(e("nope")))).contains("unknown-react-prop"))
        assertTrue(rulesOf(layer(listOf(e("scale", band = "bas")))).contains("unknown-react-band"))
        assertTrue(rulesOf(layer(listOf(e("scale", smooth = "fast")))).contains("unknown-react-smooth"))
        assertTrue(rulesOf(layer(listOf(e("scale", source = "mic")))).contains("unknown-react-source"))
        assertTrue(rulesOf(layer(List(AudioReactions.MAX_ENTRIES + 1) { e("x") })).contains("react-too-many"))
        assertTrue(rulesOf(OverlayLayer(id = "p", type = "particles", startSec = 0f, endSec = 3f, audioReact = listOf(e("scale")))).contains("react-on-particles"))
        assertTrue(rulesOf(layer(listOf(e("scale", 1.8f)))).contains("react-amount"))
        assertTrue(rulesOf(layer(listOf(e("rotationDeg", 500f)))).contains("react-amount"))
        assertTrue(rulesOf(layer(listOf(e("scale", gate = 1.5f)))).contains("react-gate"))
        assertTrue(rulesOf(layer(listOf(e("glowRadius"))).copy(glow = false)).contains("react-glow-off"))
        assertTrue(rulesOf(layer(listOf(e("width"))).copy(width = null)).contains("react-size-missing"))
        assertTrue(rulesOf(layer(listOf(e("width")), type = "text")).contains("react-size-missing"))
        assertTrue("an entry past the limit is not judged", !rulesOf(layer(List(AudioReactions.MAX_ENTRIES) { e("x") } + e("nope"))).contains("unknown-react-prop"))
        for (l in listOf(layer(listOf(e("nope"), e("scale", band = "x"), e("scale", smooth = "y"), e("scale", source = "z"))), layer(listOf(e("scale", 3f, gate = 2f)))))
            assertTrue("no rule falls to 'other'", report(l).findings.none { it.rule == "other" })
        val w = report(layer(listOf(e("nope")))).warnings.single()
        assertTrue("the message lists the allowed props", w.message.contains("glowRadius") && w.repairHint.contains("glowRadius"))
    }

    @Test
    fun audioTheProjectLacksIsAnInfoNoteNotAWarning() {
        val l = layer(listOf(e("scale"), e("x", source = "music")))
        val none = report(l, narration = false, music = false)
        assertEquals(setOf("react-no-audio", "react-no-music"), none.findings.map { it.rule }.toSet())
        assertTrue("INFO, so the editor list stays quiet", none.findings.all { it.severity == Severity.INFO } && none.warnings.isEmpty())
        assertTrue("the repair prompt carries them", none.toRepairPrompt().contains("narration"))
        assertEquals("unknown facts give no note", emptyList<String>(), report(l).findings.map { it.rule })
        assertEquals("audio present", emptyList<String>(), report(l, narration = true, music = true).findings.map { it.rule })
        assertEquals("only the narration is missing", listOf("react-no-audio"), report(l, narration = false, music = true).findings.map { it.rule })
        assertEquals("a layer that does not react asks for nothing", emptyList<String>(), report(layer(null), narration = false, music = false).findings.map { it.rule })
    }

    private companion object {
        val REACT = listOf(
        "REACT|0.00|0.05|0.2|0|0",
        "REACT|0.00|0.30|0.2|0|0",
        "REACT|0.04|0.05|0.2|0|0",
        "REACT|0.04|0.30|0.2|0|0",
        "REACT|0.05|0.05|0.2|0|0",
        "REACT|0.05|0.30|0.2|0|0",
        "REACT|0.20|0.05|0.2|0.0315789474|0.001875",
        "REACT|0.20|0.30|0.2|0|0",
        "REACT|0.50|0.05|0.2|0.0947368421|0.0075",
        "REACT|0.50|0.30|0.2|0.0571428571|0.00375",
        "REACT|0.77|0.05|0.2|0.151578947|0.01125",
        "REACT|0.77|0.30|0.2|0.134285714|0.009375",
        "REACT|1.00|0.05|0.2|0.2|0.015",
        "REACT|1.00|0.30|0.2|0.2|0.015"
        )
    }
}
