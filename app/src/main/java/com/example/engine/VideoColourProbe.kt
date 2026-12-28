package com.example.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.util.Log
import android.view.Surface
import java.util.Locale

/**
 * P1: which way of getting a drawn frame into the encoder is faster here, its input surface (GPU) or NV12 made in Kotlin
 * (CPU)? It depends on the machine: the CI emulator is faster with the CPU. Each path encodes the same few frames once per
 * frame size, timed to the end of the stream, and the answer is remembered. NOT device-tested.
 */
internal object VideoColourProbe {

    private const val TAG = "VideoColourProbe"
    private const val PREFS = "export_speed"
    private const val FRAMES = 14

    fun preferGpu(context: Context, width: Int, height: Int, fps: Int, bitrate: Int): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = key(width, height)
        if (prefs.contains(key)) return prefs.getBoolean(key, false)
        val frame = testFrame(width, height)
        val cpu = runCatching { millisPerFrame(frame, fps, bitrate, gpu = false) }
        val gpu = runCatching { millisPerFrame(frame, fps, bitrate, gpu = true) }
        frame.recycle()
        val choice = gpu.isSuccess && (cpu.isFailure || gpu.getOrThrow() < cpu.getOrThrow())
        Log.i(TAG, "colour path for ${width}x$height: gpu ${gpu.fold({ "%.1f ms".format(it) }, { "failed: ${it.message}" })}, " +
            "cpu ${cpu.fold({ "%.1f ms".format(it) }, { "failed: ${it.message}" })} -> ${if (choice) "GPU" else "CPU"}")
        fun ms(r: Result<Double>) = r.fold({ String.format(Locale.ROOT, "%.1f", it) }, { "failed" })
        if (gpu.isSuccess || cpu.isSuccess) {
            prefs.edit().putBoolean(key, choice).putString("${key}_ms", "gpu ${ms(gpu)}, cpu ${ms(cpu)} ms").apply()
        }
        return choice
    }

    /** What both paths measured for this size, for the export log; null before any measurement. */
    fun measured(context: Context, width: Int, height: Int): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("${key(width, height)}_ms", null)

    /** A real export's GPU input failed: use the CPU path for this size from now on. */
    fun gpuFailed(context: Context, width: Int, height: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(key(width, height), false).apply()
    }

    private fun key(width: Int, height: Int) = "gpu_${width}x$height"

    private fun testFrame(width: Int, height: Int): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            val canvas = Canvas(it)
            canvas.drawPaint(Paint().apply {
                shader = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(), Color.rgb(26, 26, 46), Color.rgb(122, 75, 42),
                    Shader.TileMode.CLAMP)
            })
            val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLUE; strokeWidth = width * 0.05f; strokeCap = Paint.Cap.ROUND }
            for (i in 0 until 8) canvas.drawLine(width * 0.1f, height * (0.1f + 0.1f * i), width * 0.9f, height * (0.2f + 0.08f * i), ink)
        }

    private fun millisPerFrame(frame: Bitmap, fps: Int, bitrate: Int, gpu: Boolean): Double {
        val width = frame.width
        val height = frame.height
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, if (gpu) MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
                else MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        var surface: Surface? = null
        var writer: VideoSurfaceWriter? = null
        try {
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            if (gpu) surface = encoder.createInputSurface()
            encoder.start()
            val info = MediaCodec.BufferInfo()
            var ended = false
            fun drain(waitUs: Long) {
                while (true) {
                    val index = encoder.dequeueOutputBuffer(info, waitUs)
                    if (index >= 0) {
                        encoder.releaseOutputBuffer(index, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) ended = true
                    } else if (index != MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) return
                }
            }
            fun queue(data: ByteArray?, pts: Long, flags: Int) {
                var tries = 0
                while (true) {
                    val index = encoder.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        val buffer = encoder.getInputBuffer(index)!!
                        buffer.clear()
                        if (data != null) buffer.put(data)
                        encoder.queueInputBuffer(index, 0, data?.size ?: 0, pts, flags)
                        return
                    }
                    drain(0)
                    check(++tries < 500) { "the encoder takes no input" }
                }
            }
            val pixels = IntArray(if (gpu) 0 else width * height)
            val nv12 = ByteArray(if (gpu) 0 else width * height * 3 / 2)
            if (gpu) writer = VideoSurfaceWriter(listOf(surface!!), listOf(width to height)).also { it.init() }
            val start = System.nanoTime()
            for (i in 0 until FRAMES) {
                val pts = i * 1_000_000L / fps
                val w = writer
                if (w != null) {
                    w.await(w.submit(0, frame, pts * 1000) { drain(0) })
                } else {
                    frame.getPixels(pixels, 0, width, 0, 0, width, height)
                    VideoExporter.argbToNV12(pixels, width, height, nv12)
                    queue(nv12, pts, 0)
                    drain(0)
                }
            }
            if (writer != null) encoder.signalEndOfInputStream() else queue(null, FRAMES * 1_000_000L / fps, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            val deadline = System.nanoTime() + 5_000_000_000L
            while (!ended && System.nanoTime() < deadline) drain(10_000)
            check(ended) { "no end of stream" }
            return (System.nanoTime() - start) / 1e6 / FRAMES
        } finally {
            writer?.release()
            runCatching { encoder.stop() }
            runCatching { encoder.release() }
            runCatching { surface?.release() }
        }
    }
}
