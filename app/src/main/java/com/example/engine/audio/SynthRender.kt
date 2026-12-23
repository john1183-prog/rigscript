package com.example.engine.audio

import com.example.engine.AudioMath

/** Interleaved stereo 16-bit PCM at 44.1 kHz, the mixer's own format. */
class SynthPcm(val samples: ShortArray, val warnings: List<String>)

/**
 * The one offline renderer, shared by preview and export. Bit-exact on every device: oscillators run on a 32-bit
 * integer phase, sine comes from a table built with StrictMath, noise from a local xorshift, and the rest is plain
 * IEEE double arithmetic with StrictMath. The Python twin is tools/acting_proto/synth_proto.py.
 */
object SynthRender {
    private const val SR = SynthLimits.SAMPLE_RATE
    private const val TABLE_BITS = 14
    private const val TABLE = 1 shl TABLE_BITS
    private const val CONTROL = 32
    private const val TURN = 4294967296.0
    private val SINE = DoubleArray(TABLE + 1) { StrictMath.sin(2.0 * StrictMath.PI * it / TABLE) }

    fun render(recipe: SynthRecipe): SynthPcm {
        val warnings = ArrayList<String>()
        val sum = sum(recipe, 1.0, warnings)
        val out = ShortArray(sum.size) { AudioMath.limitToShort(toInt(sum[it])) }
        return SynthPcm(out, warnings.distinct())
    }

    internal fun toInt(x: Double): Int = (x * 32767.0).coerceIn(-1e9, 1e9).toInt()

    private fun finite(x: Double, fallback: Double) = if (x.isNaN() || x.isInfinite()) fallback else x

    private class Placed(val voice: SynthVoice, val index: Int, val start: Int, val count: Int, val f0: Double, val f1: Double)

    /** The recipe as an unclipped stereo sum, every pitch multiplied by [ratio] (used by music patterns). */
    internal fun sum(recipe: SynthRecipe, ratio: Double, warnings: MutableList<String>): DoubleArray {
        val name = "recipe '${recipe.id}'"
        var voices = recipe.voices
        if (voices.size > SynthLimits.MAX_VOICES_PER_RECIPE) {
            warnings.add("$name: only the first ${SynthLimits.MAX_VOICES_PER_RECIPE} voices are used")
            voices = voices.take(SynthLimits.MAX_VOICES_PER_RECIPE)
        }
        val placed = ArrayList<Placed>(voices.size)
        for ((i, v) in voices.withIndex()) {
            if (v.wave !in WAVES) { warnings.add("$name: unknown wave '${v.wave}', voice skipped"); continue }
            val f0 = SynthNotes.hz(v.note)
            if (f0 == null) { warnings.add("$name: unknown note '${v.note}', voice skipped"); continue }
            var f1 = f0
            if (v.slideTo != null) {
                val to = SynthNotes.hz(v.slideTo)
                if (to == null) warnings.add("$name: unknown note '${v.slideTo}', no slide") else f1 = to
            }
            val at = finite(v.at, 0.0).coerceIn(0.0, SynthLimits.MAX_RECIPE_SEC)
            val dur = finite(v.dur, 0.0).coerceIn(0.0, SynthLimits.MAX_RECIPE_SEC)
            if (finite(v.at, 0.0) + finite(v.dur, 0.0) > SynthLimits.MAX_RECIPE_SEC) {
                warnings.add("$name: cut at ${SynthLimits.MAX_RECIPE_SEC.toInt()} s")
            }
            val count = (dur * SR).toInt()
            if (count > 0) placed.add(Placed(v, i, (at * SR).toInt(), count, f0 * ratio, f1 * ratio))
        }
        var len = finite(recipe.len, 0.0)
        if (len <= 0.0) {
            len = (placed.maxOfOrNull { it.start + it.count } ?: 0) / SR.toDouble()
            // Room for the echoes to die away, to the guard at most (an automatic tail is not worth a warning).
            if (len > 0.0) len = minOf(len + tail(recipe.delay), maxOf(len, SynthLimits.MAX_RECIPE_SEC))
        }
        if (len > SynthLimits.MAX_RECIPE_SEC) {
            warnings.add("$name: cut at ${SynthLimits.MAX_RECIPE_SEC.toInt()} s")
            len = SynthLimits.MAX_RECIPE_SEC
        }
        val frames = (len * SR).toInt()
        val out = DoubleArray(frames * 2)
        val ends = java.util.PriorityQueue<Int>()
        for (p in placed.sortedWith(compareBy<Placed> { it.start }.thenBy { it.index })) {
            while (ends.isNotEmpty() && ends.peek()!! <= p.start) ends.poll()
            if (ends.size >= SynthLimits.MAX_VOICES_AT_ONCE) {
                warnings.add("$name: more than ${SynthLimits.MAX_VOICES_AT_ONCE} voices at once, some are silent")
                continue
            }
            ends.add(p.start + p.count)
            voice(p, recipe.seed, name, warnings, out, frames)
        }
        recipe.delay?.let { delay(out, it) }
        return out
    }

