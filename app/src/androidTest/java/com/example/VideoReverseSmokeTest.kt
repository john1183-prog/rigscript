package com.example

import android.graphics.Bitmap
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.data.AnimScript
import com.example.data.AppJson
import com.example.data.ExportSettings
import com.example.data.ProjectDef
import com.example.engine.DiagnosticsFixtures
import com.example.engine.StickFigureRig
import com.example.engine.TimelineCompiler
import com.example.engine.VideoExporter
import com.example.engine.VideoStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** P3: a video read backwards gives, frame for frame, the pictures it gives forwards (the decoder keeps frames then). */
@RunWith(AndroidJUnit4::class)
class VideoReverseSmokeTest {

    /** A coarse fingerprint of a picture: decoding the same frame twice gives the same one. */
    private fun print(bitmap: Bitmap): List<Int> =
        (0 until 24).flatMap { i -> (0 until 24).map { j -> bitmap.getPixel((i * bitmap.width) / 24, (j * bitmap.height) / 24) } }

    @Test
    fun readingBackwardsShowsTheSameFramesAsReadingForwards() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(ctx.cacheDir, "smoke_reverse").apply { deleteRecursively(); mkdirs() }
        val started = System.currentTimeMillis()
        val problems = ArrayList<String>()
        var detail = "-"
        try {
            val script = AppJson.storage.decodeFromString<AnimScript>(DiagnosticsFixtures.visualScriptJson())
            val keyframes = TimelineCompiler.compile(script) { StickFigureRig.BUILT_IN_POSE_INDEX[it] }
            val project = ProjectDef(id = "smoke_reverse", projectName = "smoke_reverse", script = script,
                exportSettings = ExportSettings(resolution = "720p", renderer = "CANVAS"), lastModifiedMs = 0L)
            val path = runBlocking {
                VideoExporter.export(ctx, project, keyframes, onProgress = { _, _ -> }, outputDir = dir)
            }.first().location

            val forward = ArrayList<List<Int>>()
            var count = 0
            VideoStream(path, 640).use { stream ->
                count = stream.index.count
                for (i in 0 until count) forward += print(stream.frame(i / 30f))
            }
            VideoStream(path, 640).use { stream ->
                var wrong = 0
                for (i in count - 1 downTo 0) if (print(stream.frame(i / 30f)) != forward[i]) wrong++
                if (wrong > 0) problems += "$wrong of $count frames differ read backwards"
                // and forwards again on the same stream, after keeping frames
                var again = 0
                for (i in 0 until count step 7) if (print(stream.frame(i / 30f)) != forward[i]) again++
                if (again > 0) problems += "$again frames differ read forwards again"
            }
            val distinct = forward.toSet().size
            detail = "$count frames, $distinct different pictures"
            if (distinct < 10) problems += "the clip hardly moves, the check proves little ($distinct pictures)"
        } catch (e: Exception) {
            problems += e.toString()
        } finally {
            dir.deleteRecursively()
        }
        Log.i("SMOKE", "SMOKE|CANVAS video reverse|${if (problems.isEmpty()) "PASS" else "FAIL"}|" +
            "${System.currentTimeMillis() - started} ms|error=-|failures=${problems.joinToString(" ; ").ifEmpty { "-" }}|warnings=$detail")
        assertTrue("video reverse: $problems", problems.isEmpty())
    }
}
