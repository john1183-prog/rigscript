package com.example.engine.draw

import com.example.data.OverlayLayer
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Edits to a drawn `path` layer (P2): erase strokes or parts of them, and drag their points (grabbing the middle of a
 * segment adds a point). Pure. Everything happens in the pixels of a surface with the canvas's aspect, through the same
 * placement the renderers use ([PathDrawing]), and is written back as `d` (M L Q C Z in canvas fractions), so the result
 * is still an ordinary path layer. Filled shapes are erased whole; a repeated (`repeat`) drawing is erased whole and its
 * points are not edited.
 */
object PathEdit {

    /** One subpath in path coordinates: the start point followed by each segment's 1, 2 or 3 points. */
    private class Sub(val xy: FloatArray, val sizes: IntArray, val closed: Boolean)

    /** A draggable point. [anchor] points are on the line; the others are curve controls. */
    class Handle(val sub: Int, val point: Int, val x: Float, val y: Float, val anchor: Boolean)

    /** A point picked up by [grab]; [layer] may differ from the one given (a point was added). */
    class Grab(val layer: OverlayLayer, val sub: Int, val point: Int)

    /** Where a layer's `d` lands on a [w] by [h] surface at rest: position, scale and turn; no animation, camera or parent. */
    class Placement(layer: OverlayLayer, private val w: Float, private val h: Float) {
        private val flat = PathGeometry.flatten(layer.d.orEmpty(), layer.repeat, w.roundToInt(), h.roundToInt())
        private val cx = flat.offsetX + w.roundToInt() / 2f
        private val cy = flat.offsetY + h.roundToInt() / 2f
        private val originX = w * layer.x + flat.offsetX
        private val originY = h * layer.y + flat.offsetY
        val scale = layer.scale.let { if (it.isFinite() && it > 0.001f) it else 1f }
        private val c = cos(Math.toRadians(layer.rotationDeg.toDouble())).toFloat()
        private val s = sin(Math.toRadians(layer.rotationDeg.toDouble())).toFloat()

        fun surface(dx: Float, dy: Float): FloatArray {
            val lx = (dx * w - cx) * scale
            val ly = (dy * h - cy) * scale
            return floatArrayOf(originX + lx * c - ly * s, originY + lx * s + ly * c)
        }

        fun path(x: Float, y: Float): FloatArray {
            val vx = (x - originX) / scale
            val vy = (y - originY) / scale
            return floatArrayOf((vx * c + vy * s + cx) / w, (-vx * s + vy * c + cy) / h)
        }
    }

    /** Half the drawn line width in surface pixels; 0 for a drawing with no line. */
    fun inkRadius(layer: OverlayLayer, w: Float, h: Float): Float {
        if (layer.stroke == null && layer.fill != null) return 0f
        return max(0f, layer.strokeWidth) * min(w, h) / 2f * max(0.001f, layer.scale)
    }

    /**
     * [trail] is the eraser's path (x,y pairs in surface pixels) and [radius] its size. Lines are cut where they pass under
     * it; filled shapes and repeated drawings go whole. Returns the same layer when nothing was touched and null when
     * nothing is left.
     */
    fun erase(layer: OverlayLayer, trail: FloatArray, radius: Float, w: Float, h: Float): OverlayLayer? {
        val d = layer.d ?: return layer
        val subs = parse(d)
        if (subs.isEmpty() || trail.size < 2) return layer
        val place = Placement(layer, w, h)
        val filled = layer.fill != null
        val reach = radius + inkRadius(layer, w, h)
        if ((layer.repeat?.count ?: 1) > 1) {
            val hit = outlines(layer, w, h).any { touches(it, trail, reach) || (filled && inside(it, trail)) }
            return if (hit) null else layer
        }
        val out = ArrayList<Sub>()
        var changed = false
        for (sub in subs) {
            val poly = polyline(sub, place)
            if (filled) {
                if (touches(poly, trail, reach) || inside(poly, trail)) changed = true else out += sub
                continue
            }
            val pieces = cut(poly, sub.closed, trail, reach)
            if (pieces == null) { out += sub; continue }
            changed = true
            for (piece in pieces) {
                val xy = FloatArray(piece.size)
                for (i in 0 until piece.size / 2) {
                    val p = place.path(piece[2 * i], piece[2 * i + 1])
                    xy[2 * i] = p[0]; xy[2 * i + 1] = p[1]
                }
                out += Sub(xy, IntArray(xy.size / 2 - 1) { 1 }, false)
            }
        }
        if (!changed) return layer
        if (out.isEmpty()) return null
        return inPlace(layer, layer.copy(d = write(out)), w, h)
    }

