package com.example

import com.example.engine.Finding
import com.example.engine.Severity
import com.example.engine.ValidationReport
import org.junit.Assert.assertTrue
import org.junit.Test

/** L3.3: the repair prompt stays clipboard-sized however many problems a script has. */
class RepairPromptSizeTest {

    private fun over(n: Int) = (0 until n).map {
        Finding("overlay-over-figure", Severity.WARNING, "Overlay layer 's$it' may overlap the figure during its active window", "Move it.")
    }

    @Test
    fun aMergedItemNamesOnlyTheFirstOnes() {
        val p = ValidationReport(over(10_000)).toRepairPrompt()
        assertTrue(p.contains("'s199' and ${10_000 - ValidationReport.MAX_NAMED} more like these"))
        assertTrue(!p.contains("'s200'"))
        assertTrue("${p.length}", p.length < 5_000)
    }

    @Test
    fun aLongListStopsAndSaysHowManyAreLeft() {
        val findings = (0 until 5_000).map { Finding("other", Severity.WARNING, "Problem number $it: " + "x".repeat(100), "Fix it.") }
        val p = ValidationReport(findings).toRepairPrompt()
        assertTrue("${p.length}", p.length < ValidationReport.MAX_LIST_CHARS + 1_000)
        assertTrue(p.contains("more problems are not listed"))
    }
}
