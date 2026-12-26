package com.example.engine.draw

import com.example.data.PathRepeat
import com.example.engine.OverlayResolver
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The geometry of a `path` layer (L4.6), the one source both renderers draw from: Canvas fills [PathMesh.strokeContours] and
 * [PathMesh.fillContours] with the non-zero winding rule; GLES draws the same regions as triangles (stroke contours are convex
 * fans, the fill is [PathMesh.fillTriangles]) with a half pixel alpha ramp along the edges. Pure: no Android types.
 * Python twin: `tools/acting_proto/path_proto.py`.
 */
object PathGeometry {
    private const val TOLERANCE_PX = 0.25
    const val MAX_POINTS = 20_000
    const val MAX_COPIES = 500
    /** Flattened points over all copies; further copies are dropped. */
    const val MAX_FLAT_POINTS = 200_000
    /** A copy with more outline points than this is not filled (the winding split is quadratic in them). */
    const val MAX_FILL_EDGES = 8_000
    private const val MAX_STEPS = 128
    private const val CACHE_SIZE = 64

    /** A written subpath: [xy] is the start point followed by each segment's points; [sizes] is 1 (L), 2 (Q) or 3 (C) per segment. */
    class Sub(val xy: FloatArray, val sizes: IntArray, val closed: Boolean)
    class Parsed(val subs: List<Sub>, val error: String?)

    /** A flattened polyline in local pixels. */
    class Line(val xy: FloatArray, val closed: Boolean, val copy: Int) {
        /** The stroke of this whole line, kept while the drawing reveals itself so that only the last line is rebuilt. */
        @Volatile internal var pen: Pen? = null
    }

    internal class Pen(val radius: Float, val contours: List<FloatArray>, val ramp: FloatArray)

    /** The flattened path: [lines] relative to its bounding-box centre, which sits [offsetX], [offsetY] pixels from the canvas centre. */
    class Flat(val lines: List<Line>, val offsetX: Float, val offsetY: Float, val halfW: Float, val halfH: Float, val length: Float)

    /**
     * Contours are x,y arrays, all wound the same way inside the stroke. Ramps are edges `ax, ay, bx, by, nx, ny` with the unit
     * normal pointing out of the region; [fillTriangles] is x,y per vertex.
     */
    class PathMesh(
        val strokeContours: List<FloatArray>, val strokeRamp: FloatArray,
        val fillContours: List<FloatArray>, val fillTriangles: FloatArray, val fillRamp: FloatArray
    ) {
        /** A renderer's own cache of what it built from this mesh. */
        @Volatile var rendererCache: Any? = null
    }

    private val token = Regex("[A-Za-z]|[-+]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?|[^\\s,]")

    /** `M L C Q Z` with absolute canvas fractions. Reading stops at the first thing it cannot read and keeps what came before. */
    fun parse(d: String): Parsed {
        val subs = ArrayList<Sub>()
        var xy = ArrayList<Float>()
        var sizes = ArrayList<Int>()
        var open = false
        var command = ' '
        var count = 0
        var error: String? = null
        fun finish(closed: Boolean) {
            if (open && sizes.isNotEmpty()) subs += Sub(xy.toFloatArray(), sizes.toIntArray(), closed)
            open = false
            xy = ArrayList()
            sizes = ArrayList()
        }
        val tokens = token.findAll(d).map { it.value }.iterator()
        var pending: String? = null
        fun next(): String? = pending?.also { pending = null } ?: if (tokens.hasNext()) tokens.next() else null
        while (error == null) {
            var t = next() ?: break
            if (t.length == 1 && t[0].isLetter()) {
                if (t == "Z") { finish(true); command = 'Z'; continue }
                if (t[0] !in "MLQC") { error = "unknown command '$t' (only M L C Q Z, capitals)"; break }
                command = t[0]
                t = next() ?: break
            }
            if (command == ' ' || command == 'Z') { error = "expected a command"; break }
            val need = when (command) { 'C' -> 3; 'Q' -> 2; else -> 1 }
            val values = FloatArray(need * 2)
            pending = t
            for (i in values.indices) {
                val v = next()?.toFloatOrNull()
                if (v == null || !(abs(v) <= 10f)) { error = "a number is missing or out of range"; break }
                values[i] = v
            }
            if (error != null) break
            count += need
            if (count > MAX_POINTS) { error = "more than $MAX_POINTS points"; break }
            if (command == 'M') {
                finish(false)
                open = true
                xy.add(values[0]); xy.add(values[1])
                command = 'L'
            } else {
                if (!open) { error = "a path must start with M"; break }
                for (v in values) xy.add(v)
                sizes.add(need)
            }
        }
        finish(false)
        return Parsed(subs, error)
    }

