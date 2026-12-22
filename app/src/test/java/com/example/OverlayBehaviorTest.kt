package com.example

import com.example.data.OverlayBehavior
import com.example.data.OverlayAnimKeyframe
import com.example.data.OverlayLayer
import com.example.engine.OverlayBehaviors
import com.example.engine.OverlayResolver
import com.example.engine.ScriptValidator
import com.example.data.AnimScript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WP3.2 behaviors (oscillate, orbit, drift, pulse, follow): the resolver's offsets pinned to
 * `tools/acting_proto/behavior_proto.py`, determinism and seek-equals-sequential, bounds for hostile numbers, the follow
 * depth guard, legacy layers untouched (I1) and the validator rules. How the motion LOOKS (and that both renderers draw it
 * the same) is a device check, see TEST_CHECKLIST.md.
 */
class OverlayBehaviorTest {

    private fun near(label: String, expected: Float, actual: Float, tol: Float = 2e-5f) =
        assertTrue("$label: expected $expected got $actual", Math.abs(expected - actual) <= tol)

    private fun nullableFloat(s: String): Float? = if (s == "null") null else s.toFloat()

    /** A layer with no enter/exit animation, so every resolved number is the base value plus the behavior. */
    private fun plain(id: String, b: OverlayBehavior?, start: Float = 0f, end: Float = 20f) = OverlayLayer(
        id = id, type = "shape", shape = "circle", radius = 0.05f, startSec = start, endSec = end, x = 0.5f, y = 0.5f,
        enterStyle = "none", exitStyle = "none", opacity = 0.5f, behavior = b
    )

    private fun one(l: OverlayLayer, t: Float) = OverlayResolver.resolveTimeBased(listOf(l), t).single()

    @Test
    fun theOffsetsMatchThePythonPrototype() {
        for (row in REFERENCE) {
            val f = row.split(",")
            val b = OverlayBehavior(
                type = f[1], prop = f[2].takeIf { it != "null" }, amount = nullableFloat(f[3]), amountY = nullableFloat(f[4]),
                periodSec = nullableFloat(f[5]), phase = f[6].toFloat(), clockwise = f[7].toBoolean()
            )
            val r = one(plain(f[0], b), f[8].toFloat())
            near("dx $row", f[9].toFloat(), r.localX - 0.5f)
            near("dy $row", f[10].toFloat(), r.localY - 0.5f)
            near("dScale $row", f[11].toFloat(), r.localScale - 1f)
            near("dRot $row", f[12].toFloat(), r.localRotationDeg, 1e-4f)
            near("dOpacity $row", f[13].toFloat(), r.opacity - 0.5f)
        }
    }

    private fun scene(): List<OverlayLayer> = listOf(
        OverlayLayer(id = "lead", type = "shape", startSec = 1f, endSec = 9f, x = 0.2f, y = 0.5f, enterStyle = "none", exitStyle = "none",
            physics = "projectile", physicsVx = 0.1f, physicsVy = -0.05f, physicsGravity = 0.3f,
            behavior = OverlayBehavior(type = "oscillate", prop = "y", amount = 0.04f, periodSec = 1.5f)),
        OverlayLayer(id = "tail", type = "shape", startSec = 1.5f, endSec = 9f, x = 0.3f, y = 0.6f, enterStyle = "none", exitStyle = "none",
            behavior = OverlayBehavior(type = "follow", target = "lead", lagSec = 0.5f, amount = 0.8f)),
        OverlayLayer(id = "tail2", type = "shape", startSec = 1f, endSec = 9f, x = 0.5f, y = 0.5f, enterStyle = "none", exitStyle = "none",
            behavior = OverlayBehavior(type = "follow", target = "tail", lagSec = 0.25f)),
        OverlayLayer(id = "sweep", type = "shape", startSec = 0f, endSec = 6f, x = 0.1f, y = 0.4f, enterStyle = "none", exitStyle = "none",
            anim = listOf(OverlayAnimKeyframe(t = 1f, x = 0.9f, y = 0.4f)),
            behavior = OverlayBehavior(type = "drift", amount = 0.01f, periodSec = 1.5f)),
        OverlayLayer(id = "chaser", type = "shape", startSec = 0.5f, endSec = 6f, x = 0.1f, y = 0.7f, enterStyle = "none", exitStyle = "none",
            behavior = OverlayBehavior(type = "follow", target = "sweep", lagSec = 1f))
    )

    @Test
    fun followMatchesThePythonPrototype() {
        val layers = scene()
        for (row in FOLLOW_REFERENCE) {
            val f = row.split(",")
            val r = OverlayResolver.resolveTimeBased(layers, f[1].toFloat()).first { it.id == f[0] }
            near("x $row", f[2].toFloat(), r.localX)
            near("y $row", f[3].toFloat(), r.localY)
        }
    }

