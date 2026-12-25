package com.example

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.MediaMetadataRetriever
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.data.AnimScript
import com.example.data.ExportSettings
import com.example.data.MediaItem
import com.example.data.OverlayLayer
import com.example.data.ProjectDef
import com.example.engine.AudioMixer
import com.example.engine.Backend
import com.example.engine.DiagnosticsFixtures
import com.example.engine.DiagnosticsRunner
import com.example.engine.MediaProbe
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Device smoke for imported media (L4.4): a generated PNG and WAV are read by the app's own probe, placed on the
 * timeline with nothing else in the script, exported on the real exporters, and the file is checked: it lasts as long as
 * the media, the picture's colours are where they belong, and the sound is heard only inside its window.
 */
@RunWith(AndroidJUnit4::class)
class MediaSmokeTest {

    private fun picture(file: File) {
        val bitmap = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.RED)
        canvas.drawRect(200f, 0f, 400f, 200f, Paint().apply { color = Color.BLUE })
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun tone(file: File) {
        val rate = DiagnosticsFixtures.SAMPLE_RATE
        val samples = ShortArray(rate * 2) { (12000 * Math.sin(2 * Math.PI * 440 * it / rate)).toInt().toShort() }
        file.writeBytes(DiagnosticsFixtures.wavBytes(samples))
    }

    /** Root mean square of the mix between [from] and [to] seconds. */
    private fun rms(samples: ShortArray, from: Double, to: Double): Double {
        val a = (from * AudioMixer.MIX_SAMPLE_RATE).toInt() * 2
        val b = minOf((to * AudioMixer.MIX_SAMPLE_RATE).toInt() * 2, samples.size)
        if (b <= a) return 0.0
        var sum = 0.0
        for (i in a until b) sum += samples[i].toDouble() * samples[i]
        return Math.sqrt(sum / (b - a))
    }

    private fun check(path: String): List<String> {
        val failures = ArrayList<String>()
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(path)
            val seconds = (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L) / 1000.0
            if (Math.abs(seconds - 4.0) > 0.3) failures += "lasts $seconds s, expected 4 (media ends at 3, plus the tail)"
            val frame = retriever.getFrameAtTime(1_500_000L, MediaMetadataRetriever.OPTION_CLOSEST)
            if (frame == null) failures += "no frame at 1.5 s" else {
                val left = frame.getPixel(frame.width / 4, frame.height / 2)
                val right = frame.getPixel(frame.width * 3 / 4, frame.height / 2)
                if (!(Color.red(left) > 150 && Color.blue(left) < 100)) failures += "left is not red: ${Integer.toHexString(left)}"
                if (!(Color.blue(right) > 150 && Color.red(right) < 100)) failures += "right is not blue: ${Integer.toHexString(right)}"
            }
        } finally {
            retriever.release()
        }
        val mix = AudioMixer.decodeForMix(path)
        val before = rms(mix, 0.2, 0.8)
        val inside = rms(mix, 1.2, 1.8)
        val after = rms(mix, 2.4, 3.6)
        if (!(inside > 4000 && before < 400 && after < 400)) failures += "sound before/inside/after = $before / $inside / $after"
        return failures
    }

    @Test
    fun importedPictureAndSoundReachTheExportedFile() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(ctx.cacheDir, "smoke_media").apply { deleteRecursively(); mkdirs() }
        val canvasFailures = ArrayList<String>()
        try {
            val png = File(dir, "split.png").also { picture(it) }
            val wav = File(dir, "tone.wav").also { tone(it) }
            val image = MediaProbe.describe(png, "split.png").copy(id = "split")
            val sound = MediaProbe.describe(wav, "tone.wav").copy(id = "tone")
            assertTrue("probe: $image $sound", image.width == 400 && image.height == 200 &&
                sound.kind == MediaItem.AUDIO && Math.abs(sound.durationSec - 2f) < 0.1f)
            val layers = listOf(
                OverlayLayer(id = "bg", type = "media", media = "split", startSec = 0f, endSec = 3f, width = 1f, height = 1f,
                    fit = "stretch", screenSpace = true, enterStyle = "none", exitStyle = "none"),
                OverlayLayer(id = "beep", type = "media", media = "tone", startSec = 1f, endSec = 2f)
            )
            for (backend in listOf(Backend.CANVAS, Backend.GLES)) {
                val project = ProjectDef(
                    id = "smoke_media", projectName = "smoke_media_${backend.name.lowercase()}",
                    script = AnimScript(overlayLayers = layers), media = listOf(image, sound),
                    exportSettings = ExportSettings(resolution = "360p", renderer = backend.name), lastModifiedMs = 0L
                )
                val exported = runBlocking { DiagnosticsRunner.exportFile(ctx, project, emptyList(), backend, dir) }
                val path = exported.path
                val failures = if (path == null) listOf("no file: ${exported.error}") else
                    runCatching { check(path) }.getOrElse { listOf("check failed: $it") }
                Log.i("SMOKE", "SMOKE|${backend.name} media|${if (failures.isEmpty()) "PASS" else "FAIL"}|${exported.elapsedMs} ms|" +
                    "error=${exported.error ?: "-"}|failures=${failures.joinToString(" ; ").ifEmpty { "-" }}|" +
                    "warnings=${exported.warnings.joinToString(" ; ").ifEmpty { "-" }}")
                if (backend == Backend.CANVAS) canvasFailures += failures
                path?.let { File(it).delete() }
            }
        } finally {
            runCatching { dir.deleteRecursively() }
        }
        assertTrue("Canvas media export: $canvasFailures", canvasFailures.isEmpty())
    }
}