    /** Wang's bound: how many line pieces keep a Bezier of [order] within the tolerance. */
    private fun steps(c: DoubleArray, order: Int): Int {
        if (order < 2) return 1
        var m = 0.0
        for (i in 0 until order - 1) {
            m = max(m, hypot(c[2 * i] - 2 * c[2 * i + 2] + c[2 * i + 4], c[2 * i + 1] - 2 * c[2 * i + 3] + c[2 * i + 5]))
        }
        return ceil(sqrt(order * (order - 1) / 8.0 * m / TOLERANCE_PX)).toInt().coerceIn(1, MAX_STEPS)
    }

    private class FloatList(initial: Int = 64) {
        var data = FloatArray(initial)
        var size = 0
        fun add(v: Float) {
            if (size == data.size) data = data.copyOf(size * 2)
            data[size++] = v
        }
        fun point(x: Double, y: Double) { add(x.toFloat()); add(y.toFloat()) }
        fun addAll(v: FloatArray) {
            if (size + v.size > data.size) data = data.copyOf(maxOf(size + v.size, data.size * 2))
            v.copyInto(data, size)
            size += v.size
        }
        fun toArray(): FloatArray = data.copyOf(size)
    }

    /**
     * Flattens [d] for a [w] by [h] canvas with its copies: copy i is moved by `i * (dx, dy)` and turned `i * rotate` degrees about
     * the canvas centre; `jitter` (a fraction of the smaller side) shakes every written point, seeded so a frame always repeats.
     */
    fun flatten(d: String, repeat: PathRepeat?, w: Int, h: Int): Flat {
        val parsed = parse(d)
        val copies = (repeat?.count ?: 1).coerceIn(1, MAX_COPIES)
        val jitter = (repeat?.jitter ?: 0f).let { if (it > 0f) min(it, 1f) else 0f } * min(w, h)
        val seed = repeat?.seed ?: 0
        val raw = ArrayList<Line>()
        var points = 0
        var copy = 0
        while (copy < copies && points < MAX_FLAT_POINTS) {
            val angle = Math.toRadians(((repeat?.rotate ?: 0f) * copy).toDouble())
            val ca = cos(angle)
            val sa = sin(angle)
            val dx = (repeat?.dx ?: 0f) * copy * w.toDouble()
            val dy = (repeat?.dy ?: 0f) * copy * h.toDouble()
            var written = 0
            for (sub in parsed.subs) {
                val moved = DoubleArray(sub.xy.size)
                for (i in 0 until sub.xy.size / 2) {
                    var x = sub.xy[2 * i] * w.toDouble()
                    var y = sub.xy[2 * i + 1] * h.toDouble()
                    if (jitter > 0f) {
                        val salt = (written + i) * 2
                        x += (OverlayResolver.hash01(seed * 31 + copy, salt) - 0.5f) * 2.0 * jitter
                        y += (OverlayResolver.hash01(seed * 31 + copy, salt + 1) - 0.5f) * 2.0 * jitter
                    }
                    val rx = x - w / 2.0
                    val ry = y - h / 2.0
                    moved[2 * i] = w / 2.0 + rx * ca - ry * sa + dx
                    moved[2 * i + 1] = h / 2.0 + rx * sa + ry * ca + dy
                }
                written += sub.xy.size / 2
                val out = FloatList()
                out.point(moved[0], moved[1])
                var lastX = moved[0]
                var lastY = moved[1]
                fun emit(x: Double, y: Double) {
                    if (hypot(x - out.data[out.size - 2], y - out.data[out.size - 1]) > 1e-3) out.point(x, y)
                }
                var at = 1
                for (order in sub.sizes) {
                    val c = DoubleArray((order + 1) * 2)
                    c[0] = lastX; c[1] = lastY
                    moved.copyInto(c, 2, at * 2, (at + order) * 2)
                    val n = steps(c, order)
                    val q = DoubleArray(c.size)
                    for (k in 1..n) {
                        val t = k.toDouble() / n
                        c.copyInto(q)
                        for (level in order downTo 1) for (i in 0 until level * 2) q[i] += (q[i + 2] - q[i]) * t
                        emit(q[0], q[1])
                    }
                    lastX = c[order * 2]; lastY = c[order * 2 + 1]
                    at += order
                }
                if (sub.closed) emit(moved[0], moved[1])
                if (out.size >= 4) {
                    raw += Line(out.toArray(), sub.closed, copy)
                    points += out.size / 2
                }
            }
            copy++
        }
        var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
        for (line in raw) for (i in 0 until line.xy.size / 2) {
            x0 = min(x0, line.xy[2 * i]); x1 = max(x1, line.xy[2 * i])
            y0 = min(y0, line.xy[2 * i + 1]); y1 = max(y1, line.xy[2 * i + 1])
        }
        if (raw.isEmpty()) return Flat(emptyList(), 0f, 0f, 0f, 0f, 0f)
        val cx = (x0 + x1) / 2f
        val cy = (y0 + y1) / 2f
        var length = 0f
        for (line in raw) {
            for (i in 0 until line.xy.size / 2) { line.xy[2 * i] -= cx; line.xy[2 * i + 1] -= cy }
            length += lengthOf(line.xy)
        }
        return Flat(raw, cx - w / 2f, cy - h / 2f, (x1 - x0) / 2f, (y1 - y0) / 2f, length)
    }