    private fun chain(n: Int): List<OverlayLayer> = (0 until n).map { i ->
        val b = if (i < n - 1) OverlayBehavior(type = "follow", target = "c${i + 1}", lagSec = 0.1f)
        else OverlayBehavior(type = "oscillate", prop = "x", amount = 0.1f, periodSec = 2f)
        OverlayLayer(id = "c$i", type = "shape", startSec = 0f, endSec = 20f, x = 0.5f, y = 0.5f, enterStyle = "none", exitStyle = "none", behavior = b)
    }

    @Test
    fun chainsAreFollowedEightHopsDeepAndThePythonPrototypeAgrees() {
        for (row in CHAIN_REFERENCE) {
            val f = row.split(",")
            val r = OverlayResolver.resolveTimeBased(chain(f[0].toInt()), f[1].toFloat()).first { it.id == "c0" }
            near("head x $row", f[2].toFloat(), r.localX)
        }
        // eight hops reach the oscillating leaf; a ninth hop is cut, so the head stays still, however long the chain is
        val moves = (1..16).map { OverlayResolver.resolveTimeBased(chain(9), it * 0.37f).first { l -> l.id == "c0" }.localX }
        assertTrue("an 8-hop chain moves its head", moves.max() - moves.min() > 0.05f)
        for (n in listOf(10, 12, 40)) {
            for (i in 1..16) {
                val head = OverlayResolver.resolveTimeBased(chain(n), i * 0.37f).first { it.id == "c0" }
                assertEquals("head of a $n chain rests", 0.5f, head.localX, 0f)
            }
        }
    }

    @Test
    fun followDegradesToNoMotionNotToAnError() {
        val self = plain("s", OverlayBehavior(type = "follow", target = "s"))
        near("self", 0.5f, one(self, 3f).localX, 0f)
        val missing = plain("m", OverlayBehavior(type = "follow", target = "nope"))
        near("missing", 0.5f, one(missing, 3f).localX, 0f)
        val none = plain("n", OverlayBehavior(type = "follow"))
        near("no target", 0.5f, one(none, 3f).localX, 0f)
        // a cycle terminates and is deterministic
        val a = plain("a", OverlayBehavior(type = "follow", target = "b"))
        val b = plain("b", OverlayBehavior(type = "follow", target = "a")).copy(anim = listOf(OverlayAnimKeyframe(t = 1f, x = 0.9f, y = 0.5f)))
        val first = OverlayResolver.resolveTimeBased(listOf(a, b), 7f)
        assertEquals(first, OverlayResolver.resolveTimeBased(listOf(a, b), 7f))
        // a target whose window is back to front must not throw
        val odd = plain("odd", null, start = 5f, end = 2f)
        val f = plain("f", OverlayBehavior(type = "follow", target = "odd"))
        OverlayResolver.resolveTimeBased(listOf(odd, f), 3f)
    }

    @Test
    fun aFollowerRestsUntilItsTargetHasMoved() {
        val layers = scene()
        // tail follows lead 0.5 s late; lead starts at 1.0, so tail has nothing to copy before 1.5 s
        val rest = OverlayResolver.resolveTimeBased(layers, 1.5f).first { it.id == "tail" }
        near("tail at its start", 0.3f, rest.localX, 1e-6f); near("tail y at its start", 0.6f, rest.localY, 1e-6f)
        // lead keeps its last position after its window ends, and the follower keeps copying that
        val late = OverlayResolver.resolveTimeBased(layers.map { if (it.id == "lead") it.copy(endSec = 3f) else it }, 5f).first { it.id == "tail" }
        val later = OverlayResolver.resolveTimeBased(layers.map { if (it.id == "lead") it.copy(endSec = 3f) else it }, 8f).first { it.id == "tail" }
        near("frozen x", late.localX, later.localX, 1e-6f); near("frozen y", late.localY, later.localY, 1e-6f)
    }

    @Test
    fun everyBehaviorIsDeterministicAndSeekEqualsSequential() {
        val layers = scene() + listOf(
            plain("o", OverlayBehavior(type = "oscillate", prop = "rotationDeg")),
            plain("orb", OverlayBehavior(type = "orbit", amount = 0.07f, amountY = 0.03f, phase = 0.3f)),
            plain("pl", OverlayBehavior(type = "pulse", prop = "opacity", periodSec = 0.7f)),
            plain("dr", OverlayBehavior(type = "drift", periodSec = 0.9f))
        )
        val times = (0..120).map { it * 0.0625f }
        val sequential = times.map { OverlayResolver.resolveTimeBased(layers, it) }
        val shuffled = times.indices.sortedBy { (it * 37) % 121 }
        val seeked = arrayOfNulls<Any>(times.size)
        for (i in shuffled) seeked[i] = OverlayResolver.resolveTimeBased(layers, times[i])
        for (i in times.indices) assertEquals("t=${times[i]}", sequential[i], seeked[i])
        // fresh list instances of the same layers resolve identically too (no hidden state anywhere)
        assertEquals(sequential[77], OverlayResolver.resolveTimeBased(layers.map { it.copy() }, times[77]))
    }

