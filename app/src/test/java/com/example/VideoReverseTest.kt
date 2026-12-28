package com.example

import com.example.data.MediaItem
import com.example.data.OverlayLayer
import com.example.engine.media.MediaCues
import com.example.engine.media.VideoClock
import com.example.engine.media.VideoFrameIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Video played backwards (P3): the frames of the reversed layer are the forward layer's, in the opposite order. */
class VideoReverseTest {

    private val file = VideoFrameIndex.of(LongArray(90) { it * 1_000_000L / 30 }, BooleanArray(90) { it % 30 == 0 })

    /** The file frame shown at each of the layer's output frames (30 a second). */
    private fun shown(start: Float, end: Float, trim: Float, speed: Float, reverse: Boolean): List<Int> {
        val count = Math.round((end - start) * 30)
        return (0 until count).map { file.indexAt(VideoClock.sourceSec(start + it / 30f, start, trim, speed, reverse, end)) }
    }

    @Test
    fun aReversedClipMatchesFrameForFrame() {
        val forward = shown(1f, 3f, 0.5f, 1f, false)
        assertEquals((15 until 75).toList(), forward)
        assertEquals(forward.reversed(), shown(1f, 3f, 0.5f, 1f, true))
    }

    @Test
    fun slowedDownItStillMirrors() {
        val forward = shown(0f, 2f, 1f, 0.5f, false)
        assertEquals(forward.reversed(), shown(0f, 2f, 1f, 0.5f, true))
    }

    @Test
    fun aFileThatEndsEarlyHoldsItsLastFrameFirstThenRunsBack() {
        // 3 s of file, a 4 s layer from its start: one second of the last frame, then the whole file backwards
        val back = shown(0f, 4f, 0f, 1f, true)
        assertTrue(back.take(30).all { it == 89 })
        assertEquals((89 downTo 0).toList(), back.drop(30))
    }

    @Test
    fun forwardAndReversedLayersDoNotShareADecoder() {
        assertTrue(VideoClock.stream(0f, 0f, 1f, false, 2f) != VideoClock.stream(0f, 0f, 1f, true, 2f))
        assertEquals(VideoClock.stream(0f, 0f, 1f), VideoClock.stream(0f, 0f, 1f, false, 9f))
    }

    @Test
    fun theSoundOfAReversedVideoIsReversedAndWaitsWithThePicture() {
        val video = MediaItem(id = "v", kind = MediaItem.VIDEO, filePath = "/v.mp4", durationSec = 3f, hasSound = true)
        val layer = OverlayLayer(id = "l", type = "media", media = "v", startSec = 1f, endSec = 6f, reverse = true)
        val sound = MediaCues.plan(listOf(layer), listOf(video)).single()
        assertTrue(sound.reverse)
        assertEquals(3f, sound.startSec, 0.001f)
        assertEquals(3f, sound.lengthSec, 0.001f)
    }
}
