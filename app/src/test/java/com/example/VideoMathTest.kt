package com.example

import com.example.engine.media.VideoClock
import com.example.engine.media.VideoFrameIndex
import com.example.engine.media.YuvToArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** L4.5: video clips, the pure part. Rules and numbers come from `tools/acting_proto/video_proto.py`. */
class VideoMathTest {

    /** 8 frames of 29.97 fps in decoding order (B frames), a sync frame at 0 and at 4. */
    private val times = longArrayOf(0, 100_100, 33_367, 66_733, 133_467, 233_567, 166_833, 200_200)
    private val flags = booleanArrayOf(true, false, false, false, true, false, false, false)
    private val index = VideoFrameIndex.of(times, flags)

    @Test
    fun framesAreListedInShowingOrder() {
        assertEquals(8, index.count)
        assertTrue("sorted", index.ptsUs.toList() == index.ptsUs.sorted())
        assertTrue("sync ${index.sync.toList()}", index.sync.toList() == listOf(0, 4))
    }

    @Test
    fun theFrameAtATimeIsTheLastOneThatStarted() {
        assertEquals(0, index.indexAt(0f))
        assertEquals(0, index.indexAt(0.02f))
        assertEquals(1, index.indexAt(1f / 30f))       // 33.333 ms against a frame at 33.367 ms: rounding, the same instant
        assertEquals(2, index.indexAt(0.07f))
        assertEquals(7, index.indexAt(9f))             // past the file: the last frame holds
        assertEquals(0, index.indexAt(-1f))
    }

    @Test
    fun aFileThatDoesNotStartAtZeroIsCountedFromItsFirstFrame() {
        val late = VideoFrameIndex(longArrayOf(500_000, 533_000, 566_000), intArrayOf(0))
        assertEquals(0, late.indexAt(0f))
        assertEquals(1, late.indexAt(0.04f))
    }

    @Test
    fun aSeekHappensOnlyWhenItSavesWorkOrGoesBack() {
        assertEquals(0, index.seekFrom(-1, 2))         // nothing decoded yet
        assertEquals(4, index.seekFrom(-1, 6))
        assertEquals(-1, index.seekFrom(1, 3))         // decode on
        assertEquals(-1, index.seekFrom(3, 5))         // the next frame is the sync frame: decoding on is the same work
        assertEquals(4, index.seekFrom(1, 6))          // skip ahead over the frames before the sync frame
        assertEquals(0, index.seekFrom(5, 2))          // backwards
    }

    @Test
    fun theFileTimeRunsWithTheTimeline() {
        assertEquals(2f, VideoClock.sourceSec(10f, 10f, 2f))
        assertEquals(3.5f, VideoClock.sourceSec(11.5f, 10f, 2f))
        assertEquals(0.5f, VideoClock.sourceSec(0f, -0.5f, 0f))     // a layer that began before the video did
        assertEquals(2f, VideoClock.sourceSec(9f, 10f, 2f))         // before the layer: its first frame
        assertEquals(0f, VideoClock.sourceSec(Float.NaN, 0f, 0f))
        assertTrue("two layers that show the same file time share a decoder",
            VideoClock.stream(1f, 2f) == VideoClock.stream(1f, 2f) && VideoClock.stream(1f, 2f) != VideoClock.stream(2f, 1f))
    }

    /** Converts one 2x2 flat colour and returns the pixel. */
    private fun pixel(yy: Int, uu: Int, vv: Int, standard: Int, full: Boolean): Int {
        val out = IntArray(4)
        YuvToArgb.convert(ByteArray(4) { yy.toByte() }, 2, byteArrayOf(uu.toByte()), 1, 1, byteArrayOf(vv.toByte()), 1, 1,
            0, 0, 2, 2, 1, 0, YuvToArgb.matrix(standard, full, 480), out)
        return out[0]
    }

    private fun rgb(argb: Int) = Triple((argb shr 16) and 255, (argb shr 8) and 255, argb and 255)

    @Test
    fun coloursMatchTheReferenceMatrices() {
        assertTrue("black", pixel(16, 128, 128, 2, false) == -0x1000000)
        assertTrue("white", pixel(235, 128, 128, 2, false) == -1)
        assertTrue("full range grey", rgb(pixel(100, 128, 128, 2, true)) == Triple(100, 100, 100))
        // pure red in BT.601 and BT.709 limited range
        val r601 = rgb(pixel(81, 90, 240, YuvToArgb.BT601_PAL, false))
        val r709 = rgb(pixel(63, 102, 240, YuvToArgb.BT709, false))
        for ((label, c) in listOf("601" to r601, "709" to r709))
            assertTrue("$label red $c", c.first >= 253 && c.second <= 2 && c.third <= 2)
        val m = YuvToArgb.matrix(0, false, 1080)
        assertEquals(117489, m.rv)                                          // unnamed HD is BT.709
        assertEquals(104597, YuvToArgb.matrix(0, false, 480).rv)            // unnamed SD is BT.601
        assertEquals(104597, YuvToArgb.matrix(YuvToArgb.BT601_NTSC, false, 1080).rv)
    }

    /** A 6 x 4 window at (2, 2) of a padded 12 x 8 frame whose brightness numbers its own pixel. */
    private fun turned(rotation: Int, step: Int = 1): List<Int> {
        val y = ByteArray(12 * 8)
        for (j in 0 until 4) for (i in 0 until 6) y[(j + 2) * 12 + (i + 2)] = (16 + j * 6 + i).toByte()
        val chroma = ByteArray(12 * 4) { 128.toByte() }
        val out = IntArray((6 / step) * (4 / step))
        YuvToArgb.convert(y, 12, chroma, 12, 2, chroma, 12, 2, 2, 2, 6, 4, step, rotation,
            YuvToArgb.matrix(2, true, 4), out)
        return out.map { (it and 255) - 16 }
    }

    @Test
    fun aFrameIsCroppedAndTurnedUpright() {
        assertTrue("0 ${turned(0)}", turned(0) == (0 until 24).toList())
        // 90 degrees clockwise: 4 wide, 6 high, the top row is the left column read upwards
        assertTrue("90 ${turned(90)}", turned(90).take(4) == listOf(18, 12, 6, 0) && turned(90).takeLast(4) == listOf(23, 17, 11, 5))
        assertTrue("180 ${turned(180)}", turned(180) == (23 downTo 0).toList())
        assertTrue("270 ${turned(270)}", turned(270).take(4) == listOf(5, 11, 17, 23) && turned(270).takeLast(4) == listOf(0, 6, 12, 18))
        assertEquals(270, YuvToArgb.turn(-90))
        assertEquals(90, YuvToArgb.turn(450))
    }

    @Test
    fun aLargeFrameIsReducedByAWholeStepAndAveraged() {
        assertEquals(1, YuvToArgb.stepFor(1920, 1080, 1280))
        assertEquals(2, YuvToArgb.stepFor(3840, 2160, 1920))
        assertEquals(1, YuvToArgb.stepFor(640, 360, 0))
        val halves = turned(0, step = 2)
        assertEquals(6, halves.size)                                        // 3 x 2
        assertEquals(4, halves[0])                                          // mean of 0, 1, 6, 7, rounded
    }
}
