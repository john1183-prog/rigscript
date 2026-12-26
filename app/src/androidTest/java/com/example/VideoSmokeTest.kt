package com.example

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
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
import com.example.engine.VideoStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer

/**
 * Device smoke for video clips (L4.5). The clip is made by the app's own exporter so its content is known: a red and
 * blue split for the first second, green for the next, a tone during the second one. It is then imported (and once more
 * with a 90 degree rotation flag), read frame by frame with seeks both ways, and placed on a new timeline with a trim;
 * the exported file must show the right frame at the right time and play the clip's sound where the trim puts it.
 */
@RunWith(AndroidJUnit4::class)
class VideoSmokeTest {

    private fun colour(file: File, left: Int, right: Int) {
        // the app aligns export sizes to 16: a "360p" portrait video is 368 x 640
        val bitmap = Bitmap.createBitmap(368, 640, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(left)
        canvas.drawRect(184f, 0f, 368f, 640f, Paint().apply { color = right })
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun tone(file: File) {
        val rate = DiagnosticsFixtures.SAMPLE_RATE
        val samples = ShortArray(rate) { (12000 * Math.sin(2 * Math.PI * 440 * it / rate)).toInt().toShort() }
        file.writeBytes(DiagnosticsFixtures.wavBytes(samples))
    }

    private fun full(id: String, media: String, from: Float, to: Float, trim: Float = 0f) = OverlayLayer(
        id = id, type = "media", media = media, startSec = from, endSec = to, trimSec = trim, width = 1f, height = 1f,
        fit = "stretch", screenSpace = true, enterStyle = "none", exitStyle = "none")

    private fun export(dir: File, name: String, backend: Backend, layers: List<OverlayLayer>, media: List<MediaItem>) =
        runBlocking {
            DiagnosticsRunner.exportFile(
                InstrumentationRegistry.getInstrumentation().targetContext,
                ProjectDef(id = "smoke_video", projectName = name, script = AnimScript(overlayLayers = layers), media = media,
                    exportSettings = ExportSettings(resolution = "360p", renderer = backend.name), lastModifiedMs = 0L),
                emptyList(), backend, dir)
        }

    /** The same samples in a new file that says "turn me 90 degrees clockwise". */
    private fun turned(from: String, to: File) {
        val extractor = MediaExtractor()
        extractor.setDataSource(from)
        val muxer = MediaMuxer(to.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        muxer.setOrientationHint(90)
        val tracks = IntArray(extractor.trackCount) { muxer.addTrack(extractor.getTrackFormat(it)) }
        muxer.start()
        val buffer = ByteBuffer.allocate(1 shl 20)
        val info = MediaCodec.BufferInfo()
        for (i in tracks.indices) {
            extractor.selectTrack(i)
            extractor.seekTo(0L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            while (true) {
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                val key = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                info.set(0, size, extractor.sampleTime, key)
                muxer.writeSampleData(tracks[i], buffer, info)
                extractor.advance()
            }
            extractor.unselectTrack(i)
        }
        muxer.stop()
        muxer.release()
        extractor.release()
    }

    private fun name(c: Int) = when {
        Color.red(c) > 150 && Color.green(c) < 100 && Color.blue(c) < 100 -> "red"
        Color.green(c) > 150 && Color.red(c) < 100 && Color.blue(c) < 100 -> "green"
        Color.blue(c) > 150 && Color.red(c) < 100 && Color.green(c) < 100 -> "blue"
        else -> Integer.toHexString(c)
    }

    private fun sides(b: Bitmap) = name(b.getPixel(b.width / 4, b.height / 2)) + "/" + name(b.getPixel(b.width * 3 / 4, b.height / 2))
    private fun ends(b: Bitmap) = name(b.getPixel(b.width / 2, b.height / 4)) + "/" + name(b.getPixel(b.width / 2, b.height * 3 / 4))

    private fun rms(samples: ShortArray, from: Double, to: Double): Double {
        val a = (from * AudioMixer.MIX_SAMPLE_RATE).toInt() * 2
        val b = minOf((to * AudioMixer.MIX_SAMPLE_RATE).toInt() * 2, samples.size)
        if (b <= a) return 0.0
        var sum = 0.0
        for (i in a until b) sum += samples[i].toDouble() * samples[i]
        return Math.sqrt(sum / (b - a))
    }

    private fun report(name: String, failures: List<String>, more: String) {
        Log.i("SMOKE", "SMOKE|$name|${if (failures.isEmpty()) "PASS" else "FAIL"}|$more|" +
            "failures=${failures.joinToString(" ; ").ifEmpty { "-" }}")
    }

    /** Frames read directly: exact at the cut between frame 29 and 30, forwards, backwards and again. */
    private fun frames(clip: MediaItem, rotated: MediaItem, timing: StringBuilder): List<String> {
        val failures = ArrayList<String>()
        VideoStream(clip.filePath, 640).use { stream ->
            val cases = listOf(0.5f to "red/blue", 1.5f to "green/green", 29f / 30f to "red/blue", 1f to "green/green",
                0.2f to "red/blue", 1.9f to "green/green", 0f to "red/blue")
            val from = System.nanoTime()
            for ((at, expected) in cases) {
                val seen = sides(stream.frame(at))
                if (seen != expected) failures += "at $at s: $seen, expected $expected"
            }
            // every frame of the first second and a half in order, as an export asks for them
            val steady = System.nanoTime()
            for (n in 0 until 45) stream.frame(n / 30f)
            val last = sides(stream.frame(44 / 30f))
            if (last != "green/green") failures += "after playing through: $last"
            timing.append("seek ${(steady - from) / 7_000_000} ms, in order " +
                "${(System.nanoTime() - steady) / 45_000_000} ms a frame")
        }
        // turned clockwise, the left half of the portrait picture is the top half of a landscape one
        VideoStream(rotated.filePath, 640).use { stream ->
            val b = stream.frame(0.5f)
            if (b.width != 640 || b.height != 368 || ends(b) != "red/blue")
                failures += "rotated: ${b.width}x${b.height} ${ends(b)}, expected 640x368 red/blue (top/bottom)"
        }
        return failures
    }

    /** The placed clip: starts at 1 s of the new video, 0.5 s into the file. */
    private fun check(path: String): List<String> {
        val failures = ArrayList<String>()
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(path)
            val seconds = (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L) / 1000.0
            if (Math.abs(seconds - 4.0) > 0.3) failures += "lasts $seconds s, expected 4"
            for ((us, expected) in listOf(1_200_000L to "red/blue", 1_800_000L to "green/green")) {
                val frame = retriever.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST)
                val seen = frame?.let { sides(it) } ?: "no frame"
                if (seen != expected) failures += "at ${us / 1000} ms: $seen, expected $expected"
            }
        } finally {
            retriever.release()
        }
        val mix = AudioMixer.decodeForMix(path)
        // the tone sits 1 to 2 s into the file, so 1.5 to 2.5 s into the new video
        val before = rms(mix, 0.2, 1.35)
        val inside = rms(mix, 1.65, 2.35)
        val after = rms(mix, 2.7, 3.8)
        if (!(inside > 4000 && before < 500 && after < 500)) failures += "sound before/inside/after = $before / $inside / $after"
        return failures
    }

    /** Grey of one side at [us], or -1 when the pixel is not grey. */
    private fun grey(frame: Bitmap, x: Int): Int {
        val c = frame.getPixel(x, frame.height / 2)
        val values = listOf(Color.red(c), Color.green(c), Color.blue(c))
        return if (values.max() - values.min() > 14) -1 else values.average().toInt()
    }

    /** The clip at double speed with no colour (L4.7): 1.5 s of the video cover its 3 s. */
    private fun checkEdited(path: String): List<String> {
        val failures = ArrayList<String>()
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(path)
            // red, blue and green as grey are their Rec.709 luma: 54, 18 and 182
            for ((us, expected) in listOf(250_000L to (54 to 18), 750_000L to (182 to 182))) {
                val frame = retriever.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST)
                if (frame == null) { failures += "no frame at ${us / 1000} ms"; continue }
                val left = grey(frame, frame.width / 4)
                val right = grey(frame, frame.width * 3 / 4)
                if (Math.abs(left - expected.first) > 16 || Math.abs(right - expected.second) > 16)
                    failures += "at ${us / 1000} ms: grey $left/$right, expected ${expected.first}/${expected.second}"
            }
        } finally {
            retriever.release()
        }
        // the file's tone from 1 to 2 s is heard from 0.5 to 1 s
        val mix = AudioMixer.decodeForMix(path)
        val before = rms(mix, 0.1, 0.4)
        val inside = rms(mix, 0.6, 0.9)
        val after = rms(mix, 1.15, 2.0)
        if (!(inside > 4000 && before < 500 && after < 500)) failures += "sound before/inside/after = $before / $inside / $after"
        return failures
    }

