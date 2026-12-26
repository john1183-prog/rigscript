package com.example

import com.example.data.OverlayLayer
import com.example.data.PathRepeat
import com.example.engine.OverlayResolver
import com.example.engine.ResolvedOverlay
import com.example.engine.ScriptValidator
import com.example.engine.draw.PathDrawing
import com.example.engine.draw.PathGeometry
import com.example.engine.draw.PathRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** L4.6: drawings. The reference numbers come from `tools/acting_proto/path_proto.py --emit-reference`. */
class PathTest {
    private val star = "M0.5 0.08 L0.73 0.8 L0.12 0.35 L0.88 0.35 L0.27 0.8 Z"
    private val ring = "M0.5 0.1 C0.9 0.1 0.9 0.9 0.5 0.9 C0.1 0.9 0.1 0.1 0.5 0.1 Z " +
        "M0.5 0.3 C0.3 0.3 0.3 0.7 0.5 0.7 C0.7 0.7 0.7 0.3 0.5 0.3 Z"
    private val scribble = "M0.1 0.8 C0.3 0.1 0.6 1.0 0.9 0.2 Q0.5 0.1 0.2 0.3 L0.8 0.9"

    private fun near(label: String, expected: Float, actual: Float, tolerance: Float) =
        assertTrue("$label: expected $expected, got $actual", kotlin.math.abs(expected - actual) <= tolerance)

    private fun area(tris: FloatArray): Float {
        var sum = 0f
        var i = 0
        while (i + 5 < tris.size) {
            sum += kotlin.math.abs((tris[i + 2] - tris[i]) * (tris[i + 5] - tris[i + 1]) - (tris[i + 4] - tris[i]) * (tris[i + 3] - tris[i + 1])) / 2f
            i += 6
        }
        return sum
    }

    private fun resolved(layer: OverlayLayer, t: Float): ResolvedOverlay =
        OverlayResolver.applyParenting(OverlayResolver.resolveTimeBased(listOf(layer), t), emptyMap()).single()

    private fun path(d: String, fill: Long? = null, stroke: Long? = null) =
        OverlayLayer(id = "p", type = "path", startSec = 0f, endSec = 10f, d = d, fill = fill, stroke = stroke, enterStyle = "none", exitStyle = "none")

    @Test
    fun parsesAndKeepsWhatItCouldRead() {
        val ok = PathGeometry.parse("M0,0 L1,0 1,1 Z M0.2 0.2 Q0.3 0.3 0.4 0.2 C0.1 0.1 0.2 0.2 0.3 0.3")
        assertEquals(null, ok.error)
        assertEquals(2, ok.subs.size)
        assertEquals(listOf(1, 1), ok.subs[0].sizes.toList())
        assertTrue(ok.subs[0].closed)
        assertEquals(listOf(2, 3), ok.subs[1].sizes.toList())
        for (bad in listOf("M0 0 L1 1 h 0.2", "M0 0 L1 1 L2", "M0 0 L1 1 L99 0", "M0 0 L1 1 Z L0 1")) {
            val p = PathGeometry.parse(bad)
            assertTrue(bad, p.error != null)
            assertEquals(bad, 1, p.subs.size)
        }
        assertTrue(PathGeometry.parse("L0 0").error != null)
        assertEquals(0, PathGeometry.parse("").subs.size)
        assertEquals("a lone point draws nothing", 0, PathGeometry.parse("M0.5 0.5").subs.size)
    }

    @Test
    fun flattenAndFillAgreeWithThePythonTwin() {
        val f = PathGeometry.flatten(scribble, null, 1000, 1000)
        assertEquals(92, f.lines.single().xy.size / 2)
        near("length", 2739.087f, f.length, 0.5f)
        for ((d, expected, points) in listOf(Triple(star, 178091.3f, listOf(6)), Triple(ring, 287880.2f, listOf(105, 75)))) {
            val flat = PathGeometry.flatten(d, null, 1000, 1000)
            assertEquals(points, flat.lines.map { it.xy.size / 2 })
            near("area", expected, area(PathGeometry.mesh(flat, null, true, 1f).fillTriangles), 5f)
        }
        val zig = FloatArray(80) { if (it % 2 == 0) (it / 2).toFloat() else (it / 2 % 2) * 0.2f + if (it / 2 > 20) 10f else 0f }
        val kept = PathGeometry.simplify(zig, 1f)
        assertEquals(listOf(0f, 20f, 21f, 39f), kept.filterIndexed { i, _ -> i % 2 == 0 })
    }