    private fun lengthOf(xy: FloatArray): Float {
        var l = 0f
        for (i in 1 until xy.size / 2) l += hypot(xy[2 * i] - xy[2 * i - 2], xy[2 * i + 1] - xy[2 * i - 1])
        return l
    }

    /** The first [fraction] of the total length, line after line (the draw-on reveal). A cut line is no longer closed. */
    fun cut(flat: Flat, fraction: Float): List<Line> {
        if (fraction >= 1f) return flat.lines
        var left = flat.length * max(0f, fraction)
        val out = ArrayList<Line>()
        for (line in flat.lines) {
            if (left <= 0f) break
            val whole = lengthOf(line.xy)
            if (whole <= left) {
                out += line
                left -= whole
                continue
            }
            val got = FloatList()
            got.add(line.xy[0]); got.add(line.xy[1])
            for (i in 1 until line.xy.size / 2) {
                val ax = line.xy[2 * i - 2]; val ay = line.xy[2 * i - 1]
                val bx = line.xy[2 * i]; val by = line.xy[2 * i + 1]
                val d = hypot(bx - ax, by - ay)
                if (d <= left) {
                    got.add(bx); got.add(by)
                    left -= d
                } else {
                    val t = left / d
                    got.add(ax + (bx - ax) * t); got.add(ay + (by - ay) * t)
                    left = 0f
                    break
                }
            }
            left = 0f
            out += Line(got.toArray(), false, line.copy)
        }
        return out
    }

    /** Twice the signed area. */
    private fun area2(p: FloatArray): Float {
        var a = 0f
        val n = p.size / 2
        for (i in 0 until n) {
            val j = (i + 1) % n
            a += p[2 * i] * p[2 * j + 1] - p[2 * j] * p[2 * i + 1]
        }
        return a
    }

    private fun wound(p: FloatArray): FloatArray {
        if (area2(p) >= 0f) return p
        val n = p.size / 2
        return FloatArray(p.size) { p[2 * (n - 1 - it / 2) + it % 2] }
    }

