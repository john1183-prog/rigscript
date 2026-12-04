package com.example.engine

import com.example.data.OverlayLayer
import com.example.data.ScriptEvent
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * WP4.5 review sheet, the pure part: WHICH moments to render, HOW to lay them out, and the text that goes with the pictures.
 * The Android side ([ReviewSheetExporter]) only renders the planned times through the same engine and Canvas renderer as the
 * export and draws the planned rectangles, so everything that can be wrong about the sheet (counts, spacing, the 4096 limit, the
 * labels, the prompt) is tested here as plain code.
 *
 * Sheet 1 holds N frames (default 12): about half are event-driven (the moment an event's pose has landed, spread over the
 * script) and the rest are an even grid over the whole video, skipping times too close to an event frame. Sheet 2 holds two
 * motion strips of 6 frames at 10 fps around the biggest pose changes, one strip per row. Every cell has a label band with the
 * time and a short label. The longest side of a sheet never passes [MAX_SIDE].
 */
object ReviewSheetPlan {
    const val DEFAULT_FRAMES = 12
    const val STRIP_COUNT = 2
    const val STRIP_FRAMES = 6
    const val STRIP_FPS = 10
    const val MAX_SIDE = 4096
    const val GAP = 8
    const val LABEL_H = 34
    /** Frames closer than this (seconds) tell the reviewer nothing new. */
    const val MIN_SPACING_SEC = 0.35f
    /** A strip starts this long before the pose change so the first frames show the pose it leaves. */
    const val STRIP_LEAD_SEC = 0.1f
    /** Two strips are at least this far apart (seconds): the second biggest change next to the first adds little. */
    const val STRIP_MIN_APART_SEC = 1.0f

    data class Slot(val timeSec: Float, val label: String)

    class Rect(val x: Int, val y: Int, val w: Int, val h: Int) {
        val right: Int get() = x + w
        val bottom: Int get() = y + h
    }
    class Cell(val frame: Rect, val label: Rect)
    class SheetLayout(val width: Int, val height: Int, val cells: List<Cell>, val columns: Int)
    class SheetSpec(val fileName: String, val layout: SheetLayout, val slots: List<Slot>)
    class Plan(val sheets: List<SheetSpec>, val frameW: Int, val frameH: Int, val totalSec: Float)

    // ------------------------------------------------------------------------------------------------ which moments

    /** A short description of an event for the label band: its pose (or hold) and what else it does. */
    fun eventLabel(e: ScriptEvent): String {
        val parts = ArrayList<String>()
        parts += e.pose ?: "hold"
        e.act?.let { parts += "act:$it" }
        e.emote?.let { parts += "emote:$it" }
        e.sceneShape?.let { parts += "scene:$it" }
        e.caption?.let { parts += "\"" + (if (it.length > 14) it.take(13) + "~" else it) + "\"" }
        val s = parts.joinToString(" ")
        return if (s.length > 44) s.take(43) + "~" else s
    }

    private fun activeLayers(layers: List<OverlayLayer>, t: Float): String {
        val ids = layers.filter { it.startSec <= t && t < it.endSec && it.id.isNotBlank() }.map { it.id }.take(3)
        return if (ids.isEmpty()) "" else " [" + ids.joinToString(",") + "]"
    }

    private fun pickEvenly(items: List<Slot>, k: Int): List<Slot> {
        if (k <= 0 || items.isEmpty()) return emptyList()
        if (k >= items.size) return items
        if (k == 1) return listOf(items[items.size / 2])
        return (0 until k).map { items[(it * (items.size - 1) / (k - 1).toFloat()).roundToInt().coerceIn(0, items.size - 1)] }.distinct()
    }