    @Test
    fun theStrokeContoursCoverExactlyTheRoundPen() {
        val flat = PathGeometry.flatten(scribble, null, 200, 200)
        val radius = 6f
        val mesh = PathGeometry.mesh(flat, radius, false, 1f)
        val line = flat.lines.single().xy
        fun distance(x: Float, y: Float): Float {
            var best = Float.MAX_VALUE
            for (i in 1 until line.size / 2) {
                val ax = line[2 * i - 2]; val ay = line[2 * i - 1]
                val dx = line[2 * i] - ax; val dy = line[2 * i + 1] - ay
                val t = (((x - ax) * dx + (y - ay) * dy) / (dx * dx + dy * dy)).coerceIn(0f, 1f)
                best = minOf(best, kotlin.math.hypot(x - ax - t * dx, y - ay - t * dy))
            }
            return best
        }
        fun inside(c: FloatArray, x: Float, y: Float): Boolean {
            val n = c.size / 2
            return (0 until n).all { i ->
                val j = (i + 1) % n
                (c[2 * j] - c[2 * i]) * (y - c[2 * i + 1]) - (c[2 * j + 1] - c[2 * i + 1]) * (x - c[2 * i]) >= -0.01f
            }
        }
        var wrong = 0
        var tested = 0
        var y = -90.37f
        while (y < 90f) {
            var x = -90.19f
            while (x < 90f) {
                val d = distance(x, y)
                // the flattened arcs are within half a pixel of the true circle
                if (d < radius - 0.5f || d > radius + 0.5f) {
                    tested++
                    if ((d < radius) != mesh.strokeContours.any { inside(it, x, y) }) wrong++
                }
                x += 1.9f
            }
            y += 1.9f
        }
        assertTrue("tested $tested", tested > 5000)
        assertEquals(0, wrong)
    }

    @Test
    fun revealRunsAlongTheLengthAndCopiesRepeat() {
        val flat = PathGeometry.flatten("M0.1 0.5 L0.5 0.5 M0.5 0.5 L0.9 0.5", null, 1000, 1000)
        val half = PathGeometry.cut(flat, 0.5f)
        assertEquals(1, half.size)
        val three = PathGeometry.cut(flat, 0.75f)
        assertEquals(2, three.size)
        near("cut point", 200f, three[1].xy[2], 0.01f)

        val layer = path("M0.1 0.5 L0.9 0.5").copy(startSec = 2f, reveal = listOf(1f, 3f))
        assertEquals(0f, resolved(layer, 2.5f).path!!.reveal)
        assertEquals(0.5f, resolved(layer, 4f).path!!.reveal)
        assertEquals(1f, resolved(layer, 6f).path!!.reveal)
        assertEquals(1f, resolved(path(star), 1f).path!!.reveal)

        val repeat = PathRepeat(count = 4, rotate = 90f, jitter = 0.01f, seed = 7)
        val a = PathGeometry.flatten("M0.5 0.5 L0.8 0.5", repeat, 1000, 1000)
        val b = PathGeometry.flatten("M0.5 0.5 L0.8 0.5", repeat, 1000, 1000)
        assertEquals(4, a.lines.size)
        for (i in 0 until 4) assertEquals(a.lines[i].xy.toList(), b.lines[i].xy.toList())
        near("four arms make a square", a.halfW, a.halfH, 25f)
        assertTrue(a.halfW > 280f)
        assertEquals(PathGeometry.MAX_COPIES, PathGeometry.flatten("M0 0 L1 1", PathRepeat(count = 100000), 100, 100).lines.size)
    }

    @Test
    fun coloursDefaultsAndPlacement() {
        val plain = PathDrawing.of(resolved(path("M0.2 0.2 L0.4 0.2"), 1f), 1000, 2000)!!
        assertEquals("the layer colour is the stroke", -1, plain.strokeArgb)
        assertEquals(0, plain.fillArgb)
        near("as written", 300f, plain.originX, 0.01f)
        near("as written", 400f, plain.originY, 0.01f)
        val moved = PathDrawing.of(resolved(path("M0.2 0.2 L0.4 0.2").copy(x = 0.6f, y = 0.5f), 1f), 1000, 2000)!!
        near("x moves it from where it was written", 400f, moved.originX, 0.01f)

        val filled = PathDrawing.of(resolved(path(star, fill = 0xFF00FF00L).copy(opacity = 0.5f), 1f), 1000, 1000)!!
        assertEquals("a fill alone has no stroke", 0, filled.strokeArgb)
        assertEquals(0x8000FF00.toInt(), filled.fillArgb)
        assertEquals(null, PathDrawing.of(resolved(path("nonsense"), 1f), 100, 100))
        assertEquals(null, PathDrawing.of(resolved(path(star, fill = 0L), 1f), 100, 100)?.takeIf { it.fillArgb != 0 || it.strokeArgb != 0 })
    }

