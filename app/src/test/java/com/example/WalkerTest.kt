package com.example

import com.example.engine.walk.V3
import com.example.engine.walk.WalkMath
import com.example.engine.walk.WalkPose
import com.example.engine.walk.WalkStyle
import com.example.engine.walk.Walker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The walker against the approved prototype (tools/acting_proto/walk_proto.py) and against what walking has to do. */
class WalkerTest {

    private fun flat(p: WalkPose): List<Double> {
        val v = ArrayList<Double>()
        fun add(a: V3) { v.add(a.x); v.add(a.y); v.add(a.z) }
        add(p.pelvis); add(p.neck); add(p.head)
        for (part in listOf(p.elbows, p.hands, p.knees, p.ankles, p.toes)) { add(part[0]); add(part[1]) }
        v.add(p.yaw); v.add(p.headYaw); v.add(p.pitch); v.add(p.amount)
        return v
    }

    private fun scene(name: String): Walker {
        if (name == "turn") return Walker(0.0).waitUntil(0.3).turn(360.0, 2.4)
        if (name == "twice") return Walker(0.3).walk(-0.3, WalkStyle.of("brisk"), endYaw = 90.0).walk(0.0)
        val feet = name != "footless"
        val style = if (feet) name else "normal"
        return Walker(-0.30, feet = feet).waitUntil(0.4).walk(0.34, WalkStyle.of(style), feet = feet)
    }

    @Test
    fun matchesThePrototypeRows() {
        val walkers = HashMap<String, Walker>()
        var checked = 0
        for (line in Fixtures.textOrNull("walk/rows.txt")!!.lineSequence().filter { it.isNotBlank() }) {
            val cells = line.trim().split(' ')
            val name = cells[0]
            val t = cells[1].toDouble()
            val got = flat(walkers.getOrPut(name) { scene(name) }.pose(t))
            assertEquals(cells.size - 2, got.size)
            for (i in got.indices) assertEquals("$name t=$t column $i", cells[i + 2].toDouble(), got[i], 2e-5)
            checked++
        }
        assertTrue("only $checked rows", checked > 120)
    }

    @Test
    fun aPlantedFootNeverSlidesAndNothingSinks() {
        for (style in WalkStyle.NAMES) {
            val w = Walker(-0.3).waitUntil(0.2).walk(0.35, WalkStyle.of(style))
            var t = 0.0
            var last: WalkPose? = null
            while (t < w.time + 0.3) {
                val p = w.pose(t)
                for (s in 0..1) {
                    val name = p.contacts[s]
                    val before = last?.contacts?.get(s)
                    if (name != null && name == before) {
                        val a = if (name.startsWith("toe")) p.toes[s] else p.ankles[s]
                        val b = if (name.startsWith("toe")) last!!.toes[s] else last!!.ankles[s]
                        // the toe follows the ankle by the leg's reach error; a planted point holds to a fraction of a pixel
                        assertTrue("$style t=$t side $s slid ${(a - b).length()}", (a - b).length() < 2e-3)
                    }
                    assertTrue("$style t=$t foot below the ground", p.ankles[s].y > -2e-3 && p.toes[s].y > -2e-3)
                    assertTrue("$style t=$t leg over-stretched", (p.ankles[s] - p.pelvis).length() <= WalkMath.LEG + 1e-6)
                }
                last = p
                t += 1.0 / 90.0
            }
            assertEquals("$style arrives", 0.35, w.place(w.time + 1.0), 1e-9)
        }
    }

    @Test
    fun theHipDoesNotPopWhereAWalkStartsOrEnds() {
        for (style in WalkStyle.NAMES) {
            val w = Walker(-0.3).waitUntil(0.2).walk(0.35, WalkStyle.of(style))
            val walk = w.walks[0]
            for (edge in listOf(walk.tIn, walk.tEnd)) {
                val jump = kotlin.math.abs(w.pose(edge - 1e-6).pelvis.y - w.pose(edge + 1e-6).pelvis.y)
                assertTrue("$style hip jumps $jump at $edge", jump < 1e-4)
            }
        }
    }

    @Test
    fun aSeekEqualsPlayingThrough() {
        val w = Walker(0.0).walk(0.3, WalkStyle.of("happy")).turn(180.0, 1.2)
        val later = flat(w.pose(1.7))
        w.pose(0.1); w.pose(3.0)
        assertEquals(later, flat(w.pose(1.7)))
    }

    @Test
    fun aCustomStyleStartsFromItsBaseAndIsKeptSane() {
        val custom = mapOf("Skip" to mapOf("bob" to 0.04f, "cadence" to 99f, "unknown" to 1f))
        val style = WalkStyle.of("skip", custom)
        assertEquals(0.04, style.bob, 1e-6)
        assertEquals(4.0, style.cadence, 1e-6)
        assertEquals(WalkStyle.of("normal").stride, style.stride, 0.0)
        assertEquals(WalkStyle.of("normal"), WalkStyle.of("nonsense"))
    }
}