    /** Up to [count] moments, sorted by time, each at least [MIN_SPACING_SEC] from the next, all inside 0..totalSec. */
    fun frameSlots(events: List<ScriptEvent>, layers: List<OverlayLayer>, totalSec: Float, count: Int = DEFAULT_FRAMES): List<Slot> {
        val total = max(totalSec, 0.1f)
        val n = count.coerceIn(1, 24)
        val landed = events.mapIndexed { i, e ->
            Slot((e.timeSec + min(max(e.duration, 0f), 0.6f)).coerceIn(0f, total), "e$i " + eventLabel(e))
        }.sortedBy { it.timeSec }
        val chosen = ArrayList<Slot>()
        for (s in pickEvenly(landed, n / 2)) if (chosen.none { kotlin.math.abs(it.timeSec - s.timeSec) < MIN_SPACING_SEC }) chosen += s
        var passes = 1
        while (chosen.size < n && passes <= 4) {
            val m = n * passes
            for (k in 0 until m) {
                if (chosen.size >= n) break
                val t = ((k + 0.5f) / m * total).coerceIn(0f, total)
                if (chosen.none { kotlin.math.abs(it.timeSec - t) < MIN_SPACING_SEC }) chosen += Slot(t, "t=%.1fs".format(t) + activeLayers(layers, t))
            }
            passes++
        }
        return chosen.sortedBy { it.timeSec }
    }

    /**
     * Motion strips: for the [stripCount] biggest entries of [changes] (time of a pose change to its size, larger = bigger move;
     * zero or negative sizes are ignored) one strip of [frames] times at [fps] starting [STRIP_LEAD_SEC] before the change.
     */
    fun strips(changes: List<Pair<Float, Float>>, totalSec: Float, stripCount: Int = STRIP_COUNT, frames: Int = STRIP_FRAMES, fps: Int = STRIP_FPS): List<List<Slot>> {
        val total = max(totalSec, 0.1f)
        val picked = ArrayList<Pair<Float, Float>>()
        for (c in changes.filter { it.second > 0f }.sortedByDescending { it.second }) {
            if (picked.size >= stripCount) break
            if (picked.none { kotlin.math.abs(it.first - c.first) < STRIP_MIN_APART_SEC }) picked += c
        }
        return picked.sortedBy { it.first }.mapIndexed { si, c ->
            val start = (c.first - STRIP_LEAD_SEC).coerceIn(0f, max(0f, total - (frames - 1) / fps.toFloat()))
            (0 until frames).map { k -> Slot((start + k / fps.toFloat()).coerceIn(0f, total), "s${si + 1} %.2fs".format(start + k / fps.toFloat())) }
        }
    }

    // ------------------------------------------------------------------------------------------------ layout

    /** The cell size (frame width) a grid of [cols] columns can have for [count] frames of [frameW] x [frameH] within [maxSide]. */
    private fun cellWidth(count: Int, cols: Int, frameW: Int, frameH: Int, labelH: Int, maxSide: Int, gap: Int): Int {
        val rows = ceil(count / cols.toFloat()).toInt()
        val byWidth = (maxSide - (cols + 1) * gap) / cols
        val maxFrameH = (maxSide - (rows + 1) * gap) / rows - labelH
        val byHeight = (maxFrameH.toLong() * frameW / frameH).toInt()
        return min(frameW, min(byWidth, byHeight))
    }

    /** A grid of [count] cells (frame plus label band underneath), the number of columns chosen for the biggest frames. */
    fun grid(count: Int, frameW: Int, frameH: Int, labelH: Int = LABEL_H, maxSide: Int = MAX_SIDE, gap: Int = GAP, fixedCols: Int? = null): SheetLayout {
        require(count >= 1 && frameW >= 1 && frameH >= 1)
        val cols = fixedCols ?: (1..count).maxByOrNull { cellWidth(count, it, frameW, frameH, labelH, maxSide, gap) * 1000 - it }!!
        val w = max(1, cellWidth(count, cols, frameW, frameH, labelH, maxSide, gap))
        val h = max(1, (w.toLong() * frameH / frameW).toInt())
        val rows = ceil(count / cols.toFloat()).toInt()
        val cells = (0 until count).map { i ->
            val r = i / cols
            val c = i % cols
            val x = gap + c * (w + gap)
            val y = gap + r * (h + labelH + gap)
            Cell(Rect(x, y, w, h), Rect(x, y + h, w, labelH))
        }
        return SheetLayout(cols * w + (cols + 1) * gap, rows * (h + labelH) + (rows + 1) * gap, cells, cols)
    }

