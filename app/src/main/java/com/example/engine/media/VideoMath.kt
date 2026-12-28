package com.example.engine.media

/**
 * The pure half of video clips (L4.5): which frame of a file shows at a time, when a decoder has to seek, and how a
 * decoded YUV 4:2:0 frame becomes upright ARGB pixels. The Python twin is `tools/acting_proto/video_proto.py`.
 */
object VideoClock {
    /**
     * Where in the file a layer is at time [timeSec]: it starts [trimSec] in and then runs with the timeline. With
     * [reverse] it shows what it would show forwards, backwards, and arrives at [trimSec] when the layer ends at
     * [endSec] (a file that ends early holds its last frame first, then runs back). A frame at time t depends on the
     * file and t alone, however playback got there (I2).
     */
    fun sourceSec(
        timeSec: Float, startSec: Float, trimSec: Float, speed: Float = 1f, reverse: Boolean = false, endSec: Float = 0f
    ): Float {
        val trim = trimSec.coerceAtLeast(0f)
        val rate = SoundShaping.speed(speed)
        val s = if (!reverse) trim + (timeSec - startSec).coerceAtLeast(0f) * rate
        else maxOf(trim, trim + (endSec - maxOf(timeSec, startSec)) * rate - BACK_STEP_SEC)
        return if (s.isFinite()) s.coerceAtLeast(0f) else 0f
    }

    /** Backwards, the frame wanted is the one ending at the mirrored instant: just before it, past the 1 ms rounding. */
    private const val BACK_STEP_SEC = 0.002f

    /** One decoder serves every layer that shows the same file at the same file time: this names that set of layers. */
    fun stream(startSec: Float, trimSec: Float, speed: Float = 1f, reverse: Boolean = false, endSec: Float = 0f): Long =
        ((startSec.toRawBits().toLong() shl 32) or (trimSec.toRawBits().toLong() and 0xFFFFFFFFL)) xor
            (SoundShaping.speed(speed).toRawBits() * -7046029254386353131L) xor
            (if (reverse) endSec.toRawBits() * 6364136223846793005L + 1 else 0L)
}

/**
 * The frames of one file, read from its index without decoding: [ptsUs] are their times in showing order, [sync] the
 * indices (ascending) of the frames decoding can start at. Both must be non-empty for [indexAt] to mean anything.
 */
class VideoFrameIndex(val ptsUs: LongArray, val sync: IntArray) {
    val count: Int get() = ptsUs.size

    /** The last frame that has started by [sourceSec]; the first before the file, the last after it. */
    fun indexAt(sourceSec: Float): Int {
        if (ptsUs.isEmpty()) return 0
        val t = ptsUs[0] + (sourceSec.toDouble() * 1e6).toLong() + TOLERANCE_US
        var lo = 0
        var hi = ptsUs.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (ptsUs[mid] <= t) lo = mid + 1 else hi = mid
        }
        return (lo - 1).coerceIn(0, ptsUs.size - 1)
    }

    /**
     * How to get from the frame last shown ([current], -1 for none) to [wanted]: -1 to decode on, else the index of the
     * sync frame to seek to first. Seeking happens only backwards, or forwards when a later sync frame saves work.
     */
    fun seekFrom(current: Int, wanted: Int): Int {
        var lo = 0
        var hi = sync.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (sync[mid] <= wanted) lo = mid + 1 else hi = mid
        }
        val s = if (lo > 0) sync[lo - 1] else 0
        return if (current >= 0 && wanted > current && s <= current + 1) -1 else s
    }

    companion object {
        /** A 30 fps export time and a frame time that mean the same instant differ by rounding only. */
        const val TOLERANCE_US = 1000L

        /** From the samples as a file stores them (decoding order, which is not showing order with B frames). */
        fun of(times: LongArray, isSync: BooleanArray, count: Int = times.size): VideoFrameIndex {
            val sorted = times.copyOf(count)
            sorted.sort()
            var syncs = 0
            for (i in 0 until count) if (isSync[i]) syncs++
            val sync = IntArray(syncs)
            var n = 0
            for (i in 0 until count) if (isSync[i]) sync[n++] = sorted.binarySearch(times[i])
            sync.sort()
            return VideoFrameIndex(sorted, sync)
        }
    }
}

/** YUV 4:2:0 to ARGB in 16.16 fixed point, turned upright and reduced by an integer step in the same pass. */
object YuvToArgb {
    class Matrix(val yScale: Int, val yOffset: Int, val rv: Int, val gv: Int, val gu: Int, val bu: Int)

