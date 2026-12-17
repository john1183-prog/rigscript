package com.example

import com.example.engine.PerfReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** L0.2: the numbers of the Self-test's performance group and how they are written down. Pure. */
class PerfReportTest {

    private fun sample(vararg pairs: Pair<String, Double?>) = PerfReport.Result(
        startedAt = "2026-12-16 20:00:00", app = "1.0 (code 1)", device = "TEST Phone, Android 14",
        values = mapOf(*pairs), details = linkedMapOf<String, Any?>("previewFramesDrawn" to 4320), notes = listOf("a note")
    )

    @Test
    fun percentileIsTheNearestRankOfTheSortedSamples() {
        val s = DoubleArray(100) { (it + 1).toDouble() }
        assertTrue(PerfReport.percentile(s, 50.0) == 50.0)
        assertTrue(PerfReport.percentile(s, 95.0) == 95.0)
        assertTrue(PerfReport.percentile(s, 100.0) == 100.0)
        assertTrue(PerfReport.percentile(s, 0.0) == 1.0)
        assertTrue(PerfReport.percentile(doubleArrayOf(5.0, 1.0, 3.0, 2.0, 4.0), 50.0) == 3.0)
        assertTrue(PerfReport.percentile(doubleArrayOf(7.0), 95.0) == 7.0)
        assertTrue(PerfReport.percentile(DoubleArray(0), 50.0).isNaN())
    }

    @Test
    fun speedIsContentSecondsPerWorkSecondAndNullWithoutBoth() {
        assertTrue(PerfReport.xRealtime(12.0, 24_000L) == 0.5)
        assertTrue(PerfReport.xRealtime(12.0, 6_000L) == 2.0)
        assertTrue("no work time", PerfReport.xRealtime(12.0, 0L) == null)
        assertTrue("no content", PerfReport.xRealtime(0.0, 1_000L) == null)
        assertTrue("unreadable duration", PerfReport.xRealtime(Double.NaN, 1_000L) == null)
    }

    @Test
    fun unitConversions() {
        assertTrue(PerfReport.kbToMb(2048) == 2.0)
        assertTrue(PerfReport.bytesToMb(3L * 1024 * 1024) == 3.0)
        assertTrue(PerfReport.nanosToMs(2_500_000L) == 2.5)
        assertTrue(PerfReport.round2(812.3456) == 812.35)
    }

    @Test
    fun thePreviewPlaysTheFixtureOnALoop() {
        assertEquals(288, PerfReport.framesPerLoop())
        assertEquals(4320, PerfReport.previewFrameCount())
        assertTrue(PerfReport.previewTimeSec(0) == 0.0)
        assertTrue(PerfReport.previewTimeSec(24) == 1.0)
        assertTrue(PerfReport.previewTimeSec(288) == 0.0)
        assertTrue(PerfReport.previewTimeSec(288 + 12) == 0.5)
        assertTrue("the timed frames fit in the preview", PerfReport.WARMUP_FRAMES + PerfReport.TIMED_FRAMES <= PerfReport.previewFrameCount())
    }

    @Test
    fun theFixtureDecodesAndLastsTwelveSeconds() {
        val script = Fixtures.scriptFromText(PerfReport.perfScriptJson())
        assertEquals(5, script.events.size)
        assertEquals(1, script.overlayLayers.size)
        val last = script.events.last()
        assertTrue("ends at 12 s", Math.abs(last.timeSec + last.duration - PerfReport.LOOP_SEC) < 1e-4)
        assertTrue(script.events.first().caption != null)
    }

    @Test
    fun theJsonHasEveryMetricRoundedAndNullWhereNothingWasMeasured() {
        val json = PerfReport.toJson(
            sample(PerfReport.K_COLD to 812.3456, PerfReport.K_P50 to 6.0, PerfReport.K_EXPORT_CANVAS to 0.5, PerfReport.K_EXPORT_GLES to null)
        )
        assertTrue(json, json.contains("\"schema\": 1"))
        assertTrue(json, json.contains("\"fixture\": \"perf_v1\""))
        assertTrue(json, json.contains("\"coldStartToFirstFrameMs\": 812.35"))
        assertTrue(json, json.contains("\"previewFrameMsP50\": 6.0"))
        assertTrue(json, json.contains("\"exportGlesXRealtime\": null"))
        assertTrue("a metric nobody passed is null too", json.contains("\"apkMb\": null"))
        assertTrue(json, json.contains("\"previewFramesDrawn\": 4320"))
        for (m in PerfReport.METRICS) assertTrue(m.key, json.contains("\"${m.key}\":"))
    }

    @Test
    fun theSummaryNamesEveryMetricAndSaysWhatWasNotMeasured() {
        val text = PerfReport.summary(
            sample(PerfReport.K_PSS_LOAD to 210.0, PerfReport.K_PSS_PREVIEW to 245.5, PerfReport.K_EXPORT_GLES to null)
        )
        for (m in PerfReport.METRICS) assertTrue(m.label, text.contains(m.label))
        assertTrue(text, text.contains("not measured"))
        assertTrue(text, text.contains("+35.5 MB"))
        assertTrue(text, text.contains("note: a note"))
        assertTrue(text, text.contains("rigcheck.py budget perf_report.json"))
    }

    @Test
    fun metricKeysAreUniqueAndToolsBudgetsJsonHasEachWithTheSameDirection() {
        val keys = PerfReport.METRICS.map { it.key }
        assertEquals(keys.size, keys.toSet().size)
        val roots = listOfNotNull(System.getProperty("repo.root")?.let { File(it) }, File("."), File(".."), File("../.."))
        val root = roots.first { File(it, "tools/budgets.json").isFile }
        val text = File(root, "tools/budgets.json").readText(Charsets.UTF_8)
        for (m in PerfReport.METRICS) {
            val found = Regex("\"" + m.key + "\"\\s*:\\s*\\{[^}]*\"lowerIsBetter\"\\s*:\\s*(true|false)").find(text)
            assertTrue("budgets.json has no entry for ${m.key}", found != null)
            assertEquals("direction of ${m.key}", m.lowerIsBetter, found!!.groupValues[1] == "true")
        }
    }
}
