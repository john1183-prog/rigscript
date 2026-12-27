package com.example

import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.data.AnimScript
import com.example.data.ExportSettings
import com.example.data.OverlayLayer
import com.example.data.ProjectDef
import com.example.engine.Backend
import com.example.engine.DiagnosticsRunner
import com.example.engine.GlesAcceptance
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Device smoke for drawings (L4.6): path layers exported on both real exporters, checked in the pixels. A fill lands where its
 * points are, a half see-through stroke that crosses itself is no brighter at the crossing, and a reveal has drawn half its line.
 */
@RunWith(AndroidJUnit4::class)
class PathSmokeTest {

    private fun path(id: String, d: String, stroke: Long? = null, fill: Long? = null, reveal: List<Float>? = null) =
        OverlayLayer(
            id = id, type = "path", startSec = 0f, endSec = 3f, d = d, stroke = stroke, fill = fill, strokeWidth = 0.08f,
            reveal = reveal, screenSpace = true, enterStyle = "none", exitStyle = "none"
        )

    /** The frame at 1 s of the last checked file, as ARGB pixels. */
    private var pixels: IntArray? = null

    private fun check(path: String): List<String> {
        pixels = null
        val failures = ArrayList<String>()
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(path)
            // no narration, no events: the drawings alone set the length (they end at 3 s, plus the tail)
            val seconds = (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L) / 1000.0
            if (Math.abs(seconds - 4.0) > 0.3) failures += "lasts $seconds s, expected 4"
            val frame = retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST)
                ?: return listOf("no frame at 1 s")
            pixels = IntArray(frame.width * frame.height).also { frame.getPixels(it, 0, frame.width, 0, 0, frame.width, frame.height) }
            fun at(x: Float, y: Float) = frame.getPixel((x * frame.width).toInt(), (y * frame.height).toInt())
            fun expect(label: String, x: Float, y: Float, r: Int, g: Int, b: Int) {
                val p = at(x, y)
                if (maxOf(Math.abs(Color.red(p) - r), Math.abs(Color.green(p) - g), Math.abs(Color.blue(p) - b)) > 40) {
                    failures += "$label at $x,$y is ${Integer.toHexString(p)}, expected $r,$g,$b"
                }
            }
            expect("fill", 0.27f, 0.27f, 255, 0, 0)
            expect("background", 0.27f, 0.55f, 0, 0, 0)
            expect("stroke arm", 0.7f, 0.22f, 128, 128, 128)
            expect("stroke crossing", 0.7f, 0.3f, 128, 128, 128)
            expect("revealed half", 0.25f, 0.75f, 255, 255, 255)
            expect("not yet revealed", 0.75f, 0.75f, 0, 0, 0)
        } finally {
            retriever.release()
        }
        return failures
    }

    @Test
    fun drawingsReachTheExportedFile() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(ctx.cacheDir, "smoke_path").apply { deleteRecursively(); mkdirs() }
        val canvasFailures = ArrayList<String>()
        try {
            val layers = listOf(
                path("back", "M0 0 L1 0 L1 1 L0 1 Z", fill = 0xFF000000L),
                path("box", "M0.1 0.1 L0.45 0.1 L0.45 0.45 L0.1 0.45 Z", fill = 0xFFFF0000L),
                path("cross", "M0.55 0.3 L0.9 0.3 M0.7 0.15 L0.7 0.45", stroke = 0x80FFFFFFL),
                path("line", "M0.1 0.75 L0.9 0.75", stroke = 0xFFFFFFFFL, reveal = listOf(0f, 2f))
            )
            val frames = HashMap<Backend, IntArray>()
            for (backend in listOf(Backend.CANVAS, Backend.GLES)) {
                val project = ProjectDef(
                    id = "smoke_path", projectName = "smoke_path_${backend.name.lowercase()}",
                    script = AnimScript(overlayLayers = layers),
                    exportSettings = ExportSettings(resolution = "360p", renderer = backend.name), lastModifiedMs = 0L
                )
                val exported = runBlocking { DiagnosticsRunner.exportFile(ctx, project, emptyList(), backend, dir) }
                val file = exported.path
                val failures = if (file == null) listOf("no file: ${exported.error}") else
                    runCatching { check(file) }.getOrElse { listOf("check failed: $it") }
                Log.i("SMOKE", "SMOKE|${backend.name} drawing|${if (failures.isEmpty()) "PASS" else "FAIL"}|${exported.elapsedMs} ms|" +
                    "error=${exported.error ?: "-"}|failures=${failures.joinToString(" ; ").ifEmpty { "-" }}|" +
                    "warnings=${exported.warnings.joinToString(" ; ").ifEmpty { "-" }}")
                if (backend == Backend.CANVAS) canvasFailures += failures
                pixels?.let { frames[backend] = it }
                pixels = null
                file?.let { File(it).delete() }
            }
            // G15: the two renderers agree on the whole frame, not only at the sampled points (information, like every GLES line)
            val a = frames[Backend.CANVAS]
            val b = frames[Backend.GLES]
            if (a != null && b != null && a.size == b.size) {
                var sum = 0L
                for (i in a.indices) {
                    sum += Math.abs(Color.red(a[i]) - Color.red(b[i])) + Math.abs(Color.green(a[i]) - Color.green(b[i])) +
                        Math.abs(Color.blue(a[i]) - Color.blue(b[i]))
                }
                val mean = sum / (3.0 * a.size)
                val ok = mean <= GlesAcceptance.MAX_MEAN_ABS_DIFF
                Log.i("SMOKE", "SMOKE|GLES drawing parity|${if (ok) "PASS" else "FAIL"}|0 ms|mean difference " +
                    "${"%.2f".format(mean)} of 255, limit ${GlesAcceptance.MAX_MEAN_ABS_DIFF}|-")
            }
        } finally {
            runCatching { dir.deleteRecursively() }
        }
        assertTrue("Canvas drawing export: $canvasFailures", canvasFailures.isEmpty())
    }
}