    @Test
    fun glesTrianglesCarryTheSameColoursAndUnionWhenTranslucent() {
        val layer = path("M0.2 0.2 L0.8 0.2 L0.8 0.8", fill = 0xFF0000FFL, stroke = 0x80FF0000L).copy(gradientColor = 0xFF00FF00L)
        val d = PathDrawing.of(resolved(layer, 1f), 1000, 1000)!!
        val fill = d.triangles(true, 0f, 1f)!!
        assertEquals(255, fill.alpha)
        assertEquals(fill.core.size / 2, fill.coreColors.size)
        assertEquals(fill.ramp.size / 2, fill.rampColors.size)
        assertTrue("top is blue", (fill.coreColors.indices).any { fill.core[2 * it + 1] < 201f && fill.coreColors[it] == 0xFF0000FF.toInt() })
        assertTrue("bottom is green", (fill.coreColors.indices).any { fill.core[2 * it + 1] > 799f && fill.coreColors[it] == 0xFF00FF00.toInt() })
        near("fill area", 180000f, area(fill.core), 1f)
        val stroke = d.triangles(false, 0f, 1f)!!
        assertEquals(0x80, stroke.alpha)
        assertTrue("only the fill is shaded", stroke.coreColors.all { it == 0x80FF0000.toInt() })
        assertTrue(stroke.rampColors.all { (it ushr 24) == 0 || (it ushr 24) == 0x40 })
        val turned = d.triangles(true, 90f, 2f)!!
        near("turning and doubling about the centre", 720000f, area(turned.core), 5f)
    }

    @Test
    fun theValidatorNamesWhatWillNotShow() {
        fun messages(vararg l: OverlayLayer) = PathRules.findings(l.toList()).map { it.message }
        assertTrue(messages(path(star), path(ring, fill = 0xFFFF0000L)).isEmpty())
        assertTrue(messages(path(star).copy(d = null)).single().contains("without d"))
        assertTrue(messages(path("M0 0 l1 1")).single().contains("unknown command 'l'"))
        assertTrue(messages(path("M0.1 0.1")).single().contains("no line or curve"))
        assertTrue(messages(path(star).copy(reveal = listOf(2f, 1f))).single().contains("reveal"))
        assertTrue(messages(path(star).copy(repeat = PathRepeat(count = 9999))).single().contains("count"))
        assertTrue(messages(path(star, fill = 0x00FFFFFFL)).single().contains("nothing visible"))
        assertTrue(messages(OverlayLayer(type = "text", text = "a", d = star, startSec = 0f, endSec = 1f)).single().contains("only used by path"))
        val script = com.example.data.AnimScript(events = emptyList(), overlayLayers = listOf(path(star), path(ring).copy(id = "q")))
        val all = ScriptValidator.validate(script, emptySet())
        assertTrue("no type or clash warning: $all", all.none { it.contains("collide") || it.contains("path") })
    }

    @Test
    fun fingerStrokesBecomeD() {
        val d = PathGeometry.toD(listOf(floatArrayOf(0.1f, 0.2f, 0.33333f, 0.4f), floatArrayOf(0.5f, 0.5f)))
        assertEquals("M0.1 0.2 L0.3333 0.4 M0.5 0.5 L0.5 0.5", d)
        val parsed = PathGeometry.parse(d)
        assertEquals(null, parsed.error)
        assertEquals(2, parsed.subs.size)
        assertTrue("a tap is a dot", PathGeometry.mesh(PathGeometry.flatten(d, null, 100, 100), 3f, false, 1f).strokeContours.isNotEmpty())
    }