    /**
     * Convex contours whose union is the stroke of [lines] with half width [radius], round caps and joins, and its outer edges
     * appended to [ramp].
     */
    private fun stroke(lines: List<Line>, radius: Float, keep: Boolean, contours: ArrayList<FloatArray>, ramp: FloatList) {
        for (line in lines) {
            val known = line.pen?.takeIf { it.radius == radius }
            val pen = known ?: strokeLine(line, radius).also { if (keep) line.pen = it }
            contours.addAll(pen.contours)
            ramp.addAll(pen.ramp)
        }
    }

    private fun strokeLine(line: Line, radius: Float): Pen {
        val contours = ArrayList<FloatArray>()
        val ramp = FloatList()
        val step = max(0.2, 2 * acos(max(-1.0, 1 - TOLERANCE_PX / max(radius.toDouble(), TOLERANCE_PX))))
        fun edge(ax: Float, ay: Float, bx: Float, by: Float, nx: Float, ny: Float) {
            ramp.add(ax); ramp.add(ay); ramp.add(bx); ramp.add(by); ramp.add(nx); ramp.add(ny)
        }
        fun fan(cx: Float, cy: Float, from: Double, sweep: Double) {
            val n = max(1, ceil(abs(sweep) / step).toInt())
            val poly = FloatArray((n + 2) * 2)
            poly[0] = cx; poly[1] = cy
            for (k in 0..n) {
                val a = from + sweep * k / n
                poly[2 * k + 2] = cx + (radius * cos(a)).toFloat()
                poly[2 * k + 3] = cy + (radius * sin(a)).toFloat()
            }
            for (k in 0 until n) {
                val a = from + sweep * (k + 0.5) / n
                edge(poly[2 * k + 2], poly[2 * k + 3], poly[2 * k + 4], poly[2 * k + 5], cos(a).toFloat(), sin(a).toFloat())
            }
            contours += wound(poly)
        }
        val p = line.xy
        val count = p.size / 2 - 1
        val dirs = DoubleArray(max(0, count))
        for (i in 0 until count) {
            val ax = p[2 * i]; val ay = p[2 * i + 1]; val bx = p[2 * i + 2]; val by = p[2 * i + 3]
            val l = hypot(bx - ax, by - ay).let { if (it > 0f) it else 1f }
            val nx = -(by - ay) / l
            val ny = (bx - ax) / l
            dirs[i] = atan2((by - ay).toDouble(), (bx - ax).toDouble())
            val ox = nx * radius
            val oy = ny * radius
            edge(ax + ox, ay + oy, bx + ox, by + oy, nx, ny)
            edge(bx - ox, by - oy, ax - ox, ay - oy, -nx, -ny)
            contours += wound(floatArrayOf(ax + ox, ay + oy, bx + ox, by + oy, bx - ox, by - oy, ax - ox, ay - oy))
        }
        if (count == 0) {
            fan(p[0], p[1], 0.0, 2 * PI)
            return Pen(radius, contours, ramp.toArray())
        }
        fun join(i: Int, d0: Double, d1: Double) {
            val turn = (d1 - d0 + PI).mod(2 * PI) - PI
            if (abs(turn) < 1e-3) return
            fan(p[2 * i], p[2 * i + 1], d0 + if (turn > 0) -PI / 2 else PI / 2, turn)
        }
        for (i in 1 until count) join(i, dirs[i - 1], dirs[i])
        if (line.closed) {
            join(0, dirs[count - 1], dirs[0])
        } else {
            fan(p[0], p[1], dirs[0] + PI / 2, PI)
            fan(p[2 * count], p[2 * count + 1], dirs[count - 1] - PI / 2, PI)
        }
        return Pen(radius, contours, ramp.toArray())
    }

