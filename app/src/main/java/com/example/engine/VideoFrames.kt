package com.example.engine

import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.util.Log
import com.example.engine.media.MediaRules
import com.example.engine.media.VideoFrameIndex
import com.example.engine.media.YuvToArgb
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One open video file (L4.5): any frame of it as an upright ARGB bitmap. Which frame shows when, and whether to seek,
 * is decided by [VideoFrameIndex] from the file's own index; only the frame that is wanted is converted. Frames passed
 * on the way are decoded and dropped. Not thread safe: one thread at a time.
 *
 * [buffers] bitmaps are written in turn, so with 1 the returned bitmap is overwritten by the next call, and with 3 the
 * preview can still be drawing the one before.
 */
class VideoStream(private val path: String, private val maxSide: Int, buffers: Int = 1) : Closeable {
    private val extractor = MediaExtractor()
    private var codec: MediaCodec? = null
    private val format: MediaFormat
    val index: VideoFrameIndex
    /** Degrees clockwise the stored picture has to be turned to stand upright. */
    val rotation: Int

    private val bitmaps = arrayOfNulls<Bitmap>(buffers.coerceAtLeast(1))
    private var front = 0
    private var current = -1
    private var fed = false
    private var inputDone = false
    /** The decoder has given its last output: it gives no more until a seek flushes it. */
    private var ended = false
    private var standard = 0
    private var fullRange = false
    private var pixels: IntArray? = null
    /** The frame the decoder gave last, -1 when unknown; unlike [current], not moved by showing a kept frame. */
    private var decoded = -1
    private var scratch: Planes? = null
    /**
     * Frames kept while going backwards (P3): one decode pass from a sync frame then serves several earlier frames, so a
     * reversed clip does not decode its whole group of pictures for every frame it shows.
     */
    private val kept = HashMap<Int, Planes>()
    private val spare = ArrayList<Planes>()

    /** A decoded frame copied out of the decoder, still in YUV (much smaller than the picture it becomes). */
    private class Planes(
        val y: ByteArray, val yRow: Int, val u: ByteArray, val uRow: Int, val uPixel: Int,
        val v: ByteArray, val vRow: Int, val vPixel: Int, val left: Int, val top: Int, val width: Int, val height: Int
    )
    private val info = MediaCodec.BufferInfo()

