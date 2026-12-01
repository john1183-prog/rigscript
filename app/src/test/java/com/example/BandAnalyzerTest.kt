package com.example

import com.example.engine.AudioReactSource
import com.example.engine.BandAnalyzer
import com.example.engine.BandData
import com.example.engine.BandFormat
import com.example.engine.BandIds
import com.example.engine.BandSources
import com.example.engine.BandTrack
import com.example.engine.SmoothIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * WP3.7 band analysis: the FFT against a naive DFT, tones landing in their bands at three sample rates, the raw frames, the
 * normalization scales and the smoothed variants pinned to `tools/acting_proto/react_proto.py` (change both together), streaming
 * equals batch, sampling continuity, the file format round trip and the music loop. The numbers say nothing about how a reaction
 * LOOKS; that is TEST_CHECKLIST.md.
 */
class BandAnalyzerTest {

    private fun near(label: String, expected: Double, actual: Double, abs: Double = 1e-6, rel: Double = 1e-4) =
        assertTrue("$label: expected $expected got $actual", Math.abs(expected - actual) <= abs + rel * Math.abs(expected))

    /** The prototype's tone_signal: three tones with raised-cosine amplitude envelopes (no random numbers). */
    private fun toneSignal(sr: Int, seconds: Double): FloatArray = FloatArray((sr * seconds).toInt()) { i ->
        val t = i.toDouble() / sr
        val a1 = 0.5 - 0.5 * cos(2.0 * PI * 1.0 * t)
        val a2 = 0.5 - 0.5 * cos(2.0 * PI * 1.7 * t)
        val a3 = 0.5 - 0.5 * cos(2.0 * PI * 2.3 * t)
        (0.5 * sin(2.0 * PI * 100.0 * t) * a1 + 0.3 * sin(2.0 * PI * 1000.0 * t) * a2 + 0.2 * sin(2.0 * PI * 4000.0 * t) * a3).toFloat()
    }

    private fun tone(sr: Int, hz: Double, seconds: Double, amp: Double = 0.5) =
        FloatArray((sr * seconds).toInt()) { (amp * sin(2.0 * PI * hz * it / sr)).toFloat() }

    private fun track(sr: Int = 44100, seconds: Double = 2.0) = BandTrack(BandAnalyzer.analyze(toneSignal(sr, seconds), sr))

    @Test
    fun theFftEqualsTheNaiveDft() {
        val n = 64
        val x = DoubleArray(n) { Math.sin(0.37 * it) + 0.5 * Math.cos(1.9 * it) + (it % 7) / 7.0 }
        val re = x.copyOf()
        val im = DoubleArray(n)
        BandAnalyzer.fft(re, im)
        var worst = 0.0
        for (k in 0 until n) {
            var sr = 0.0
            var si = 0.0
            for (t in 0 until n) {
                val a = -2.0 * Math.PI * k * t / n
                sr += x[t] * Math.cos(a)
                si += x[t] * Math.sin(a)
            }
            worst = Math.max(worst, Math.max(Math.abs(re[k] - sr), Math.abs(im[k] - si)))
        }
        assertTrue("max difference $worst", worst < 1e-9)
    }

    @Test
    fun tonesLandInTheirBandsAtThreeSampleRates() {
        for (sr in listOf(16000, 44100, 48000)) {
            for ((hz, want) in listOf(100.0 to BandIds.BASS, 1000.0 to BandIds.MID, 4000.0 to BandIds.TREBLE)) {
                val raw = BandAnalyzer.rawFrames(tone(sr, hz, 0.5), sr)
                val lv = (1..3).map { raw[it][4] }
                val top = lv.indexOf(lv.max()) + 1
                val second = lv.sortedDescending()[1]
                assertEquals("$hz Hz at $sr Hz lands in ${BandIds.NAMES[want]}", want, top)
                assertTrue("$hz Hz at $sr Hz: the winner must beat the next band by 20x ($lv)", lv.max() > 20 * second)
            }
        }
    }

