package com.example

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.media.MediaMetadataRetriever
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.opengl.GLUtils
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.data.AnimScript
import com.example.data.ProjectDef
import com.example.engine.StickFigureRig
import com.example.engine.TimelineCompiler
import com.example.engine.VideoExporter
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * L4.0 experiments (design note only, nothing here is product code): image decode, texture upload and video frame seek,
 * logged as SMOKE|l4 lines. An emulator with software GL: orders of magnitude, not device numbers.
 */
@RunWith(AndroidJUnit4::class)
class L4ProbeTest {

    private fun ms(block: () -> Unit): Long {
        val t = System.nanoTime()
        block()
        return (System.nanoTime() - t) / 1_000_000
    }

    private fun say(text: String) { Log.i("SMOKE", "SMOKE|l4|$text") }

    @Test
    fun imageDecodeAndUpload() {
        val src = Bitmap.createBitmap(4000, 3000, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(src)
        val paint = Paint()
        for (i in 0 until 3000) {
            paint.color = -0x1000000 or (i * 7919)
            canvas.drawCircle((i * 131 % 4000).toFloat(), (i * 71 % 3000).toFloat(), 60f, paint)
        }
        val jpeg = ByteArrayOutputStream().also { src.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        src.recycle()
        for (sample in intArrayOf(1, 2, 4)) {
            var bytes = 0
            val t = ms {
                val b = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inSampleSize = sample })
                bytes = b.byteCount
                b.recycle()
            }
            say("decode 12MP jpeg ${jpeg.size / 1024}KB sample=$sample: ${t}ms, ${bytes / 1_048_576}MB")
        }
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val v = IntArray(2)
        EGL14.eglInitialize(display, v, 0, v, 1)
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        EGL14.eglChooseConfig(display, intArrayOf(EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE), 0, configs, 0, 1, count, 0)
        val context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        val surface = EGL14.eglCreatePbufferSurface(display, configs[0], intArrayOf(EGL14.EGL_WIDTH, 16, EGL14.EGL_HEIGHT, 16, EGL14.EGL_NONE), 0)
        EGL14.eglMakeCurrent(display, surface, surface, context)
        for (size in intArrayOf(512, 1024, 2048)) {
            val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val tex = IntArray(1)
            GLES20.glGenTextures(1, tex, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[0])
            val t = ms { GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, b, 0); GLES20.glFinish() }
            say("texture upload ${size}x$size: ${t}ms")
            GLES20.glDeleteTextures(1, tex, 0)
            b.recycle()
        }
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, surface)
        EGL14.eglDestroyContext(display, context)
    }

    @Test
    fun videoSeek() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(ctx.cacheDir, "l4").apply { deleteRecursively(); mkdirs() }
        try {
            val project = ProjectDef(id = "l4", lastModifiedMs = 0L, script = AnimScript.DEMO)
            val keys = TimelineCompiler.compile(project.script) { StickFigureRig.BUILT_IN_POSE_INDEX[it] }
            VideoExporter.export(ctx, project, keys, onProgress = { _, _ -> }, outputDir = dir)
            val file = dir.listFiles()!!.first { it.name.endsWith(".mp4") }
            val r = MediaMetadataRetriever()
            r.setDataSource(file.absolutePath)
            val length = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()
            val size = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH) + "x" + r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            val random = java.util.Random(1)
            val closest = (0 until 12).map { ms { r.getFrameAtTime(random.nextInt(length.toInt()) * 1000L, MediaMetadataRetriever.OPTION_CLOSEST)?.recycle() } }.sorted()
            val inOrder = (0 until 12).map { i -> ms { r.getFrameAtTime(1_000_000L + i * 33_333L, MediaMetadataRetriever.OPTION_CLOSEST)?.recycle() } }.sorted()
            r.release()
            say("video $size ${length}ms: random frame median ${closest[6]}ms max ${closest.last()}ms; consecutive frames median ${inOrder[6]}ms")
        } finally {
            dir.deleteRecursively()
        }
        Unit
    }
}