    init {
        try {
            extractor.setDataSource(path)
            var track = -1
            var found: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) { track = i; found = f; break }
            }
            require(found != null) { "there is no picture track" }
            format = found
            extractor.selectTrack(track)
            index = scan()
            require(index.count > 0) { "the video has no frames" }
            rotation = rotationOf(path)
            readColour(format)
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    /** The times and sync flags of all frames, from the container's index: nothing is decoded. */
    private fun scan(): VideoFrameIndex {
        var times = LongArray(1024)
        var sync = BooleanArray(1024)
        var n = 0
        while (extractor.sampleTrackIndex >= 0) {
            if (n == times.size) { times = times.copyOf(n * 2); sync = sync.copyOf(n * 2) }
            times[n] = extractor.sampleTime
            sync[n] = extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
            n++
            if (!extractor.advance()) break
        }
        extractor.seekTo(0L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        return VideoFrameIndex.of(times, sync, n)
    }

    /** The frame that shows [sourceSec] into the file. Throws when the file cannot be decoded. */
    fun frame(sourceSec: Float): Bitmap {
        val wanted = index.indexAt(sourceSec)
        if (wanted != current) {
            val saved = kept[wanted]
            if (saved != null) {
                render(saved)
                current = wanted
            } else decode(wanted)
        }
        return bitmaps[front] ?: throw IllegalStateException("no frame could be decoded")
    }

    /** How many frames may be kept: an eighth of the app's memory limit, at most 96 MB, at 2 bytes a pixel. */
    private fun keepCount(): Int {
        val w = if (format.containsKey(MediaFormat.KEY_WIDTH)) format.getInteger(MediaFormat.KEY_WIDTH) else 1920
        val h = if (format.containsKey(MediaFormat.KEY_HEIGHT)) format.getInteger(MediaFormat.KEY_HEIGHT) else 1080
        val budget = minOf(Runtime.getRuntime().maxMemory() / 8, 96L shl 20)
        return (budget / (2L * w * h).coerceAtLeast(1)).toInt().coerceIn(1, 40)
    }

    /** The frame a decoder output time belongs to. */
    private fun frameAt(ptsUs: Long): Int {
        val i = index.ptsUs.binarySearch(ptsUs + HALF_MS_US)
        return (if (i >= 0) i else -i - 2).coerceIn(0, index.count - 1)
    }

    private fun decode(wanted: Int) {
        val decoder = codec ?: throw IllegalStateException("the video is closed")
        val backwards = current >= 0 && wanted < current
        val keepFrom = if (backwards) maxOf(0, wanted - keepCount() + 1) else wanted
        spare.addAll(kept.values)
        kept.clear()
        if (!backwards) spare.clear()      // going forwards again: give the memory back
        val seek = index.seekFrom(if (ended) -1 else decoded, wanted)
        if (seek >= 0) {
            extractor.seekTo(index.ptsUs[seek], MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            if (fed) decoder.flush()
            fed = false
            inputDone = false
            ended = false
        }
        current = -1     // until the wanted frame is here, a failure leaves the position unknown
        decoded = -1
        val target = index.ptsUs[wanted]
        var lastProgress = System.nanoTime()
        while (true) {
            if (!inputDone) {
                val i = decoder.dequeueInputBuffer(WAIT_US)
                if (i >= 0) {
                    val size = extractor.readSampleData(decoder.getInputBuffer(i)!!, 0)
                    if (size < 0) {
                        decoder.queueInputBuffer(i, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        decoder.queueInputBuffer(i, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                    fed = true
                }
            }
            val o = decoder.dequeueOutputBuffer(info, WAIT_US)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) readColour(decoder.outputFormat)
            if (o >= 0) {
                lastProgress = System.nanoTime()
                val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                val here = info.size > 0 && (info.presentationTimeUs >= target - HALF_MS_US || end)
                val keeping = !here && backwards && info.size > 0 && info.presentationTimeUs >= index.ptsUs[keepFrom] - HALF_MS_US
                try {
                    if (here) {
                        val planes = read(decoder, o, scratch)
                        scratch = planes
                        render(planes)
                    } else if (keeping) {
                        try {
                            kept[frameAt(info.presentationTimeUs)] = read(decoder, o, spare.removeLastOrNull())
                        } catch (e: OutOfMemoryError) {   // keeping is only speed: without it the frame is decoded again
                            kept.clear()
                            spare.clear()
                        }
                    }
                } finally {
                    decoder.releaseOutputBuffer(o, false)
                }
                if (end) ended = true
                if (here) {
                    current = wanted
                    decoded = wanted
                    return
                }
                if (end) {
                    // the file stops before its index says: hold what there is, do not decode the tail again every frame
                    if (bitmaps[front] != null) current = wanted
                    return
                }
            }
            check(System.nanoTime() - lastProgress < STALL_NANOS) { "the video decoder gave no frame for 10 seconds" }
        }
    }

    /** Copies output [outputIndex] out of the decoder, into [reuse]'s arrays when they are big enough. */
    private fun read(decoder: MediaCodec, outputIndex: Int, reuse: Planes?): Planes {
        val image: Image = decoder.getOutputImage(outputIndex)
            ?: throw IllegalStateException("the decoder gives no readable picture")
        image.use {
            require(it.format == ImageFormat.YUV_420_888) { "unsupported picture format ${it.format}" }
            val crop = it.cropRect
            val planes = it.planes
            return Planes(
                copy(planes[0], reuse?.y), planes[0].rowStride,
                copy(planes[1], reuse?.u), planes[1].rowStride, planes[1].pixelStride,
                copy(planes[2], reuse?.v), planes[2].rowStride, planes[2].pixelStride,
                crop.left, crop.top, crop.width(), crop.height()
            )
        }
    }

    /** Turns [p] into the next bitmap, upright and reduced to the size asked for. */
    private fun render(p: Planes) {
        val step = YuvToArgb.stepFor(p.width, p.height, maxSide)
        val w = p.width / step
        val h = p.height / step
        val turned = rotation == 90 || rotation == 270
        val outW = if (turned) h else w
        val outH = if (turned) w else h
        var argb = pixels
        if (argb == null || argb.size < outW * outH) argb = IntArray(outW * outH).also { a -> pixels = a }
        YuvToArgb.convert(
            p.y, p.yRow, p.u, p.uRow, p.uPixel, p.v, p.vRow, p.vPixel, p.left, p.top, p.width, p.height, step, rotation,
            YuvToArgb.matrix(standard, fullRange, minOf(p.width, p.height)), argb
        )
        val next = (front + 1) % bitmaps.size
        var bitmap = bitmaps[next]
        if (bitmap == null || bitmap.width != outW || bitmap.height != outH) {
            bitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            bitmaps[next] = bitmap
        }
        bitmap.setPixels(argb, 0, outW, 0, 0, outW, outH)
        front = next
    }

    private fun copy(plane: Image.Plane, into: ByteArray?): ByteArray {
        val buffer = plane.buffer
        val size = buffer.remaining()
        val bytes = if (into != null && into.size >= size) into else ByteArray(size)
        buffer.get(bytes, 0, size)
        return bytes
    }

    private fun readColour(f: MediaFormat) {
        if (f.containsKey(MediaFormat.KEY_COLOR_STANDARD)) standard = f.getInteger(MediaFormat.KEY_COLOR_STANDARD)
        if (f.containsKey(MediaFormat.KEY_COLOR_RANGE))
            fullRange = f.getInteger(MediaFormat.KEY_COLOR_RANGE) == MediaFormat.COLOR_RANGE_FULL
    }

    override fun close() {
        codec?.let { c ->
            runCatching { c.stop() }
            runCatching { c.release() }
        }
        codec = null
        runCatching { extractor.release() }
    }

    companion object {
        private const val WAIT_US = 5_000L
        private const val HALF_MS_US = 500L
        private const val STALL_NANOS = 10_000_000_000L

        fun rotationOf(path: String): Int {
            val retriever = MediaMetadataRetriever()
            return try {
                retriever.setDataSource(path)
                YuvToArgb.turn(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0)
            } catch (e: Exception) {
                0
            } finally {
                runCatching { retriever.release() }
            }
        }
    }
}

/**
 * The open videos of one [MediaImages]. Without [onFrame] (export) a call returns exactly the frame asked for, on the
 * calling thread. With it (preview) decoding runs on its own thread and a call returns the newest frame there is, which
 * may be a little behind while playing or scrubbing. At most [MediaRules.MAX_VIDEOS_AT_ONCE] decoders stay open; more
 * videos at once still show correctly, each reopening its file, which is slow.
 */
class VideoFrames(private val maxSide: Int, private val onFrame: (() -> Unit)?) : Closeable {
    private data class Key(val path: String, val stream: Long)

    private class Slot {
        @Volatile var wanted = 0f
        /** The file time [shown] was made for: behind [wanted] until the decode thread catches up. */
        @Volatile var done = Float.NaN
        @Volatile var shown: Bitmap? = null
        val busy = AtomicBoolean(false)
    }

    /** Least recently used first. Export: the caller's thread. Preview: the decode thread only. */
    private val open = LinkedHashMap<Key, VideoStream>(8, 0.75f, true)
    private val slots = ConcurrentHashMap<Key, Slot>()
    private val broken = ConcurrentHashMap<String, String>()
    private val worker = lazy { Executors.newSingleThreadExecutor() }
    @Volatile private var closed = false

    fun isBroken(path: String): Boolean = broken.containsKey(path)

    /** One line per file that could not be decoded, for the export's warnings. */
    fun problems(): List<String> = broken.entries.map {
        "The video '${it.key.substringAfterLast('/')}' could not be decoded (${it.value})."
    }

    fun frame(path: String, sourceSec: Float, stream: Long): Bitmap? {
        if (closed || broken.containsKey(path)) return null
        val key = Key(path, stream)
        val notify = onFrame ?: return decode(key, sourceSec)
        val slot = slots.getOrPut(key) { Slot() }
        slot.wanted = sourceSec
        if (slot.done != sourceSec && slot.busy.compareAndSet(false, true)) runCatching {
            worker.value.execute {
                val at = slot.wanted
                val bitmap = decode(key, at)
                if (bitmap != null) slot.shown = bitmap
                slot.done = at
                slot.busy.set(false)
                notify()
            }
        }.onFailure { slot.busy.set(false) }
        return slot.shown
    }

    private fun decode(key: Key, sourceSec: Float): Bitmap? = try {
        var stream = open[key]
        if (stream == null) {
            val oldest = open.entries.iterator()
            while (open.size >= MediaRules.MAX_VIDEOS_AT_ONCE && oldest.hasNext()) {
                oldest.next().value.close()
                oldest.remove()
            }
            stream = VideoStream(key.path, maxSide, if (onFrame == null) 1 else 3)
            open[key] = stream
        }
        stream.frame(sourceSec)
    } catch (e: Throwable) {   // OutOfMemoryError too: one video must not stop the rest
        Log.e(TAG, "cannot decode ${key.path}", e)
        broken[key.path] = e.message ?: e.javaClass.simpleName
        open.remove(key)?.close()
        null
    }

    private fun closeOpen() {
        for (stream in open.values) stream.close()
        open.clear()
    }

    /** Gives the decoders back (the preview left the screen). The next call opens them again. */
    fun release() {
        if (onFrame == null) closeOpen()
        else if (worker.isInitialized()) runCatching { worker.value.execute { closeOpen() } }
    }

    override fun close() {
        closed = true
        release()
        if (worker.isInitialized()) worker.value.shutdown()
    }

    private companion object {
        const val TAG = "VideoFrames"
    }
}
