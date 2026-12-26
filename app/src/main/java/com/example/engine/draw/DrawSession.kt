package com.example.engine.draw

import com.example.data.OverlayLayer

/** One finger stroke: [points] are x,y pairs in the pixels of the drawing surface. */
class DrawStroke(val points: FloatArray, val color: Long, val width: Float, val filled: Boolean)

/**
 * Turns finger strokes into `path` layers (L4.6), the same data a script writes, so a drawing can be edited as JSON afterwards.
 * Pure. Neighbouring strokes of one style share a layer; the order stays, later strokes lie on top.
 */
object DrawSession {
    private const val SIMPLIFY_PX = 1.5f
    /** Share of the smaller side a self-drawing line covers in a second. */
    private const val DRAW_SPEED = 1.5f
    private const val MAX_REVEAL_SEC = 4f

    fun layers(
        strokes: List<DrawStroke>, surfaceW: Float, surfaceH: Float, existing: List<OverlayLayer>,
        startSec: Float, endSec: Float, behindFigure: Boolean, pinned: Boolean, drawsItself: Boolean
    ): List<OverlayLayer> {
        if (surfaceW <= 0f || surfaceH <= 0f) return emptyList()
        val start = Math.round(startSec.coerceAtLeast(0f) * 100f) / 100f
        val end = Math.round(maxOf(endSec, start + 0.5f) * 100f) / 100f
        val groups = ArrayList<ArrayList<DrawStroke>>()
        for (s in strokes) {
            if (s.points.size < 2) continue
            val last = groups.lastOrNull()?.first()
            if (last != null && last.color == s.color && last.width == s.width && last.filled == s.filled) groups.last() += s
            else groups += arrayListOf(s)
        }
        val used = existing.mapTo(HashSet()) { it.id }
        var n = 1
        fun nextId(): String {
            while ("drawing$n" in used) n++
            return "drawing$n".also { used += it }
        }

        // how long each layer takes to draw itself, by length, all of them squeezed into the time there is
        val seconds = groups.map { group ->
            var length = 0f
            for (s in group) for (i in 1 until s.points.size / 2) {
                length += kotlin.math.hypot(s.points[2 * i] - s.points[2 * i - 2], s.points[2 * i + 1] - s.points[2 * i - 1])
            }
            maxOf(0.2f, length / (DRAW_SPEED * minOf(surfaceW, surfaceH)))
        }
        val total = seconds.sum()
        val room = minOf(MAX_REVEAL_SEC, end - start)
        val squeeze = if (total > room) room / total else 1f
        var from = 0f
        return groups.mapIndexed { i, group ->
            val d = PathGeometry.toD(group.map { s ->
                val kept = PathGeometry.simplify(s.points, SIMPLIFY_PX)
                FloatArray(kept.size) { if (it % 2 == 0) kept[it] / surfaceW else kept[it] / surfaceH }
            })
            val style = group.first()
            val to = from + seconds[i] * squeeze
            val reveal = if (drawsItself) listOf(Math.round(from * 100f) / 100f, Math.round(to * 100f) / 100f) else null
            from = to
            OverlayLayer(
                id = nextId(), type = "path", startSec = start, endSec = end, d = d,
                stroke = if (style.filled) null else style.color,
                fill = if (style.filled) style.color else null,
                strokeWidth = style.width, color = style.color, reveal = reveal,
                inFrontOfFigure = !behindFigure, screenSpace = pinned,
                enterStyle = if (drawsItself) "none" else "fade"
            )
        }
    }
}