    /** The drawing as polylines on the surface (every copy of a repeated one), for showing it while it is edited. */
    fun outlines(layer: OverlayLayer, w: Float, h: Float): List<FloatArray> {
        val d = layer.d ?: return emptyList()
        val place = Placement(layer, w, h)
        val flat = PathGeometry.flatten(d, layer.repeat, w.roundToInt(), h.roundToInt())
        return flat.lines.map { line ->
            FloatArray(line.xy.size).also { out ->
                for (i in 0 until line.xy.size / 2) {
                    val p = place.surface((line.xy[2 * i] + flat.offsetX + w.roundToInt() / 2f) / w,
                        (line.xy[2 * i + 1] + flat.offsetY + h.roundToInt() / 2f) / h)
                    out[2 * i] = p[0]; out[2 * i + 1] = p[1]
                }
            }
        }
    }

    /** Every point of the drawing on the surface. A repeated drawing has none. */
    fun handles(layer: OverlayLayer, w: Float, h: Float): List<Handle> {
        val d = layer.d ?: return emptyList()
        if ((layer.repeat?.count ?: 1) > 1) return emptyList()
        val place = Placement(layer, w, h)
        val out = ArrayList<Handle>()
        parse(d).forEachIndexed { s, sub ->
            val anchors = anchors(sub)
            for (i in 0 until sub.xy.size / 2) {
                val p = place.surface(sub.xy[2 * i], sub.xy[2 * i + 1])
                out += Handle(s, i, p[0], p[1], i in anchors)
            }
        }
        return out
    }

    /**
     * The point at surface ([x], [y]): an existing point within [reach], else the nearest spot on a line within [reach], made
     * into a point there. Null when the drawing is not under the finger.
     */
    fun grab(layer: OverlayLayer, x: Float, y: Float, reach: Float, w: Float, h: Float): Grab? {
        val near = handles(layer, w, h).minByOrNull { hypot(it.x - x, it.y - y) } ?: return null
        if (hypot(near.x - x, near.y - y) <= reach) return Grab(layer, near.sub, near.point)
        val subs = parse(layer.d.orEmpty())
        val place = Placement(layer, w, h)
        var best = reach + inkRadius(layer, w, h)
        var at: Triple<Int, Int, Float>? = null            // sub, segment, parameter
        subs.forEachIndexed { s, sub ->
            var first = 0
            sub.sizes.forEachIndexed { k, order ->
                val control = FloatArray((order + 1) * 2)
                for (i in 0..order) {
                    val p = place.surface(sub.xy[2 * (first + i)], sub.xy[2 * (first + i) + 1])
                    control[2 * i] = p[0]; control[2 * i + 1] = p[1]
                }
                var px = control[0]
                var py = control[1]
                val steps = if (order == 1) 1 else 32
                for (j in 1..steps) {
                    val q = bezier(control, j.toFloat() / steps)
                    val u = project(x, y, px, py, q[0], q[1])
                    val gap = hypot(px + (q[0] - px) * u - x, py + (q[1] - py) * u - y)
                    if (gap < best) {
                        best = gap
                        at = Triple(s, k, (j - 1 + u) / steps)
                    }
                    px = q[0]; py = q[1]
                }
                first += order
            }
        }
        val (s, k, t) = at ?: return null
        val sub = subs[s]
        val first = sub.sizes.take(k).sum()
        val order = sub.sizes[k]
        // split the segment at t (de Casteljau keeps the shape)
        val left = ArrayList<Float>()
        val right = ArrayList<Float>()
        val row = FloatArray((order + 1) * 2) { sub.xy[2 * first + it] }
        for (level in order downTo 0) {
            left.add(row[0]); left.add(row[1])
            right.add(0, row[2 * level + 1]); right.add(0, row[2 * level])
            for (i in 0 until level * 2) row[i] += (row[i + 2] - row[i]) * t
        }
        val xy = ArrayList<Float>()
        for (i in 0 until 2 * first) xy.add(sub.xy[i])
        xy.addAll(left)
        xy.addAll(right.drop(2))
        for (i in 2 * (first + order + 1) until sub.xy.size) xy.add(sub.xy[i])
        val sizes = sub.sizes.toMutableList().apply { add(k, order) }.toIntArray()
        val split = subs.toMutableList().apply { set(s, Sub(xy.toFloatArray(), sizes, sub.closed)) }
        return Grab(inPlace(layer, layer.copy(d = write(split)), w, h), s, first + order)
    }