    @Test
    fun theRawFramesMatchThePythonPrototype() {
        val raw = BandAnalyzer.rawFrames(toneSignal(44100, 2.0), 44100)
        assertEquals(121, raw[0].size)
        var seen = 0
        for (row in RAW) {
            val f = row.split("|")
            val i = f[1].toInt()
            val want = f[2].split(",").map { it.toDouble() }
            for (b in 0 until 4) near("raw frame $i band $b", want[b], raw[b][i], abs = 2e-6)
            seen++
        }
        assertEquals(8, seen)
    }

    @Test
    fun theNormalizationScalesAndTheSmoothedVariantsMatchThePythonPrototype() {
        val data = BandAnalyzer.analyze(toneSignal(44100, 2.0), 44100)
        val want = SCALES.single().split("|")[1].split(",").map { it.toDouble() }
        for (b in 0 until 4) near("scale of band $b", want[b], data.scales[b].toDouble(), rel = 2e-4)
        val tr = BandTrack(data)
        var seen = 0
        for (row in SMOOTH) {
            val f = row.split("|")
            val preset = SmoothIds.indexOf(f[1])
            val band = f[2].toInt()
            val i = f[3].toInt()
            near("smoothed ${f[1]} band $band frame $i", f[4].toDouble(), tr.level(band, preset, i / 60.0).toDouble(), abs = 2e-4)
            seen++
        }
        assertEquals(60, seen)
    }

    @Test
    fun normalizedValuesAreBoundedAndTheNinetyFifthPercentileIsOne() {
        val data = BandAnalyzer.analyze(toneSignal(44100, 2.0), 44100)
        for (b in 0 until 4) {
            assertTrue("band $b in 0..1", data.levels[b].all { it in 0f..1f })
            val sorted = data.levels[b].sortedArray()
            val p95 = sorted[Math.min(sorted.size - 1, Math.floor(0.95 * sorted.size).toInt())]
            assertEquals("p95 of band $b", 1f, p95, 1e-6f)
        }
    }

    @Test
    fun aBassOnlyFileLeavesTheOtherBandsSilentInsteadOfBlowingUpTheirLeakage() {
        val data = BandAnalyzer.analyze(tone(44100, 100.0, 1.0), 44100)
        assertEquals(0f, data.scales[BandIds.MID], 0f)
        assertEquals(0f, data.scales[BandIds.TREBLE], 0f)
        assertTrue("mid stays zero", data.levels[BandIds.MID].all { it == 0f })
        assertTrue("treble stays zero", data.levels[BandIds.TREBLE].all { it == 0f })
        assertTrue("bass is present", data.scales[BandIds.BASS] > 0f)
    }

    @Test
    fun silenceAndEmptyInputGiveZerosAndNeverThrow() {
        val quiet = BandAnalyzer.analyze(FloatArray(44100), 44100)
        assertEquals(61, quiet.frames)
        assertTrue(quiet.levels.all { band -> band.all { it == 0f } })
        val none = BandAnalyzer.analyze(FloatArray(0), 44100)
        assertEquals(0, none.frames)
        val t = BandTrack(none)
        assertEquals(0f, t.level(BandIds.BASS, SmoothIds.MEDIUM, 1.0), 0f)
        assertEquals(0, BandAnalyzer.analyze(FloatArray(10), 0).frames)
        val short = BandAnalyzer.analyze(FloatArray(100) { 0.5f }, 44100)    // shorter than one window: zero padded, still one frame
        assertEquals(1, short.frames)
    }

