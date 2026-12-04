package com.example

import com.example.data.OverlayLayer
import com.example.data.ScriptEvent
import com.example.engine.ReviewSheetPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** WP4.5: the review sheet's moments, layout math (the 4096 limit) and prompt text, all as pure code. */
class ReviewSheetPlanTest {
    private fun events(n: Int, every: Float = 4f) = (0 until n).map { ScriptEvent(timeSec = it * every, pose = if (it % 2 == 0) "explain" else "wave", duration = 0.5f) }

    @Test
    fun twelveSortedSpacedMomentsInsideTheVideo() {
        val s = ReviewSheetPlan.frameSlots(events(20), emptyList(), 80f)
        assertEquals(12, s.size)
        assertEquals(s.map { it.timeSec }, s.map { it.timeSec }.sorted())
        assertTrue("spacing", s.zipWithNext().all { (a, b) -> b.timeSec - a.timeSec >= ReviewSheetPlan.MIN_SPACING_SEC - 1e-4f })
        assertTrue("inside", s.all { it.timeSec in 0f..80f })
        assertEquals("about half follow events", 6, s.count { it.label.startsWith("e") })
        assertTrue(s.any { it.label.startsWith("t=") })
    }

    @Test
    fun withoutEventsItIsAnEvenGridAndAShortVideoStillWorks() {
        val g = ReviewSheetPlan.frameSlots(emptyList(), emptyList(), 60f)
        assertEquals(12, g.size)
        assertTrue(g.all { it.label.startsWith("t=") })
        val short = ReviewSheetPlan.frameSlots(events(2), emptyList(), 1.2f)
        assertTrue("some frames, none crowded: ${short.size}", short.size in 1..4)
        assertEquals(5, ReviewSheetPlan.frameSlots(events(9), emptyList(), 40f, count = 5).size)
    }

    @Test
    fun anEvenSampleNamesTheLayersThatAreOnScreen() {
        val layers = listOf(OverlayLayer(id = "title", type = "text", text = "x", startSec = 0f, endSec = 100f))
        val g = ReviewSheetPlan.frameSlots(emptyList(), layers, 30f, count = 4)
        assertTrue(g.all { it.label.contains("[title]") })
    }

    @Test
    fun eventLabelsAreShortAndNameTheActAndCaption() {
        val l = ReviewSheetPlan.eventLabel(ScriptEvent(timeSec = 1f, pose = null, act = "nod", emote = "idea", caption = "A very long caption indeed"))
        assertTrue(l, l.startsWith("hold act:nod emote:idea \"A very long c~\"") && l.length <= 44)
    }

    @Test
    fun stripsAreTheBiggestChangesAtTenFps() {
        val changes = listOf(2f to 1f, 10f to 9f, 10.4f to 8f, 30f to 5f, 50f to 0f)
        val st = ReviewSheetPlan.strips(changes, 60f)
        assertEquals(2, st.size)
        assertEquals("the second strip skips the change next to the biggest", 30f, st[1][1].timeSec, 1e-3f)
        assertTrue(st.all { it.size == 6 })
        assertEquals(9.9f, st[0][0].timeSec, 1e-4f)
        assertEquals(0.1f, st[0][1].timeSec - st[0][0].timeSec, 1e-4f)
        assertTrue(ReviewSheetPlan.strips(listOf(5f to 0f), 60f).isEmpty())
        val edge = ReviewSheetPlan.strips(listOf(59.9f to 3f), 60f)
        assertTrue("clamped inside", edge[0].all { it.timeSec <= 60f })
        assertEquals(0f, ReviewSheetPlan.strips(listOf(0f to 3f), 60f)[0][0].timeSec, 1e-6f)
    }