    /**
     * Moves point [point] of subpath [sub] to surface ([x], [y]). With [bend] above 0, the stroke's other points within that
     * length follow, less the farther they are, so a line bends smoothly (long straight segments are split first).
     */
    fun drag(layer: OverlayLayer, sub: Int, point: Int, x: Float, y: Float, bend: Float, w: Float, h: Float): OverlayLayer {
        val subs = parse(layer.d.orEmpty())
        val source = subs.getOrNull(sub) ?: return layer
        if (point !in 0 until source.xy.size / 2) return layer
        val place = Placement(layer, w, h)
        val (line, grabbed) = if (bend > 0f) densify(source, point, bend, place) else source to point
        val count = line.xy.size / 2
        val spot = Array(count) { place.surface(line.xy[2 * it], line.xy[2 * it + 1]) }
        val along = FloatArray(count)
        for (i in 1 until count) along[i] = along[i - 1] + hypot(spot[i][0] - spot[i - 1][0], spot[i][1] - spot[i - 1][1])
        val anchors = anchors(line)
        val weight = FloatArray(count)
        if (bend > 0f) for (i in 0 until count) {
            var gap = Math.abs(along[i] - along[grabbed])
            if (line.closed) gap = min(gap, along[count - 1] - gap)
            val f = 1f - (gap / bend) * (gap / bend)
            weight[i] = if (gap < bend) f * f else 0f
        }
        weight[grabbed] = 1f
        // an anchor carries its curve controls with it
        if (grabbed in anchors) for (n in intArrayOf(grabbed - 1, grabbed + 1)) if (n in 0 until count && n !in anchors) weight[n] = 1f
        val target = place.path(x, y)
        val dx = target[0] - line.xy[2 * grabbed]
        val dy = target[1] - line.xy[2 * grabbed + 1]
        val moved = line.xy.copyOf()
        for (i in 0 until count) {
            moved[2 * i] += dx * weight[i]
            moved[2 * i + 1] += dy * weight[i]
        }
        // a closed line ends where it starts: keep the two copies together
        if (line.closed && count > 1 && hypot(spot[0][0] - spot[count - 1][0], spot[0][1] - spot[count - 1][1]) < 0.5f &&
            (grabbed == 0 || grabbed == count - 1)) {
            val other = if (grabbed == 0) count - 1 else 0
            moved[2 * other] = moved[2 * grabbed]
            moved[2 * other + 1] = moved[2 * grabbed + 1]
        }
        val out = subs.toMutableList().apply { set(sub, Sub(moved, line.sizes, line.closed)) }
        return inPlace(layer, layer.copy(d = write(out)), w, h)
    }

