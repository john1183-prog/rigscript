package com.example.engine.audio

/**
 * A music track's pattern as a grid of steps and pitches (L4.7c): another view of the same text, one column per eighth note.
 * A tap rewrites only the token it touches, so the writer's spacing and bar lines stay. Pure.
 */
object PatternGrid {
    const val BAR = 8
    private const val MIN_OCTAVE = 0
    private const val MAX_OCTAVE = 8
    private val NAMES = listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

    /** The same separators the renderer splits on ([SynthSongs]). */
    private val TOKEN = Regex("[^ \n\t|]+")

    /** One row of the grid: the note as it is written into the pattern, and its pitch. */
    data class Row(val note: String, val hz: Double)

    private fun spans(pattern: String): List<IntRange> = TOKEN.findAll(pattern).map { it.range }.toList()

    /** The pattern as steps, each the notes that start there (empty for a rest). */
    fun steps(pattern: String): List<List<String>> = TOKEN.findAll(pattern).map { match ->
        if (match.value == ".") emptyList() else match.value.split('+').filter { it.isNotEmpty() }
    }.toList()

    /** Within a quarter tone: "Db4", "C#4" and its frequency written as a number are one pitch. */
    private fun same(a: Double, b: Double): Boolean = Math.abs(Math.log(a / b)) < Math.log(2.0) / 24.0

    /** Whether a note of [row]'s pitch starts at [step]. */
    fun has(steps: List<List<String>>, step: Int, row: Row): Boolean =
        steps.getOrNull(step)?.any { n -> SynthNotes.hz(n)?.let { same(it, row.hz) } == true } == true

    /** The octave of the pattern's first note, 4 when it has none. */
    fun octaveOf(pattern: String): Int {
        val hz = steps(pattern).flatten().firstNotNullOfOrNull { SynthNotes.hz(it) } ?: return 4
        val c0 = SynthNotes.hz("C0")!!
        return Math.floor(Math.log(hz / c0) / Math.log(2.0) + 1e-6).toInt().coerceIn(MIN_OCTAVE, MAX_OCTAVE)
    }

    fun clampOctave(octave: Int): Int = octave.coerceIn(MIN_OCTAVE, MAX_OCTAVE)

    /** The twelve notes of [octave] and every other pitch the pattern uses, so no note is ever hidden. Highest first. */
    fun rows(pattern: String, octave: Int): List<Row> {
        val o = clampOctave(octave)
        val rows = ArrayList<Row>()
        for (name in NAMES) rows.add(Row("$name$o", SynthNotes.hz("$name$o")!!))
        for (note in steps(pattern).flatten()) {
            val hz = SynthNotes.hz(note) ?: continue
            if (rows.none { same(it.hz, hz) }) rows.add(Row(note, hz))
        }
        return rows.sortedByDescending { it.hz }
    }

    /** Pages of one bar each; an empty pattern still shows one. */
    fun bars(pattern: String): Int = maxOf(1, (spans(pattern).size + BAR - 1) / BAR)

    /** Adds the note at [step], or takes it away when one of that pitch is there. Past the end the pattern grows by whole bars. */
    fun toggle(pattern: String, step: Int, row: Row): String {
        if (step < 0) return pattern
        val spans = spans(pattern)
        val old = steps(pattern).getOrElse(step) { emptyList() }
        val kept = old.filter { n -> SynthNotes.hz(n)?.let { same(it, row.hz) } != true }
        val notes = if (kept.size < old.size) kept else old + row.note
        val token = if (notes.isEmpty()) "." else notes.joinToString("+")
        if (step < spans.size) return pattern.replaceRange(spans[step], token)
        val length = (step / BAR + 1) * BAR
        val added = (spans.size until length).map { if (it == step) token else "." }
        return join(pattern, added)
    }

    /** One more bar of rests. */
    fun addBar(pattern: String): String {
        val length = bars(pattern) * BAR + if (spans(pattern).isEmpty()) 0 else BAR
        return join(pattern, List(length - spans(pattern).size) { "." })
    }

    /** Drops the last bar (or the part of one); the first bar stays. */
    fun removeBar(pattern: String): String {
        val spans = spans(pattern)
        val keep = (bars(pattern) - 1) * BAR
        return if (keep <= 0) pattern else pattern.substring(0, spans[keep - 1].last + 1)
    }

    private fun join(pattern: String, tokens: List<String>): String {
        if (tokens.isEmpty()) return pattern
        val head = pattern.trimEnd()
        return (if (head.isEmpty()) "" else "$head ") + tokens.joinToString(" ")
    }
}