    @Test
    fun anImportedVideoShowsItsFramesAndPlaysItsSound() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(ctx.cacheDir, "smoke_video").apply { deleteRecursively(); mkdirs() }
        val canvasFailures = ArrayList<String>()
        try {
            val split = File(dir, "split.png").also { colour(it, Color.RED, Color.BLUE) }
            val green = File(dir, "green.png").also { colour(it, Color.GREEN, Color.GREEN) }
            val wav = File(dir, "tone.wav").also { tone(it) }
            val parts = listOf(
                MediaProbe.describe(split, "split.png").copy(id = "split"),
                MediaProbe.describe(green, "green.png").copy(id = "green"),
                MediaProbe.describe(wav, "tone.wav").copy(id = "tone"))
            val made = export(dir, "smoke_video_source", Backend.CANVAS,
                listOf(full("a", "split", 0f, 1f), full("b", "green", 1f, 2f),
                    OverlayLayer(id = "c", type = "media", media = "tone", startSec = 1f, endSec = 2f)), parts)
            val source = made.path
            assertTrue("no source clip: ${made.error}", source != null)

            val clip = MediaProbe.describe(File(source!!), "clip.mp4").copy(id = "clip")
            val turnedFile = File(dir, "turned.mp4").also { turned(source, it) }
            val rotated = MediaProbe.describe(turnedFile, "turned.mp4").copy(id = "turned")
            val probe = ArrayList<String>()
            if (!(clip.kind == MediaItem.VIDEO && clip.width == 368 && clip.height == 640 && clip.hasSound &&
                    Math.abs(clip.durationSec - 3f) < 0.2f)) probe += "clip read as $clip"
            if (!(rotated.width == 640 && rotated.height == 368)) probe += "rotated read as ${rotated.width}x${rotated.height}"
            val timing = StringBuilder()
            val direct = probe + runCatching { frames(clip, rotated, timing) }.getOrElse { listOf("frames failed: $it") }
            report("CANVAS video frames", direct,
                "${clip.width}x${clip.height}, ${clip.durationSec} s, sound=${clip.hasSound}|$timing|-")
            canvasFailures += direct

            for (backend in listOf(Backend.CANVAS, Backend.GLES)) {
                val exported = export(dir, "smoke_video_${backend.name.lowercase()}", backend,
                    listOf(full("v", "clip", 1f, 3f, trim = 0.5f)), listOf(clip))
                val path = exported.path
                val failures = if (path == null) listOf("no file: ${exported.error}") else
                    runCatching { check(path) }.getOrElse { listOf("check failed: $it") }
                report("${backend.name} video", failures, "${exported.elapsedMs} ms|error=${exported.error ?: "-"}|" +
                    "warnings=${exported.warnings.joinToString(" ; ").ifEmpty { "-" }}")
                if (backend == Backend.CANVAS) canvasFailures += failures
                path?.let { File(it).delete() }

                val edited = export(dir, "smoke_video_edited_${backend.name.lowercase()}", backend,
                    listOf(full("e", "clip", 0f, 1.5f).copy(speed = 2f, saturation = 0f)), listOf(clip))
                val editedFailures = edited.path?.let { p -> runCatching { checkEdited(p) }.getOrElse { listOf("check failed: $it") } }
                    ?: listOf("no file: ${edited.error}")
                report("${backend.name} video edited", editedFailures, "${edited.elapsedMs} ms|error=${edited.error ?: "-"}|" +
                    "warnings=${edited.warnings.joinToString(" ; ").ifEmpty { "-" }}")
                if (backend == Backend.CANVAS) canvasFailures += editedFailures
                edited.path?.let { File(it).delete() }
            }
            File(source).delete()
        } finally {
            runCatching { dir.deleteRecursively() }
        }
        assertTrue("video clips: $canvasFailures", canvasFailures.isEmpty())
    }
}
