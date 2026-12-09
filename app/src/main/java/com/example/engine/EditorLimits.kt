package com.example.engine

/**
 * How much of a script the script editor puts on screen at once (known issue: importing a 447-layer script crashed the app).
 * Printed with every default field, such a script is about 1 MB of text in one text box, and its warnings used to be one text
 * row each (about 1,500); that is the suspected cause of the crash right after the import (read from the code, not reproduced
 * on a device).
 *
 * Display only. The script is stored, validated, rendered and exported exactly as before. The shorter text decodes to the same
 * script because every field it leaves out equals its default, and the patch applier already accepts a `replace` of a field
 * the text does not show.
 */
object EditorLimits {
    /** Above this many overlay layers the editor text leaves out the fields that equal their default. */
    const val LEAN_ABOVE_OVERLAYS = 60
    /** Above this many events the editor text leaves out the fields that equal their default. */
    const val LEAN_ABOVE_EVENTS = 400
    /** At most this many warning rows are drawn; the header still counts all of them. */
    const val MAX_WARNING_ROWS = 40

    /** True when the editor text of a script this big should leave out the fields that equal their default. */
    fun useLean(overlayCount: Int, eventCount: Int): Boolean =
        overlayCount > LEAN_ABOVE_OVERLAYS || eventCount > LEAN_ABOVE_EVENTS

    /** The warnings to draw, and how many were left out. */
    fun shownWarnings(all: List<String>): Pair<List<String>, Int> =
        if (all.size <= MAX_WARNING_ROWS) all to 0
        else all.take(MAX_WARNING_ROWS) to (all.size - MAX_WARNING_ROWS)
}
