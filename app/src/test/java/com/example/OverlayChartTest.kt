package com.example

import com.example.data.AnimScript
import com.example.data.OverlayLayer
import com.example.engine.OverlayCharts
import com.example.engine.OverlayCounters
import com.example.engine.OverlayResolver
import com.example.engine.ScriptValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WP3.6 counters and charts: number formats and the counter value pinned to `tools/acting_proto/chart_proto.py`, the 15 Hz
 * quantization and the cap on distinct strings, the template, chart geometry (baseline growth, stagger, labels, caps), the
 * exit fade, statelessness (I2), legacy text untouched (I1) and the validator rules. How it LOOKS is a device check.
 */
class OverlayChartTest {

    private fun counter(text: String? = null, from: Double = 0.0, to: Double = 1200000.0, duration: Float = 2f, format: String = "int",
                        ease: String = "ease_out", start: Float = 0f, end: Float = 10f) =
        OverlayLayer(id = "c", type = "text", text = text, textMode = "counter", from = from, to = to, duration = duration, format = format,
            enterEase = ease, startSec = start, endSec = end)

    private fun chart(values: List<Float>?, labels: List<String>? = null, format: String = "int", stagger: Float = 0.125f, duration: Float = 0.5f,
                      start: Float = 0f, end: Float = 6f, id: String = "ch") =
        OverlayLayer(id = id, type = "chart", values = values, labels = labels, format = format, stagger = stagger, duration = duration,
            startSec = start, endSec = end, x = 0.5f, y = 0.5f, width = 0.6f, height = 0.4f, exitStyle = "fade", exitDuration = 0.5f)

    private fun resolve(l: OverlayLayer, t: Float) = OverlayResolver.resolveTimeBased(listOf(l), t)
    private fun near(label: String, expected: Double, actual: Double, rel: Double = 1e-5) =
        assertTrue("$label: expected $expected got $actual", Math.abs(expected - actual) <= rel * Math.max(1.0, Math.abs(expected)))

    // ── formats and the counter value ────────────────────────────────────────────────────────────────────────────────

    @Test
    fun theFormatsMatchThePythonPrototype() {
        val rows = listOf(
            Triple("int", 1234.5, "1235"), Triple("int", 0.49, "0"), Triple("comma", 1234567.0, "1,234,567"), Triple("comma", 999.5, "1,000"),
            Triple("dec1", 12.25, "12.3"), Triple("dec1", 0.04, "0.0"), Triple("dec2", 12.345, "12.35"), Triple("percent", 41.5, "42%"),
            Triple("compact", 999.0, "999"), Triple("compact", 1234.0, "1.2K"), Triple("compact", 999950.0, "1M"), Triple("compact", 3400000.0, "3.4M"),
            Triple("compact", 5.6e9, "5.6B"), Triple("compact", -1500.0, "-1.5K"), Triple("dec1", -0.04, "0.0"), Triple("int", -2.5, "-3")
        )
        assertTrue("rows: ${rows.size}", rows.size == 16)
        for ((kind, v, want) in rows) assertEquals("$kind $v", want, OverlayCounters.format(kind, v))
        assertEquals("unknown format reads as int", "7", OverlayCounters.format("zigzag", 7.2))
        assertEquals("NaN reads as 0", "0", OverlayCounters.format("comma", Double.NaN))
    }

    @Test
    fun theCounterMatchesThePythonPrototype() {
        val rows = listOf(0.0 to 0.0, 0.25 to 325199.9999999999, 0.5 to 659244.4444444446, 1.0 to 1050000.0, 1.5 to 1177244.4444444445, 2.0 to 1200000.0, 3.0 to 1200000.0)
        assertTrue(rows.size == 7)
        for ((t, want) in rows) near("t=$t", want, OverlayCounters.value(counter(), t.toFloat()))
    }

    @Test
    fun theCounterReachesTheTargetHoldsItAndNeverChangesTextAfterwards() {
        val l = counter(text = "{n} views", format = "comma", start = 1f)
        assertTrue("nothing before the start", resolve(l, 0.9f).isEmpty())
        assertEquals("starts at from", "0 views", resolve(l, 1f).single().text)
        assertEquals("1,200,000 views", resolve(l, 3f).single().text)
        assertEquals("holds", "1,200,000 views", resolve(l, 9.5f).single().text)
        assertEquals("no placeholder: the number replaces the text", "1200000", resolve(counter(text = "ignored", start = 0f), 4f).single().text)
        assertTrue("one block, no kinetic units", resolve(l, 1.5f).single().textUnits == null)
    }

    @Test
    fun theCounterChangesTextAtMostFifteenTimesASecond() {
        val l = counter(duration = 10f, to = 100000.0)
        val seen = HashSet<String>()
        var t = 0f
        while (t < 9.9f) { seen += resolve(l, t).single().text!!; t += 1f / 240f }
        assertTrue("distinct strings: ${seen.size}", seen.size <= 15 * 10 + 2)
        assertEquals("same slot, same string", resolve(l, 0.5f).single().text, resolve(l, 0.52f).single().text)
    }

    @Test
    fun aPlainTextLayerAndAnUnknownFormatAreUntouched() {
        val plain = OverlayLayer(id = "p", type = "text", text = "hello {n}", startSec = 0f, endSec = 3f)
        assertEquals("hello {n}", resolve(plain, 1f).single().text)
        assertEquals("unknown format counts as int", "1200000", resolve(counter(format = "bogus"), 5f).single().text)
    }

