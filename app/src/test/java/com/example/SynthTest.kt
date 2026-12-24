package com.example

import com.example.engine.SoundEffectCue
import com.example.engine.audio.sounds
import com.example.engine.audio.SynthCues
import com.example.engine.audio.SynthBank
import com.example.engine.audio.SynthPresets
import com.example.engine.AudioMath
import com.example.engine.audio.SynthCache
import com.example.engine.audio.SynthDelay
import com.example.engine.audio.SynthFilter
import com.example.engine.audio.SynthLfo
import com.example.engine.audio.SynthMusic
import com.example.engine.audio.SynthNotes
import com.example.engine.audio.SynthRecipe
import com.example.engine.audio.SynthRender
import com.example.engine.audio.SynthSongs
import com.example.engine.audio.SynthTrack
import com.example.engine.audio.SynthVoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SynthTest {
    private fun one(v: SynthVoice, seed: Int = 1) = SynthRecipe(id = "t", seed = seed, voices = listOf(v))
    private fun left(r: SynthRecipe): IntArray {
        val s = SynthRender.render(r).samples
        return IntArray(s.size / 2) { s[it * 2].toInt() }
    }

    /** The voices of CASES in tools/acting_proto/synth_proto.py, with the samples it prints. */
    @Test
    fun matchesThePythonTwin() {
        val at = intArrayOf(1, 100, 500, 1000, 1500, 2000)
        val cases = listOf(
            one(SynthVoice("square", "1800", dur = 0.05, adsr = listOf(0.001, 0.02, 0.2, 0.02), gain = 0.5, slideTo = "900",
                filter = SynthFilter("low", 5000.0))) to intArrayOf(30, -1216, 10115, 3540, -2613, 843),
            one(SynthVoice("noise", "440", dur = 0.55, adsr = listOf(0.25, 0.2, 0.4, 0.2), gain = 0.6,
                filter = SynthFilter("band", 1800.0)), seed = 7) to intArrayOf(0, 6, 153, -553, 116, -31),
            one(SynthVoice("saw", "220", dur = 0.3, adsr = listOf(0.005, 0.1, 0.6, 0.05), gain = 0.4,
                filter = SynthFilter("high", 600.0))) to intArrayOf(1, -10340, -8972, -80, -3, -88),
            one(SynthVoice("triangle", "330", dur = 0.3, adsr = listOf(0.01, 0.1, 0.5, 0.1), gain = 0.5))
                to intArrayOf(-34, -85, 66, 14760, -1039, -12056),
            one(SynthVoice("sine", "523.25", dur = 0.4, adsr = listOf(0.005, 0.1, 0.5, 0.2), gain = 0.3))
                to intArrayOf(6, 4225, -3257, -6258, -7823, -7836)
        )
        for ((c, case) in cases.withIndex()) {
            val x = left(case.first)
            for ((i, n) in at.withIndex()) assertEquals("case $c sample $n", case.second[i], x[n])
        }
    }

    private val rich = SynthRecipe(
        id = "rich", seed = 5, len = 1.0, delay = SynthDelay(0.11, 0.4, 0.5),
        voices = listOf(
            SynthVoice("saw", "C3", dur = 0.7, filter = SynthFilter("low", 900.0, 3.0), lfo = SynthLfo("cutoff", 4.0, 1.5)),
            SynthVoice("square", "G4", at = 0.1, dur = 0.4, pan = -0.6, lfo = SynthLfo("pitch", 6.0, 0.4)),
            SynthVoice("noise", at = 0.2, dur = 0.3, pan = 0.8, lfo = SynthLfo("gain", 12.0, 1.0)),
            SynthVoice("sine", "E5", at = 0.3, dur = 0.5, slideTo = "E6")
        )
    )

    @Test
    fun rendersTheSameBitsEveryTimeAndOnEveryMachine() {
        val a = SynthRender.render(rich).samples
        assertTrue("repeat", a.contentEquals(SynthRender.render(rich).samples))
        assertEquals(44100 * 2, a.size)
        val crc = java.util.zip.CRC32()
        for (s in a) { crc.update(s.toInt() and 0xFF); crc.update((s.toInt() shr 8) and 0xFF) }
        println("CAPTURE|synth:crc|${crc.value}")
        assertEquals("pinned checksum", PINNED_CRC, crc.value)
        assertTrue("seed changes noise", !a.contentEquals(SynthRender.render(rich.copy(seed = 6)).samples))
    }

    @Test
    fun envelopeAttacksSustainsAndReleasesOnTime() {
        val x = left(one(SynthVoice("square", "100", dur = 1.0, adsr = listOf(0.1, 0.1, 0.5, 0.2), gain = 0.5)))
        fun peak(from: Double, to: Double) = (( from * 44100).toInt() until (to * 44100).toInt()).maxOf { kotlin.math.abs(x[it]) }
        assertTrue("starts quiet", peak(0.0, 0.01) < 2000)
        assertTrue("attack peak", peak(0.09, 0.11) > 15500)
        assertTrue("sustain ${peak(0.3, 0.7)}", peak(0.3, 0.7) in 8000..8400)
        assertTrue("released", peak(0.99, 1.0) < 600)
    }

    /** Magnitude squared of a Hann-windowed 16384-point frame. */
    private fun power(x: IntArray, from: Int = 4096): DoubleArray {
        val n = 16384
        val re = DoubleArray(n) { x[from + it] * (0.5 - 0.5 * kotlin.math.cos(2 * Math.PI * it / n)) }
        val im = DoubleArray(n)
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j or bit
            if (i < j) { val t = re[i]; re[i] = re[j]; re[j] = t }
        }
        var len = 2
        while (len <= n) {
            for (i in 0 until n step len) for (k in 0 until len / 2) {
                val w = -2 * Math.PI * k / len
                val wr = kotlin.math.cos(w); val wi = kotlin.math.sin(w)
                val a = i + k; val b = a + len / 2
                val tr = re[b] * wr - im[b] * wi; val ti = re[b] * wi + im[b] * wr
                re[b] = re[a] - tr; im[b] = im[a] - ti; re[a] += tr; im[a] += ti
            }
            len *= 2
        }
        return DoubleArray(n / 2) { re[it] * re[it] + im[it] * im[it] }
    }

    private fun bin(hz: Double) = (hz * 16384 / 44100).toInt()
    private fun db(a: Double, b: Double) = 10 * kotlin.math.log10(a / b)

    @Test
    fun theLowPassShapesNoiseAndTheSquareAliasesLittle() {
        val noise = power(left(one(SynthVoice("noise", dur = 1.0, adsr = listOf(0.001, 0.001, 1.0, 0.001),
            filter = SynthFilter("low", 1800.0)))))
        fun mean(p: DoubleArray, lo: Double, hi: Double) = (bin(lo)..bin(hi)).sumOf { p[it] } / (bin(hi) - bin(lo) + 1)
        val roll = db(mean(noise, 7000.0, 9000.0), mean(noise, 100.0, 1000.0))
        val square = power(left(one(SynthVoice("square", "2637", dur = 1.0, adsr = listOf(0.001, 0.001, 1.0, 0.001)))))
        var alias = 0.0
        var all = 0.0
        for (i in 2..bin(15000.0)) {
            val hz = i * 44100.0 / 16384
            val near = (1..9 step 2).any { kotlin.math.abs(hz - it * 2637.0) < 12.0 }
            all += square[i]
            if (!near) alias += square[i]
        }
        val aliasDb = db(alias, all)
        println("CAPTURE|synth:spectrum|lowpass=$roll dB alias=$aliasDb dB")
        assertTrue("low pass $roll", roll < -24.0)
        assertTrue("alias $aliasDb", aliasDb < -35.0)
    }

    @Test
    fun aRenderedCueSurvivesTheExportMixUnchanged() {
        val pcm = SynthRender.render(one(SynthVoice("sine", "C5", dur = 0.2))).samples
        val out = ShortArray(pcm.size + 400)
        val fx = listOf(AudioMath.PlacedEffect(200, pcm, 1f))
        AudioMath.mixChunk(out, IntArray(out.size), 0, out.size, null, 0f, null, 0f, false, fx)
        assertTrue("null test", out.copyOfRange(200, 200 + pcm.size).contentEquals(pcm))
        assertTrue("silence around", out.take(200).all { it.toInt() == 0 } && out.takeLast(200).all { it.toInt() == 0 })
    }

    @Test
    fun badInputDegradesWithAWarningAndGuardsAreNamed() {
        val bad = SynthRecipe("b", voices = listOf(
            SynthVoice("organ"), SynthVoice(note = "H9"), SynthVoice(filter = SynthFilter("comb"), dur = 0.1),
            SynthVoice(lfo = SynthLfo("speed"), dur = 0.1, gain = Double.NaN), SynthVoice(dur = Double.NaN)
        ))
        val w = SynthRender.render(bad).warnings.joinToString()
        for (word in listOf("organ", "H9", "comb", "speed")) assertTrue(word, word in w)
        val long = SynthRender.render(SynthRecipe("l", len = 99.0))
        assertEquals(30 * 44100 * 2, long.samples.size)
        assertTrue("cut", "cut at 30 s" in long.warnings.joinToString())
        val crowd = SynthRecipe("c", voices = List(40) { SynthVoice(dur = 0.1, gain = 0.01) })
        assertTrue("32", "32 voices" in SynthRender.render(crowd).warnings.joinToString())
        val inTurn = SynthRecipe("s", voices = List(40) { SynthVoice(at = it * 0.1, dur = 0.05) })
        assertTrue("in turn is fine", SynthRender.render(inTurn).warnings.isEmpty())
        assertEquals(0, SynthRender.render(SynthRecipe()).samples.size)
    }

    @Test
    fun echoesRepeatAtTheDelayTimeAndTheTailIsKept() {
        val dry = one(SynthVoice("sine", "A4", dur = 0.05))
        val wet = left(dry.copy(delay = SynthDelay(time = 0.1, feedback = 0.5, mix = 0.5)))
        val x = left(dry)
        // Echoes at 0.1, 0.2 ... while at least 1 percent loud: 0.5 halves six times.
        assertEquals("tail", x.size + 6 * 4410, wet.size)
        for (i in intArrayOf(100, 500, 1000)) {
            assertTrue("first echo", kotlin.math.abs(wet[4410 + i] - x[i] / 2) <= 1)
            assertTrue("second echo", kotlin.math.abs(wet[8820 + i] - x[i] / 4) <= 1)
        }
    }

    @Test
    fun notesAreEqualTempered() {
        assertEquals(440.0.toFloat(), SynthNotes.hz("A4")!!.toFloat())
        assertTrue("C4", kotlin.math.abs(SynthNotes.hz("C4")!! - 261.6256) < 0.001)
        assertEquals(SynthNotes.hz("A#3"), SynthNotes.hz("Bb3"))
        assertEquals(880.0, SynthNotes.hz("880"))
        assertTrue("junk", SynthNotes.hz("x") == null && SynthNotes.hz("C") == null && SynthNotes.hz("") == null)
    }

    @Test
    fun musicPlaysPatternsInTimeWithChords() {
        val pluck = SynthRecipe("pluck", voices = listOf(SynthVoice("sine", "A4", dur = 0.1, gain = 0.3)))
        val song = SynthMusic("m", bpm = 120.0, bars = 1, tracks = listOf(SynthTrack("pluck", "A4 . C5+E5 ."), SynthTrack("none", "C4")))
        val r = SynthSongs.render(song, mapOf("pluck" to pluck))
        assertEquals(2 * 44100 * 2, r.samples.size)
        assertTrue("names the missing recipe", "none" in r.warnings.joinToString())
        fun loud(step: Int) = (0 until 2000).any { r.samples[(step * 11025 + it) * 2].toInt() != 0 }
        for (step in 0 until 8) assertEquals("step $step", step % 2 == 0, loud(step))
        // The first note is the recipe itself: same pitch, so the same samples.
        val alone = SynthRender.render(pluck).samples
        assertTrue("same samples", r.samples.copyOfRange(0, alone.size).contentEquals(alone))
    }

    @Test
    fun theCacheSharesEqualRecipesAndKeepsItsBudget() {
        val cache = SynthCache(budgetBytes = 40_000)
        val a = one(SynthVoice(dur = 0.1))
        assertTrue("shared", cache.get(a) === cache.get(a.copy()))
        for (i in 1..5) cache.get(one(SynthVoice(dur = 0.1, gain = i * 0.1)))
        assertTrue("budget ${cache.bytes}", cache.bytes <= 40_000)
    }

    @Test
    fun rendersAtLeastTwentyTimesRealTime() {
        val heavy = SynthRecipe("h", voices = List(16) {
            SynthVoice("saw", "${110 + it * 37}", dur = 5.0, gain = 0.05, filter = SynthFilter("low", 1500.0), lfo = SynthLfo("cutoff", 3.0, 1.0))
        })
        val best = (1..3).minOf { val t = System.nanoTime(); SynthRender.render(heavy); (System.nanoTime() - t) / 1e9 }
        println("CAPTURE|synth:speed|${5.0 / best} x real time, 16 filtered voices")
        assertTrue("speed ${5.0 / best}", 5.0 / best >= 20.0)
    }

    private companion object { const val PINNED_CRC = 2428156233L }

    @Test
    fun everyPresetRendersCleanlyAndAProjectRecipeWinsOverIt() {
        assertEquals(SynthPresets.IDS, SynthPresets.ALL.map { it.id })
        for (r in SynthPresets.ALL) {
            val pcm = SynthRender.render(r)
            assertTrue("${r.id}: ${pcm.warnings}", pcm.warnings.isEmpty())
            val peak = pcm.samples.maxOf { kotlin.math.abs(it.toInt()) }
            assertTrue("${r.id} peak $peak", peak in 9000..32000)
            assertTrue("${r.id} length", pcm.samples.size in 1000..(44100 * 2))
        }
        val mine = SynthRecipe("click", voices = listOf(SynthVoice(dur = 0.2)))
        assertTrue(SynthBank(listOf(mine)).sounds()["click"] === mine)
        assertEquals(14, SynthBank(listOf(mine)).sounds().size)
        val cue = SoundEffectCue(1f, "bong", 1f)
        assertEquals(1, SynthCues.plan(listOf(cue), emptySet(), SynthBank(), emptyMap()).placements.size)
        assertEquals("an imported clip wins", listOf(cue), SynthCues.plan(listOf(cue), setOf("bong"), SynthBank(), emptyMap()).clipCues)
    }

    @Test
    fun aManyVoicedInstrumentStillPlaysChords() {
        val song = SynthMusic("m", bpm = 120.0, bars = 1, tracks = listOf(SynthTrack("pluck", "A4+C5+E5 .")))
        val r = SynthSongs.render(song, SynthBank().sounds())
        assertTrue(r.warnings.toString(), r.warnings.isEmpty())
    }
}
