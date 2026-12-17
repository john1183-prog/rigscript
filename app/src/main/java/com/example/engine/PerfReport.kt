package com.example.engine

import java.util.Locale
import kotlin.math.ceil

/**
 * L0.2: what the Self-test's performance group measures and how the numbers are written down. Pure and tested; the
 * measuring on the phone is [PerfRunner]. `perf_report.json` and `perf_summary.txt` are written beside
 * `diagnostics_report.json`; `tools/rigcheck.py perf` and `budget` read them against `tools/budgets.json`.
 *
 * The fixture ([perfScriptJson], named [FIXTURE]) and the preview size are fixed. Change either and every earlier
 * report stops being comparable: bump [FIXTURE] and say so in `V3_DECISIONS.md`.
 *
 * The preview figures are a proxy: the fixture is drawn flat out into an offscreen bitmap of preview size with the
 * real engine and renderer, so the number is the cost of one frame (tick plus draw), not what the display shows.
 */
object PerfReport {

    const val SCHEMA = 1
    const val FIXTURE = "perf_v1"
    const val FILE_JSON = "perf_report.json"
    const val FILE_TEXT = "perf_summary.txt"

    /** The offscreen preview size, the frame rate the engine is stepped at, and the length of the "3-minute preview". */
    const val PREVIEW_W = 540
    const val PREVIEW_H = 960
    const val PREVIEW_FPS = 24
    const val PREVIEW_SECONDS = 180

    /** Frames drawn and not timed first; then the frames whose times give p50 and p95 (the first 20 s of the preview). */
    const val WARMUP_FRAMES = 24
    const val TIMED_FRAMES = 480

    /** The preview loop stops here at the latest, whatever it has drawn (a slow phone must not stall the self-test). */
    const val PREVIEW_WALL_CAP_MS = 120_000L

    /** The fixture plays on a loop of this many seconds. */
    const val LOOP_SEC = 12.0

    const val K_COLD = "coldStartToFirstFrameMs"
    const val K_P50 = "previewFrameMsP50"
    const val K_P95 = "previewFrameMsP95"
    const val K_PSS_LOAD = "pssAfterLoadMb"
    const val K_PSS_PREVIEW = "pssAfterPreviewMb"
    const val K_EXPORT_CANVAS = "exportCanvasXRealtime"
    const val K_EXPORT_GLES = "exportGlesXRealtime"
    const val K_APK = "apkMb"

    class Metric(val key: String, val label: String, val unit: String, val lowerIsBetter: Boolean)

    /** Every number of the report, in print order. `tools/budgets.json` has one entry per key (a test pins that). */
    val METRICS: List<Metric> = listOf(
        Metric(K_COLD, "Cold start to first frame", "ms", true),
        Metric(K_P50, "Preview frame time p50", "ms", true),
        Metric(K_P95, "Preview frame time p95", "ms", true),
        Metric(K_PSS_LOAD, "Memory (PSS) after load", "MB", true),
        Metric(K_PSS_PREVIEW, "Memory (PSS) after the 3-minute preview", "MB", true),
        Metric(K_EXPORT_CANVAS, "Canvas export speed (720p), times real time", "x", false),
        Metric(K_EXPORT_GLES, "GLES export speed (720p), times real time", "x", false),
        Metric(K_APK, "Installed APK size", "MB", true)
    )

    /** One finished measurement. A metric that could not be measured is null in [values] and explained in [notes]. */
    class Result(
        val startedAt: String,
        val app: String,
        val device: String,
        val values: Map<String, Double?>,
        val details: Map<String, Any?>,
        val notes: List<String>
    )

    // ------------------------------------------------------------------------------------------------ arithmetic

    /** Nearest-rank percentile ([p] from 0 to 100) of [samples], in any order; NaN when there are none. */
    fun percentile(samples: DoubleArray, p: Double): Double {
        if (samples.isEmpty()) return Double.NaN
        val sorted = samples.sortedArray()
        val rank = ceil(p * sorted.size / 100.0).toInt().coerceIn(1, sorted.size)
        return sorted[rank - 1]
    }

    fun nanosToMs(nanos: Long): Double = nanos / 1_000_000.0

    fun kbToMb(kb: Int): Double = kb / 1024.0

    fun bytesToMb(bytes: Long): Double = bytes / (1024.0 * 1024.0)

    /** Seconds of video made per second of work; null unless both are positive. */
    fun xRealtime(contentSec: Double, elapsedMs: Long): Double? =
        if (contentSec > 0.0 && !contentSec.isNaN() && elapsedMs > 0L) contentSec / (elapsedMs / 1000.0) else null

