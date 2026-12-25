package com.example.engine.draw

import com.example.engine.PathLook
import com.example.engine.ResolvedOverlay

/** One resolved `path` layer placed on a canvas (L4.6): everything both renderers need, so they cannot disagree. Pure. */
class PathDrawing private constructor(
    val mesh: PathGeometry.PathMesh,
    /** Where the mesh's local origin lands, in pixels; rotation and scale of the layer act about it. */
    val originX: Float, val originY: Float,
    /** ARGB with the layer's opacity (and, for the fill, the reveal) applied; 0 = not drawn. */
    val strokeArgb: Int, val fillArgb: Int,
    /** RGB the gradient runs to, on the fill if there is one, else on the stroke; null = flat. */
    val gradientRgb: Int?,
    /** Top and bottom of the gradient, local pixels. */
    val gradientTop: Float, val gradientBottom: Float
) {
    /** World-pixel triangles (x,y per vertex) with a colour per vertex: the solid [core] and the anti-aliasing [ramp]. */
    class Triangles(
        val core: FloatArray, val coreColors: IntArray, val ramp: FloatArray, val rampColors: IntArray,
        /** The alpha of the solid colour, 1 to 255; below 255 the overlapping pieces must be drawn as one union. */
        val alpha: Int
    )

    /** The fill ([fill] true) or the stroke as triangles for a renderer without paths (GLES), or null when not drawn. */
    fun triangles(fill: Boolean, rotationDeg: Float, scale: Float): Triangles? {
        val argb = if (fill) fillArgb else strokeArgb
        if (argb == 0) return null
        val rad = Math.toRadians(rotationDeg.toDouble())
        val cos = kotlin.math.cos(rad).toFloat()
        val sin = kotlin.math.sin(rad).toFloat()
        val graded = gradientRgb != null && (fill || fillArgb == 0) && gradientBottom > gradientTop
        val alpha = argb ushr 24
        fun color(localY: Float): Int {
            val to = gradientRgb
            if (!graded || to == null) return argb
            val t = ((localY - gradientTop) / (gradientBottom - gradientTop)).coerceIn(0f, 1f)
            var out = alpha shl 24
            for (shift in intArrayOf(16, 8, 0)) {
                val a = (argb ushr shift) and 0xFF
                val b = (to ushr shift) and 0xFF
                out = out or ((a + (b - a) * t + 0.5f).toInt() shl shift)
            }
            return out
        }

        var vertices = 0
        if (fill) vertices = mesh.fillTriangles.size / 2
        else for (c in mesh.strokeContours) vertices += (c.size / 2 - 2) * 3
        val core = FloatArray(vertices * 2)
        val coreColors = IntArray(vertices)
        var at = 0
        fun put(lx: Float, ly: Float) {
            core[2 * at] = originX + (lx * cos - ly * sin) * scale
            core[2 * at + 1] = originY + (lx * sin + ly * cos) * scale
            coreColors[at++] = color(ly)
        }
        if (fill) {
            val t = mesh.fillTriangles
            for (i in 0 until t.size / 2) put(t[2 * i], t[2 * i + 1])
        } else {
            // the contours are convex: a fan from the first corner
            for (c in mesh.strokeContours) for (i in 1 until c.size / 2 - 1) {
                put(c[0], c[1]); put(c[2 * i], c[2 * i + 1]); put(c[2 * i + 2], c[2 * i + 3])
            }
        }

        // half a pixel outward from each edge, from half the alpha to nothing: what Canvas covers outside an edge
        val edges = if (fill) mesh.fillRamp else mesh.strokeRamp
        val count = edges.size / 6
        val ramp = FloatArray(count * 12)
        val rampColors = IntArray(count * 6)
        var r = 0
        for (e in 0 until count) {
            val o = e * 6
            val ax = originX + (edges[o] * cos - edges[o + 1] * sin) * scale
            val ay = originY + (edges[o] * sin + edges[o + 1] * cos) * scale
            val bx = originX + (edges[o + 2] * cos - edges[o + 3] * sin) * scale
            val by = originY + (edges[o + 2] * sin + edges[o + 3] * cos) * scale
            val nx = (edges[o + 4] * cos - edges[o + 5] * sin) * RAMP_PX
            val ny = (edges[o + 4] * sin + edges[o + 5] * cos) * RAMP_PX
            val ca = color(edges[o + 1])
            val cb = color(edges[o + 3])
            fun v(x: Float, y: Float, c: Int) {
                ramp[2 * r] = x
                ramp[2 * r + 1] = y
                rampColors[r++] = c
            }
            fun half(c: Int) = (c and 0xFFFFFF) or (((c ushr 24) / 2) shl 24)
            fun none(c: Int) = c and 0xFFFFFF
            v(ax, ay, half(ca)); v(bx, by, half(cb)); v(bx + nx, by + ny, none(cb))
            v(ax, ay, half(ca)); v(bx + nx, by + ny, none(cb)); v(ax + nx, ay + ny, none(ca))
        }
        return Triangles(core, coreColors, ramp, rampColors, alpha)
    }

    companion object {
        private const val RAMP_PX = 0.5f

        /** A stroke is never thinner than this on screen (pixels of half width): below it GLES triangles vanish. */
        private const val MIN_HALF_PX = 0.4f

        fun of(layer: ResolvedOverlay, canvasW: Int, canvasH: Int): PathDrawing? {
            val look: PathLook = layer.path ?: return null
            if (layer.opacity <= 0.001f || layer.scale <= 0f || canvasW <= 0 || canvasH <= 0) return null
            val shown = look.reveal
            if (shown <= 0f) return null
            val minDim = minOf(canvasW, canvasH).toFloat()
            val width = look.strokeWidth.let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
            val half = if (look.stroke != null && width > 0f) maxOf(width * minDim / 2f, MIN_HALF_PX / layer.scale) else null
            val filled = look.fill != null
            if (half == null && !filled) return null
            val flat = PathGeometry.flatCached(look.d, look.repeat, canvasW, canvasH)
            if (flat.lines.isEmpty()) return null
            val mesh = PathGeometry.meshCached(look.d, look.repeat, canvasW, canvasH, half, filled, shown)
            fun argb(color: Long?, opacity: Float): Int {
                if (color == null) return 0
                val c = color.toInt()
                val a = (((c ushr 24) and 0xFF) * opacity.coerceIn(0f, 1f) + 0.5f).toInt()
                return if (a <= 0) 0 else (a shl 24) or (c and 0xFFFFFF)
            }
            val pad = half ?: 0f
            return PathDrawing(
                mesh,
                canvasW * layer.x + flat.offsetX, canvasH * layer.y + flat.offsetY,
                if (half != null) argb(look.stroke, layer.opacity) else 0,
                argb(look.fill, layer.opacity * shown),
                layer.gradientColor?.let { it.toInt() and 0xFFFFFF },
                -flat.halfH - if (filled) 0f else pad, flat.halfH + if (filled) 0f else pad
            )
        }
    }
}