    // ── charts ───────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun barGrowthMatchesThePythonPrototype() {
        val l = chart(listOf(1f, 1f, 1f, 1f, 1f))
        val rows = listOf(Triple(0.0, 0, 0.0), Triple(0.25, 0, 0.875), Triple(0.5, 1, 0.984375), Triple(0.75, 2, 1.0), Triple(1.0, 3, 1.0), Triple(2.0, 4, 1.0))
        assertTrue(rows.size == 6)
        for ((t, i, g) in rows) near("t=$t bar $i", g, OverlayCharts.growth(l, i, t.toFloat()).toDouble(), 2e-5)
    }

    @Test
    fun aFinishedChartIsABaselineBarsAndLabelsGrowingFromTheBaseline() {
        val l = chart(listOf(2f, 4f, 1f, 4f, 3f), labels = listOf("a", "b", "c", "d", "e"), format = "compact")
        val r = resolve(l, 3f)
        val bars = r.filter { it.type == "shape" && it.type == "shape" && it.shape == "rect" }
        assertEquals("one bar per value", 5, bars.size)
        assertEquals("baseline + 5 labels + 5 values + 5 bars", 16, r.size)
        val base = 0.5f + 0.4f / 2f
        for ((i, b) in bars.withIndex()) {
            assertTrue("bar $i x", Math.abs(b.localX - (0.2f + 0.12f * (i + 0.5f))) < 1e-5f)
            assertTrue("bar $i height", Math.abs(b.height!! - 0.4f * listOf(2f, 4f, 1f, 4f, 3f)[i] / 4f) < 1e-5f)
            assertTrue("bar $i sits on the baseline", Math.abs(b.localY + b.height!! / 2f - base) < 1e-5f)
        }
        assertTrue("one line", r.count { it.shape == "line" } == 1)
        assertEquals(setOf("a", "b", "c", "d", "e", "2", "4", "1", "3"), r.filter { it.type == "text" }.mapNotNull { it.text }.toSet())
    }

    @Test
    fun barsGrowOneAfterAnotherAndNothingDrawsBeforeTheStart() {
        val l = chart(listOf(1f, 1f, 1f, 1f), stagger = 0.2f, duration = 0.5f, start = 1f)
        assertTrue("nothing before", resolve(l, 0.99f).isEmpty())
        assertTrue("nothing at the very start (everything is at 0)", resolve(l, 1f).isEmpty())
        val early = resolve(l, 1.3f).filter { it.type == "shape" && it.shape == "rect" }
        assertEquals("bars 0 and 1 have started, 2 and 3 not", 2, early.size)
        assertTrue("the first is taller", early[0].height!! > early[1].height!!)
    }

    @Test
    fun aChartIsCappedAndReadsBadValuesAsZero() {
        assertEquals("24 bars at most", 24, resolve(chart(List(30) { 1f }), 4f).count { it.type == "shape" && it.shape == "rect" })
        val r = resolve(chart(listOf(-3f, Float.NaN, 2f)), 4f).filter { it.type == "shape" && it.shape == "rect" }
        assertEquals("only the real value has a bar", 1, r.size)
        assertTrue("no values draws nothing", resolve(chart(null), 2f).isEmpty() && resolve(chart(emptyList()), 2f).isEmpty())
        assertTrue("all zero draws no bar and no NaN", resolve(chart(listOf(0f, 0f)), 4f).none { it.type == "shape" && it.shape == "rect" })
    }

    @Test
    fun theChartFadesOutAtTheEndAndIsStateless() {
        val l = chart(listOf(1f, 2f, 3f))
        val full = resolve(l, 3f).first { it.type == "shape" && it.shape == "rect" }.opacity
        val fading = resolve(l, 5.9f).first { it.type == "shape" && it.shape == "rect" }.opacity
        assertTrue("full $full then fading $fading", full > 0.99f && fading < 0.2f)
        assertTrue("gone at the end", resolve(l, 6f).isEmpty())
        assertEquals("a seek equals the same time again (I2)", resolve(l, 1.37f), resolve(l, 1.37f))
        assertTrue("no NaN", resolve(l, 1.37f).all { !it.localX.isNaN() && !it.localY.isNaN() && !it.opacity.isNaN() })
    }

    // ── validator ────────────────────────────────────────────────────────────────────────────────────────────────────

    private fun rules(vararg layers: OverlayLayer) =
        ScriptValidator.report(AnimScript(events = emptyList(), overlayLayers = layers.toList()), emptySet()).warnings.map { it.rule }

    @Test
    fun theValidatorNamesEveryWayAChartOrCounterQuietlyDoesLess() {
        val good = rules(chart(listOf(1f, 2f), labels = listOf("a", "b")), counter(text = "{n}"))
        val mine = setOf("chart-values", "chart-too-many", "chart-bad-values", "chart-labels", "count-duration", "count-format", "chart-ignored", "chart-fields-off-type", "counter-fields-off-type")
        assertTrue("a good chart and counter: $good", good.none { it in mine })
        fun has(rule: String, vararg l: OverlayLayer) = assertTrue("$rule in ${rules(*l)}", rule in rules(*l))
        has("chart-values", chart(null))
        has("chart-too-many", chart(List(25) { 1f }))
        has("chart-bad-values", chart(listOf(-1f, 2f)))
        has("chart-labels", chart(listOf(1f, 2f), labels = listOf("a")))
        has("count-duration", chart(listOf(1f), duration = 130f))
        has("count-duration", counter(duration = 0.01f))
        has("count-format", chart(listOf(1f), format = "euro"))
        has("chart-ignored", chart(listOf(1f)).copy(physics = "bounce"))
        has("chart-fields-off-type", OverlayLayer(id = "t", type = "text", text = "x", startSec = 0f, endSec = 2f, values = listOf(1f)))
        has("counter-fields-off-type", OverlayLayer(id = "t", type = "text", text = "x", startSec = 0f, endSec = 2f, to = 5.0))
    }
}