    /** The whole plan: sheet 1 (frames) and, when the script has pose changes, sheet 2 (the strips, one row each). */
    fun plan(
        events: List<ScriptEvent>, layers: List<OverlayLayer>, changes: List<Pair<Float, Float>>,
        totalSec: Float, frameW: Int, frameH: Int, count: Int = DEFAULT_FRAMES
    ): Plan {
        val slots = frameSlots(events, layers, totalSec, count)
        val sheets = ArrayList<SheetSpec>()
        sheets += SheetSpec("review_sheet_1.png", grid(max(1, slots.size), frameW, frameH), slots)
        val strips = strips(changes, totalSec)
        if (strips.isNotEmpty()) {
            val flat = strips.flatten()
            sheets += SheetSpec("review_sheet_2.png", grid(flat.size, frameW, frameH, fixedCols = STRIP_FRAMES), flat)
        }
        return Plan(sheets, frameW, frameH, totalSec)
    }

    // ------------------------------------------------------------------------------------------------ the prompt

    private fun clock(t: Float): String {
        val m = (t / 60f).toInt()
        return "%d:%04.1f".format(m, t - m * 60f)
    }

    /** review_prompt.txt: what the pictures are, what to check, and the patch format that the Patch button of WP4.6 accepts. */
    fun reviewPrompt(plan: Plan): String {
        val sb = StringBuilder()
        sb.append("REVIEW REQUEST\n")
        sb.append("The pictures are renders of the stick-figure video made from your JSON script (${clock(plan.totalSec)} long). ")
        sb.append("review_sheet_1.png: frames in time order, left to right, top to bottom. ")
        if (plan.sheets.size > 1) sb.append("review_sheet_2.png: motion strips, one per row, 6 frames at 10 fps around the biggest pose changes. ")
        sb.append("Each frame shows its time in seconds and a label: eN is the event with index N in \"events\", t= is an even sample (layer ids active then in brackets).\n\n")
        for ((si, sheet) in plan.sheets.withIndex()) {
            sb.append("SHEET ${si + 1} FRAMES\n")
            sheet.slots.forEachIndexed { i, s -> sb.append("${i + 1}. ${clock(s.timeSec)}  ${s.label}\n") }
            sb.append('\n')
        }
        sb.append("Critique this against the rules in the script prompt and against what each beat should READ as. Check: ")
        sb.append("a hook that is stacked in the first seconds; a pose, act or camera change on the beats the narration emphasizes (not evenly spaced); ")
        sb.append("text or shapes covering the head and torso corridor or the caption area; more than the figure, one caption and two overlays at one moment; ")
        sb.append("the figure left off-center, shrunk or faded after a stretch ended; a backdrop that never changes; motion strips that show a pose change landing on the wrong word or snapping; ")
        sb.append("anything cropped differently in 9:16 and 16:9.\n\n")
        sb.append("Return ONLY a JSON patch, an array of ops, no commentary. Each op: {\"op\":\"add\"|\"replace\"|\"remove\",\"path\":\"...\",\"value\":...} (remove has no value; you may add a short \"why\" string, it is ignored).\n")
        sb.append("Paths: /events/N/field, /overlayLayers/N/field, /blinkEvents/N, /markers/name, /cameraReact/N/field. N counts from 0 in the script as sent. ")
        sb.append("\"add\" to /events/- or /overlayLayers/- appends an item (an object); \"add\" to /events/N inserts before N; \"replace\" and \"add\" on a field set it (replace of a field that is not there sets it); \"remove\" deletes an item or a field that exists. ")
        sb.append("Ops apply in order and an index refers to the list as the earlier ops left it, so list changes from the highest index to the lowest. ")
        sb.append("A time may be a number or an \"@marker\" string. Use only values from the closed vocabularies of the script prompt. At most 20 ops: the most valuable fixes only. ")
        sb.append("Example: [{\"op\":\"replace\",\"path\":\"/events/4/pose\",\"value\":\"explain\"},{\"op\":\"add\",\"path\":\"/events/4/act\",\"value\":\"nod\"},{\"op\":\"remove\",\"path\":\"/overlayLayers/2\"}]\n")
        return sb.toString()
    }
}