    private val WAVES = setOf("sine", "triangle", "saw", "square", "noise")

    private fun sine(phase: Int): Double {
        val u = phase.toLong() and 0xFFFFFFFFL
        val i = (u ushr (32 - TABLE_BITS)).toInt()
        val frac = (u and ((1L shl (32 - TABLE_BITS)) - 1)).toDouble() / (1L shl (32 - TABLE_BITS))
        return SINE[i] + (SINE[i + 1] - SINE[i]) * frac
    }

    /** PolyBLEP: rounds a step over one sample on each side, which keeps the folded harmonics down. */
    private fun blep(t: Double, dt: Double): Double = when {
        t < dt -> { val x = t / dt; x + x - x * x - 1.0 }
        t > 1.0 - dt -> { val x = (t - 1.0) / dt; x * x + x + x + 1.0 }
        else -> 0.0
    }

    internal fun noiseSeed(seed: Int, index: Int): Int {
        var x = seed * -1640531535 + (index + 1) * -2048144789
        x = x xor (x ushr 16)
        x *= -2048144789
        x = x xor (x ushr 13)
        return if (x == 0) 1 else x
    }

    private fun voice(p: Placed, seed: Int, name: String, warnings: MutableList<String>, out: DoubleArray, frames: Int) {
        val v = p.voice
        val n = p.count
        val a = finite(v.adsr.getOrElse(0) { 0.005 }, 0.005).coerceAtLeast(0.0001)
        val d = finite(v.adsr.getOrElse(1) { 0.1 }, 0.1).coerceAtLeast(0.0001)
        val s = finite(v.adsr.getOrElse(2) { 0.7 }, 0.7).coerceIn(0.0, 1.0)
        val r = finite(v.adsr.getOrElse(3) { 0.1 }, 0.1).coerceAtLeast(0.0001)
        val gain = finite(v.gain, 0.0).coerceIn(-8.0, 8.0)
        val pan = finite(v.pan, 0.0).coerceIn(-1.0, 1.0)
        val left = gain * minOf(1.0, 1.0 - pan)
        val right = gain * minOf(1.0, 1.0 + pan)

        var filterType = v.filter?.type
        if (filterType != null && filterType != "low" && filterType != "high" && filterType != "band") {
            warnings.add("$name: unknown filter '$filterType', ignored")
            filterType = null
        }
        val cutoff = finite(v.filter?.hz ?: 2000.0, 2000.0)
        val k = 1.0 / finite(v.filter?.q ?: 0.707, 0.707).coerceIn(0.1, 40.0)

        var target = v.lfo?.target
        if (target != null && target != "pitch" && target != "gain" && target != "cutoff") {
            warnings.add("$name: unknown lfo target '$target', ignored")
            target = null
        }
        val lfoStep = (finite(v.lfo?.hz ?: 0.0, 0.0).coerceIn(0.0, 2000.0) / SR * TURN).toLong().toInt()
        val depth = finite(v.lfo?.depth ?: 0.0, 0.0).coerceIn(-48.0, 48.0)

        var phase = 0
        var lfoPhase = 0
        var noise = noiseSeed(seed, p.index)
        var c1 = 0.0
        var c2 = 0.0
        var a1 = 0.0
        var a2 = 0.0
        var a3 = 0.0
        var bend = 1.0
        var lfo = 0.0
        val end = n.toDouble() / SR
        val count = minOf(n, frames - p.start)
        for (i in 0 until count) {
            if (i % CONTROL == 0) {
                lfo = if (target != null) sine(lfoPhase) else 0.0
                bend = if (target == "pitch") StrictMath.pow(2.0, lfo * depth / 12.0) else 1.0
                if (filterType != null) {
                    val swept = if (target == "cutoff") cutoff * StrictMath.pow(2.0, lfo * depth) else cutoff
                    val g = StrictMath.tan(StrictMath.PI * swept.coerceIn(10.0, 0.45 * SR) / SR)
                    a1 = 1.0 / (1.0 + g * (g + k))
                    a2 = g * a1
                    a3 = g * a2
                }
            }
            val glide = if (n > 1) i.toDouble() / (n - 1) else 0.0
            val f = ((p.f0 + (p.f1 - p.f0) * glide) * bend).coerceIn(0.0, 0.45 * SR)
            val dt = f / SR
            phase += (dt * TURN).toLong().toInt()
            lfoPhase += lfoStep
            var x = when (v.wave) {
                "sine" -> sine(phase)
                "noise" -> {
                    noise = noise xor (noise shl 13)
                    noise = noise xor (noise ushr 17)
                    noise = noise xor (noise shl 5)
                    noise / 2147483648.0
                }
                else -> {
                    val t = (phase.toLong() and 0xFFFFFFFFL) / TURN
                    when (v.wave) {
                        "triangle" -> { val u = t + 0.5; 4.0 * StrictMath.abs(u - StrictMath.floor(u) - 0.5) - 1.0 }
                        "saw" -> { val u = (t + 0.5) % 1.0; 2.0 * u - 1.0 - blep(u, dt) }
                        else -> (if (t < 0.5) 1.0 else -1.0) + blep(t, dt) - blep((t + 0.5) % 1.0, dt)
                    }
                }
            }
            val time = i.toDouble() / SR
            val body = when {
                time < a -> time / a
                time < a + d -> 1.0 + (s - 1.0) * (time - a) / d
                else -> s
            }
            x *= body * ((end - time) / r).coerceIn(0.0, 1.0)
            if (filterType != null) {
                val v3 = x - c2
                val v1 = a1 * c1 + a2 * v3
                val v2 = c2 + a2 * c1 + a3 * v3
                c1 = 2.0 * v1 - c1
                c2 = 2.0 * v2 - c2
                x = when (filterType) { "low" -> v2; "band" -> v1; else -> x - k * v1 - v2 }
            }
            if (target == "gain") x *= 1.0 - StrictMath.abs(depth).coerceAtMost(1.0) * (0.5 - 0.5 * lfo)
            val j = (p.start + i) * 2
            out[j] += x * left
            out[j + 1] += x * right
        }
    }