    @Test
    fun streamingInOddChunksEqualsAnalysingAllAtOnce() {
        val x = toneSignal(44100, 2.0)
        val whole = BandAnalyzer.rawFrames(x, 44100)
        val s = BandAnalyzer.Stream(44100)
        val sizes = listOf(1, 7, 735, 5000, 333, 1024, 2)
        var pos = 0
        var k = 0
        while (pos < x.size) {
            val n = Math.min(sizes[k++ % sizes.size], x.size - pos)
            s.push(x.copyOfRange(pos, pos + n), n)
            pos += n
        }
        val chunked = s.finishRaw()
        assertEquals(whole[0].size, chunked[0].size)
        for (b in 0 until 4) for (i in whole[b].indices) assertEquals("band $b frame $i", whole[b][i], chunked[b][i], 1e-12)
    }

    @Test
    fun theSmoothingPresetsAreOrdered() {
        // a hand-made step track: silent, then full level for 1 s, then silent again
        val frames = 240
        val levels = Array(4) { FloatArray(frames) { i -> if (i in 60 until 120) 1f else 0f } }
        val data = BandData(60, 4.0, 0L, floatArrayOf(1f, 1f, 1f, 1f), levels)
        val tr = BandTrack(data)
        fun riseFrames(p: Int): Int { for (i in 60 until 120) if (tr.level(1, p, i / 60.0) >= 0.9f) return i - 60; return 99 }
        fun fallFrames(p: Int): Int { for (i in 120 until 239) if (tr.level(1, p, i / 60.0) <= 0.1f) return i - 120; return 99 }
        assertTrue("rise tight < medium < slow", riseFrames(0) < riseFrames(1) && riseFrames(1) < riseFrames(2))
        assertTrue("fall tight < medium < slow", fallFrames(0) < fallFrames(1) && fallFrames(1) < fallFrames(2))
        for (p in 0 until 3) assertTrue("every preset attacks faster than it releases", riseFrames(p) < fallFrames(p))
    }

    @Test
    fun samplingIsContinuousDeterministicAndEndsAtZero() {
        val tr = track()
        var worst = 0f
        var prev = tr.level(BandIds.BASS, SmoothIds.MEDIUM, 0.0)
        for (k in 1..13000) {
            val v = tr.level(BandIds.BASS, SmoothIds.MEDIUM, k / 6000.0)
            worst = Math.max(worst, Math.abs(v - prev))
            prev = v
        }
        assertTrue("largest step over 1/6000 s was $worst", worst < 0.02f)
        assertEquals(0f, tr.level(BandIds.ALL, SmoothIds.TIGHT, 50.0), 0f)
        assertEquals(tr.level(BandIds.ALL, SmoothIds.TIGHT, 0.0), tr.level(BandIds.ALL, SmoothIds.TIGHT, -3.0), 0f)
        for (bad in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) assertEquals(0f, tr.level(1, 1, bad), 0f)
        assertEquals(0f, tr.level(9, 1, 0.5), 0f)
        assertEquals(0f, tr.level(1, 9, 0.5), 0f)
        val again = track()
        for (i in 0..200) assertEquals(tr.level(2, 1, i * 0.0123), again.level(2, 1, i * 0.0123), 0f)
    }

    @Test
    fun theFileFormatRoundTripsAndRefusesAnythingItDoesNotRecognise() {
        val data = BandAnalyzer.analyze(toneSignal(44100, 1.0), 44100, stamp = 123456789012345L)
        val bytes = BandFormat.encode(data)
        val back = BandFormat.decode(bytes)
        assertNotNull(back)
        back!!
        assertEquals(data.fps, back.fps)
        assertEquals(data.frames, back.frames)
        assertEquals(data.stamp, back.stamp)
        assertEquals(data.durationSec, back.durationSec, 0.0)
        for (b in 0 until 4) {
            assertEquals(data.scales[b], back.scales[b], 0f)
            assertTrue("band $b identical", data.levels[b].contentEquals(back.levels[b]))
        }
        assertTrue("missing file", BandFormat.decode(null) == null)
        assertTrue("empty", BandFormat.decode(ByteArray(0)) == null)
        assertTrue("truncated", BandFormat.decode(bytes.copyOf(bytes.size - 3)) == null)
        assertTrue("too long", BandFormat.decode(bytes + byteArrayOf(0)) == null)
        assertTrue("wrong magic", BandFormat.decode(bytes.copyOf().also { it[0] = 'X'.code.toByte() }) == null)
        assertTrue("wrong version", BandFormat.decode(bytes.copyOf().also { it[7] = 9 }) == null)
        assertTrue("a level above 1", BandFormat.decode(bytes.copyOf().also { it[it.size - 4] = 0x40 }) == null)
        assertTrue("garbage", BandFormat.decode(ByteArray(400) { (it * 37).toByte() }) == null)
        assertTrue(
            "the stamp follows path, size and mtime",
            BandFormat.stampOf("a.wav", 10, 5) != BandFormat.stampOf("a.wav", 11, 5) &&
                BandFormat.stampOf("a.wav", 10, 5) != BandFormat.stampOf("b.wav", 10, 5) &&
                BandFormat.stampOf("a.wav", 10, 5) == BandFormat.stampOf("a.wav", 10, 5)
        )
    }

