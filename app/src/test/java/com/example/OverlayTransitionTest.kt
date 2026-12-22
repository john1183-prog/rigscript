package com.example

import com.example.data.AnimScript
import com.example.data.OverlayLayer
import com.example.engine.OverlayResolver
import com.example.engine.ScriptValidator
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WP3.4 transitions and emitters: the closed-form motion pinned to `tools/acting_proto/transition_proto.py`, the covered-frame
 * guarantee of the wipes, windows, clamps, the emitter's birth timing and caps, statelessness (I2), legacy layers untouched (I1)
 * and the validator rules. How it LOOKS (and that both renderers draw it the same) is a device check, see TEST_CHECKLIST.md.
 */
class OverlayTransitionTest {

    private fun near(label: String, expected: Float, actual: Float, tol: Float = 2e-5f) =
        assertTrue("$label: expected $expected got $actual", Math.abs(expected - actual) <= tol)

    private fun transition(style: String?, start: Float = 1f, duration: Float = 0.5f, end: Float = start + duration, opacity: Float = 1f) =
        OverlayLayer(id = "tr", type = "transition", style = style, startSec = start, endSec = end, duration = duration, color = 0xFF1E3A8AL, opacity = opacity)

    private fun emitter(
        id: String = "e", rate: Float = 8f, life: Float = 1f, start: Float = 0f, end: Float = 4f,
        speed: Float = 0.3f, gravity: Float = 0f
    ) = OverlayLayer(
        id = id, type = "particles", emit = true, emitRate = rate, particleLifetimeSec = life, startSec = start, endSec = end,
        x = 0.5f, y = 0.5f, particleSpeed = speed, particleGravity = gravity, opacity = 1f
    )

    private fun resolve(l: OverlayLayer, t: Float) = OverlayResolver.resolveTimeBased(listOf(l), t)