    /** An edit can move the box centre that scale and turn act about: the layer is moved so the untouched ink stays put. */
    private fun inPlace(before: OverlayLayer, after: OverlayLayer, w: Float, h: Float): OverlayLayer {
        val a = Placement(before, w, h).surface(0f, 0f)
        val b = Placement(after, w, h).surface(0f, 0f)
        if (Math.abs(a[0] - b[0]) < 0.05f && Math.abs(a[1] - b[1]) < 0.05f) return after
        return after.copy(x = after.x + (a[0] - b[0]) / w, y = after.y + (a[1] - b[1]) / h)
    }

    // ── geometry ──────────────────────────────────────────────────────────────────────────────

    private fun parse(d: String): List<Sub> = PathGeometry.parse(d).subs.map { Sub(it.xy, it.sizes, it.closed) }

    private fun write(subs: List<Sub>): String {
        val out = StringBuilder()
        fun num(v: Float) = (Math.round(v.coerceIn(-10f, 10f) * 10_000) / 10_000.0).toString().removeSuffix(".0")
        for (sub in subs) {
            if (sub.xy.size < 2 || sub.sizes.isEmpty()) continue
            if (out.isNotEmpty()) out.append(' ')
            out.append('M').append(num(sub.xy[0])).append(' ').append(num(sub.xy[1]))
            var at = 1
            for (order in sub.sizes) {
                out.append(' ').append(when (order) { 3 -> 'C'; 2 -> 'Q'; else -> 'L' })
                for (i in at until at + order) {
                    if (i > at) out.append(' ')
                    out.append(num(sub.xy[2 * i])).append(' ').append(num(sub.xy[2 * i + 1]))
                }
                at += order
            }
            if (sub.closed) out.append(" Z")
        }
        return out.toString()
    }

    private fun anchors(sub: Sub): Set<Int> {
        val out = hashSetOf(0)
        var at = 0
        for (order in sub.sizes) {
            at += order
            out += at
        }
        return out
    }

    private fun bezier(control: FloatArray, t: Float): FloatArray {
        val row = control.copyOf()
        for (level in control.size / 2 - 1 downTo 1) for (i in 0 until level * 2) row[i] += (row[i + 2] - row[i]) * t
        return floatArrayOf(row[0], row[1])
    }

    /** The subpath as drawn, in surface pixels; a closed one comes back to its start. */
    private fun polyline(sub: Sub, place: Placement): FloatArray {
        val out = ArrayList<Float>()
        val start = place.surface(sub.xy[0], sub.xy[1])
        out.add(start[0]); out.add(start[1])
        var first = 0
        for (order in sub.sizes) {
            val control = FloatArray((order + 1) * 2)
            for (i in 0..order) {
                val p = place.surface(sub.xy[2 * (first + i)], sub.xy[2 * (first + i) + 1])
                control[2 * i] = p[0]; control[2 * i + 1] = p[1]
            }
            var reach = 0f
            for (i in 1..order) reach += hypot(control[2 * i] - control[2 * i - 2], control[2 * i + 1] - control[2 * i - 1])
            val steps = if (order == 1) 1 else sqrt(reach).roundToInt().coerceIn(8, 64)
            for (j in 1..steps) {
                val q = if (j == steps) floatArrayOf(control[2 * order], control[2 * order + 1]) else bezier(control, j.toFloat() / steps)
                out.add(q[0]); out.add(q[1])
            }
            first += order
        }
        if (sub.closed && (out[out.size - 2] != start[0] || out[out.size - 1] != start[1])) { out.add(start[0]); out.add(start[1]) }
        return out.toFloatArray()
    }

    private fun project(x: Float, y: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax
        val dy = by - ay
        val l2 = dx * dx + dy * dy
        return if (l2 <= 0f) 0f else (((x - ax) * dx + (y - ay) * dy) / l2).coerceIn(0f, 1f)
    }