    // The colour standards as MediaFormat.KEY_COLOR_STANDARD numbers them.
    const val BT709 = 1
    const val BT601_PAL = 2
    const val BT601_NTSC = 4
    const val BT2020 = 6

    /** [standard] 0 (the file does not say) follows the usual rule: HD is BT.709, smaller is BT.601. */
    fun matrix(standard: Int, fullRange: Boolean, height: Int): Matrix {
        val kr: Double
        val kb: Double
        when {
            standard == BT2020 -> { kr = 0.2627; kb = 0.0593 }
            standard == BT709 || (standard != BT601_PAL && standard != BT601_NTSC && height >= 720) -> { kr = 0.2126; kb = 0.0722 }
            else -> { kr = 0.299; kb = 0.114 }
        }
        val kg = 1.0 - kr - kb
        val ys = if (fullRange) 1.0 else 255.0 / 219.0
        val cs = if (fullRange) 1.0 else 255.0 / 224.0
        fun q(v: Double) = Math.round(v * 65536.0).toInt()
        return Matrix(q(ys), if (fullRange) 0 else 16, q(2 * (1 - kr) * cs), q(2 * kr * (1 - kr) / kg * cs),
            q(2 * kb * (1 - kb) / kg * cs), q(2 * (1 - kb) * cs))
    }

    /** The integer reduction that keeps the long side at least [maxSide] (1 when the frame is not twice that). */
    fun stepFor(width: Int, height: Int, maxSide: Int): Int =
        if (maxSide <= 0) 1 else (maxOf(width, height) / maxSide).coerceAtLeast(1)

    /** A multiple of 90 degrees in 0..270, whatever the file says. */
    fun turn(degrees: Int): Int = (((degrees % 360) + 360) % 360) / 90 * 90

    /**
     * Writes the [width] x [height] window at ([left], [top]) of a planar or semi-planar 4:2:0 frame into [out] as
     * opaque ARGB, turned [rotation] degrees clockwise. The result is (width / step) x (height / step) pixels, its
     * sides swapped for 90 and 270. With a step of 2 or more the brightness is the mean of a 2x2 block.
     */
    fun convert(
        y: ByteArray, yRow: Int, u: ByteArray, uRow: Int, uPixel: Int, v: ByteArray, vRow: Int, vPixel: Int,
        left: Int, top: Int, width: Int, height: Int, step: Int, rotation: Int, m: Matrix, out: IntArray
    ) {
        val w = width / step
        val h = height / step
        if (w <= 0 || h <= 0) return
        // where source pixel (i, j) lands: base + i * di + j * dj
        val base: Int
        val di: Int
        val dj: Int
        when (rotation) {
            90 -> { base = h - 1; di = h; dj = -1 }
            180 -> { base = w * h - 1; di = -1; dj = -w }
            270 -> { base = (w - 1) * h; di = -h; dj = 1 }
            else -> { base = 0; di = 1; dj = w }
        }
        val average = step >= 2
        for (j in 0 until h) {
            val sy = top + j * step
            val yLine = sy * yRow + left
            val uLine = (sy / 2) * uRow
            val vLine = (sy / 2) * vRow
            var at = base + j * dj
            var sx = 0
            for (i in 0 until w) {
                val k = yLine + sx
                val luma = if (average)
                    ((y[k].toInt() and 255) + (y[k + 1].toInt() and 255) +
                        (y[k + yRow].toInt() and 255) + (y[k + yRow + 1].toInt() and 255) + 2) shr 2
                else y[k].toInt() and 255
                val c = (left + sx) / 2
                val cb = (u[uLine + c * uPixel].toInt() and 255) - 128
                val cr = (v[vLine + c * vPixel].toInt() and 255) - 128
                val l = (luma - m.yOffset) * m.yScale + 32768
                var r = (l + m.rv * cr) shr 16
                var g = (l - m.gv * cr - m.gu * cb) shr 16
                var b = (l + m.bu * cb) shr 16
                if (r < 0) r = 0 else if (r > 255) r = 255
                if (g < 0) g = 0 else if (g > 255) g = 255
                if (b < 0) b = 0 else if (b > 255) b = 255
                out[at] = -0x1000000 or (r shl 16) or (g shl 8) or b
                at += di
                sx += step
            }
        }
    }
}