    @Test
    fun hostileNumbersStayFiniteAndBounded() {
        val wild = listOf(
            OverlayBehavior(type = "oscillate", prop = "x", amount = 1e9f, periodSec = -5f, phase = 1e9f),
            OverlayBehavior(type = "oscillate", prop = "scale", amount = -1e9f, periodSec = 0f),
            OverlayBehavior(type = "oscillate", prop = "rotationDeg", amount = Float.NaN, periodSec = Float.NaN, phase = Float.NaN),
            OverlayBehavior(type = "oscillate", prop = "opacity", amount = Float.POSITIVE_INFINITY),
            OverlayBehavior(type = "orbit", amount = 1e9f, amountY = -1e9f, periodSec = 1e-9f),
            OverlayBehavior(type = "drift", amount = 1e9f, amountY = Float.NaN, periodSec = 1e-9f),
            OverlayBehavior(type = "pulse", prop = "scale", amount = 1e9f, periodSec = 1e-9f),
            OverlayBehavior(type = "pulse", prop = "opacity", amount = -1e9f),
            OverlayBehavior(type = "follow", target = "lead", amount = 1e9f, lagSec = -3f),
            OverlayBehavior(type = "follow", target = "lead", amount = Float.NaN, lagSec = Float.NaN)
        )
        val lead = scene().first()
        for (b in wild) {
            val l = plain("w", b)
            var t = 0f
            while (t < 20f) {
                val r = OverlayResolver.resolveTimeBased(listOf(lead, l), t).last().takeIf { it.id == "w" } ?: break
                assertTrue("finite $b at $t", r.localX.isFinite() && r.localY.isFinite() && r.localScale.isFinite() && r.localRotationDeg.isFinite() && r.opacity.isFinite())
                // a follower copies its target's own travel (times at most 2), so only the other types have a fixed reach
                if (b.type != OverlayBehaviors.FOLLOW) assertTrue("position within reach $b at $t", Math.abs(r.localX - 0.5f) <= 1.01f && Math.abs(r.localY - 0.5f) <= 1.01f)
                assertTrue("scale not negative $b", r.localScale >= 0f && r.localScale <= 3.01f)
                assertTrue("opacity in range $b", r.opacity in 0f..1f)
                assertTrue("rotation bounded $b", Math.abs(r.localRotationDeg) <= 360.01f)
                t += 0.173f
            }
        }
    }

    @Test
    fun theDocumentedShapesHold() {
        // oscillate and pulse start at rest; the pulse never goes below its base
        val osc = plain("a", OverlayBehavior(type = "oscillate", prop = "y", amount = 0.03f))
        near("rest", 0.5f, one(osc, 0f).localY, 1e-7f)
        val pulse = plain("b", OverlayBehavior(type = "pulse", prop = "scale", amount = 0.2f, periodSec = 1f))
        var t = 0f
        while (t < 4f) { val s = one(pulse, t).localScale; assertTrue("pulse in 1..1.2 at $t: $s", s >= 1f - 1e-6f && s <= 1.2f + 1e-6f); t += 0.0625f }
        near("peak", 1.2f, one(pulse, 0.5f).localScale, 1e-6f)
        // orbit is an ellipse with the given radii, round the layer's own position
        val orb = plain("c", OverlayBehavior(type = "orbit", amount = 0.08f, amountY = 0.03f, periodSec = 3f))
        t = 0f
        while (t < 6f) {
            val r = one(orb, t); val dx = (r.localX - 0.5f) / 0.08f; val dy = (r.localY - 0.5f) / 0.03f
            assertTrue("on the ellipse at $t", Math.abs(dx * dx + dy * dy - 1f) < 1e-3f); t += 0.07f
        }
        // clockwise on screen (y down) moves down first, counter-clockwise up first
        assertTrue(one(plain("cw", OverlayBehavior(type = "orbit", periodSec = 4f)), 0.25f).localY > 0.5f)
        assertTrue(one(plain("ccw", OverlayBehavior(type = "orbit", periodSec = 4f, clockwise = false)), 0.25f).localY < 0.5f)
        // drift stays inside its range, never jumps, and a different id gives a different path
        var prev: Pair<Float, Float>? = null
        val d1 = plain("id-1", OverlayBehavior(type = "drift", amount = 0.02f, periodSec = 2.5f), end = 45f)
        t = 0f
        while (t < 40f) {
            val r = one(d1, t)
            assertTrue("inside the range at $t", Math.abs(r.localX - 0.5f) <= 0.02f + 1e-6f && Math.abs(r.localY - 0.5f) <= 0.02f + 1e-6f)
            prev?.let { assertTrue("no jump at $t", Math.abs(r.localX - it.first) < 0.0015f && Math.abs(r.localY - it.second) < 0.0015f) }
            prev = r.localX to r.localY
            t += 0.01f
        }
        assertTrue(one(d1, 3.3f).localX != one(plain("id-2", d1.behavior), 3.3f).localX)
    }