    /** The parts of segment a->b (as parameters) within [r] of the eraser capsule c->d, or null. */
    private fun capsule(ax: Float, ay: Float, bx: Float, by: Float, cx: Float, cy: Float, dx: Float, dy: Float, r: Float): Pair<Float, Float>? {
        val vx = bx - ax
        val vy = by - ay
        var lo = Float.MAX_VALUE
        var hi = -Float.MAX_VALUE
        fun take(a: Float, b: Float) {
            if (a <= b) { lo = min(lo, a); hi = max(hi, b) }
        }
        val length2 = vx * vx + vy * vy
        if (length2 <= 1e-12f) {
            val u = project(ax, ay, cx, cy, dx, dy)
            return if (hypot(cx + (dx - cx) * u - ax, cy + (dy - cy) * u - ay) <= r) 0f to 1f else null
        }
        for ((px, py) in arrayOf(cx to cy, dx to dy)) {          // the round ends
            val ex = ax - px
            val ey = ay - py
            val b = 2 * (vx * ex + vy * ey)
            val c = ex * ex + ey * ey - r * r
            val disc = b * b - 4 * length2 * c
            if (disc >= 0f) take((-b - sqrt(disc)) / (2 * length2), (-b + sqrt(disc)) / (2 * length2))
        }
        val len = hypot(dx - cx, dy - cy)
        if (len > 1e-6f) {                                      // the straight middle
            val ux = (dx - cx) / len
            val uy = (dy - cy) / len
            var from = -Float.MAX_VALUE
            var to = Float.MAX_VALUE
            fun band(start: Float, rate: Float, min: Float, max: Float) {
                if (Math.abs(rate) < 1e-9f) {
                    if (start < min || start > max) { from = 1f; to = -1f }
                } else {
                    val t0 = (min - start) / rate
                    val t1 = (max - start) / rate
                    from = max(from, min(t0, t1))
                    to = min(to, max(t0, t1))
                }
            }
            band((ax - cx) * ux + (ay - cy) * uy, vx * ux + vy * uy, 0f, len)
            band(-(ax - cx) * uy + (ay - cy) * ux, -vx * uy + vy * ux, -r, r)
            take(from, to)
        }
        lo = max(lo, 0f)
        hi = min(hi, 1f)
        return if (lo < hi) lo to hi else null
    }

    private fun removed(ax: Float, ay: Float, bx: Float, by: Float, trail: FloatArray, r: Float): List<Pair<Float, Float>> {
        val found = ArrayList<Pair<Float, Float>>()
        val last = trail.size / 2 - 1
        for (i in 0..max(0, last - 1)) {
            val j = min(i + 1, last)
            capsule(ax, ay, bx, by, trail[2 * i], trail[2 * i + 1], trail[2 * j], trail[2 * j + 1], r)?.let { found += it }
        }
        if (found.size < 2) return found
        found.sortBy { it.first }
        val merged = arrayListOf(found[0])
        for (i in 1 until found.size) {
            val top = merged.last()
            if (found[i].first <= top.second) merged[merged.size - 1] = top.first to max(top.second, found[i].second)
            else merged += found[i]
        }
        return merged
    }

    private fun touches(poly: FloatArray, trail: FloatArray, r: Float): Boolean {
        for (i in 0 until poly.size / 2 - 1) {
            if (removed(poly[2 * i], poly[2 * i + 1], poly[2 * i + 2], poly[2 * i + 3], trail, r).isNotEmpty()) return true
        }
        return false
    }

    /** Is any point of the eraser inside the shape (even-odd)? */
    private fun inside(poly: FloatArray, trail: FloatArray): Boolean {
        val n = poly.size / 2
        for (k in 0 until trail.size / 2) {
            val x = trail[2 * k]
            val y = trail[2 * k + 1]
            var odd = false
            var j = n - 1
            for (i in 0 until n) {
                val yi = poly[2 * i + 1]
                val yj = poly[2 * j + 1]
                if ((yi > y) != (yj > y) && x < (poly[2 * j] - poly[2 * i]) * (y - yi) / (yj - yi) + poly[2 * i]) odd = !odd
                j = i
            }
            if (odd) return true
        }
        return false
    }

