package com.example.engine

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.min

/**
 * Where the shared resolver reads loudness from for `audioReact` (WP3.7). [source] is 0 for the narration and 1 for the music,
 * [band] and [preset] are [BandIds] and [SmoothIds] indexes. The answer is 0..1 and is 0 when that source has no data
 * (no audio, no music, a file that could not be analysed): a missing source never throws and never reacts.
 *
 * Implementations are pure functions of (their data, [timeSec]), so preview, export and a seek all read the same number (I2).
 */
interface AudioReactSource {
    fun level(source: Int, band: Int, preset: Int, timeSec: Double): Float

    companion object {
        const val NARRATION = 0
        const val MUSIC = 1
        val SOURCE_NAMES: List<String> = listOf("narration", "music")
        fun sourceIndexOf(name: String): Int = SOURCE_NAMES.indexOf(name)
    }
}

/**
 * The analysed loudness of one audio file, ready to be read at any time (WP3.7). Built from the normalized [BandData]; for every
 * band it holds the three smoothed variants (see [SmoothIds]) so a query is two array reads and a mix, never a search or a
 * recursion (deterministic and seek-independent). Python twin: `react_proto.variants` and `react_proto.sample`.
 *
 * A smoothed variant is re-scaled so ITS OWN 95th percentile is 1.0 (a follower never reaches a short kick's peak, so without the
 * re-scale `amount` would not mean the swing the author wrote); an all-zero variant stays zero.
 */
class BandTrack(val data: BandData) {
    private val variants: Array<Array<FloatArray>>

    val durationSec: Double get() = data.durationSec
    val frames: Int get() = data.frames

    init {
        val dt = 1.0 / BandAnalyzer.FPS
        variants = Array(BandIds.COUNT) { b ->
            Array(SmoothIds.COUNT) { p ->
                val x = data.levels[b]
                val attack = 1.0 - exp(-dt / (SmoothIds.ATTACK_MS[p] / 1000.0))
                val release = 1.0 - exp(-dt / (SmoothIds.RELEASE_MS[p] / 1000.0))
                val y = DoubleArray(x.size)
                var state = 0.0
                for (i in x.indices) {
                    val v = x[i].toDouble()
                    state += (if (v > state) attack else release) * (v - state)
                    y[i] = state
                }
                val sorted = y.copyOf().also { it.sort() }
                val p95 = if (sorted.isEmpty()) 0.0 else sorted[min(sorted.size - 1, floor(BandAnalyzer.PERCENTILE * sorted.size).toInt())]
                val k = if (p95 >= 1e-6) 1.0 / p95 else 0.0
                FloatArray(y.size) { min(1.0, y[it] * k).toFloat() }
            }
        }
    }

    /**
     * The smoothed, re-scaled level of [band] with [preset] at [tSec]: linear between frames, frame 0 before the start, falling to 0
     * over the last frame and 0 after it. 0 for an unknown band or preset and for a non-finite time.
     */
    fun level(band: Int, preset: Int, tSec: Double): Float {
        if (band < 0 || band >= BandIds.COUNT || preset < 0 || preset >= SmoothIds.COUNT) return 0f
        val y = variants[band][preset]
        val n = y.size
        if (n == 0 || tSec.isNaN() || tSec.isInfinite()) return 0f
        val idx = tSec * BandAnalyzer.FPS
        if (idx <= 0.0) return y[0]
        if (idx >= n) return 0f
        val i0 = floor(idx).toInt()
        val frac = idx - i0
        val a = y[i0].toDouble()
        val b = if (i0 + 1 < n) y[i0 + 1].toDouble() else 0.0
        return (a + (b - a) * frac).toFloat()
    }
}

/**
 * The narration track and the music track of a project as one [AudioReactSource]. A looping music source repeats every
 * [BandTrack.durationSec] (the mix plays `music[i % size]` from frame 0, so the same modulo gives the sound's own position);
 * a music that does not loop is 0 after its end. NOT verified against the real mixer's loop point on a device.
 */
