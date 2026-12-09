package com.example

import com.example.engine.EditorLimits
import org.junit.Assert.assertEquals
import org.junit.Test

/** Known issue (session 21): when the editor text of a big script is shortened and how many warning rows are drawn. */
class EditorLimitsTest {
    @Test
    fun smallAndMediumScriptsKeepTheFullEditorText() {
        assertEquals(false, EditorLimits.useLean(0, 0))
        assertEquals(false, EditorLimits.useLean(30, 63))   // the showcase sample
        assertEquals(false, EditorLimits.useLean(EditorLimits.LEAN_ABOVE_OVERLAYS, EditorLimits.LEAN_ABOVE_EVENTS))
    }

    @Test
    fun manyLayersOrManyEventsGoLean() {
        assertEquals(true, EditorLimits.useLean(EditorLimits.LEAN_ABOVE_OVERLAYS + 1, 0))
        assertEquals(true, EditorLimits.useLean(0, EditorLimits.LEAN_ABOVE_EVENTS + 1))
        assertEquals(true, EditorLimits.useLean(447, 90))    // the script that crashed the import
        assertEquals(true, EditorLimits.useLean(131, 254))   // the long dense fixture
    }

    @Test
    fun fewWarningsAreAllShown() {
        val few = List(EditorLimits.MAX_WARNING_ROWS) { "w$it" }
        val (shown, hidden) = EditorLimits.shownWarnings(few)
        assertEquals(few, shown)
        assertEquals(0, hidden)
        assertEquals(Pair(emptyList<String>(), 0), EditorLimits.shownWarnings(emptyList()))
    }

    @Test
    fun manyWarningsAreCappedAndTheRestIsCounted() {
        val many = List(1500) { "w$it" }
        val (shown, hidden) = EditorLimits.shownWarnings(many)
        assertEquals(EditorLimits.MAX_WARNING_ROWS, shown.size)
        assertEquals("w0", shown.first())
        assertEquals(1500 - EditorLimits.MAX_WARNING_ROWS, hidden)
        val (_, one) = EditorLimits.shownWarnings(List(EditorLimits.MAX_WARNING_ROWS + 1) { "w$it" })
        assertEquals(1, one)
    }
}
