package com.example

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.engine.Backend
import com.example.engine.DiagnosticsFixtures
import com.example.engine.DiagnosticsReport.AudioCell
import com.example.engine.DiagnosticsRunner
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Device smoke on an emulator (CI workflow `device-smoke.yml`): the Self-test's audio matrix run through the REAL Canvas
 * exporter (MediaCodec, MediaMuxer, AudioMixer) on synthetic WAV narration, music and sound effects, which is exactly the
 * kind of Android glue the JVM tests cannot reach (the WP1.1 regression "Failed to add the track to the muxer" lived here).
 * Every Canvas cell must pass. One GLES cell is run too, for information only: an emulator may have no usable GLES path.
 * Results are logged as `SMOKE|...` lines under the tag SMOKE; the workflow reads them with adb logcat.
 */
@RunWith(AndroidJUnit4::class)
class ExportSmokeTest {

    private fun line(cell: AudioCell, round: Int = 1): String =
        "SMOKE|${cell.label}|${if (cell.pass) "PASS" else "FAIL"}|${cell.elapsedMs} ms|error=${cell.error ?: "-"}|" +
            "failures=${cell.failures.joinToString(" ; ").ifEmpty { "-" }}|warnings=${cell.warnings.joinToString(" ; ").ifEmpty { "-" }}|round=$round"

    @Test
    fun audioMatrixOnCanvasAndOneGlesCell() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(ctx.cacheDir, "smoke").apply { deleteRecursively(); mkdirs() }
        val canvasFailures = ArrayList<String>()
        try {
            Log.i("SMOKE", "SMOKE|start|device=${android.os.Build.MODEL}|api=${android.os.Build.VERSION.SDK_INT}")
            val files = DiagnosticsFixtures.writeAudioFiles(dir)
            // Two rounds: a failure that comes and goes between rounds is a race, not a content problem.
            for (round in 1..2) for (sources in DiagnosticsFixtures.AUDIO_CASES) {
                val cell = runBlocking { DiagnosticsRunner.runAudioCell(ctx, dir, files, sources, Backend.CANVAS) }
                Log.i("SMOKE", line(cell, round))
                if (!cell.pass) canvasFailures += cell.label + " (round $round)"
            }
            val all = DiagnosticsFixtures.AUDIO_CASES.last()
            val gles = runBlocking { DiagnosticsRunner.runAudioCell(ctx, dir, files, all, Backend.GLES) }
            Log.i("SMOKE", line(gles) + "|information only")
        } finally {
            runCatching { dir.deleteRecursively() }
            Log.i("SMOKE", "SMOKE|end|canvasFailures=${canvasFailures.size}")
        }
        assertTrue("Canvas audio cells failed: $canvasFailures", canvasFailures.isEmpty())
    }
}