class BandSources(
    private val narration: BandTrack?,
    private val music: BandTrack?,
    private val loopMusic: Boolean
) : AudioReactSource {
    override fun level(source: Int, band: Int, preset: Int, timeSec: Double): Float {
        if (source == AudioReactSource.MUSIC) {
            val m = music ?: return 0f
            val d = m.durationSec
            val t = if (loopMusic && d > 0.0 && timeSec >= d) timeSec - floor(timeSec / d) * d else timeSec
            return m.level(band, preset, t)
        }
        return narration?.level(band, preset, timeSec) ?: 0f
    }
}

/**
 * The `<projectId>_bands.bin` file format (WP3.7), big endian like the envelope files:
 * `"RBND"`, version (Int, 1), fps (Int), frames (Int), band count (Int, 4), stamp (Long), duration in seconds (Double), the four
 * scale factors (Float), then the normalized levels band by band (Float, frames each). The smoothed variants are NOT stored: they
 * are rebuilt on load, so the presets can be tuned without invalidating any cache. [decode] answers null for anything it does not
 * fully recognise (wrong magic, version, sizes, non-finite numbers) and the caller then treats the file as missing.
 */
object BandFormat {
    const val VERSION = 1
    private val MAGIC = byteArrayOf('R'.code.toByte(), 'B'.code.toByte(), 'N'.code.toByte(), 'D'.code.toByte())
    private const val HEADER_BYTES = 4 + 4 + 4 + 4 + 4 + 8 + 8 + 4 * BandIds.COUNT
    private const val MAX_FRAMES = 60 * 3600 * 4   // four hours: anything larger is a corrupt header, not a file

    fun encode(data: BandData): ByteArray {
        val bos = ByteArrayOutputStream(HEADER_BYTES + 4 * BandIds.COUNT * data.frames)
        DataOutputStream(bos).use { out ->
            out.write(MAGIC)
            out.writeInt(VERSION)
            out.writeInt(data.fps)
            out.writeInt(data.frames)
            out.writeInt(BandIds.COUNT)
            out.writeLong(data.stamp)
            out.writeDouble(data.durationSec)
            for (b in 0 until BandIds.COUNT) out.writeFloat(data.scales[b])
            for (b in 0 until BandIds.COUNT) for (v in data.levels[b]) out.writeFloat(v)
        }
        return bos.toByteArray()
    }

    fun decode(bytes: ByteArray?): BandData? {
        if (bytes == null || bytes.size < HEADER_BYTES) return null
        return runCatching {
            val inp = DataInputStream(ByteArrayInputStream(bytes))
            val magic = ByteArray(4).also { inp.readFully(it) }
            if (!magic.contentEquals(MAGIC)) return null
            if (inp.readInt() != VERSION) return null
            val fps = inp.readInt()
            val frames = inp.readInt()
            if (inp.readInt() != BandIds.COUNT || fps != BandAnalyzer.FPS || frames < 0 || frames > MAX_FRAMES) return null
            val stamp = inp.readLong()
            val duration = inp.readDouble()
            if (duration.isNaN() || duration.isInfinite() || duration < 0.0) return null
            if (bytes.size.toLong() != HEADER_BYTES.toLong() + 4L * BandIds.COUNT * frames) return null
            val scales = FloatArray(BandIds.COUNT) { inp.readFloat() }
            val levels = Array(BandIds.COUNT) { FloatArray(frames) { inp.readFloat() } }
            for (s in scales) if (s.isNaN() || s.isInfinite()) return null
            for (band in levels) for (v in band) if (v.isNaN() || v.isInfinite() || v < 0f || v > 1f) return null
            BandData(fps, duration, stamp, scales, levels)
        }.getOrNull()
    }

    /** A stable identity of an audio file for the cache: its path, size and modification time. */
    fun stampOf(path: String, sizeBytes: Long, modifiedMs: Long): Long {
        var h = 1125899906842597L
        for (c in path) h = 31L * h + c.code
        h = 31L * h + sizeBytes
        h = 31L * h + modifiedMs
        return h
    }

}