    /** What is left of [poly] outside the eraser, or null when nothing was touched. */
    private fun cut(poly: FloatArray, closed: Boolean, trail: FloatArray, r: Float): List<FloatArray>? {
        val pieces = ArrayList<ArrayList<Float>>()
        var piece: ArrayList<Float>? = null
        var touched = false
        var startsAtStart = false
        var endsAtEnd = false
        val segments = poly.size / 2 - 1
        for (i in 0 until segments) {
            val ax = poly[2 * i]; val ay = poly[2 * i + 1]; val bx = poly[2 * i + 2]; val by = poly[2 * i + 3]
            val gone = removed(ax, ay, bx, by, trail, r)
            if (gone.isNotEmpty()) touched = true
            var from = 0f
            val kept = ArrayList<Pair<Float, Float>>()
            for ((a, b) in gone) {
                if (a > from) kept += from to a
                from = max(from, b)
            }
            if (from < 1f) kept += from to 1f
            if (kept.isEmpty()) piece = null
            for ((a, b) in kept) {
                if (piece == null || a > 0f) {
                    piece = ArrayList<Float>().also { pieces.add(it) }
                    piece.add(if (a == 0f) ax else ax + (bx - ax) * a)
                    piece.add(if (a == 0f) ay else ay + (by - ay) * a)
                    if (i == 0 && a == 0f) startsAtStart = true
                }
                piece.add(if (b == 1f) bx else ax + (bx - ax) * b)
                piece.add(if (b == 1f) by else ay + (by - ay) * b)
                if (i == segments - 1 && b == 1f) endsAtEnd = true
                if (b < 1f) piece = null
            }
        }
        if (!touched) return null
        if (closed && pieces.size > 1 && startsAtStart && endsAtEnd) {      // a cut loop stays one line through its start
            val first = pieces.removeAt(0)
            pieces.last().addAll(first.drop(2))
        }
        return pieces.map { it.toFloatArray() }.filter { p ->
            var length = 0f
            for (i in 1 until p.size / 2) length += hypot(p[2 * i] - p[2 * i - 2], p[2 * i + 1] - p[2 * i - 1])
            length >= 0.75f
        }
    }

    /** Splits the straight segments near [point] into short ones, so a bend is smooth. Returns the point's new index. */
    private fun densify(sub: Sub, point: Int, bend: Float, place: Placement): Pair<Sub, Int> {
        val spot = Array(sub.xy.size / 2) { place.surface(sub.xy[2 * it], sub.xy[2 * it + 1]) }
        val gx = spot[point][0]
        val gy = spot[point][1]
        val xy = arrayListOf(sub.xy[0], sub.xy[1])
        val sizes = ArrayList<Int>()
        var at = 0
        var moved = 0
        for (order in sub.sizes) {
            val end = at + order
            var parts = 1
            if (order == 1) {
                val a = spot[at]
                val b = spot[end]
                val u = project(gx, gy, a[0], a[1], b[0], b[1])
                if (hypot(a[0] + (b[0] - a[0]) * u - gx, a[1] + (b[1] - a[1]) * u - gy) < bend) {
                    parts = (hypot(b[0] - a[0], b[1] - a[1]) / (bend / 6f)).toInt().coerceIn(1, 64)
                }
            }
            if (parts > 1) {
                for (j in 1..parts) {
                    val t = j.toFloat() / parts
                    xy.add(sub.xy[2 * at] + (sub.xy[2 * end] - sub.xy[2 * at]) * t)
                    xy.add(sub.xy[2 * at + 1] + (sub.xy[2 * end + 1] - sub.xy[2 * at + 1]) * t)
                    sizes.add(1)
                }
            } else {
                for (i in at + 1..end) { xy.add(sub.xy[2 * i]); xy.add(sub.xy[2 * i + 1]) }
                sizes.add(order)
            }
            if (point > at && point <= end) moved = xy.size / 2 - 1 - (end - point)
            at = end
        }
        return Sub(xy.toFloatArray(), sizes.toIntArray(), sub.closed) to moved
    }
}