    private fun assertLayoutSound(l: ReviewSheetPlan.SheetLayout, count: Int, fw: Int, fh: Int) {
        assertEquals(count, l.cells.size)
        assertTrue("longest side ${l.width}x${l.height}", maxOf(l.width, l.height) <= ReviewSheetPlan.MAX_SIDE)
        for (c in l.cells) {
            assertTrue(c.frame.x >= 0 && c.frame.y >= 0 && c.label.bottom <= l.height && c.frame.right <= l.width)
            assertEquals(c.frame.bottom, c.label.y)
            assertTrue("aspect", kotlin.math.abs(c.frame.w * fh - c.frame.h * fw) <= fw)
            assertTrue("never upscaled", c.frame.w <= fw && c.frame.h <= fh)
        }
        for (i in l.cells.indices) for (j in i + 1 until l.cells.size) {
            val a = l.cells[i]; val b = l.cells[j]
            val apart = a.frame.right + 0 <= b.frame.x || b.frame.right <= a.frame.x || a.label.bottom <= b.frame.y || b.label.bottom <= a.frame.y
            assertTrue("cells $i and $j overlap", apart)
        }
    }

    @Test
    fun layoutsStayInside4096AndKeepTheAspect() {
        assertLayoutSound(ReviewSheetPlan.grid(12, 360, 640), 12, 360, 640)
        assertLayoutSound(ReviewSheetPlan.grid(12, 640, 360), 12, 640, 360)
        assertLayoutSound(ReviewSheetPlan.grid(12, 1080, 1920), 12, 1080, 1920)
        assertLayoutSound(ReviewSheetPlan.grid(24, 1920, 1080), 24, 1920, 1080)
        assertLayoutSound(ReviewSheetPlan.grid(1, 360, 640), 1, 360, 640)
        assertLayoutSound(ReviewSheetPlan.grid(12, 360, 640, fixedCols = 6), 12, 360, 640)
        val small = ReviewSheetPlan.grid(12, 360, 640)
        assertEquals("small frames are not scaled", 360, small.cells[0].frame.w)
        assertTrue("a portrait sheet of 12 uses a column count that fits", small.columns in 2..6)
        val big = ReviewSheetPlan.grid(12, 1080, 1920)
        assertTrue("big frames are scaled down", big.cells[0].frame.w < 1080)
    }

    @Test
    fun theStripSheetIsOneRowPerStrip() {
        val p = ReviewSheetPlan.plan(events(10), emptyList(), listOf(3f to 5f, 20f to 9f), 40f, 360, 640)
        assertEquals(listOf("review_sheet_1.png", "review_sheet_2.png"), p.sheets.map { it.fileName })
        val strips = p.sheets[1]
        assertEquals(12, strips.slots.size)
        assertEquals(6, strips.layout.columns)
        assertEquals(strips.layout.cells[0].frame.y, strips.layout.cells[5].frame.y)
        assertTrue(strips.layout.cells[6].frame.y > strips.layout.cells[0].frame.y)
        assertEquals(1, ReviewSheetPlan.plan(events(10), emptyList(), emptyList(), 40f, 360, 640).sheets.size)
    }

    @Test
    fun theReviewPromptListsTheFramesAndTheOpsTheApplierAccepts() {
        val p = ReviewSheetPlan.plan(events(10), emptyList(), listOf(3f to 5f), 40f, 360, 640)
        val t = ReviewSheetPlan.reviewPrompt(p)
        assertTrue(t.startsWith("REVIEW REQUEST") && t.contains("JSON patch") && t.contains("review_sheet_2.png"))
        for (op in listOf("add", "replace", "remove")) assertTrue(op, t.contains("\"$op\""))
        for (root in com.example.engine.ScriptPatch.ROOTS) assertTrue(root, t.contains("/$root/") || t.contains("/$root"))
        assertTrue(t.contains("1. 0:00.5") || t.contains("1. 0:00."))
        assertTrue("size ${t.length}", t.length < 6000)
        val example = t.substringAfter("Example: ").trim()
        val parsed = com.example.engine.ScriptPatch.parsePatch(example)
        assertTrue(parsed.errors.toString(), parsed.errors.isEmpty() && parsed.ops.size == 3)
    }
}
