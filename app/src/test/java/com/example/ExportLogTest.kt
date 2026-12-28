package com.example

import com.example.engine.ExportLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** P0.2: the export log line, its cap, and the share text. Pure. */
class ExportLogTest {

    @Test
    fun theFrameTimingFollowsTheRetryOnlyWhenThereIsOne() {
        val timed = ExportLog.Entry("t", "a.mp4", "CANVAS", "enc", 720, 1280, 30, 1.0, "none", "draw 1.0")
        assertTrue(ExportLog.jsonLine(timed).endsWith("\"retry\":\"none\",\"timing\":\"draw 1.0\"}"))
        assertTrue(ExportLog.jsonLine(entry()).endsWith("\"retry\":\"none\"}"))
    }

    private fun entry(file: String = "/storage/emulated/0/Movies/RigScript/First.mp4", retry: String = "none") = ExportLog.Entry(
        at = "2026-12-13 18:20:00", file = file, renderer = "GLES", encoder = "c2.mtk.avc.encoder",
        width = 720, height = 1280, fps = 30, seconds = 187.04, retry = retry
    )

    @Test
    fun oneExportIsOneLineWithEveryField() {
        val line = ExportLog.jsonLine(entry())
        assertFalse(line, line.contains('\n'))
        assertEquals(
            "{\"at\":\"2026-12-13 18:20:00\",\"file\":\"First.mp4\",\"renderer\":\"GLES\",\"encoder\":\"c2.mtk.avc.encoder\"," +
                "\"size\":\"720x1280\",\"fps\":30,\"seconds\":187.0,\"retry\":\"none\"}",
            line
        )
    }

    @Test
    fun quotesBackslashesAndControlCharactersAreEscaped() {
        val line = ExportLog.jsonLine(entry(retry = "auto fallback: \"x\" \\ y\nz"))
        assertTrue(line, line.contains("\"retry\":\"auto fallback: \\\"x\\\" \\\\ y\\nz\""))
        assertFalse(line, line.contains('\n'))
    }

    @Test
    fun theFileNameKeepsOnlyTheLastPathPart() {
        assertEquals("a.mp4", ExportLog.baseName("/x/y/a.mp4"))
        assertEquals("a.mp4", ExportLog.baseName("C:\\x\\a.mp4"))
        assertEquals("a.mp4", ExportLog.baseName("a.mp4"))
    }

    @Test
    fun anUnmeasuredTimeIsNullNotNaN() {
        val e = ExportLog.Entry("t", "f", "CANVAS", "e", 1, 2, 24, Double.NaN, "none")
        assertTrue(ExportLog.jsonLine(e).contains("\"seconds\":null"))
    }

    @Test
    fun theFileKeepsTheNewestLinesAndEndsWithANewline() {
        var text = ""
        for (i in 1..5) text = ExportLog.appendCapped(text, listOf("line$i"), maxLines = 3)
        assertEquals("line3\nline4\nline5\n", text)
        assertEquals("a\nb\nc\n", ExportLog.appendCapped("a\n\n", listOf("b", "", "c")))
        assertEquals(listOf("line4", "line5"), ExportLog.tail(text, 2))
        assertTrue(ExportLog.tail(text, 0).isEmpty())
    }

    @Test
    fun theShareTextPutsTheLogUnderTheSummary() {
        val withLog = ExportLog.shareText("SUMMARY", listOf("{a}", "{b}"))
        assertTrue(withLog, withLog.startsWith("SUMMARY\n\nEXPORT LOG (newest 2 exports"))
        assertTrue(withLog, withLog.endsWith("\n{a}\n{b}"))
        assertTrue(ExportLog.shareText("S", emptyList()).contains("no export has been logged"))
    }

    @Test
    fun theSummaryNamesTheParityAndSharpnessPngsThatAreAttached() {
        val summary = "FAIL frame 1 at 0.6 s: offset  [diag_parity_1_6.png]\n" +
            "PASS frame 4 at 2.6 s: x  [diag_parity_4_26.png]\n" +
            "    PASS frame 1 at 0.6 s: sharpness 1.02  [diag_sharp_1_6.png]\n" +
            "again [diag_parity_1_6.png] and [not_a_diag.png] and [diag_parity_x_6.png]"
        assertEquals(listOf("diag_parity_1_6.png", "diag_parity_4_26.png", "diag_sharp_1_6.png"), ExportLog.pngNamesIn(summary))
        assertTrue(ExportLog.pngNamesIn("a quick check summary with no frames").isEmpty())
    }
}
