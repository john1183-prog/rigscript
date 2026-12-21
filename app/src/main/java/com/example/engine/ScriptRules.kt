package com.example.engine

import com.example.data.AnimScript
import com.example.data.OverlayLayer
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * The WP3.5 validator rules, pure and deterministic (no clock, no random numbers, no Android types). Every number is approximate
 * on purpose: the validator has no access to the project's appearance settings, the canvas shape or the font, so boxes are
 * estimated on a 9:16 canvas and every message says so. They are SUGGESTIONS to the AI, never a gate: nothing here changes what
 * the engine does (A4, I4).
 *
 * Order (stable): reads density, text box overlap, text outside the safe area, static framing, crowded screen. Inside a rule:
 * by time, then layer order.
 */
internal object ScriptRules {
    /** A new text (caption or text layer) is a "read". Three or more reads starting inside this window are too many. */
    const val READ_WINDOW_SEC = 0.4f
    /** Two text boxes visible together may overlap by at most this fraction of the smaller box. */
    const val TEXT_OVERLAP_FRACTION = 0.20f
    const val SAFE_MIN = 0.10f
    const val SAFE_MAX = 0.90f
    /** The figure sitting dead centre with no framing change for longer than this is worth a note. */
    const val STATIC_FRAMING_SEC = 45f
    /** More than this many overlay layers visible at once crowds the screen. */
    const val MAX_SIMULTANEOUS_OVERLAYS = 8

    private const val REF_W = 9f
    private const val REF_H = 16f

    fun findings(script: AnimScript): List<Finding> {
        val out = ArrayList<Finding>()
        readDensity(script)?.let { out += it }
        out += textBoxOverlap(script)
        textOutsideSafe(script)?.let { out += it }
        staticFraming(script)?.let { out += it }
        tooManyOverlays(script)?.let { out += it }
        return out
    }

    /**
     * WP3.7: INFO notes when a layer reacts to audio the project does not have. [hasNarration] and [hasMusic] are null when the
     * caller does not know (no note then). Only usable entries count (an unknown value is already a warning).
     */
    fun audioReactNotes(script: AnimScript, hasNarration: Boolean?, hasMusic: Boolean?): List<Finding> {
        val sources = AudioReactions.sourcesUsed(script)
        if (sources.isEmpty()) return emptyList()
        val out = ArrayList<Finding>()
        if (AudioReactSource.NARRATION in sources && hasNarration == false) out += Finding(
            "react-no-audio", Severity.INFO,
            "audioReact reads the narration, but this project has no narration audio imported, so those layers will not react.",
            "Remove the audioReact entries, or ask the user to import narration audio first.")
        if (AudioReactSource.MUSIC in sources && hasMusic == false) out += Finding(
            "react-no-music", Severity.INFO,
            "audioReact reads the music (source \"music\"), but this project has no background music, so those layers will not react.",
            "Use source \"narration\" instead, or ask the user to add background music first.")
        return out
    }

    /**
     * WP4.1 helper, wired in WP5.1: an INFO note when spoken lines of the project transcript have nothing in the script at that
     * moment (no event and no overlay layer starting in the line, with [Transcript.COVER_LEAD_SEC] of lead). Empty when there is
     * no transcript, no parsable line, or the script has nothing at all yet (every line would be flagged while the script is
     * still being written). At most three lines are named, the count is complete.
     */
    fun transcriptCoverage(script: AnimScript, transcriptRaw: String): List<Finding> {
        if (transcriptRaw.isBlank()) return emptyList()
        if (script.events.isEmpty() && script.overlayLayers.isEmpty()) return emptyList()
        val cues = Transcript.parse(transcriptRaw).cues
        if (cues.isEmpty()) return emptyList()
        val times = script.events.map { it.timeSec } + script.overlayLayers.map { it.startSec }
        val missing = Transcript.uncovered(cues, times)
        if (missing.isEmpty()) return emptyList()
        val named = missing.take(3).joinToString("; ") { c ->
            Transcript.time(c.startSec) + " \"" + (if (c.text.length > 40) c.text.take(40) + "..." else c.text) + "\""
        }
        return listOf(Finding(
            "transcript-coverage", Severity.INFO,
            "${missing.size} of ${cues.size} transcript lines have no event or overlay near them, so the picture does nothing while they are spoken (first: $named).",
            "Add a pose, expression, gesture, caption or overlay at those times, or leave them still on purpose."))
    }

    private fun label(l: OverlayLayer) = l.id.ifBlank { "@${l.startSec}s" }
    private fun fmt(v: Float) = "%.2f".format(v)