    @Test
    fun behaviorsAddOnTopOfAnimEnterAndPhysics() {
        val b = OverlayBehavior(type = "oscillate", prop = "x", amount = 0.05f, periodSec = 4f)
        // on top of the enter slide: a slideup's y offset is untouched, the behavior only adds in x
        val slide = OverlayLayer(id = "s", type = "shape", startSec = 0f, endSec = 6f, x = 0.5f, y = 0.5f, enterStyle = "slideup", enterDuration = 1f, enterEase = "linear", behavior = b)
        val bare = slide.copy(behavior = null)
        near("y the same", one(bare, 0.4f).localY, one(slide, 0.4f).localY, 0f)
        near("x gets the swing", one(bare, 0.4f).localX + (0.05f * Math.sin(2 * Math.PI * 0.4 / 4).toFloat()), one(slide, 0.4f).localX, 1e-6f)
        near("opacity untouched", one(bare, 0.4f).opacity, one(slide, 0.4f).opacity, 0f)
        // on top of anim
        val anim = plain("an", b).copy(anim = listOf(OverlayAnimKeyframe(t = 1f, x = 0.9f, y = 0.5f)), endSec = 10f)
        near("anim x plus swing", 0.5f + 0.4f * 0.5f + 0.05f * Math.sin(2 * Math.PI * 5.0 / 4).toFloat(), one(anim, 5f).localX, 1e-5f)
        // on top of physics, the trail's head stays on the layer
        val phys = plain("ph", b).copy(physics = "projectile", physicsVx = 0.05f, physicsVy = 0f, physicsGravity = 0.2f, trail = true)
        val r = one(phys, 3f)
        assertTrue(r.trailPointsLocal.isNotEmpty())
        near("trail head x", r.localX, r.trailPointsLocal.last().first, 1e-6f); near("trail head y", r.localY, r.trailPointsLocal.last().second, 1e-6f)
    }

    @Test
    fun layersWithoutAUsableBehaviorResolveExactlyAsBefore() {
        val layers = scene().map { it.copy(behavior = null) } + listOf(
            plain("p", null), OverlayLayer(id = "t", type = "text", text = "hello there you", startSec = 0f, endSec = 5f, textMode = "word")
        )
        val base = OverlayResolver.resolveTimeBased(layers, 2.2f)
        // unknown behavior types and props add nothing and change nothing (not even a rounding)
        val odd = layers.map { it.copy(behavior = OverlayBehavior(type = "wobble")) }
        sameList("unknown type", base, OverlayResolver.resolveTimeBased(odd, 2.2f))
        val badProp = layers.map { it.copy(behavior = OverlayBehavior(type = "oscillate", prop = "nope")) }
        sameList("unknown prop", base, OverlayResolver.resolveTimeBased(badProp, 2.2f))
        // particles ignore a behavior
        val burst = OverlayLayer(id = "pb", type = "particles", startSec = 0f, endSec = 3f, particleCount = 12, particleLifetimeSec = 2f)
        assertEquals(OverlayResolver.resolveTimeBased(listOf(burst), 0.7f),
            OverlayResolver.resolveTimeBased(listOf(burst.copy(behavior = OverlayBehavior(type = "orbit"))), 0.7f))
        assertEquals(0, OverlayBehaviors.faultCount)
    }

    private fun sameList(label: String, a: List<Any>, b: List<Any>) {
        assertEquals("$label: count", a.size, b.size)
        for (i in a.indices) assertEquals("$label: element $i", a[i], b[i])
    }

    private fun warnings(vararg layers: OverlayLayer): List<String> =
        ScriptValidator.validate(AnimScript(events = emptyList(), overlayLayers = layers.toList()), emptySet())

    @Test
    fun theValidatorNamesEveryQuietDegradation() {
        fun has(w: List<String>, part: String) = w.any { it.contains(part) }
        assertTrue(has(warnings(plain("a", OverlayBehavior(type = "wobble"))), "Unknown overlay behavior type"))
        assertTrue(has(warnings(plain("a", OverlayBehavior(type = "oscillate", prop = "wiggle"))), "Unknown behavior prop"))
        assertTrue(has(warnings(plain("a", OverlayBehavior(type = "pulse", prop = "x"))), "Unknown behavior prop"))
        assertTrue(has(warnings(OverlayLayer(id = "p", type = "particles", startSec = 0f, endSec = 2f, behavior = OverlayBehavior(type = "drift"))), "not used by particles"))
        assertTrue(has(warnings(plain("a", OverlayBehavior(type = "orbit", periodSec = 0.01f))), "periodSec"))
        assertTrue(has(warnings(plain("a", OverlayBehavior(type = "follow", target = "a"))), "target is missing"))
        assertTrue(has(warnings(plain("a", OverlayBehavior(type = "follow", target = "zzz"))), "matches no layer id"))
        assertTrue(has(warnings(plain("t", null), plain("a", OverlayBehavior(type = "follow", target = "t", lagSec = 6f))), "lagSec"))
        assertTrue(has(warnings(plain("t", null), plain("a", OverlayBehavior(type = "follow", target = "t", amount = 12f))), "gain"))
        assertTrue(has(warnings(*chain(10).toTypedArray()), "hops"))
        assertTrue(has(warnings(plain("a", OverlayBehavior(type = "follow", target = "b")), plain("b", OverlayBehavior(type = "follow", target = "a"))), "hops"))
        // negatives: a good script says nothing about behaviors
        val good = warnings(*chain(9).toTypedArray(), plain("o", OverlayBehavior(type = "oscillate", prop = "scale")),
            plain("d", OverlayBehavior(type = "drift")), plain("q", OverlayBehavior(type = "pulse")), plain("r", OverlayBehavior(type = "orbit")))
        assertTrue("no behavior warning in $good", good.none { it.contains("ehavior") || it.contains("ollow") || it.contains("hops") })
    }

