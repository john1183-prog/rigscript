package com.example

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.MediaMetadataRetriever
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.engine.media.SoundDriveProvider
import com.example.engine.AmplitudeAnalyzer
import com.example.data.AudioReactEntry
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
            // L4.7b: at 0.72 of the width the bar is there only while the tone is heard
            fun white(seconds: Double): Boolean {
                val at = retriever.getFrameAtTime((seconds * 1_000_000).toLong(), MediaMetadataRetriever.OPTION_CLOSEST) ?: return false
                val p = at.getPixel(at.width * 72 / 100, at.height / 10)
                return Color.red(p) > 180 && Color.green(p) > 180 && Color.blue(p) > 180
            }
            if (!white(1.5)) failures += "the bar did not widen while the tone played"
            if (white(0.5) || white(2.5)) failures += "the bar is wide with no sound"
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

    /** L4.7b: an imported sound analysed as a voice moves the mouth like the same file analysed as the narration. */
    @Test
    fun aDrivingSoundIsHeardLikeANarration() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(ctx.cacheDir, "smoke_drive").apply { deleteRecursively(); mkdirs() }
        try {
            // syllable-like swells, so that the envelope and the mouth classes have something to differ on
            val rate = DiagnosticsFixtures.SAMPLE_RATE
            val speech = ShortArray(rate * 2) {
                val t = it.toDouble() / rate
                (12000 * (0.05 + 0.95 * Math.abs(Math.sin(2 * Math.PI * 1.7 * t))) * Math.sin(2 * Math.PI * 220 * t)).toInt().toShort()
            }
            val wav = File(dir, "tone.wav").also { it.writeBytes(DiagnosticsFixtures.wavBytes(speech)) }
            val sound = MediaProbe.describe(wav, "tone.wav").copy(id = "tone")
            val layer = OverlayLayer(id = "v", type = "media", media = "tone", startSec = 0f, endSec = 2f, drives = "narration")
            val project = ProjectDef(id = "smoke_drive", script = AnimScript(overlayLayers = listOf(layer)),
                media = listOf(sound), lastModifiedMs = 0L)
            val narration = runBlocking { AmplitudeAnalyzer.analyze(wav.absolutePath) }
            val drive = runBlocking { SoundDriveProvider.ensureOrNull(project) }
            val voice = drive?.envelope ?: FloatArray(0)
            val frames = 3 until 57
            val apart = if (voice.size < 60 || narration.envelope.size < 60) 1f else
                frames.maxOf { Math.abs(voice[it] - narration.envelope[it]) }
            val differing = if (drive == null || voice.size < 60) frames.count() else frames.count { drive.mouthShapes[it] != narration.mouthShapes[it] }
            // a frame on a class boundary may fall on either side after resampling
            val classes = differing <= 3
            val ok = apart < 0.03f && classes
            Log.i("SMOKE", "SMOKE|CANVAS drive parity|${if (ok) "PASS" else "FAIL"}|0 ms|narration=${narration.envelope.size} " +
                "voice=${voice.size} apart=$apart differing=$differing|-")
            assertTrue("drive against narration: apart=$apart differing=$differing", ok)
        } finally {
            runCatching { dir.deleteRecursively() }
        }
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
                OverlayLayer(id = "beep", type = "media", media = "tone", startSec = 1f, endSec = 2f, drives = "narration"),
                // L4.7b: a white bar that widens from 0.2 to 0.6 of the frame while it hears the tone
                OverlayLayer(id = "bar", type = "shape", shape = "rect", color = 0xFFFFFFFFL, x = 0.5f, y = 0.1f,
                    width = 0.2f, height = 0.04f, startSec = 0f, endSec = 3f, screenSpace = true, enterStyle = "none",
                    exitStyle = "none", audioReact = listOf(AudioReactEntry(prop = "width", amount = 0.4f)))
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
