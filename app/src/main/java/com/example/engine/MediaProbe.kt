package com.example.engine

import android.media.MediaExtractor
import android.media.MediaFormat
import com.example.data.MediaItem
import java.io.File

/** What an imported file is (L4.4): a picture with its shown size, or a sound with its length. */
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
            var video = false
            if (opened) for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/")) video = true
                if (mime.startsWith("audio/") && format.containsKey(MediaFormat.KEY_DURATION)) {
                    seconds = format.getLong(MediaFormat.KEY_DURATION) / 1_000_000f
                }
            }
            if (video) throw IllegalArgumentException("video clips cannot be placed yet")
            if (seconds <= 0f) throw IllegalArgumentException("it is neither a picture nor a sound this phone can read")
            return MediaItem(kind = MediaItem.AUDIO, name = name, filePath = copy.absolutePath, durationSec = seconds)
        } finally {
            extractor.release()
        }
    }
}