    /** Trapezoids, as triangles, of the non-zero winding region of the closed [contours]; adds nothing past [MAX_FILL_EDGES]. */
    private fun fill(contours: List<FloatArray>, out: FloatList) {
        class Seg(val y0: Double, val y1: Double, val x0: Double, val slope: Double, val dir: Int) {
            fun x(y: Double) = x0 + slope * (y - y0)
        }
        val segs = ArrayList<Seg>()
        for (c in contours) {
            val n = c.size / 2
            for (i in 0 until n) {
                val j = (i + 1) % n
                val ay = c[2 * i + 1].toDouble()
                val by = c[2 * j + 1].toDouble()
                if (abs(ay - by) < 1e-6) continue
                val lo = if (by > ay) i else j
                val hi = if (by > ay) j else i
                val x0 = c[2 * lo].toDouble(); val y0 = c[2 * lo + 1].toDouble()
                val x1 = c[2 * hi].toDouble(); val y1 = c[2 * hi + 1].toDouble()
                segs += Seg(y0, y1, x0, (x1 - x0) / (y1 - y0), if (by > ay) 1 else -1)
            }
        }
        if (segs.size > MAX_FILL_EDGES) return
        segs.sortBy { it.y0 }
        val events = ArrayList<Double>(segs.size * 2)
        for (s in segs) { events += s.y0; events += s.y1 }
        for (a in segs.indices) {
            val s = segs[a]
            var b = a + 1
            while (b < segs.size && segs[b].y0 < s.y1) {
                val t = segs[b++]
                val lo = t.y0
                val hi = min(s.y1, t.y1)
                val d0 = s.x(lo) - t.x(lo)
                val d1 = s.x(hi) - t.x(hi)
                if (d0 * d1 < 0) events += lo + (hi - lo) * d0 / (d0 - d1)
            }
        }
        events.sort()
        var active = ArrayList<Seg>()
        var next = 0
        for (e in 1 until events.size) {
            val ya = events[e - 1]
            val yb = events[e]
            if (yb - ya < 1e-6) continue
            val ym = (ya + yb) / 2
            while (next < segs.size && segs[next].y0 <= ym) active += segs[next++]
            active = active.filterTo(ArrayList(active.size)) { it.y1 > ym }
            active.sortBy { it.x(ym) }
            var wind = 0
            var left: Seg? = null
            for (s in active) {
                val before = wind
                wind += s.dir
                if (before == 0 && wind != 0) {
                    left = s
                } else if (before != 0 && wind == 0) {
                    val l = left ?: continue
                    fun v(x: Double, y: Double) { out.add(x.toFloat()); out.add(y.toFloat()) }
                    v(l.x(ya), ya); v(s.x(ya), ya); v(s.x(yb), yb)
                    v(l.x(ya), ya); v(s.x(yb), yb); v(l.x(yb), yb)
                }
            }
        }
    }

    /** The drawable geometry of [flat] at reveal [fraction]; [strokeRadius] null = no stroke, [filled] false = no fill. */
    fun mesh(flat: Flat, strokeRadius: Float?, filled: Boolean, fraction: Float): PathMesh {
        val contours = ArrayList<FloatArray>()
        val ramp = FloatList()
        if (strokeRadius != null) stroke(cut(flat, fraction), strokeRadius, fraction < 1f, contours, ramp)
        val fillContours = ArrayList<FloatArray>()
        val fillTris = FloatList()
        val fillRamp = FloatList()
        if (filled) {
            // copy by copy: the copies turn the same way, so their union is the same and each split stays small
            for ((_, lines) in flat.lines.groupBy { it.copy }) {
                val group = lines.map { it.xy }
                if (group.sumOf { it.size / 2 } > MAX_FILL_EDGES) continue
                fill(group, fillTris)
                fillContours.addAll(group)
                for (c in group) {
                    val n = c.size / 2
                    for (i in 0 until n) {
                        val j = (i + 1) % n
                        val dx = c[2 * j] - c[2 * i]; val dy = c[2 * j + 1] - c[2 * i + 1]
                        val l = hypot(dx, dy)
                        if (l < 1e-3f) continue
                        // which side is inside is not known for a self-crossing outline: ramp both, the inner one hides in the fill
                        for (side in intArrayOf(1, -1)) {
                            fillRamp.add(c[2 * i]); fillRamp.add(c[2 * i + 1]); fillRamp.add(c[2 * j]); fillRamp.add(c[2 * j + 1])
                            fillRamp.add(side * dy / l); fillRamp.add(-side * dx / l)
                        }
                    }
                }
            }
        }
        return PathMesh(contours, ramp.toArray(), fillContours, fillTris.toArray(), fillRamp.toArray())
    }