    @Test
    fun theSampleRowsMatchThePythonPrototype() {
        val tr = track()
        for (row in SAMPLE) {
            val f = row.split("|")
            near("sample at ${f[3]} s", f[4].toDouble(), tr.level(f[2].toInt(), SmoothIds.indexOf(f[1]), f[3].toDouble()).toDouble(), abs = 2e-4)
        }
        assertEquals(8, SAMPLE.size)
    }

    @Test
    fun aLoopingMusicSourceRepeatsAtItsOwnLengthAndMissingSourcesReadZero() {
        val music = track(seconds = 2.0)
        val narr = track(seconds = 2.0)
        val d = music.durationSec
        val loop = BandSources(narr, music, true)
        val once = BandSources(narr, music, false)
        for (t in listOf(0.3, 1.1, 1.9)) {
            val direct = music.level(1, 1, t)
            assertEquals("loop at $t", direct, loop.level(AudioReactSource.MUSIC, 1, 1, t + d), 1e-4f)
            assertEquals("loop twice at $t", direct, loop.level(AudioReactSource.MUSIC, 1, 1, t + 2 * d), 1e-4f)
            assertEquals("no loop after the end at $t", 0f, once.level(AudioReactSource.MUSIC, 1, 1, t + d + 0.5), 0f)
            assertEquals("narration never loops", 0f, loop.level(AudioReactSource.NARRATION, 1, 1, t + d + 0.5), 0f)
        }
        assertEquals(0f, BandSources(null, null, true).level(0, 1, 1, 1.0), 0f)
        assertEquals(0f, BandSources(narr, null, true).level(AudioReactSource.MUSIC, 1, 1, 1.0), 0f)
        assertEquals(0f, BandSources(null, music, true).level(AudioReactSource.NARRATION, 1, 1, 1.0), 0f)
    }