    @Test
    fun aDrawingSessionBecomesPathLayersInOrder() {
        fun stroke(color: Long, filled: Boolean = false, vararg p: Float) = com.example.engine.draw.DrawStroke(p, color, 0.02f, filled)
        val strokes = listOf(
            stroke(0xFFFF0000L, false, 10f, 20f, 11f, 20.2f, 90f, 20f),
            stroke(0xFFFF0000L, false, 10f, 40f, 90f, 40f),
            stroke(0xFF00FF00L, true, 10f, 60f, 90f, 60f, 50f, 180f),
            stroke(0xFFFF0000L, false, 50f, 100f)
        )
        val layers = com.example.engine.draw.DrawSession.layers(
            strokes, 100f, 200f, listOf(OverlayLayer(id = "drawing1", type = "text", startSec = 0f, endSec = 1f)),
            2f, 12f, behindFigure = true, pinned = true, drawsItself = true
        )
        assertEquals(listOf("drawing2", "drawing3", "drawing4"), layers.map { it.id })
        assertEquals("the middle point of a straight line goes", "M0.1 0.1 L0.9 0.1 M0.1 0.2 L0.9 0.2", layers[0].d)
        assertEquals(null, layers[1].stroke)
        assertEquals(0xFF00FF00L, layers[1].fill)
        assertTrue(layers.all { !it.inFrontOfFigure && it.screenSpace && it.startSec == 2f && it.endSec == 12f })
        val reveals = layers.map { it.reveal!! }
        assertTrue("one after the other: $reveals", reveals.zipWithNext().all { (a, b) -> a[1] <= b[0] + 0.011f } && reveals.last()[1] <= 4.01f)
        assertTrue(PathRules.findings(layers).isEmpty())
        assertTrue(com.example.engine.draw.DrawSession.layers(strokes, 0f, 0f, emptyList(), 0f, 1f, false, true, false).isEmpty())
    }

    @Test
    fun everyRowOfADrawingEditsItsLayer() {
        val layer = path(star, fill = 0xFF00FF00L, stroke = 0xFFFF0000L)
        val state = com.example.engine.doc.DocState(com.example.data.ProjectDef(
            id = "p", projectName = "p", script = com.example.data.AnimScript(events = emptyList(), overlayLayers = listOf(layer))
        ))
        val store = com.example.engine.doc.DocStore(state, Fixtures.docCodec())
        for (def in com.example.engine.doc.DrawingItems.rows(0, layer)) {
            val value = def.valueIn(store.state)
            assertTrue("${def.path.last()} has a value", value !is com.example.engine.doc.J.Null)
            val result = store.set(def.pointer, value)
            assertTrue("${def.path.last()}: ${(result as? com.example.engine.doc.ApplyResult.Refused)?.errors}", result !is com.example.engine.doc.ApplyResult.Refused)
        }
    }

    @Test
    fun aVideoOfOnlyDrawingsLastsAsLongAsTheyDo() {
        val end = com.example.engine.ExportAudioPlan::contentEndSec
        val drawing = path(star).copy(endSec = 6f)
        val wipe = OverlayLayer(type = "transition", startSec = 7f, endSec = 0f, duration = 0.5f)
        assertEquals(6f, end(0f, listOf(drawing), 0f))
        assertEquals(7.5f, end(2f, listOf(drawing, wipe), 0f))
        assertEquals(9f, end(9f, listOf(drawing), 0f))
        assertEquals("narration sets the length", 0f, end(0f, listOf(drawing), 4f))
        assertEquals(0f, end(0f, listOf(drawing.copy(endSec = Float.POSITIVE_INFINITY)), 0f))
    }

    @Test
    fun aHalfDrawnPathReusesItsFinishedLinesAndComesOutTheSame() {
        val d = "M0.1 0.2 C0.3 0.1 0.6 0.4 0.9 0.2 M0.1 0.5 L0.9 0.5 M0.1 0.8 L0.9 0.8"
        val flat = PathGeometry.flatten(d, null, 500, 500)
        assertTrue("a finished line is the same object", PathGeometry.cut(flat, 0.7f)[0] === flat.lines[0])
        val first = PathGeometry.mesh(flat, 4f, false, 0.7f)
        val again = PathGeometry.mesh(flat, 4f, false, 0.7f)
        val fresh = PathGeometry.mesh(PathGeometry.flatten(d, null, 500, 500), 4f, false, 0.7f)
        for (other in listOf(again, fresh)) {
            assertEquals(first.strokeContours.map { it.toList() }, other.strokeContours.map { it.toList() })
            assertEquals(first.strokeRamp.toList(), other.strokeRamp.toList())
        }
        assertTrue(first.strokeContours[0] === again.strokeContours[0])
        assertTrue("another width is built anew", PathGeometry.mesh(flat, 6f, false, 0.7f).strokeContours[0] !== first.strokeContours[0])
    }
}