    @Test
    fun theFieldDecodesFromScriptJsonAndIsAbsentInLegacyScripts() {
        val script = Fixtures.scriptFromText(
            """{"overlayLayers":[
                {"type":"text","startSec":0,"endSec":2,"text":"hi"},
                {"id":"o","type":"shape","startSec":0,"endSec":4,"behavior":{"type":"orbit","amount":0.06,"periodSec":3,"clockwise":false}},
                {"id":"f","type":"shape","startSec":0,"endSec":4,"behavior":{"type":"follow","target":"o","lagSec":0.5}}
            ]}"""
        )
        assertTrue(script.overlayLayers[0].behavior == null)
        assertEquals(OverlayBehavior(type = "orbit", amount = 0.06f, periodSec = 3f, clockwise = false), script.overlayLayers[1].behavior)
        assertEquals(OverlayBehavior(type = "follow", target = "o", lagSec = 0.5f), script.overlayLayers[2].behavior)
    }

    private companion object {
        val REFERENCE = listOf(
        "a,oscillate,y,0.03,null,2.0,0.0,true,0.0,0.0000000,0.0000000,0.0000000,0.0000000,0.0000000",
        "a,oscillate,y,0.03,null,2.0,0.0,true,0.125,0.0000000,0.0114805,0.0000000,0.0000000,0.0000000",
        "a,oscillate,y,0.03,null,2.0,0.0,true,0.25,0.0000000,0.0212132,0.0000000,0.0000000,0.0000000",
        "a,oscillate,y,0.03,null,2.0,0.0,true,0.390625,0.0000000,0.0282463,0.0000000,0.0000000,0.0000000",
        "a,oscillate,y,0.03,null,2.0,0.0,true,0.75,0.0000000,0.0212132,0.0000000,0.0000000,0.0000000",
        "a,oscillate,y,0.03,null,2.0,0.0,true,1.0,0.0000000,0.0000000,0.0000000,0.0000000,0.0000000",
        "a,oscillate,y,0.03,null,2.0,0.0,true,1.609375,0.0000000,-0.0282463,0.0000000,0.0000000,0.0000000",
        "a,oscillate,y,0.03,null,2.0,0.0,true,2.5,0.0000000,0.0300000,0.0000000,0.0000000,0.0000000",
        "a,oscillate,y,0.03,null,2.0,0.0,true,4.0,0.0000000,0.0000000,0.0000000,0.0000000,0.0000000",
        "a,oscillate,y,0.03,null,2.0,0.0,true,7.3125,0.0000000,-0.0249441,0.0000000,0.0000000,0.0000000",
        "b,oscillate,rotationDeg,12.0,null,1.5,0.25,true,0.0,0.0000000,0.0000000,0.0000000,12.0000000,0.0000000",
        "b,oscillate,rotationDeg,12.0,null,1.5,0.25,true,0.125,0.0000000,0.0000000,0.0000000,10.3923048,0.0000000",
        "b,oscillate,rotationDeg,12.0,null,1.5,0.25,true,0.25,0.0000000,0.0000000,0.0000000,6.0000000,0.0000000",
        "b,oscillate,rotationDeg,12.0,null,1.5,0.25,true,0.390625,0.0000000,0.0000000,0.0000000,-0.7848376,0.0000000",
        "b,oscillate,rotationDeg,12.0,null,1.5,0.25,true,0.75,0.0000000,0.0000000,0.0000000,-12.0000000,0.0000000",
        "b,oscillate,rotationDeg,12.0,null,1.5,0.25,true,1.0,0.0000000,0.0000000,0.0000000,-6.0000000,0.0000000",
        "b,oscillate,rotationDeg,12.0,null,1.5,0.25,true,1.609375,0.0000000,0.0000000,0.0000000,10.7624729,0.0000000",
        "b,oscillate,rotationDeg,12.0,null,1.5,0.25,true,2.5,0.0000000,0.0000000,0.0000000,-6.0000000,0.0000000",
        "b,oscillate,rotationDeg,12.0,null,1.5,0.25,true,4.0,0.0000000,0.0000000,0.0000000,-6.0000000,0.0000000",
        "b,oscillate,rotationDeg,12.0,null,1.5,0.25,true,7.3125,0.0000000,0.0000000,0.0000000,8.4852814,0.0000000",
        "k1,oscillate,scale,null,null,0.75,0.0,true,0.0,0.0000000,0.0000000,0.0000000,0.0000000,0.0000000",
        "k1,oscillate,scale,null,null,0.75,0.0,true,0.125,0.0000000,0.0000000,0.0866025,0.0000000,0.0000000",
        "k1,oscillate,scale,null,null,0.75,0.0,true,0.25,0.0000000,0.0000000,0.0866025,0.0000000,0.0000000",
        "k1,oscillate,scale,null,null,0.75,0.0,true,0.390625,0.0000000,0.0000000,-0.0130526,0.0000000,0.0000000",
        "k1,oscillate,scale,null,null,0.75,0.0,true,0.75,0.0000000,0.0000000,0.0000000,0.0000000,0.0000000",
        "k1,oscillate,scale,null,null,0.75,0.0,true,1.0,0.0000000,0.0000000,0.0866025,0.0000000,0.0000000",
        "k1,oscillate,scale,null,null,0.75,0.0,true,1.609375,0.0000000,0.0000000,0.0793353,0.0000000,0.0000000",
        "k1,oscillate,scale,null,null,0.75,0.0,true,2.5,0.0000000,0.0000000,0.0866025,0.0000000,0.0000000",
        "k1,oscillate,scale,null,null,0.75,0.0,true,4.0,0.0000000,0.0000000,0.0866025,0.0000000,0.0000000",
        "k1,oscillate,scale,null,null,0.75,0.0,true,7.3125,0.0000000,0.0000000,-0.1000000,0.0000000,0.0000000",
        "pulse-id,oscillate,opacity,0.3,null,3.0,0.5,true,0.0,0.0000000,0.0000000,0.0000000,0.0000000,0.0000000",
        "pulse-id,oscillate,opacity,0.3,null,3.0,0.5,true,0.125,0.0000000,0.0000000,0.0000000,0.0000000,-0.0776457",
        "pulse-id,oscillate,opacity,0.3,null,3.0,0.5,true,0.25,0.0000000,0.0000000,0.0000000,0.0000000,-0.1500000",
        "pulse-id,oscillate,opacity,0.3,null,3.0,0.5,true,0.390625,0.0000000,0.0000000,0.0000000,0.0000000,-0.2189592",
        "pulse-id,oscillate,opacity,0.3,null,3.0,0.5,true,0.75,0.0000000,0.0000000,0.0000000,0.0000000,-0.3000000",
        "pulse-id,oscillate,opacity,0.3,null,3.0,0.5,true,1.0,0.0000000,0.0000000,0.0000000,0.0000000,-0.2598076",
        "pulse-id,oscillate,opacity,0.3,null,3.0,0.5,true,1.609375,0.0000000,0.0000000,0.0000000,0.0000000,0.0681229",
        "pulse-id,oscillate,opacity,0.3,null,3.0,0.5,true,2.5,0.0000000,0.0000000,0.0000000,0.0000000,0.2598076",
        "pulse-id,oscillate,opacity,0.3,null,3.0,0.5,true,4.0,0.0000000,0.0000000,0.0000000,0.0000000,-0.2598076",
        "pulse-id,oscillate,opacity,0.3,null,3.0,0.5,true,7.3125,0.0000000,0.0000000,0.0000000,0.0000000,-0.1148050",
        "orb,orbit,null,0.08,null,4.0,0.0,true,0.0,0.0800000,0.0000000,0.0000000,0.0000000,0.0000000",
        "orb,orbit,null,0.08,null,4.0,0.0,true,0.125,0.0784628,0.0156072,0.0000000,0.0000000,0.0000000",
        "orb,orbit,null,0.08,null,4.0,0.0,true,0.25,0.0739104,0.0306147,0.0000000,0.0000000,0.0000000",
        "orb,orbit,null,0.08,null,4.0,0.0,true,0.390625,0.0654068,0.0460647,0.0000000,0.0000000,0.0000000",
        "orb,orbit,null,0.08,null,4.0,0.0,true,0.75,0.0306147,0.0739104,0.0000000,0.0000000,0.0000000",
        "orb,orbit,null,0.08,null,4.0,0.0,true,1.0,0.0000000,0.0800000,0.0000000,0.0000000,0.0000000",
        "orb,orbit,null,0.08,null,4.0,0.0,true,1.609375,-0.0654068,0.0460647,0.0000000,0.0000000,0.0000000",
        "orb,orbit,null,0.08,null,4.0,0.0,true,2.5,-0.0565685,-0.0565685,0.0000000,0.0000000,0.0000000",
        "orb,orbit,null,0.08,null,4.0,0.0,true,4.0,0.0800000,0.0000000,0.0000000,0.0000000,0.0000000",
        "orb,orbit,null,0.08,null,4.0,0.0,true,7.3125,0.0377117,-0.0705537,0.0000000,0.0000000,0.0000000",
        "orb2,orbit,null,0.06,0.03,2.5,0.125,false,0.0,0.0424264,-0.0212132,0.0000000,0.0000000,0.0000000",
        "orb2,orbit,null,0.06,0.03,2.5,0.125,false,0.125,0.0272394,-0.0267302,0.0000000,0.0000000,0.0000000",
        "orb2,orbit,null,0.06,0.03,2.5,0.125,false,0.25,0.0093861,-0.0296307,0.0000000,0.0000000,0.0000000",
        "orb2,orbit,null,0.06,0.03,2.5,0.125,false,0.390625,-0.0117054,-0.0294236,0.0000000,0.0000000,0.0000000",
        "orb2,orbit,null,0.06,0.03,2.5,0.125,false,0.75,-0.0534604,-0.0136197,0.0000000,0.0000000,0.0000000",
        "orb2,orbit,null,0.06,0.03,2.5,0.125,false,1.0,-0.0592613,0.0046930,0.0000000,0.0000000,0.0000000",
        "orb2,orbit,null,0.06,0.03,2.5,0.125,false,1.609375,0.0070522,0.0297921,0.0000000,0.0000000,0.0000000",
        "orb2,orbit,null,0.06,0.03,2.5,0.125,false,2.5,0.0424264,-0.0212132,0.0000000,0.0000000,0.0000000",
        "orb2,orbit,null,0.06,0.03,2.5,0.125,false,4.0,-0.0093861,0.0296307,0.0000000,0.0000000,0.0000000",
        "orb2,orbit,null,0.06,0.03,2.5,0.125,false,7.3125,0.0570634,-0.0092705,0.0000000,0.0000000,0.0000000",
        "drift-a,drift,null,0.02,null,2.5,0.0,true,0.0,-0.0074646,-0.0018688,0.0000000,0.0000000,0.0000000",
        "drift-a,drift,null,0.02,null,2.5,0.0,true,0.125,-0.0085417,0.0007312,0.0000000,0.0000000,0.0000000",
        "drift-a,drift,null,0.02,null,2.5,0.0,true,0.25,-0.0061550,0.0045907,0.0000000,0.0000000,0.0000000",
        "drift-a,drift,null,0.02,null,2.5,0.0,true,0.390625,-0.0030161,0.0067714,0.0000000,0.0000000,0.0000000",
        "drift-a,drift,null,0.02,null,2.5,0.0,true,0.75,-0.0135449,0.0132334,0.0000000,0.0000000,0.0000000",
        "drift-a,drift,null,0.02,null,2.5,0.0,true,1.0,-0.0075967,0.0145796,0.0000000,0.0000000,0.0000000",
        "drift-a,drift,null,0.02,null,2.5,0.0,true,1.609375,0.0123805,-0.0106140,0.0000000,0.0000000,0.0000000",
        "drift-a,drift,null,0.02,null,2.5,0.0,true,2.5,0.0003401,-0.0038334,0.0000000,0.0000000,0.0000000",
        "drift-a,drift,null,0.02,null,2.5,0.0,true,4.0,0.0119021,-0.0089219,0.0000000,0.0000000,0.0000000",
        "drift-a,drift,null,0.02,null,2.5,0.0,true,7.3125,-0.0124338,-0.0077851,0.0000000,0.0000000,0.0000000",
        "d2,drift,null,0.05,0.01,1.0,0.0,true,0.0,-0.0256325,0.0069289,0.0000000,0.0000000,0.0000000",
        "d2,drift,null,0.05,0.01,1.0,0.0,true,0.125,-0.0448636,-0.0041028,0.0000000,0.0000000,0.0000000",
        "d2,drift,null,0.05,0.01,1.0,0.0,true,0.25,-0.0001546,-0.0067414,0.0000000,0.0000000,0.0000000",
        "d2,drift,null,0.05,0.01,1.0,0.0,true,0.390625,0.0133499,-0.0042730,0.0000000,0.0000000,0.0000000",
        "d2,drift,null,0.05,0.01,1.0,0.0,true,0.75,0.0299050,0.0019888,0.0000000,0.0000000,0.0000000",
        "d2,drift,null,0.05,0.01,1.0,0.0,true,1.0,-0.0384916,0.0005934,0.0000000,0.0000000,0.0000000",
        "d2,drift,null,0.05,0.01,1.0,0.0,true,1.609375,0.0319756,0.0020807,0.0000000,0.0000000,0.0000000",
        "d2,drift,null,0.05,0.01,1.0,0.0,true,2.5,0.0242780,0.0050436,0.0000000,0.0000000,0.0000000",
        "d2,drift,null,0.05,0.01,1.0,0.0,true,4.0,-0.0249488,-0.0050620,0.0000000,0.0000000,0.0000000",
        "d2,drift,null,0.05,0.01,1.0,0.0,true,7.3125,0.0383433,0.0041230,0.0000000,0.0000000,0.0000000",
        "heart,pulse,scale,0.2,null,1.0,0.0,true,0.0,0.0000000,0.0000000,0.0000000,0.0000000,0.0000000",
        "heart,pulse,scale,0.2,null,1.0,0.0,true,0.125,0.0000000,0.0000000,0.0042893,0.0000000,0.0000000",
        "heart,pulse,scale,0.2,null,1.0,0.0,true,0.25,0.0000000,0.0000000,0.0500000,0.0000000,0.0000000",
        "heart,pulse,scale,0.2,null,1.0,0.0,true,0.390625,0.0000000,0.0000000,0.1571783,0.0000000,0.0000000",
        "heart,pulse,scale,0.2,null,1.0,0.0,true,0.75,0.0000000,0.0000000,0.0500000,0.0000000,0.0000000",
        "heart,pulse,scale,0.2,null,1.0,0.0,true,1.0,0.0000000,0.0000000,0.0000000,0.0000000,0.0000000",
        "heart,pulse,scale,0.2,null,1.0,0.0,true,1.609375,0.0000000,0.0000000,0.1571783,0.0000000,0.0000000",
        "heart,pulse,scale,0.2,null,1.0,0.0,true,2.5,0.0000000,0.0000000,0.2000000,0.0000000,0.0000000",
        "heart,pulse,scale,0.2,null,1.0,0.0,true,4.0,0.0000000,0.0000000,0.0000000,0.0000000,0.0000000",
        "heart,pulse,scale,0.2,null,1.0,0.0,true,7.3125,0.0000000,0.0000000,0.0955907,0.0000000,0.0000000",
        "glint,pulse,opacity,null,null,0.5,0.75,true,0.0,0.0000000,0.0000000,0.0000000,0.0000000,0.0750000",
        "glint,pulse,opacity,null,null,0.5,0.75,true,0.125,0.0000000,0.0000000,0.0000000,0.0000000,0.0000000",
        "glint,pulse,opacity,null,null,0.5,0.75,true,0.25,0.0000000,0.0000000,0.0000000,0.0000000,0.0750000",
        "glint,pulse,opacity,null,null,0.5,0.75,true,0.390625,0.0000000,0.0000000,0.0000000,0.0000000,0.2942633",
        "glint,pulse,opacity,null,null,0.5,0.75,true,0.75,0.0000000,0.0000000,0.0000000,0.0000000,0.0750000",
        "glint,pulse,opacity,null,null,0.5,0.75,true,1.0,0.0000000,0.0000000,0.0000000,0.0000000,0.0750000",
        "glint,pulse,opacity,null,null,0.5,0.75,true,1.609375,0.0000000,0.0000000,0.0000000,0.0000000,0.0000277",
        "glint,pulse,opacity,null,null,0.5,0.75,true,2.5,0.0000000,0.0000000,0.0000000,0.0000000,0.0750000",
        "glint,pulse,opacity,null,null,0.5,0.75,true,4.0,0.0000000,0.0000000,0.0000000,0.0000000,0.0750000",
        "glint,pulse,opacity,null,null,0.5,0.75,true,7.3125,0.0000000,0.0000000,0.0000000,0.0000000,0.2185660",
        )
        val FOLLOW_REFERENCE = listOf(
        "lead,1.0,0.2000000,0.5000000",
        "lead,1.25,0.2250000,0.5315160",
        "lead,2.0,0.3000000,0.5653590",
        "lead,3.5,0.4500000,1.2778590",
        "lead,4.75,0.5750000,2.4218750",
        "lead,6.0,0.7000000,4.0346410",
        "lead,8.0,0.9000000,7.4653590",
        "tail,2.0,0.3400000,0.6377128",
        "tail,3.5,0.4600000,1.0277128",
        "tail,4.75,0.5600000,1.7652128",
        "tail,6.0,0.6600000,2.8500000",
        "tail,8.0,0.8200000,5.4377128",
        "tail2,1.0,0.5000000,0.5000000",
        "tail2,1.25,0.5000000,0.5000000",
        "tail2,2.0,0.5200000,0.5252128",
        "tail2,3.5,0.6400000,0.8252128",
        "tail2,4.75,0.7400000,1.4600000",
        "tail2,6.0,0.8400000,2.4697872",
        "tail2,8.0,1.0000000,4.9652128",
        "sweep,0.5,0.1599627,0.4038303",
        "sweep,1.0,0.2368509,0.4042198",
        "sweep,1.25,0.2712170,0.3952294",
        "sweep,2.0,0.3616289,0.4033655",
        "sweep,3.5,0.5644812,0.4018935",
        "sweep,4.75,0.7369838,0.4057681",
        "chaser,0.5,0.1000000,0.7000000",
        "chaser,1.0,0.1000000,0.7000000",
        "chaser,1.25,0.1310837,0.7077208",
        "chaser,2.0,0.2384874,0.7127503",
        "chaser,3.5,0.4356001,0.7101869",
        "chaser,4.75,0.5931188,0.7111883",
        )
        val CHAIN_REFERENCE = listOf(
        "3,1.0,0.5587785",
        "3,2.75,0.5987688",
        "3,5.0,0.5587785",
        "5,1.0,0.5951057",
        "5,2.75,0.5891007",
        "5,5.0,0.5951057",
        "9,1.0,0.5587785",
        "9,2.75,0.4843566",
        "9,5.0,0.5587785",
        "10,1.0,0.5000000",
        "10,2.75,0.5000000",
        "10,5.0,0.5000000",
        )
    }
}