    private companion object {
        val SCALES = listOf(
        "SCALES|2.43782527,1.65151326,2.74679507,4.1135356"
        )
        val RAW = listOf(
        "RAW|0|0.000125558004,7.36977942e-05,0.000129336054,0.000157747688",
        "RAW|5|0.0647614723,0.0411842095,0.0683533186,0.0788196882",
        "RAW|17|0.320562663,0.369800171,0.366099842,0.193399744",
        "RAW|30|0.357312049,0.612087145,0.0760653458,0.0507847439",
        "RAW|59|0.173684594,0.00186607309,0.270531022,0.131561751",
        "RAW|60|0.166905126,0.000106083629,0.240524888,0.160373721",
        "RAW|91|0.429014103,0.610511758,0.345546745,0.244482978",
        "RAW|119|0.225236016,0.00186612193,0.310823114,0.235752611"
        )
        val SMOOTH = listOf(
        "SMOOTH|tight|0|3|0.0288907767",
        "SMOOTH|tight|0|10|0.374192422",
        "SMOOTH|tight|0|40|0.836374953",
        "SMOOTH|tight|0|70|0.380687728",
        "SMOOTH|tight|0|100|0.864095",
        "SMOOTH|tight|1|3|0.0117104537",
        "SMOOTH|tight|1|10|0.183998674",
        "SMOOTH|tight|1|40|0.898497239",
        "SMOOTH|tight|1|70|0.187621854",
        "SMOOTH|tight|1|100|0.898497266",
        "SMOOTH|tight|2|3|0.0341916064",
        "SMOOTH|tight|2|10|0.470228518",
        "SMOOTH|tight|2|40|0.159527473",
        "SMOOTH|tight|2|70|0.264772465",
        "SMOOTH|tight|2|100|0.603642892",
        "SMOOTH|tight|3|3|0.0632820195",
        "SMOOTH|tight|3|10|0.731673723",
        "SMOOTH|tight|3|40|0.997935859",
        "SMOOTH|tight|3|70|0.941141005",
        "SMOOTH|tight|3|100|0.67437707",
        "SMOOTH|medium|0|3|0.0178692532",
        "SMOOTH|medium|0|10|0.284394487",
        "SMOOTH|medium|0|40|0.892971146",
        "SMOOTH|medium|0|70|0.47899205",
        "SMOOTH|medium|0|100|0.953241245",
        "SMOOTH|medium|1|3|0.0071891984",
        "SMOOTH|medium|1|10|0.136324757",
        "SMOOTH|medium|1|40|0.959681312",
        "SMOOTH|medium|1|70|0.222391708",
        "SMOOTH|medium|1|100|0.960032983",
        "SMOOTH|medium|2|3|0.0220112191",
        "SMOOTH|medium|2|10|0.369983388",
        "SMOOTH|medium|2|40|0.378609188",
        "SMOOTH|medium|2|70|0.542886663",
        "SMOOTH|medium|2|100|0.801346743",
        "SMOOTH|medium|3|3|0.041572464",
        "SMOOTH|medium|3|10|0.598104909",
        "SMOOTH|medium|3|40|0.968358418",
        "SMOOTH|medium|3|70|0.994933552",
        "SMOOTH|medium|3|100|0.853301265",
        "SMOOTH|slow|0|3|0.0110967544",
        "SMOOTH|slow|0|10|0.201509702",
        "SMOOTH|slow|0|40|0.922804633",
        "SMOOTH|slow|0|70|0.625182153",
        "SMOOTH|slow|0|100|0.990338123",
        "SMOOTH|slow|1|3|0.00455607727",
        "SMOOTH|slow|1|10|0.0974866772",
        "SMOOTH|slow|1|40|0.986992009",
        "SMOOTH|slow|1|70|0.42199309",
        "SMOOTH|slow|1|100|1",
        "SMOOTH|slow|2|3|0.0140782756",
        "SMOOTH|slow|2|10|0.269102149",
        "SMOOTH|slow|2|40|0.577680347",
        "SMOOTH|slow|2|70|0.743922669",
        "SMOOTH|slow|2|100|0.910381222",
        "SMOOTH|slow|3|3|0.0265240375",
        "SMOOTH|slow|3|10|0.43868385",
        "SMOOTH|slow|3|40|0.925582972",
        "SMOOTH|slow|3|70|1",
        "SMOOTH|slow|3|100|0.938221819"
        )
        val SAMPLE = listOf(
        "SAMPLE|medium|1|0.0000|2.40598449e-05",
        "SAMPLE|medium|1|0.0083|0.000325191673",
        "SAMPLE|medium|1|0.5000|0.962275298",
        "SAMPLE|medium|1|1.2345|0.330444156",
        "SAMPLE|medium|1|1.9000|0.532420082",
        "SAMPLE|medium|1|1.9900|0.350440305",
        "SAMPLE|medium|1|2.0000|0.334766692",
        "SAMPLE|medium|1|2.1000|0"
        )
    }
}
