package com.example

import com.example.data.OverlayLayer
import com.example.data.PathRepeat
import com.example.engine.draw.PathEdit
import com.example.engine.draw.PathGeometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Drawing edits (P2) on a 1000 x 2000 surface: a path point (x, y) sits at (1000x, 2000y). */
class PathEditTest {

    private val w = 1000f
    private val h = 2000f

    private fun layer(d: String, stroke: Long? = 0xFFFFFFFFL, fill: Long? = null, scale: Float = 1f, turn: Float = 0f) =
        OverlayLayer(id = "drawing1", type = "path", startSec = 0f, endSec = 5f, d = d, stroke = stroke, fill = fill, strokeWidth = 0.02f,
            scale = scale, rotationDeg = turn)

    private val line = "M0.1 0.5 L0.9 0.5"

    private fun points(l: OverlayLayer) = PathEdit.handles(l, w, h)

    /** The drawing as flattened polylines on the surface. */
    private fun drawn(l: OverlayLayer): List<FloatArray> {
        val flat = PathGeometry.flatten(l.d!!, null, w.toInt(), h.toInt())
        return flat.lines.map { line -> FloatArray(line.xy.size) { line.xy[it] + if (it % 2 == 0) flat.offsetX + w / 2 else flat.offsetY + h / 2 } }
    }

    private fun distanceTo(lines: List<FloatArray>, x: Float, y: Float): Float {
        var best = Float.MAX_VALUE
        for (p in lines) for (i in 0 until p.size / 2 - 1) {
            val ax = p[2 * i]; val ay = p[2 * i + 1]; val dx = p[2 * i + 2] - ax; val dy = p[2 * i + 3] - ay
            val u = (((x - ax) * dx + (y - ay) * dy) / maxOf(dx * dx + dy * dy, 1e-9f)).coerceIn(0f, 1f)
            best = minOf(best, hypot(ax + dx * u - x, ay + dy * u - y))
        }
        return best
    }

    @Test
    fun erasingTheMiddleOfALineLeavesTwoWithTheirInkAtTheEraserEdge() {
        // line width 0.02 of 1000 is 20 px, so the ink reaches 10 px past each end: the cut is at 30 + 10
        val out = PathEdit.erase(layer(line), floatArrayOf(500f, 1000f), 30f, w, h)!!
        assertEquals(2, PathGeometry.parse(out.d!!).subs.size)
        assertEquals(listOf(100, 460, 540, 900), points(out).map { it.x.roundToInt() })
    }

    @Test
    fun missingTheDrawingChangesNothingAndCoveringItRemovesIt() {
        val l = layer(line)
        assertTrue(PathEdit.erase(l, floatArrayOf(500f, 1200f), 30f, w, h) === l)
        assertNull(PathEdit.erase(l, floatArrayOf(90f, 1000f, 910f, 1000f), 30f, w, h))
    }

    @Test
    fun aSwipeAcrossBothLinesCutsBothAndCurvesElsewhereStayAsWritten() {
        val d = "M0.1 0.1 C0.2 0 0.3 0.2 0.4 0.1 M0.1 0.8 L0.9 0.8 M0.1 0.9 L0.9 0.9"
        val out = PathEdit.erase(layer(d), floatArrayOf(500f, 1500f, 500f, 1900f), 10f, w, h)!!
        assertTrue(out.d!!.startsWith("M0.1 0.1 C0.2 0 0.3 0.2 0.4 0.1 M"))
        assertEquals(5, PathGeometry.parse(out.d!!).subs.size)
    }

    @Test
    fun aFilledShapeGoesWholeWhenTheEraserIsInsideIt() {
        val square = layer("M0.2 0.2 L0.8 0.2 L0.8 0.4 L0.2 0.4 Z", stroke = null, fill = 0xFF00FF00L)
        assertNull(PathEdit.erase(square, floatArrayOf(500f, 600f), 5f, w, h))
        assertTrue(PathEdit.erase(square, floatArrayOf(500f, 900f), 5f, w, h) === square)
    }

    @Test
    fun aClosedOutlineCutOnceStaysOneLineThroughItsStart() {
        val out = PathEdit.erase(layer("M0.2 0.2 L0.8 0.2 L0.8 0.4 L0.2 0.4 Z"), floatArrayOf(500f, 400f), 20f, w, h)!!
        val subs = PathGeometry.parse(out.d!!).subs
        assertEquals(1, subs.size)
        assertTrue(!subs[0].closed)
        val p = points(out)
        assertEquals(530f, p.first().x, 0.5f)
        assertEquals(470f, p.last().x, 0.5f)
    }

    @Test
    fun aScaledAndTurnedDrawingKeepsTheRestOfItsInkInPlace() {
        val l = layer("M0.1 0.5 L0.5 0.5 M0.6 0.8 L0.9 0.9", scale = 1.5f, turn = 30f)
        val before = points(l)
        val out = PathEdit.erase(l, floatArrayOf(before[2].x, before[2].y, before[3].x, before[3].y), 5f, w, h)!!
        val after = points(out)
        assertEquals(2, after.size)
        for (i in 0..1) {
            assertEquals(before[i].x, after[i].x, 0.2f)
            assertEquals(before[i].y, after[i].y, 0.2f)
        }
    }

    @Test
    fun grabbingALineAddsAPointAndABendMovesItsNeighboursLess() {
        val grab = PathEdit.grab(layer(line), 505f, 1008f, 30f, w, h)!!
        val added = points(grab.layer)[grab.point]
        assertEquals(505f, added.x, 0.5f)
        assertEquals(1000f, added.y, 0.5f)
        val sharp = points(PathEdit.drag(grab.layer, grab.sub, grab.point, 505f, 900f, 0f, w, h))
        assertEquals(listOf(100 to 1000, 505 to 900, 900 to 1000), sharp.map { it.x.roundToInt() to it.y.roundToInt() })

        val soft = PathEdit.drag(grab.layer, grab.sub, grab.point, 505f, 900f, 300f, w, h)
        val lifted = { x: Float -> 1000f - drawn(soft)[0].let { p ->
            (0 until p.size / 2).minByOrNull { Math.abs(p[2 * it] - x) }!!.let { p[2 * it + 1] } } }
        assertEquals(100f, lifted(505f), 1f)
        assertTrue("half way out: ${lifted(355f)}", lifted(355f) in 20f..80f)
        assertEquals(0f, lifted(150f), 0.5f)
        assertEquals(0f, lifted(880f), 0.5f)
    }

    @Test
    fun grabbingACurveSplitsItWithoutChangingItsShape() {
        val curve = layer("M0.1 0.5 C0.3 0.1 0.7 0.9 0.9 0.5")
        val old = drawn(curve)
        val k = old[0].size / 3                                                  // a point two thirds of the way along
        val grab = PathEdit.grab(curve, old[0][2 * k], old[0][2 * k + 1], 20f, w, h)
        assertNotNull(grab)
        assertEquals(2, PathGeometry.parse(grab!!.layer.d!!).subs[0].sizes.size)
        for (p in drawn(grab.layer)) for (i in 0 until p.size / 2) assertTrue(distanceTo(old, p[2 * i], p[2 * i + 1]) < 0.8f)
    }

    @Test
    fun aMissedGrabIsNullAndARepeatedDrawingIsOnlyErasedWhole() {
        assertNull(PathEdit.grab(layer(line), 500f, 1100f, 30f, w, h))
        val many = layer(line).copy(repeat = PathRepeat(count = 3, dy = 0.1f))
        assertTrue(points(many).isEmpty())
        assertNull(PathEdit.erase(many, floatArrayOf(500f, 1200f), 10f, w, h))
    }
}
