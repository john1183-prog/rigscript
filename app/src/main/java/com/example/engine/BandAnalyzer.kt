package com.example.engine

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Band indexes used in every band array (WP3.7): the whole signal, then three frequency bands. */
object BandIds {
    const val ALL = 0
    const val BASS = 1
    const val MID = 2
    const val TREBLE = 3
    const val COUNT = 4
    val NAMES: List<String> = listOf("all", "bass", "mid", "treble")

    /** The index of a band name, or -1 when the name is not one of [NAMES]. */
    fun indexOf(name: String): Int = NAMES.indexOf(name)
}

/** The three smoothing presets of a band (attack and release of a one-pole follower, in milliseconds). */
object SmoothIds {
    const val TIGHT = 0
    const val MEDIUM = 1
    const val SLOW = 2
    const val COUNT = 3
    val NAMES: List<String> = listOf("tight", "medium", "slow")
    val ATTACK_MS = doubleArrayOf(40.0, 80.0, 150.0)
    val RELEASE_MS = doubleArrayOf(90.0, 200.0, 400.0)

    /** The index of a preset name, or -1 when the name is not one of [NAMES]. */
    fun indexOf(name: String): Int = NAMES.indexOf(name)
}

/**
 * Normalized band frames of one audio file, what [BandFormat] stores (WP3.7).
 *
 * [levels] is `[band][frame]` in 0..1 at [fps] frames per second (each band scaled so its own 95th percentile is 1.0; a band the
 * file does not really contain is all zeros). [scales] is the factor each band was multiplied by (0 for a silent band).
 * [durationSec] is the decoded length (samples / sample rate) and is what a looping music source repeats at. [stamp] identifies
 * the audio file the frames came from (see [BandFormat.stampOf]), so a stale cache file can be told from a current one.
 */
class BandData(
    val fps: Int,
    val durationSec: Double,
    val stamp: Long,
    val scales: FloatArray,
    val levels: Array<FloatArray>
) {
    val frames: Int get() = if (levels.isEmpty()) 0 else levels[0].size
}

/**
 * Audio band analysis for audio-reactive overlays (WP3.7), pure Kotlin so JUnit and the local harness can run it. Python twin:
 * `tools/acting_proto/react_proto.py`; change both together.
 *
 * Frame i (60 per second) is a Hann window of 1024 samples centred on sample `round(i * sampleRate / 60)`; the frame count is
 * `floor(duration * 60) + 1`. Per frame: the FFT, then the amplitude of each band, `sqrt(sum |X_k|^2) * 2 / sum(window)` over the
 * bins k with `lo <= k * sampleRate / 1024 < hi` (bass 20 to 250 Hz, mid 250 to 2000 Hz, treble 2000 to 8000 Hz), and the
 * Hann-weighted RMS of the frame for the whole signal. Normalization, smoothing and sampling live in [BandData] and [BandTrack].
 */
object BandAnalyzer {
    const val FPS = 60
    const val WINDOW = 1024
    private const val HALF = WINDOW / 2

    /** A band is silent (not present in the file) when its 95th percentile is under this absolute floor or [REL_FLOOR] of the whole signal's. */
    const val ABS_FLOOR = 1e-4
    const val REL_FLOOR = 0.02
    const val PERCENTILE = 0.95

    private val BAND_HZ_LO = doubleArrayOf(0.0, 20.0, 250.0, 2000.0)
    private val BAND_HZ_HI = doubleArrayOf(0.0, 250.0, 2000.0, 8000.0)

    private val HANN = DoubleArray(WINDOW) { 0.5 - 0.5 * cos(2.0 * PI * it / WINDOW) }
    private val W_SUM = HANN.sum()
    private val W2_SUM = HANN.sumOf { it * it }