    /** Seconds until the echoes fall below 1 percent of the dry level. */
    private fun tail(d: SynthDelay?): Double {
        if (d == null) return 0.0
        val time = finite(d.time, 0.25).coerceIn(0.001, SynthLimits.MAX_RECIPE_SEC)
        val feedback = finite(d.feedback, 0.0).coerceIn(0.0, 0.95)
        var level = finite(d.mix, 0.0).coerceIn(0.0, 2.0)
        var seconds = 0.0
        while (level >= 0.01 && seconds < SynthLimits.MAX_RECIPE_SEC) {
            seconds += time
            level *= feedback
        }
        return seconds
    }

    private fun delay(out: DoubleArray, d: SynthDelay) {
        val frames = (finite(d.time, 0.25).coerceIn(0.001, SynthLimits.MAX_RECIPE_SEC) * SR).toInt()
        val feedback = finite(d.feedback, 0.0).coerceIn(0.0, 0.95)
        val mix = finite(d.mix, 0.0).coerceIn(0.0, 2.0)
        val step = frames * 2
        if (step >= out.size) return
        val line = DoubleArray(out.size)
        for (i in step until out.size) line[i] = out[i - step] + feedback * line[i - step]
        for (i in step until out.size) out[i] += mix * line[i]
    }
}