    fun round2(x: Double): Double = Math.round(x * 100.0) / 100.0

    fun framesPerLoop(): Int = (LOOP_SEC * PREVIEW_FPS).toInt()

    /** The most frames the "3-minute preview" draws. */
    fun previewFrameCount(): Int = PREVIEW_SECONDS * PREVIEW_FPS

    /** The script time shown by preview frame [index]: the fixture plays on a loop. */
    fun previewTimeSec(index: Int): Double = (index % framesPerLoop()).toDouble() / PREVIEW_FPS

    // ------------------------------------------------------------------------------------------------ the fixture

    private const val TEXT_COLOR = 4294956288L

    /**
     * The fixed 12-second script of the performance group ("perf_v1"): mountains with a gradient sky, two wrapped
     * captions, a tilted text layer, two poses and three camera zooms. It is the preview loop AND the clip both
     * backends export, so the two numbers describe the same content.
     */
    fun perfScriptJson(): String =
        "{\"version\":\"1.0\",\"events\":[" +
            "{\"timeSec\":0.0,\"pose\":\"explain\",\"duration\":0.3,\"sceneShape\":\"mountains\",\"sceneAtmosphere\":\"none\"," +
            "\"skyColor\":4286204714,\"groundColor\":4281228858,\"horizonY\":0.68,\"cameraZoom\":1.0," +
            "\"caption\":\"Performance fixture: a caption that wraps over two lines\",\"captionDurationSec\":5.0}," +
            "{\"timeSec\":3.0,\"pose\":\"present\",\"duration\":0.4,\"cameraZoom\":1.25}," +
            "{\"timeSec\":6.0,\"pose\":\"explain\",\"duration\":0.4,\"cameraZoom\":1.0," +
            "\"caption\":\"A second caption\",\"captionDurationSec\":4.0}," +
            "{\"timeSec\":9.0,\"pose\":\"present\",\"duration\":0.4,\"cameraZoom\":1.15}," +
            "{\"timeSec\":11.6,\"pose\":\"explain\",\"duration\":0.4}" +
            "],\"overlayLayers\":[" +
            "{\"id\":\"perf_text\",\"type\":\"text\",\"text\":\"PERF\",\"x\":0.5,\"y\":0.2,\"fontSize\":0.09," +
            "\"color\":$TEXT_COLOR,\"rotationDeg\":12.0,\"scale\":1.3,\"startSec\":0.0,\"endSec\":12.0," +
            "\"enterStyle\":\"none\",\"exitStyle\":\"none\"}" +
            "]}"

    // ------------------------------------------------------------------------------------------------ writing it down

    fun toTree(r: Result): Map<String, Any?> {
        val metrics = LinkedHashMap<String, Any?>()
        val units = LinkedHashMap<String, Any?>()
        for (m in METRICS) {
            metrics[m.key] = r.values[m.key]?.let { round2(it) }
            units[m.key] = m.unit
        }
        return linkedMapOf(
            "schema" to SCHEMA,
            "kind" to "perf",
            "fixture" to FIXTURE,
            "startedAt" to r.startedAt,
            "app" to r.app,
            "device" to r.device,
            "metrics" to metrics,
            "units" to units,
            "details" to r.details,
            "notes" to r.notes
        )
    }

    fun toJson(r: Result): String = DiagnosticsReport.renderJson(toTree(r))

    private fun fmt(v: Double): String = String.format(Locale.ROOT, "%.2f", v)

    fun summary(r: Result): String {
        val sb = StringBuilder()
        sb.append("PERFORMANCE GROUP (fixture ").append(FIXTURE).append(")\n")
        sb.append("started ").append(r.startedAt).append('\n')
        sb.append("app ").append(r.app).append('\n')
        sb.append("device ").append(r.device).append('\n')
        for (m in METRICS) {
            val v = r.values[m.key]
            sb.append("  ").append(m.label.padEnd(46)).append(' ')
                .append(if (v == null) "not measured" else fmt(v) + " " + m.unit).append('\n')
        }
        val load = r.values[K_PSS_LOAD]
        val after = r.values[K_PSS_PREVIEW]
        if (load != null && after != null) {
            sb.append("  Memory growth during the preview               ")
                .append(String.format(Locale.ROOT, "%+.1f MB", after - load)).append('\n')
        }
        for (n in r.notes) sb.append("note: ").append(n).append('\n')
        sb.append("Compare: python3 tools/rigcheck.py budget ").append(FILE_JSON).append(" --baseline BASE.json\n")
        return sb.toString()
    }
}