    /** In-place iterative radix-2 FFT; the arrays must have the same power-of-two length. */
    internal fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var length = 2
        while (length <= n) {
            val ang = -2.0 * PI / length
            val wr = cos(ang)
            val wi = sin(ang)
            val half = length / 2
            var start = 0
            while (start < n) {
                var cr = 1.0
                var ci = 0.0
                for (k in 0 until half) {
                    val a = start + k
                    val b = a + half
                    val tr = re[b] * cr - im[b] * ci
                    val ti = re[b] * ci + im[b] * cr
                    re[b] = re[a] - tr
                    im[b] = im[a] - ti
                    re[a] += tr
                    im[a] += ti
                    val ncr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr
                    cr = ncr
                }
                start += length
            }
            length = length shl 1
        }
    }

    /** `[first bin, one past the last bin]` of band 1..3 for [sampleRate] (DC excluded, Nyquist included). */
    internal fun binRange(band: Int, sampleRate: Int): IntArray {
        val k0 = max(1, ceil(BAND_HZ_LO[band] * WINDOW / sampleRate).toInt())
        val k1 = min(HALF + 1, ceil(BAND_HZ_HI[band] * WINDOW / sampleRate).toInt())
        return intArrayOf(k0, max(k0, k1))
    }

    /** Number of frames for [totalSamples] samples at [sampleRate]: `floor(duration * 60) + 1`, 0 for no audio. */
    fun frameCount(totalSamples: Long, sampleRate: Int): Int {
        if (totalSamples <= 0L || sampleRate <= 0) return 0
        return floor(totalSamples.toDouble() / sampleRate * FPS).toInt() + 1
    }

    /** The sample index frame [i] is centred on. */
    internal fun frameCenter(i: Int, sampleRate: Int): Long = floor(i.toDouble() * sampleRate / FPS + 0.5).toLong()

    private fun percentile(values: DoubleArray, n: Int): Double {
        if (n == 0) return 0.0
        val s = values.copyOf(n)
        s.sort()
        return s[min(n - 1, floor(PERCENTILE * n).toInt())]
    }

    /**
     * Scales every band so its own 95th percentile is 1.0 (clamped to 0..1). A band whose percentile is under the absolute floor,
     * or (for the three frequency bands) under [REL_FLOOR] of the whole signal's, is silent: scale 0, all zeros, so window
     * leakage in a bass-only file is not blown up to full scale in the other bands.
     */
    internal fun normalize(raw: Array<DoubleArray>, frames: Int): Pair<Array<FloatArray>, FloatArray> {
        val p = DoubleArray(BandIds.COUNT) { percentile(raw[it], frames) }
        val floorAll = max(ABS_FLOOR, REL_FLOOR * p[0])
        val scales = FloatArray(BandIds.COUNT)
        val levels = Array(BandIds.COUNT) { FloatArray(frames) }
        for (b in 0 until BandIds.COUNT) {
            val floor = if (b == 0) ABS_FLOOR else floorAll
            val scale = if (p[b] >= floor) 1.0 / p[b] else 0.0
            scales[b] = scale.toFloat()
            for (i in 0 until frames) levels[b][i] = min(1.0, max(0.0, raw[b][i] * scale)).toFloat()
        }
        return levels to scales
    }

    /**
     * Streaming analysis: [push] mono samples (in -1..1) as they are decoded, then [finish]. Frames are computed as soon as their
     * window is complete and the samples no longer needed are dropped, so a long file never sits in memory; the result is the
     * same as analysing the whole signal at once (a test checks it with odd chunk sizes).
     */
    class Stream(private val sampleRate: Int) {
        private val bins = Array(BandIds.COUNT) { if (it == 0) IntArray(2) else binRange(it, sampleRate) }
        private var buf = DoubleArray(WINDOW * 4)
        private var bufStart = 0L
        private var count = 0
        private var total = 0L
        private var nextFrame = 0
        private val re = DoubleArray(WINDOW)
        private val im = DoubleArray(WINDOW)
        private val raw = Array(BandIds.COUNT) { Growable() }

        private class Growable {
            var a = DoubleArray(4096)
            var n = 0
            fun add(v: Double) {
                if (n == a.size) a = a.copyOf(a.size * 2)
                a[n++] = v
            }
        }

        /** Adds the first [n] values of [samples]. */
        fun push(samples: FloatArray, n: Int) {
            if (n <= 0 || sampleRate <= 0) return
            if (count + n > buf.size) buf = buf.copyOf(max(buf.size * 2, count + n))
            for (i in 0 until n) buf[count + i] = samples[i].toDouble()
            count += n
            total += n
            while (frameCenter(nextFrame, sampleRate) + HALF <= total) computeFrame(nextFrame++)
            val drop = min(frameCenter(nextFrame, sampleRate) - HALF - bufStart, count.toLong()).toInt()
            if (drop > 0) {
                System.arraycopy(buf, drop, buf, 0, count - drop)
                bufStart += drop
                count -= drop
            }
        }

        private fun computeFrame(i: Int) {
            val start = frameCenter(i, sampleRate) - HALF
            var wx2 = 0.0
            for (n in 0 until WINDOW) {
                val p = start + n
                val v = if (p >= bufStart && p < bufStart + count) buf[(p - bufStart).toInt()] else 0.0
                val w = v * HANN[n]
                re[n] = w
                im[n] = 0.0
                wx2 += w * w
            }
            fft(re, im)
            raw[0].add(sqrt(wx2 / W2_SUM))
            for (b in 1 until BandIds.COUNT) {
                var e = 0.0
                for (k in bins[b][0] until bins[b][1]) e += re[k] * re[k] + im[k] * im[k]
                raw[b].add(sqrt(e) * 2.0 / W_SUM)
            }
        }

        /** Computes the frames still open (their windows run past the end, padded with zeros) and returns the raw frames, `[band][frame]`. */
        internal fun finishRaw(): Array<DoubleArray> {
            val frames = frameCount(total, sampleRate)
            while (nextFrame < frames) computeFrame(nextFrame++)
            return Array(BandIds.COUNT) { raw[it].a.copyOf(frames) }
        }

        /** Finishes the open frames and normalizes (see [normalize]); [stamp] identifies the audio file for the cache. */
        fun finish(stamp: Long = 0L): BandData {
            val rawFrames = finishRaw()
            val frames = rawFrames[0].size
            val (levels, scales) = normalize(rawFrames, frames)
            val duration = if (sampleRate > 0) total.toDouble() / sampleRate else 0.0
            return BandData(FPS, duration, stamp, scales, levels)
        }
    }

    /** Analyses a whole signal at once (tests, the local tools). */
    fun analyze(samples: FloatArray, sampleRate: Int, stamp: Long = 0L): BandData {
        val s = Stream(sampleRate)
        s.push(samples, samples.size)
        return s.finish(stamp)
    }

    /** The raw (not yet normalized) frames of [samples], `[band][frame]`; the tests pin these to the Python prototype. */
    internal fun rawFrames(samples: FloatArray, sampleRate: Int): Array<DoubleArray> {
        val s = Stream(sampleRate)
        s.push(samples, samples.size)
        return s.finishRaw()
    }
}
