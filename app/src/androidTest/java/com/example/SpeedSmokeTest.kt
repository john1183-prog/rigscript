package com.example

import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.data.AnimScript
import com.example.data.AppJson
import com.example.data.ExportSettings
import com.example.data.ProjectDef
import com.example.engine.DiagnosticsFixtures
import com.example.engine.ExportResult
import com.example.engine.StickFigureRig
import com.example.engine.TimelineCompiler
import com.example.engine.VideoExporter
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * P1 (export speed): the Canvas export with the encoder's input surface against the CPU colour path, on the same project.
 * Both files must show the same picture; the per-stage timings are logged. These are emulator numbers, not a phone's.
 */
@RunWith(AndroidJUnit4::class)
class SpeedSmokeTest {

    private fun frame(path: String): Pair<IntArray, Long> {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(path)
            val millis = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
            val bitmap = retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST) ?: error("no frame at 1 s")
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            return pixels to millis
        } finally {
            retriever.release()
        }
    }

    @Test
    fun theSurfaceInputShowsWhatTheCpuPathShows() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(ctx.cacheDir, "smoke_speed").apply { deleteRecursively(); mkdirs() }
        val script = AppJson.storage.decodeFromString<AnimScript>(DiagnosticsFixtures.visualScriptJson())
        val keyframes = TimelineCompiler.compile(script) { StickFigureRig.BUILT_IN_POSE_INDEX[it] }
        val problems = ArrayList<String>()
        try {
            for (resolution in listOf("720p", "1080p")) {
                val failures = ArrayList<String>()
                val results = HashMap<Boolean, ExportResult>()
                val started = SystemClock.elapsedRealtime()
                for (gpu in listOf(false, true)) {
                    val project = ProjectDef(
                        id = "smoke_speed", projectName = "smoke_speed_${resolution}_${if (gpu) "gpu" else "cpu"}", script = script,
                        exportSettings = ExportSettings(resolution = resolution, renderer = "CANVAS"), lastModifiedMs = 0L)
                    runCatching {
                        runBlocking {
                            VideoExporter.export(ctx, project, keyframes, onProgress = { _, _ -> }, outputDir = dir,
                                colourPath = if (gpu) VideoExporter.ColourPath.GPU else VideoExporter.ColourPath.CPU)
                        }.first()
                    }.onSuccess { results[gpu] = it }.onFailure { failures += "${if (gpu) "gpu" else "cpu"} export: $it" }
                }
                val elapsed = SystemClock.elapsedRealtime() - started
                val cpu = results[false]
                val gpu = results[true]
                var detail = "-"
                if (cpu != null && gpu != null) {
                    runCatching {
                        val (a, aMillis) = frame(cpu.location)
                        val (b, bMillis) = frame(gpu.location)
                        if (Math.abs(aMillis - bMillis) > 100) failures += "lengths differ: $aMillis and $bMillis ms"
                        if (a.size != b.size) failures += "frame sizes differ" else {
                            var sum = 0L
                            for (i in a.indices) sum += Math.abs(Color.red(a[i]) - Color.red(b[i])) +
                                Math.abs(Color.green(a[i]) - Color.green(b[i])) + Math.abs(Color.blue(a[i]) - Color.blue(b[i]))
                            val mean = sum / (3.0 * a.size)
                            detail = "mean difference ${"%.2f".format(mean)} of 255"
                            if (mean > 4.0) failures += detail
                        }
                    }.onFailure { failures += "check: $it" }
                    Log.i("SMOKE", "SMOKE|TIMING|$resolution cpu: ${cpu.timing}")
                    Log.i("SMOKE", "SMOKE|TIMING|$resolution gpu: ${gpu.timing}")
                }
                Log.i("SMOKE", "SMOKE|CANVAS speed $resolution|${if (failures.isEmpty()) "PASS" else "FAIL"}|$elapsed ms|" +
                    "error=-|failures=${failures.joinToString(" ; ").ifEmpty { "-" }}|warnings=$detail")
                problems += failures
                results.values.forEach { File(it.location).delete() }
            }
            // AUTO times both paths once and picks one: which one is in the timing line
            runCatching {
                val project = ProjectDef(id = "smoke_speed", projectName = "smoke_speed_auto", script = script,
                    exportSettings = ExportSettings(resolution = "720p", renderer = "CANVAS"), lastModifiedMs = 0L)
                val auto = runBlocking {
                    VideoExporter.export(ctx, project, keyframes, onProgress = { _, _ -> }, outputDir = dir)
                }.first()
                Log.i("SMOKE", "SMOKE|TIMING|720p auto: ${auto.timing}")
                File(auto.location).delete()
            }.onFailure { problems += "auto export: $it" }
        } finally {
            runCatching { dir.deleteRecursively() }
        }
        assertTrue("Canvas speed export: $problems", problems.isEmpty())
    }
}