    private fun slotY(l: OverlayLayer): Float = when (l.slot) {
        "upper" -> 0.22f
        "center" -> 0.50f
        "lower" -> 0.78f
        else -> l.y
    }

    private fun textLayers(script: AnimScript): List<OverlayLayer> =
        script.overlayLayers.filter { it.type == "text" && !it.text.isNullOrBlank() && it.endSec > it.startSec }

    // ── reads density ─────────────────────────────────────────────────────────────────────────────────────────────────

    private fun readDensity(script: AnimScript): Finding? {
        val reads = ArrayList<Float>()
        for (e in script.events) if (!e.caption.isNullOrBlank()) reads += e.timeSec
        for (l in textLayers(script)) reads += l.startSec
        reads.sort()
        for (i in 0 until reads.size - 2) {
            if (reads[i + 2] - reads[i] <= READ_WINDOW_SEC) {
                return Finding(
                    "read-density", Severity.WARNING,
                    "3 or more texts start within 0.4 s (first at ${fmt(reads[i])}s), viewers cannot read them all at once.",
                    "Space new texts at least 0.4 s apart, or combine them into one text."
                )
            }
        }
        return null
    }

    // ── text boxes ────────────────────────────────────────────────────────────────────────────────────────────────────

    /** Estimated box of a text layer as fractions of the canvas: left, top, right, bottom (9:16 canvas, 0.55 em per character, 1.2 line height). */
    private fun textBox(l: OverlayLayer): FloatArray? {
        val text = l.text?.takeIf { it.isNotBlank() } ?: return null
        val size = (if (l.fontSize.isFinite() && l.fontSize > 0f) l.fontSize else 0.05f) * (if (l.scale.isFinite() && l.scale > 0f) l.scale else 1f)
        val charW = size * (REF_H / REF_W) * 0.55f
        val maxW = TextLayoutMath.availableWidthPx(l.align, l.x, 1000).toFloat() / 1000f
        if (maxW <= 0f) return null
        var lines = 0
        var widest = 0f
        for (para in text.split('\n')) {
            val w = para.length * charW
            lines += max(1, ceil(w / maxW).toInt())
            widest = max(widest, min(w, maxW))
        }
        val h = lines * size * 1.2f
        val yc = slotY(l)
        val x0 = when (l.align) { "left" -> l.x; "right" -> l.x - widest; else -> l.x - widest / 2f }
        return floatArrayOf(x0, yc - h / 2f, x0 + widest, yc + h / 2f)
    }

    /** The older overlay-collision rule's condition (same slot, or both unset and near the same x/y): those pairs are already reported there. */
    private fun alreadyCollides(a: OverlayLayer, b: OverlayLayer): Boolean {
        val sameSlot = a.slot != null && a.slot == b.slot
        val nearSame = a.slot == null && b.slot == null && abs(a.x - b.x) < 0.08f && abs(a.y - b.y) < 0.08f
        return sameSlot || nearSame
    }

    private fun textBoxOverlap(script: AnimScript): List<Finding> {
        val layers = textLayers(script).filter { it.physics == "none" }
        if (layers.size < 2) return emptyList()
        val boxes = Array(layers.size) { textBox(layers[it]) }
        // the part of the smaller box that two text boxes cover, or null when they do not touch or a box cannot be estimated
        fun covered(i: Int, j: Int): Float? {
            val ba = boxes[i] ?: return null
            val bb = boxes[j] ?: return null
            val ix = min(ba[2], bb[2]) - max(ba[0], bb[0])
            val iy = min(ba[3], bb[3]) - max(ba[1], bb[1])
            if (ix <= 0f || iy <= 0f) return null
            val smaller = min((ba[2] - ba[0]) * (ba[3] - ba[1]), (bb[2] - bb[0]) * (bb[3] - bb[1]))
            if (smaller <= 0f) return null
            return ix * iy / smaller
        }
        // pairs whose windows overlap come from a sweep over the start times (V3, L2.0), in the order the nested loops gave
        val found = TimePairs.find(
            FloatArray(layers.size) { layers[it].startSec }, FloatArray(layers.size) { layers[it].endSec }, TimePairs.MAX_LISTED
        ) { i, j -> !alreadyCollides(layers[i], layers[j]) && (covered(i, j) ?: 0f) > TEXT_OVERLAP_FRACTION }
        val hint = "Move one of the two texts to another slot or position, or change their start and end times so they are not visible together."
        val out = ArrayList<Finding>()
        for (n in 0 until found.size) {
            val i = found.first[n]; val j = found.second[n]
            val frac = covered(i, j) ?: continue
            out += Finding(
                "text-box-overlap", Severity.WARNING,
                "Text layers '${label(layers[i])}' and '${label(layers[j])}' overlap by about ${(frac * 100f).toInt().coerceAtMost(100)}% of the smaller box while both are visible (approximate check).",
                hint
            )
        }
        if (found.total > found.size) {
            out += Finding(
                "text-box-overlap", Severity.WARNING,
                "${found.total - found.size} more text layer pairs overlap while both are visible (approximate check) — only the first ${found.size} are listed above.",
                hint
            )
        }
        return out
    }

