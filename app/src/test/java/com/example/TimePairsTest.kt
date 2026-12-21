package com.example

import com.example.data.AnimScript
import com.example.data.OverlayLayer
import com.example.engine.ScriptRules
import com.example.engine.ScriptValidator
import com.example.engine.TimePairs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * V3 L2.0: the sweep that replaced the validator's nested loops finds the same pairs in the same order (the nested loop is the
 * oracle here), takes its second pass when there are too many pairs to sort, and the validator lists at most
 * [TimePairs.MAX_LISTED] pairs per rule and counts the rest.
 */
class TimePairsTest {

    private class Naive(val first: List<Int>, val second: List<Int>, val total: Long)

    /** The loops the validator used to run: every pair i < j in order, the window test, then the caller's filter. */
    private fun naive(start: FloatArray, end: FloatArray, limit: Int, keep: (Int, Int) -> Boolean): Naive {
        val a = ArrayList<Int>()
        val b = ArrayList<Int>()
        var total = 0L
        for (i in start.indices) for (j in i + 1 until start.size) {
            if (!(start[i] < end[j] && start[j] < end[i])) continue
            if (!keep(i, j)) continue
            total++
            if (a.size < limit) { a += i; b += j }
        }
        return Naive(a, b, total)
    }

    private fun check(label: String, start: FloatArray, end: FloatArray, limit: Int, keep: (Int, Int) -> Boolean) {
        val want = naive(start, end, limit, keep)
        val got = TimePairs.find(start, end, limit, keep)
        assertEquals("$label: total", want.total, got.total)
        assertEquals("$label: first indexes", want.first, got.first.toList())
        assertEquals("$label: second indexes", want.second, got.second.toList())
    }

    @Test
    fun theSweepGivesTheNestedLoopsAnswer() {
        val rnd = Random(20261221)
        val starts = floatArrayOf(0f, 0f, 0.5f, 1f, 1f, 2f, 3.5f, 5f, 5f, 8f, 10f)
        val lengths = floatArrayOf(-1f, 0f, 0.5f, 1f, 2f, 5f, 20f)
        repeat(300) { n ->
            val size = 2 + rnd.nextInt(60)
            val start = FloatArray(size) { starts[rnd.nextInt(starts.size)] + (if (rnd.nextInt(4) == 0) 0.25f else 0f) }
            val end = FloatArray(size) { start[it] + lengths[rnd.nextInt(lengths.size)] }
            val mod = 1 + rnd.nextInt(4)
            val keep: (Int, Int) -> Boolean = { i, j -> (i * 31 + j * 17) % mod != 0 }
            for (limit in listOf(1, 3, 200)) check("case $n limit $limit", start, end, limit, keep)
        }
    }

    @Test
    fun aHugeNumberOfPairsStillGivesTheFirstOnesInOrder() {
        val rnd = Random(77)
        val size = 400 // every window is open for a long time: about 80,000 pairs, far over what pass 1 keeps
        val start = FloatArray(size) { rnd.nextInt(50) * 0.1f }
        val end = FloatArray(size) { 100f + rnd.nextInt(10) }
        check("all pairs", start, end, 200, { _, _ -> true })
        check("some pairs", start, end, 200, { i, j -> (i + 2 * j) % 5 != 0 })
        check("one pair", start, end, 1, { _, _ -> true })
        val got = TimePairs.find(start, end, 200) { _, _ -> true }
        assertTrue("many pairs: ${got.total}", got.total > 50_000)
        assertEquals(200, got.size)
    }

    @Test
    fun emptyInputAndNoOverlap() {
        assertEquals(0L, TimePairs.find(FloatArray(0), FloatArray(0), 5) { _, _ -> true }.total)
        assertEquals(0L, TimePairs.find(floatArrayOf(1f), floatArrayOf(2f), 5) { _, _ -> true }.total)
        val start = FloatArray(1000) { it * 3f }
        val end = FloatArray(1000) { it * 3f + 2f }
        val got = TimePairs.find(start, end, 5) { _, _ -> true }
        assertEquals(0L, got.total)
        assertEquals(0, got.size)
        // windows that only touch do not overlap
        assertEquals(0L, TimePairs.find(floatArrayOf(0f, 1f), floatArrayOf(1f, 2f), 5) { _, _ -> true }.total)
    }

