package com.example.engine.media

import com.example.engine.AudioMath
import com.example.engine.AudioReactSource
import com.example.engine.BandAnalyzer
import com.example.engine.BandTrack
import com.example.engine.EnvelopeMath
import com.example.engine.MouthShape

/**
 * Imported sounds that drive the figure and the audio reactions (L4.7b). A `media` layer opts in with `drives`: "narration"
 * moves the mouth, the acting and the `source: "narration"` reactions; "music" moves the `source: "music"` reactions only.
 * A sound is analysed as it is heard (trim, speed, backwards, filters, volume and fades), each placement on its own loudness
 * scale, so a quiet recording moves the mouth as far as a loud one. Where it overlaps the narration or music, the louder of
 * the two counts. Pure.
 */
object SoundDrive {
    const val NONE = "none"
    const val NARRATION = "narration"
    const val MUSIC = "music"
    val CHOICES: List<String> = listOf(NONE, NARRATION, MUSIC)

    private const val CHUNK = 4096

    /** One placement's loudness bands for one source, from [startSec] on. */
    private class Part(val source: Int, val startSec: Double, val track: BandTrack)

    class Result internal constructor(
        /** Speech envelope and mouth classes on the timeline at [EnvelopeMath.FPS], ending in silence; empty without a voice. */
        val envelope: FloatArray,
        val mouthShapes: IntArray,
        private val parts: List<Any>
    ) {
        val hasVoice: Boolean get() = envelope.isNotEmpty()

        private fun frame(timeSec: Float): Int = (timeSec * EnvelopeMath.FPS).toInt()

        fun amplitudeAt(timeSec: Float): Float {
            val i = frame(timeSec)
            return if (i >= 0 && i < envelope.size) envelope[i] else 0f
        }

        fun shapeAt(timeSec: Float): Int {
            val i = frame(timeSec)
            return if (i >= 0 && i < mouthShapes.size) mouthShapes[i] else MouthShape.CLOSED
        }

        /** The narration's envelope and mouth classes with the voice on top; the same arrays when there is no voice. */
        fun merge(narration: FloatArray, shapes: IntArray): Pair<FloatArray, IntArray> {
            if (!hasVoice) return narration to shapes
            val n = maxOf(narration.size, envelope.size)
            val outEnvelope = FloatArray(n)
            val outShapes = IntArray(n)
            for (i in 0 until n) {
                val spoken = if (i < narration.size) narration[i] else 0f
                val voice = if (i < envelope.size) envelope[i] else 0f
                if (voice > spoken) {
                    outEnvelope[i] = voice
                    outShapes[i] = mouthShapes[i]
                } else {
                    outEnvelope[i] = spoken
                    // a narration without stored classes reads as closed, as the exporters read it
                    if (shapes.isNotEmpty()) outShapes[i] = shapes[minOf(i, shapes.size - 1)]
                }
            }
            return outEnvelope to outShapes
        }

        /** [base] (the narration and music analysis, may be null) with these sounds added. */
        fun wrap(base: AudioReactSource?): AudioReactSource? {
            if (parts.isEmpty()) return base
            val own = parts.map { it as Part }
            return object : AudioReactSource {
                override fun level(source: Int, band: Int, preset: Int, timeSec: Double): Float {
                    var level = base?.level(source, band, preset, timeSec) ?: 0f
                    for (i in own.indices) {
                        val p = own[i]
                        if (p.source != source || !(timeSec >= p.startSec)) continue
                        level = maxOf(level, p.track.level(band, preset, timeSec - p.startSec))
                    }
                    return level
                }
            }
        }
    }

    private fun sourceOf(drives: String): Int =
        if (drives == MUSIC) AudioReactSource.MUSIC else AudioReactSource.NARRATION

    /**
     * The sounds worth analysing: every voice, and a music sound only when something reacts to the music. [reactSources] is
     * [com.example.engine.AudioReactions.sourcesUsed] of the script.
     */
    fun wanted(sounds: List<MediaSound>, reactSources: Set<Int>): List<MediaSound> =
        sounds.filter { it.drives == NARRATION || (it.drives == MUSIC && AudioReactSource.MUSIC in reactSources) }

    /**
     * Analyses [sounds] (from [wanted]); [pcm] gives a file as interleaved stereo at [rate], or null when it cannot be read.
     * Null when nothing could be analysed.
     */
    fun analyze(sounds: List<MediaSound>, rate: Int, reactSources: Set<Int>, pcm: (String) -> ShortArray?): Result? {
        var envelope = FloatArray(0)
        var shapes = IntArray(0)
        val parts = ArrayList<Part>()
        val perFrame = (rate / EnvelopeMath.FPS).coerceAtLeast(1)
        for (sound in sounds) {
            val fx = MediaCues.render(listOf(sound), rate, HashSet(), pcm).singleOrNull() ?: continue
            val voice = sound.drives == NARRATION
            val source = sourceOf(sound.drives)
            val bands = if (source in reactSources) BandAnalyzer.Stream(rate) else null
            val startFrame = fx.startSample / 2
            val firstFrame = startFrame / perFrame
            val framer = if (voice) EnvelopeMath.Framer(rate) else null
            // silence up to the sound's own start keeps the frames on the timeline's grid
            if (framer != null) repeat(startFrame % perFrame) { framer.add(0.0) }
            forEachMono(fx) { chunk, n ->
                if (framer != null) for (i in 0 until n) framer.add(chunk[i].toDouble())
                bands?.push(chunk, n)
            }
            if (bands != null) parts.add(Part(source, startFrame.toDouble() / rate, BandTrack(bands.finish())))
            if (framer != null) {
                val heard = framer.finish()
                val end = firstFrame + heard.envelope.size + 1   // one silent frame: readers hold the last value
                if (end > envelope.size) {
                    envelope = envelope.copyOf(end)
                    shapes = shapes.copyOf(end)
                }
                for (i in heard.envelope.indices) {
                    if (heard.envelope[i] > envelope[firstFrame + i]) {
                        envelope[firstFrame + i] = heard.envelope[i]
                        shapes[firstFrame + i] = heard.mouthShapes[i]
                    }
                }
            }
        }
        return if (envelope.isEmpty() && parts.isEmpty()) null else Result(envelope, shapes, parts)
    }

    /** The placed sound as mono -1 to 1 in chunks, with its volume curve applied, as the mixer would play it. */
    private inline fun forEachMono(fx: AudioMath.PlacedEffect, use: (FloatArray, Int) -> Unit) {
        val curve = fx.curve?.takeIf { it.positions.isNotEmpty() }
        val frames = fx.length / 2
        val chunk = FloatArray(CHUNK)
        var segment = 0
        var n = 0
        for (f in 0 until frames) {
            val k = f * 2
            var gain = fx.volume
            if (curve != null) {
                while (segment < curve.positions.size - 1 && curve.positions[segment + 1] <= k) segment++
                gain *= curve.gain(segment, k)
            }
            chunk[n++] = (fx.samples[fx.offset + k] + fx.samples[fx.offset + k + 1]) * gain / 65536f
            if (n == CHUNK) {
                use(chunk, n)
                n = 0
            }
        }
        if (n > 0) use(chunk, n)
    }
}