    private fun textOutsideSafe(script: AnimScript): Finding? {
        val bad = textLayers(script).filter {
            val y = slotY(it)
            it.x < SAFE_MIN || it.x > SAFE_MAX || y < SAFE_MIN || y > SAFE_MAX
        }
        if (bad.isEmpty()) return null
        val shown = bad.take(6).joinToString { "${label(it)} (x=${fmt(it.x)}, y=${fmt(slotY(it))})" } + if (bad.size > 6) ", ..." else ""
        return Finding(
            "text-outside-safe", Severity.INFO,
            "Text layer(s) anchored outside the 10 to 90% safe area, the screen edge or platform UI may cover them: $shown",
            "Keep the x and y of text between 0.10 and 0.90, or use a slot (upper, center, lower)."
        )
    }

    // ── framing ───────────────────────────────────────────────────────────────────────────────────────────────────────

    /** The longest stretch, over the whole script, in which the figure sits at the dead centre (or the default) and no event changes the framing. */
    private fun staticFraming(script: AnimScript): Finding? {
        val events = script.events.sortedBy { it.timeSec }
        if (events.isEmpty()) return null
        val end = max(events.last().timeSec, script.overlayLayers.maxOfOrNull { it.endSec } ?: 0f)
        var fx = 0.5f; var fy = 0.5f; var fs = 1f; var zoom = 1f; var px = 0f; var py = 0f
        fun centred() = abs(fx - 0.5f) <= 0.03f && abs(fy - 0.5f) <= 0.03f && abs(fs - 1f) <= 0.1f &&
            abs(zoom - 1f) <= 0.05f && abs(px) <= 0.02f && abs(py) <= 0.02f
        var start = 0f
        var best = 0f; var bestFrom = 0f; var bestTo = 0f
        fun close(to: Float) {
            if (centred() && to - start > best) { best = to - start; bestFrom = start; bestTo = to }
        }
        for (e in events) {
            if (e.figureX == null && e.figureY == null && e.figureScale == null && e.cameraZoom == null && e.cameraPanX == null && e.cameraPanY == null) continue
            close(e.timeSec)
            e.figureX?.let { fx = it }; e.figureY?.let { fy = it }; e.figureScale?.let { fs = it }
            e.cameraZoom?.let { zoom = it }; e.cameraPanX?.let { px = it }; e.cameraPanY?.let { py = it }
            start = e.timeSec
        }
        close(end)
        if (best <= STATIC_FRAMING_SEC) return null
        return Finding(
            "static-framing", Severity.INFO,
            "The figure sits dead centre with no framing change from ${fmt(bestFrom)}s to ${fmt(bestTo)}s (${best.toInt()} s).",
            "Add a figureX, figureY or figureScale change, or a camera move, now and then so the framing changes."
        )
    }

    // ── crowded screen ────────────────────────────────────────────────────────────────────────────────────────────────

    private fun tooManyOverlays(script: AnimScript): Finding? {
        val layers = script.overlayLayers.filter { it.endSec > it.startSec }
        if (layers.size <= MAX_SIMULTANEOUS_OVERLAYS) return null
        // The most layers visible at one moment is reached at some layer's start. Sweep the starts (V3, L2.0: it used to count the
        // visible layers again for every start, which is quadratic) and keep the ends of the layers still open in a queue.
        val byStart = layers.sortedBy { it.startSec }
        val open = java.util.PriorityQueue<Float>()
        var worst = 0
        var at = 0f
        var i = 0
        while (i < byStart.size) {
            val t = byStart[i].startSec
            while (i < byStart.size && byStart[i].startSec == t) { open.add(byStart[i].endSec); i++ }
            while (open.isNotEmpty() && open.peek() <= t) open.poll()
            if (open.size > worst) { worst = open.size; at = t }
        }
        if (worst <= MAX_SIMULTANEOUS_OVERLAYS) return null
        return Finding(
            "too-many-overlays", Severity.WARNING,
            "$worst overlay layers are visible at once at ${fmt(at)}s (more than $MAX_SIMULTANEOUS_OVERLAYS), the screen gets crowded.",
            "Show at most $MAX_SIMULTANEOUS_OVERLAYS overlay layers at once: shorten their start and end windows or drop the least important ones."
        )
    }
}
