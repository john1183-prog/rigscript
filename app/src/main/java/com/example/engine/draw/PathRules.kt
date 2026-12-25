package com.example.engine.draw

import com.example.data.OverlayLayer
import com.example.engine.Finding
import com.example.engine.Severity

/** What the validator says about `path` layers (L4.6). Pure: every way a drawing can quietly show nothing or less than written. */
object PathRules {
    private const val LISTED = 8
    /** The point counts are judged on a square of this side: flattening scales with size, this is a mid value. */
    private const val NOMINAL_PX = 1080

    fun findings(layers: List<OverlayLayer>): List<Finding> {
        val paths = layers.filter { it.type == "path" }
        val out = ArrayList<Finding>()
        fun warn(message: String, hint: String) { out += Finding("path", Severity.WARNING, message, hint) }
        fun label(l: OverlayLayer) = l.id.ifBlank { "@${l.startSec}s" }
        fun names(bad: List<OverlayLayer>) =
            bad.take(LISTED).joinToString { label(it) } + if (bad.size > LISTED) " and ${bad.size - LISTED} more" else ""

        val stray = layers.filter { it.type != "path" && (it.d != null || it.repeat != null || it.reveal != null) }
        if (stray.isNotEmpty()) warn("d, repeat and reveal are only used by path layers, ignored on: ${names(stray)}",
            "Set type to \"path\" or remove those fields.")
        if (paths.isEmpty()) return out

        val empty = paths.filter { it.d.isNullOrBlank() }
        if (empty.isNotEmpty()) warn("Path layer(s) without d, nothing is drawn: ${names(empty)}",
            "Give d with M L C Q Z and canvas fractions, for example \"M0.2 0.5 L0.8 0.5\".")
        var listed = 0
        for (l in paths) {
            val d = l.d?.takeIf { it.isNotBlank() } ?: continue
            if (listed >= LISTED) break
            val parsed = PathGeometry.parse(d)
            val error = parsed.error
            if (error != null) {
                listed++
                warn("Path layer '${label(l)}' d: $error; only what comes before is drawn",
                    "Use only M L C Q Z (capitals, absolute canvas fractions).")
            } else if (parsed.subs.isEmpty()) {
                listed++
                warn("Path layer '${label(l)}' d has no line or curve, nothing is drawn", "Follow M with L, Q or C points.")
            }
        }
        val copies = paths.filter { val c = it.repeat?.count ?: 1; c < 1 || c > PathGeometry.MAX_COPIES }
        if (copies.isNotEmpty()) warn("Path repeat count is kept within 1..${PathGeometry.MAX_COPIES}, on: ${names(copies)}",
            "Lower repeat.count.")
        val heavy = paths.filter { l ->
            val d = l.d ?: return@filter false
            // a cheap bound first: only long or much repeated drawings are flattened to be counted
            if (d.length.toLong() * (l.repeat?.count ?: 1).coerceIn(1, PathGeometry.MAX_COPIES) < 20_000L) return@filter false
            val flat = PathGeometry.flatCached(d, l.repeat, NOMINAL_PX, NOMINAL_PX)
            val perCopy = flat.lines.groupBy { it.copy }.values.maxOfOrNull { g -> g.sumOf { it.xy.size / 2 } } ?: 0
            flat.lines.sumOf { it.xy.size / 2 } >= PathGeometry.MAX_FLAT_POINTS || (l.fill != null && perCopy > PathGeometry.MAX_FILL_EDGES)
        }
        if (heavy.isNotEmpty()) warn("Path layer(s) too detailed to draw whole (copies are dropped past ${PathGeometry.MAX_FLAT_POINTS} points, " +
            "a copy over ${PathGeometry.MAX_FILL_EDGES} points is not filled): ${names(heavy)}", "Use fewer points or copies.")
        val reveal = paths.filter { l ->
            val r = l.reveal ?: return@filter false
            r.isEmpty() || r.size > 2 || r.any { !it.isFinite() || it < 0f } || (r.size == 2 && r[1] < r[0])
        }
        if (reveal.isNotEmpty()) warn("Path reveal should be [from, to] seconds after startSec, on: ${names(reveal)}",
            "For example \"reveal\": [0, 1.5].")
        val unseen = paths.filter { l ->
            val noStroke = l.fill != null && l.stroke == null
            val strokeGone = l.stroke != null && ((l.stroke ushr 24) and 0xFF) == 0L
            val fillGone = l.fill != null && ((l.fill ushr 24) and 0xFF) == 0L
            (noStroke && fillGone) || (!noStroke && l.strokeWidth <= 0f && l.fill == null) || (strokeGone && (l.fill == null || fillGone))
        }
        if (unseen.isNotEmpty()) warn("Path layer(s) with nothing visible (transparent colours or strokeWidth 0): ${names(unseen)}",
            "Colours are ARGB with the alpha first: 4294967295 is opaque white.")
        return out
    }
}