    // ------------------------------------------------------------------------------------------------ the validator

    @Test
    fun theCrowdedScreenSweepGivesTheCountingLoopsAnswer() {
        val rnd = Random(4242)
        val starts = floatArrayOf(0f, 0.5f, 1f, 1f, 2f, 3f, 3.5f, 5f, 8f)
        val lengths = floatArrayOf(-0.5f, 0f, 0.5f, 1f, 2f, 4f, 9f)
        var flagged = 0
        repeat(300) { n ->
            val layers = List(10 + rnd.nextInt(50)) { i ->
                val s = starts[rnd.nextInt(starts.size)]
                OverlayLayer(id = "l$i", type = "shape", startSec = s, endSec = s + lengths[rnd.nextInt(lengths.size)], x = rnd.nextInt(10) * 0.1f, y = rnd.nextInt(10) * 0.1f)
            }
            // the loop the rule used to run: for every start, count the layers visible then
            val visible = layers.filter { it.endSec > it.startSec }
            var worst = 0
            var at = 0f
            for (l in visible.sortedBy { it.startSec }) {
                val t = l.startSec
                val c = visible.count { it.startSec <= t && t < it.endSec }
                if (c > worst) { worst = c; at = t }
            }
            val finding = ScriptValidator.report(AnimScript(overlayLayers = layers), emptySet()).findings.firstOrNull { it.rule == "too-many-overlays" }
            if (visible.size > ScriptRules.MAX_SIMULTANEOUS_OVERLAYS && worst > ScriptRules.MAX_SIMULTANEOUS_OVERLAYS) {
                assertTrue("case $n: expected a finding for $worst at $at", finding != null)
                assertTrue("case $n: ${finding!!.message}", finding.message.startsWith("$worst overlay layers are visible at once at ${"%.2f".format(at)}s "))
                flagged++
            } else {
                assertTrue("case $n: no finding expected (worst $worst)", finding == null)
            }
        }
        assertTrue("the run flags some scripts and spares others ($flagged flagged)", flagged in 50..290)
    }

    private fun layer(id: String, start: Float, end: Float, slot: String? = "upper") =
        OverlayLayer(id = id, type = "text", text = id, startSec = start, endSec = end, slot = slot)

    private fun clashLines(layers: List<OverlayLayer>): List<String> =
        ScriptValidator.validate(AnimScript(overlayLayers = layers), emptySet()).filter { it.contains("overlap in both time and position") }

    @Test
    fun aFewClashesAreListedOneByOneInTheOldOrder() {
        val lines = clashLines(listOf(layer("a", 0f, 5f), layer("b", 1f, 6f), layer("c", 2f, 3f), layer("d", 9f, 10f)))
        assertEquals(
            listOf("a" to "b", "a" to "c", "b" to "c").map { "Overlay layers '${it.first}' and '${it.second}' overlap in both time and position \u2014 they may visually collide on screen." },
            lines
        )
    }

    @Test
    fun aHugeScriptListsTheFirstPairsAndCountsTheRest() {
        val layers = List(600) { layer("l$it", 0f, 10f) } // all 179,700 pairs clash
        val lines = clashLines(layers)
        assertEquals(TimePairs.MAX_LISTED + 1, lines.size)
        assertTrue(lines[0].startsWith("Overlay layers 'l0' and 'l1' overlap"))
        assertTrue(lines[1].startsWith("Overlay layers 'l0' and 'l2' overlap"))
        assertTrue(lines[TimePairs.MAX_LISTED - 1].startsWith("Overlay layers 'l0' and 'l200' overlap"))
        assertTrue(lines.last(), lines.last().startsWith("${179_700 - TimePairs.MAX_LISTED} more overlay layer pairs overlap in both time and position"))
    }

    @Test
    fun aNoSlotPairIsAClashOnlyWhenTheyAreNear() {
        val near = listOf(layer("a", 0f, 5f, slot = null), layer("b", 1f, 6f, slot = null))
        assertEquals(1, clashLines(near).size) // both at the default x and y
        val far = listOf(near[0], near[1].copy(x = 0.9f))
        assertEquals(0, clashLines(far).size)
        val moving = listOf(near[0], near[1].copy(physics = "gravity"))
        assertEquals(0, clashLines(moving).size)
    }
}