    private data class Key(val d: String, val repeat: PathRepeat?, val w: Int, val h: Int)
    private data class MeshKey(val path: Key, val radius: Float?, val filled: Boolean)

    private class Lru<K, V> : LinkedHashMap<K, V>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>): Boolean = size > CACHE_SIZE
    }

    private val flats = Lru<Key, Flat>()
    private val meshes = Lru<MeshKey, PathMesh>()

    /** [flatten], cached: a path's shape does not change while it plays. Safe from the preview and export threads. */
    fun flatCached(d: String, repeat: PathRepeat?, w: Int, h: Int): Flat = synchronized(flats) {
        flats.getOrPut(Key(d, repeat, w, h)) { flatten(d, repeat, w, h) }
    }

    /** [mesh], cached once the reveal is complete; a partly drawn path is built for its frame only. */
    fun meshCached(d: String, repeat: PathRepeat?, w: Int, h: Int, strokeRadius: Float?, filled: Boolean, fraction: Float): PathMesh {
        val flat = flatCached(d, repeat, w, h)
        if (fraction < 1f) return mesh(flat, strokeRadius, filled, fraction)
        return synchronized(meshes) {
            meshes.getOrPut(MeshKey(Key(d, repeat, w, h), strokeRadius, filled)) { mesh(flat, strokeRadius, filled, 1f) }
        }
    }

    /** Douglas-Peucker over x,y pairs: the points of a finger stroke that matter, within [epsilon]. */
    fun simplify(xy: FloatArray, epsilon: Float): FloatArray {
        val n = xy.size / 2
        if (n < 3) return xy.copyOf()
        val keep = BooleanArray(n)
        keep[0] = true
        keep[n - 1] = true
        val stack = ArrayList<Pair<Int, Int>>()
        stack += 0 to n - 1
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeAt(stack.size - 1)
            val ax = xy[2 * a]; val ay = xy[2 * a + 1]
            val dx = xy[2 * b] - ax; val dy = xy[2 * b + 1] - ay
            val l2 = dx * dx + dy * dy
            var best = -1f
            var index = -1
            for (i in a + 1 until b) {
                val px = xy[2 * i] - ax; val py = xy[2 * i + 1] - ay
                val t = if (l2 == 0f) 0f else ((px * dx + py * dy) / l2).coerceIn(0f, 1f)
                val d = hypot(px - t * dx, py - t * dy)
                if (d > best) { best = d; index = i }
            }
            if (best > epsilon) {
                keep[index] = true
                stack += a to index
                stack += index to b
            }
        }
        val out = FloatList()
        for (i in 0 until n) if (keep[i]) { out.add(xy[2 * i]); out.add(xy[2 * i + 1]) }
        return out.toArray()
    }

    /** Finger strokes (x,y pairs as canvas fractions) as a `d` string, four decimals. */
    fun toD(strokes: List<FloatArray>): String {
        val out = StringBuilder()
        fun num(v: Float) = (Math.round(v.coerceIn(-10f, 10f) * 10_000) / 10_000.0).toString().removeSuffix(".0")
        for (s in strokes) {
            val n = s.size / 2
            if (n == 0) continue
            if (out.isNotEmpty()) out.append(' ')
            out.append('M').append(num(s[0])).append(' ').append(num(s[1]))
            // a single tap is a dot: a line of no length, drawn as a round cap
            for (i in 1 until max(n, 2)) {
                val k = min(i, n - 1)
                out.append(" L").append(num(s[2 * k])).append(' ').append(num(s[2 * k + 1]))
            }
        }
        return out.toString()
    }
}
