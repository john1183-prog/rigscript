package com.example.engine

import android.media.MediaExtractor
import android.media.MediaFormat
import com.example.data.MediaItem
import java.io.File

/** What an imported file is (L4.4, L4.5): a picture with its shown size, a sound with its length, or a video. */
object MediaProbe {
    /** The library entry for [copy] (its id is given by the caller). Throws with a message fit for the user. */
    fun describe(copy: File, name: String): MediaItem {
        MediaImages.probe(copy.path)?.let { (w, h) ->
            return MediaItem(kind = MediaItem.IMAGE, name = name, filePath = copy.absolutePath, width = w, height = h)
        }
        val extractor = MediaExtractor()
        try {
            val opened = runCatching { extractor.setDataSource(copy.path) }.isSuccess
            var seconds = -1f
            var video: MediaFormat? = null
            var videoSeconds = 0f
            if (opened) for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") && video == null) {
                    video = format
                    if (format.containsKey(MediaFormat.KEY_DURATION))
                        videoSeconds = format.getLong(MediaFormat.KEY_DURATION) / 1_000_000f
                }
                if (mime.startsWith("audio/") && format.containsKey(MediaFormat.KEY_DURATION)) {
                    seconds = format.getLong(MediaFormat.KEY_DURATION) / 1_000_000f
                }
            }
            video?.let { return video(copy, name, it, videoSeconds, hasSound = seconds > 0f) }
            if (seconds <= 0f) throw IllegalArgumentException("it is not a picture, sound or video this phone can read")
            return MediaItem(kind = MediaItem.AUDIO, name = name, filePath = copy.absolutePath, durationSec = seconds)
        } finally {
            extractor.release()
        }
    }

    /** Decodes the first frame before the video is accepted, so a file this phone cannot play is refused at import. */
    private fun video(copy: File, name: String, format: MediaFormat, seconds: Float, hasSound: Boolean): MediaItem {
        val turned: Boolean
        val length: Float
        VideoStream(copy.path, PROBE_SIDE).use { stream ->
            stream.frame(0f)
            turned = stream.rotation == 90 || stream.rotation == 270
            // a container without a duration: the time of its last frame
            length = if (seconds > 0f) seconds else (stream.index.ptsUs.last() - stream.index.ptsUs.first()) / 1_000_000f
        }
        val width = format.getInteger(MediaFormat.KEY_WIDTH)
        val height = format.getInteger(MediaFormat.KEY_HEIGHT)
        return MediaItem(kind = MediaItem.VIDEO, name = name, filePath = copy.absolutePath,
            width = if (turned) height else width, height = if (turned) width else height,
            durationSec = length, hasSound = hasSound)
    }

    private const val PROBE_SIDE = 320
}
