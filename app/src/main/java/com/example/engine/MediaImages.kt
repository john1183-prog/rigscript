package com.example.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import android.util.Log
import android.util.LruCache
import com.example.data.MediaItem
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Where a renderer gets the picture of a `media` layer: for a video, the frame [sourceSec] into the file, [stream]
 * naming the layers that show the same file time. Null means "draw nothing" (a sound, or not loaded yet).
 */
fun interface MediaBitmaps {
    fun bitmap(id: String?, sourceSec: Float, stream: Long): Bitmap?
}

/**
 * The pictures and video frames of one project (L4.4, L4.5). Pictures are decoded upright, at most [MAX_SIDE] pixels on
 * the long side, and kept in one cache of [CACHE_BYTES] shared by preview and export. Video frames come from
 * [VideoFrames], reduced by a whole factor when the file is at least twice [videoMaxSide]. An unknown id or an
 * unreadable file gives a labelled grey box, the same one in both renderers. [close] it when done: videos hold decoders.
 *
 * With [onLoaded] set (the preview) a picture that is not cached yet is decoded in the background and [onLoaded] is
 * called when it is there; without it (export) [bitmap] decodes on the calling thread, so no frame is ever missing one.
 */
class MediaImages(
    library: List<MediaItem>, private val onLoaded: (() -> Unit)? = null, videoMaxSide: Int = MAX_SIDE
) : MediaBitmaps, java.io.Closeable {
    private val items = library.associateBy { it.id }
    private val videos = VideoFrames(videoMaxSide, onLoaded)

    /** Videos that could not be decoded, as lines for the export's warnings. */
    fun problems(): List<String> = videos.problems()

    /** Gives the video decoders back; they are opened again when a frame is next asked for. */
    fun releaseDecoders() = videos.release()

    override fun close() = videos.close()

    override fun bitmap(id: String?, sourceSec: Float, stream: Long): Bitmap? {
        val item = items[id] ?: return placeholder(id ?: "?", "media")
        if (item.kind == MediaItem.VIDEO) {
            return videos.frame(item.filePath, sourceSec, stream)
                ?: if (videos.isBroken(item.filePath)) placeholder(item.id, "video") else null
        }
        if (item.kind != MediaItem.IMAGE) return null
        cache.get(item.filePath)?.let { return it }
        if (item.filePath in broken) return placeholder(item.id, "picture")
        val notify = onLoaded ?: return load(item) ?: placeholder(item.id, "picture")
        if (loading.add(item.filePath)) loader.execute {
            load(item)
            loading.remove(item.filePath)
            notify()
        }
        return null
    }

    private fun load(item: MediaItem): Bitmap? {
        val bitmap = try {
            decode(item.filePath)
        } catch (e: Throwable) {   // OutOfMemoryError too: one picture must not stop the video
            Log.e(TAG, "cannot decode ${item.filePath}", e)
            null
        }
        if (bitmap == null) broken.add(item.filePath) else cache.put(item.filePath, bitmap)
        return bitmap
    }

    companion object {
        private const val TAG = "MediaImages"
        const val MAX_SIDE = 2048
        private const val CACHE_BYTES = 64 * 1024 * 1024

        private val cache = object : LruCache<String, Bitmap>(CACHE_BYTES) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
        }
        private val broken: MutableSet<String> = ConcurrentHashMap.newKeySet()
        private val loading: MutableSet<String> = ConcurrentHashMap.newKeySet()
        private val placeholders = ConcurrentHashMap<String, Bitmap>()
        private val loader by lazy { Executors.newSingleThreadExecutor() }

        /** Width and height as the picture is shown (the camera's rotation applied), or null when it cannot be read. */
        fun probe(path: String): Pair<Int, Int>? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val turned = orientation(path) >= ExifInterface.ORIENTATION_TRANSPOSE
            return if (turned) bounds.outHeight to bounds.outWidth else bounds.outWidth to bounds.outHeight
        }

        private fun orientation(path: String): Int = runCatching {
            ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        private fun decode(path: String): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            val long = maxOf(bounds.outWidth, bounds.outHeight)
            if (long <= 0) return null
            val options = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                // powers of two first (cheap, little memory), then one exact scale below
                var sample = 1
                while (long / (sample * 2) >= MAX_SIDE) sample *= 2
                inSampleSize = sample
            }
            val raw = BitmapFactory.decodeFile(path, options) ?: return null
            val matrix = Matrix()
            val scale = MAX_SIDE.toFloat() / maxOf(raw.width, raw.height)
            if (scale < 1f) matrix.postScale(scale, scale)
            when (orientation(path)) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.postRotate(90f); matrix.postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.postRotate(270f); matrix.postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            }
            return if (matrix.isIdentity) raw else Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
        }

        private fun placeholder(label: String, what: String): Bitmap = placeholders.getOrPut("$what $label") {
            val bitmap = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.rgb(96, 96, 104))
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 24f; textAlign = Paint.Align.CENTER }
            canvas.drawText("missing $what", 160f, 80f, paint)
            canvas.drawText(label.take(24), 160f, 116f, paint)
            bitmap
        }
    }
}