    // ── transitions ──────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun theTransitionsMatchThePythonPrototype() {
        assertTrue("reference rows: ${TRANSITION_REFERENCE.size}", TRANSITION_REFERENCE.size == 48)
        for (row in TRANSITION_REFERENCE) {
            val f = row.split(",")
            val r = resolve(transition(f[0]), 1f + f[1].toFloat() * 0.5f)
            assertTrue("one rectangle for $row", r.size == 1)
            near("x $row", f[2].toFloat(), r[0].localX)
            near("y $row", f[3].toFloat(), r[0].localY)
            near("opacity $row", f[4].toFloat(), r[0].opacity)
        }
    }

    @Test
    fun aWipeCoversTheWholeFrameWhileTheHoldLastsAndStartsOffScreen() {
        for (style in listOf("wipe_left", "wipe_right", "wipe_up", "wipe_down")) {
            for (p in listOf(0.4f, 0.45f, 0.5f, 0.55f, 0.59f)) {
                val r = resolve(transition(style), 1f + p * 0.5f).single()
                val w = r.width!!; val h = r.height!!
                assertTrue("$style covers the frame at p=$p", r.localX - w / 2f <= 0f && r.localX + w / 2f >= 1f && r.localY - h / 2f <= 0f && r.localY + h / 2f >= 1f)
            }
            val start = resolve(transition(style), 1f).single()
            val w = start.width!!; val h = start.height!!
            val clear = start.localX - w / 2f >= 1f || start.localX + w / 2f <= 0f || start.localY - h / 2f >= 1f || start.localY + h / 2f <= 0f
            assertTrue("$style starts off screen", clear)
        }
    }

    @Test
    fun theRectangleIsAPlainScreenSpaceShapeInFrontOfTheFigure() {
        val r = resolve(transition("fade_color", opacity = 0.5f), 1.25f).single() // p = 0.5: the hold, full opacity before the ceiling
        assertTrue("shape rect", r.type == "shape" && r.shape == "rect")
        assertTrue("screen space, in front, no glow", r.screenSpace && r.inFrontOfFigure && !r.glow)
        assertTrue("colour from the layer", r.color == 0xFF1E3A8AL)
        near("opacity ceiling", 0.5f, r.opacity)
        assertTrue("full frame plus margin", r.width!! > 1f && r.width!! < 1.1f && r.height == r.width)
    }

    @Test
    fun theWindowIsStartPlusDurationAndEndSecIsNotUsed() {
        val l = transition("flash", start = 2f, duration = 0.4f, end = 2.05f)
        assertTrue("before", resolve(l, 1.99f).isEmpty())
        assertTrue("inside, past endSec", resolve(l, 2.3f).size == 1)
        assertTrue("at the end", resolve(l, 2.4f).isEmpty())
    }

    @Test
    fun theDurationDefaultsAndIsClamped() {
        assertTrue("default 0.4", OverlayLayer(type = "transition", startSec = 0f, endSec = 1f).duration == 0.4f)
        assertTrue("long is capped at 15 s", resolve(transition("flash", duration = 100f), 15.9f).size == 1 && resolve(transition("flash", duration = 100f), 16.1f).isEmpty())
        assertTrue("short is raised to 0.1 s", resolve(transition("flash", duration = 0f), 1.05f).size == 1 && resolve(transition("flash", duration = 0f), 1.11f).isEmpty())
        assertTrue("NaN reads as 0.4", resolve(transition("flash", duration = Float.NaN), 1.35f).size == 1 && resolve(transition("flash", duration = Float.NaN), 1.45f).isEmpty())
    }

    @Test
    fun anUnknownOrMissingStyleDrawsNothing() {
        assertTrue(resolve(transition(null), 1.2f).isEmpty())
        assertTrue(resolve(transition("spin"), 1.2f).isEmpty())
        assertTrue(resolve(transition("WIPE_LEFT"), 1.2f).isEmpty())
    }

    @Test
    fun aTransitionIsAPureFunctionOfTheTime() {
        val times = listOf(0.9f, 1.0f, 1.1f, 1.25f, 1.3f, 1.4f, 1.49f, 1.6f)
        val sequential = times.map { resolve(transition("wipe_up"), it) }
        val shuffled = times.reversed().map { resolve(transition("wipe_up"), it) }.reversed()
        assertTrue("seek equals sequential", sequential == shuffled)
    }

    // ── emitters ─────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun theEmitterMatchesThePythonPrototype() {
        assertTrue("reference rows: ${EMITTER_REFERENCE.size}", EMITTER_REFERENCE.size == 4)
        for (row in EMITTER_REFERENCE) {
            val f = row.split(",")
            val l = emitter(id = f[0], rate = f[1].toFloat(), life = f[2].toFloat(), speed = f[3].toFloat(), gravity = f[4].toFloat(), end = f[5].toFloat())
            val r = resolve(l, f[6].toFloat())
            assertTrue("count $row (got ${r.size})", r.size == f[7].toInt())
            near("first x $row", f[10].toFloat(), r.first().localX); near("first y $row", f[11].toFloat(), r.first().localY); near("first opacity $row", f[12].toFloat(), r.first().opacity)
            near("last x $row", f[13].toFloat(), r.last().localX); near("last y $row", f[14].toFloat(), r.last().localY); near("last opacity $row", f[15].toFloat(), r.last().opacity)
            near("last radius $row", f[16].toFloat(), r.last().radius!!)
        }
    }

    @Test
    fun particlesAreBornOnTheRateAndFadeOverTheirLife() {
        val l = emitter()
        assertTrue("nothing before the start", resolve(l, -0.1f).isEmpty())
        val first = resolve(l, 0f)
        assertTrue("the first particle is born at the start, at the origin", first.size == 1 && first[0].localX == 0.5f && first[0].localY == 0.5f)
        near("it starts opaque", 1f, first[0].opacity)
        assertTrue("five born in the first 0.5 s (k = 0..4)", resolve(l, 0.5f).size == 5)
        near("the oldest is half faded at 0.5 s", 0.5f, resolve(l, 0.5f).first().opacity)
        assertTrue("births stop at endSec, the last four finish their life", resolve(l, 4.5f).size == 4)
        assertTrue("then nothing", resolve(l, 5.0f).isEmpty())
    }

    @Test
    fun anEmitterKeepsTheNewest200AndTheFrameKeeps256() {
        val busy = emitter(rate = 60f, life = 5f, end = 10f)
        val r = resolve(busy, 6f)
        assertTrue("at most 200 alive (got ${r.size})", r.size == 200)
        near("the newest is brand new", 1f, r.last().opacity)
        near("the oldest kept is 161/60 s old", 1f - (6f - 161f / 60f) / 5f, r.first().opacity, 1e-4f)
        val two = OverlayResolver.resolveTimeBased(listOf(busy.copy(id = "a"), busy.copy(id = "b")), 6f)
        assertTrue("256 emitter particles in a frame (got ${two.size})", two.size == 256)
        val burst = OverlayLayer(id = "burst", type = "particles", particleCount = 300, startSec = 5.5f, endSec = 9f)
        val withBurst = OverlayResolver.resolveTimeBased(listOf(burst, busy.copy(id = "a"), busy.copy(id = "b")), 6f)
        assertTrue("a burst is not counted against the cap and is not capped (got ${withBurst.size})", withBurst.size == 300 + 256)
    }

    @Test
    fun anEmittersRectParticleIsASmallSquareAndACircleKeepsItsRadius() {
        val rect = resolve(emitter().copy(particleShape = "rect"), 0.5f)
        assertTrue("rects have a size of twice the particle size", rect.all { it.width == it.radius!! * 2f && it.height == it.width })
        val circle = resolve(emitter(), 0.5f)
        assertTrue("circles have no width or height", circle.all { it.width == null && it.height == null && it.radius!! > 0f })
        val burst = resolve(OverlayLayer(id = "b", type = "particles", particleShape = "rect", startSec = 0f, endSec = 3f), 0.5f)
        assertTrue("a burst's rect is a small circle of its own size (it used to be a huge default block)",
            burst.isNotEmpty() && burst.all { it.shape == "circle" && it.width == null && it.height == null && it.radius!! in 0.006f..0.016f })
    }

    @Test
    fun theRateIsClamped() {
        assertTrue("1000 acts as 60", resolve(emitter(rate = 1000f, end = 2f), 1.5f) == resolve(emitter(rate = 60f, end = 2f), 1.5f))
        assertTrue("below the range acts as 0.5", resolve(emitter(rate = -5f, end = 8f), 3f) == resolve(emitter(rate = 0.5f, end = 8f), 3f))
        assertTrue("NaN acts as 10", resolve(emitter(rate = Float.NaN, end = 2f), 1.5f) == resolve(emitter(rate = 10f, end = 2f), 1.5f))
    }

    @Test
    fun anEmitterIsAPureFunctionOfTheTime() {
        val l = emitter(rate = 24f, life = 1.5f, gravity = 0.3f)
        val times = listOf(0.25f, 1.0f, 2.5f, 3.75f, 4.5f, 5.25f)
        val sequential = times.map { resolve(l, it) }
        val shuffled = times.reversed().map { resolve(l, it) }.reversed()
        assertTrue("seek equals sequential", sequential == shuffled)
        assertTrue("another id gives another stream", resolve(l, 2.5f) != resolve(l.copy(id = "other"), 2.5f))
    }

    // ── legacy (I1) ──────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun legacyLayersAreUntouched() {
        val d = OverlayLayer(type = "shape", startSec = 0f, endSec = 1f)
        assertTrue("defaults", d.style == null && d.duration == 0.4f && !d.emit && d.emitRate == 10f)
        val burst = OverlayLayer(id = "b", type = "particles", particleCount = 20, emitRate = 50f, startSec = 0f, endSec = 3f)
        assertTrue("a burst ignores emitRate (and keeps its 20 particles)", resolve(burst, 0.5f).size == 20)
        val shape = OverlayLayer(id = "s", type = "shape", startSec = 0f, endSec = 3f, emit = true, style = "flash")
        assertTrue("emit and style on a shape change nothing", resolve(shape, 1f) == resolve(shape.copy(emit = false, style = null), 1f))
        val others = listOf(burst, OverlayLayer(id = "t", type = "text", text = "hi", startSec = 0f, endSec = 3f))
        val before = OverlayResolver.resolveTimeBased(others, 1.2f)
        val after = OverlayResolver.resolveTimeBased(others + transition("wipe_left", start = 5f) + emitter(start = 5f, end = 6f), 1.2f)
        assertTrue("other layers resolve the same next to the new ones", before == after)
    }

    // ── validator ────────────────────────────────────────────────────────────────────────────────────────────────────

    private fun script(vararg layers: OverlayLayer) = AnimScript(events = emptyList(), overlayLayers = layers.toList())
    private fun warnings(vararg layers: OverlayLayer) = ScriptValidator.validate(script(*layers), emptySet())

    @Test
    fun validTransitionsAndEmittersHaveNothingToSay() {
        val text = OverlayLayer(id = "title", type = "text", text = "Hello", startSec = 1f, endSec = 3f, x = 0.5f, y = 0.5f)
        assertTrue("a full-frame transition does not clash with a layer at the same place: ${warnings(text, transition("wipe_left", start = 1.5f))}",
            warnings(text, transition("wipe_left", start = 1.5f)).isEmpty())
        assertTrue("a normal emitter: ${warnings(emitter())}", warnings(emitter()).isEmpty())
    }

    @Test
    fun everyWayTheNewFieldsDoNothingIsReportedAndClassified() {
        val bad = listOf(
            transition("spin") to "Unknown or missing transition style",
            transition("flash", duration = 20f) to "Transition duration outside",
            OverlayLayer(id = "s", type = "shape", startSec = 0f, endSec = 1f, x = 0.1f, y = 0.1f, style = "flash") to "style is only used by transition layers",
            OverlayLayer(id = "s", type = "shape", startSec = 0f, endSec = 1f, x = 0.1f, y = 0.1f, emit = true) to "emit is only used by particles layers",
            emitter(rate = 200f) to "Emitter emitRate outside",
            emitter(rate = 60f, life = 5f) to "Emitter(s) with more than"
        )
        val rules = listOf("unknown-transition-style", "transition-duration", "style-not-transition", "emit-not-particles", "emit-rate", "emit-cap")
        for ((i, pair) in bad.withIndex()) {
            val (layer, start) = pair
            assertTrue("warns '$start': ${warnings(layer)}", warnings(layer).any { it.startsWith(start) })
            val found = ScriptValidator.report(script(layer), emptySet()).warnings.map { it.rule }
            assertTrue("classified as ${rules[i]}: $found", rules[i] in found && "other" !in found)
        }
    }

    private companion object {
        /** style,p,x,y,opacity (p = progress through a 0.5 s transition that starts at 1 s) from `transition_proto.py --emit-reference` */
        val TRANSITION_REFERENCE = listOf(
        "wipe_left,0.0,1.520000,0.500000,1.000000",
        "wipe_left,0.0625,1.226152,0.500000,1.000000",
        "wipe_left,0.25,0.643437,0.500000,1.000000",
        "wipe_left,0.4375,0.500000,0.500000,1.000000",
        "wipe_left,0.5,0.500000,0.500000,1.000000",
        "wipe_left,0.5625,0.500000,0.500000,1.000000",
        "wipe_left,0.75,0.356563,0.500000,1.000000",
        "wipe_left,0.9375,-0.226152,0.500000,1.000000",
        "wipe_right,0.0,-0.520000,0.500000,1.000000",
        "wipe_right,0.0625,-0.226152,0.500000,1.000000",
        "wipe_right,0.25,0.356563,0.500000,1.000000",
        "wipe_right,0.4375,0.500000,0.500000,1.000000",
        "wipe_right,0.5,0.500000,0.500000,1.000000",
        "wipe_right,0.5625,0.500000,0.500000,1.000000",
        "wipe_right,0.75,0.643437,0.500000,1.000000",
        "wipe_right,0.9375,1.226152,0.500000,1.000000",
        "wipe_up,0.0,0.500000,1.520000,1.000000",
        "wipe_up,0.0625,0.500000,1.226152,1.000000",
        "wipe_up,0.25,0.500000,0.643437,1.000000",
        "wipe_up,0.4375,0.500000,0.500000,1.000000",
        "wipe_up,0.5,0.500000,0.500000,1.000000",
        "wipe_up,0.5625,0.500000,0.500000,1.000000",
        "wipe_up,0.75,0.500000,0.356563,1.000000",
        "wipe_up,0.9375,0.500000,-0.226152,1.000000",
        "wipe_down,0.0,0.500000,-0.520000,1.000000",
        "wipe_down,0.0625,0.500000,-0.226152,1.000000",
        "wipe_down,0.25,0.500000,0.356563,1.000000",
        "wipe_down,0.4375,0.500000,0.500000,1.000000",
        "wipe_down,0.5,0.500000,0.500000,1.000000",
        "wipe_down,0.5625,0.500000,0.500000,1.000000",
        "wipe_down,0.75,0.500000,0.643437,1.000000",
        "wipe_down,0.9375,0.500000,1.226152,1.000000",
        "flash,0.0,0.500000,0.500000,0.000000",
        "flash,0.0625,0.500000,0.500000,0.520833",
        "flash,0.25,0.500000,0.500000,0.619064",
        "flash,0.4375,0.500000,0.500000,0.261168",
        "flash,0.5,0.500000,0.500000,0.183426",
        "flash,0.5625,0.500000,0.500000,0.122881",
        "flash,0.75,0.500000,0.500000,0.022928",
        "flash,0.9375,0.500000,0.500000,0.000358",
        "fade_color,0.0,0.500000,0.500000,0.000000",
        "fade_color,0.0625,0.500000,0.500000,0.015259",
        "fade_color,0.25,0.500000,0.500000,0.789062",
        "fade_color,0.4375,0.500000,0.500000,1.000000",
        "fade_color,0.5,0.500000,0.500000,1.000000",
        "fade_color,0.5625,0.500000,0.500000,1.000000",
        "fade_color,0.75,0.500000,0.500000,0.789063",
        "fade_color,0.9375,0.500000,0.500000,0.015259"
        )

        /** id,rate,life,speed,gravity,window,t,count,kmin,kmax,x_first,y_first,op_first,x_last,y_last,op_last,r_last, same source */
        val EMITTER_REFERENCE = listOf(
        "spark,8.0,1.0,0.3,0.0,4.0,0.5,5,0,4,0.510867,0.446471,0.500000,0.500000,0.500000,1.000000,0.009330",
        "spark,8.0,1.0,0.3,0.0,4.0,2.25,9,10,18,0.476261,0.628930,0.000000,0.500000,0.500000,1.000000,0.007441",
        "ember,16.0,0.75,0.2,-0.4,2.0,1.5,13,12,24,0.381876,0.424146,0.000000,0.500000,0.500000,1.000000,0.013217",
        "ember,16.0,0.75,0.2,-0.4,2.0,2.5,4,28,31,0.589091,0.376119,0.000000,0.450909,0.402417,0.250000,0.006855"
        )
    }
}
