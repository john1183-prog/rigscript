package com.example.engine.media

import com.example.data.MediaItem
import com.example.data.OverlayLayer
import com.example.engine.AudioMath
import com.example.engine.EasingMath

/** One imported sound on the timeline. [points] is its volume curve, (seconds from the start, level), empty when flat. */
data class MediaSound(
    val path: String,
    val startSec: Float,
    /** Where in the file it starts. */
    val trimSec: Float,
    /** How long it plays on the timeline (the file may be shorter). */
    val lengthSec: Float,
    val gain: Float,
    val fadeInSec: Float,
    val fadeOutSec: Float,
    val keys: List<Pair<Float, Float>>,
    val eases: List<String>,
    /** L4.7: how fast it plays, whether backwards, and its filters (0 = off). */
    val speed: Float = 1f,
    val reverse: Boolean = false,
    val lowPassHz: Float = 0f,
    val highPassHz: Float = 0f,
    /** L4.7b: what it moves besides being heard, one of [SoundDrive.CHOICES]. */
    val drives: String = SoundDrive.NONE
) {
    /** Needs a processed copy; a plain sound is mixed straight from the decoded file. */
    val shaped: Boolean get() = speed != 1f || reverse || lowPassHz > 0f || highPassHz > 0f
}

/**
 * The imported sounds a script places (L4.4), shared by preview and export: a `media` layer whose item is a sound, or a
 * video with sound (L4.5), plays
 * from `startSec` to `endSec`, starting `trimSec` into the file, at `gain`, with `fadeIn`/`fadeOut` seconds and, when its
 * `anim` keyframes name `gain`, that volume curve. Pure.
 */
object MediaCues {
    const val MAX_GAIN = 4f

    /** A ramp this short at a cut into or out of a file, so a trim does not click. */
    private const val DECLICK_SEC = 0.003f

    /** The volume curve is followed in steps of this length (straight lines between). */
    private const val STEP_SEC = 0.01f

    fun plan(layers: List<OverlayLayer>, library: List<MediaItem>): List<MediaSound> {
        if (library.isEmpty()) return emptyList()
        // a video's own sound is an imported sound like any other: same window, trim, gain and fades (L4.5)
        val sounds = library.filter { it.kind == MediaItem.AUDIO || (it.kind == MediaItem.VIDEO && it.hasSound) }
            .associateBy { it.id }
        if (sounds.isEmpty()) return emptyList()
        val out = ArrayList<MediaSound>()
        for (l in layers) {
            if (l.type != "media") continue
            val item = sounds[l.media] ?: continue
            var start = finite(l.startSec).coerceAtLeast(0f)
            val speed = SoundShaping.speed(l.speed)
            val reverse = l.reverse
            // A reversed video holds its last frame while its stretch runs past the file's end; its sound waits as long.
            val inFile = item.durationSec - finite(l.trimSec).coerceAtLeast(0f)
            if (reverse && item.kind == MediaItem.VIDEO && inFile > 0f) start = maxOf(start, finite(l.endSec) - inFile / speed)
            // a layer that starts before 0 plays what is left of it (backwards, what is left is the start of the stretch)
            val trim = finite(l.trimSec).coerceAtLeast(0f) + (if (reverse) 0f else (start - finite(l.startSec)) * speed)
            val length = finite(l.endSec) - start
            if (!(length > 0f)) continue
            val span = finite(l.endSec) - finite(l.startSec)
            val cut = start - finite(l.startSec)
            val keyed = l.anim.orEmpty().filter { it.gain != null && it.t.isFinite() }.sortedBy { it.t }
            val keys = if (keyed.isEmpty()) emptyList() else {
                val list = ArrayList<Pair<Float, Float>>()
                if (keyed.first().t > 0f) list.add(-cut to clampGain(l.gain))
                for (k in keyed) list.add(k.t.coerceIn(0f, 1f) * span - cut to clampGain(k.gain!!))
                list
            }
            val eases = if (keyed.isEmpty()) emptyList() else
                (if (keyed.first().t > 0f) listOf("linear") else emptyList()) + keyed.map { it.ease }
            out.add(MediaSound(item.filePath, start, trim, length, clampGain(l.gain),
                finite(l.fadeIn).coerceAtLeast(0f), finite(l.fadeOut).coerceAtLeast(0f), keys, eases,
                speed, reverse, SoundShaping.cutoff(l.lowPassHz), SoundShaping.cutoff(l.highPassHz),
                if (l.drives in SoundDrive.CHOICES) l.drives else SoundDrive.NONE))
        }
        return out
    }

    /** When the last placed picture or sound ends: a video made only of media must not stop at the last pose event. */
    fun endSec(layers: List<OverlayLayer>): Float {
        var end = 0f
        for (l in layers) if (l.type == "media" && l.endSec.isFinite() && l.endSec > end) end = l.endSec
        return end
    }

    /** The volume at [t] seconds after the sound starts, before the fades. */
    fun levelAt(s: MediaSound, t: Float): Float {
        val k = s.keys
        if (k.isEmpty()) return s.gain
        if (t <= k[0].first) return k[0].second
        for (i in 1 until k.size) {
            if (t <= k[i].first) {
                val (t0, v0) = k[i - 1]
                val (t1, v1) = k[i]
                if (t1 <= t0) return v1
                return v0 + (v1 - v0) * EasingMath.ease(s.eases[i - 1], (t - t0) / (t1 - t0))
            }
        }
        return k.last().second
    }

    /**
     * The sounds as mixer effects over the decoded files (interleaved stereo at [rate]): the samples are not copied, a
     * trim is an offset and fades are a volume curve. [pcm] returns null for a file that cannot be read; it is asked once
     * per path and the path is reported in [unreadable].
     */
    fun render(
        sounds: List<MediaSound>, rate: Int, unreadable: MutableSet<String>, pcm: (String) -> ShortArray?
    ): List<AudioMath.PlacedEffect> {
        val decoded = HashMap<String, ShortArray?>()
        val out = ArrayList<AudioMath.PlacedEffect>(sounds.size)
        for (s in sounds) {
            val samples = if (decoded.containsKey(s.path)) decoded[s.path] else pcm(s.path).also { decoded[s.path] = it }
            if (samples == null) { unreadable.add(s.path); continue }
            val source = if (!s.shaped) samples else SoundShaping.shape(
                samples, rate, s.trimSec, s.lengthSec, s.speed, s.reverse, s.lowPassHz, s.highPassHz)
            val frames = source.size / 2
            val from = if (s.shaped) 0 else (s.trimSec.toDouble() * rate).toLong().coerceIn(0L, frames.toLong()).toInt()
            val wanted = (s.lengthSec.toDouble() * rate).toLong().coerceAtLeast(0L)
            val count = minOf(wanted, (frames - from).toLong()).toInt()
            if (count <= 0) continue
            val stopsEarly = if (!s.shaped) from + count < frames
                else s.reverse || (s.trimSec + s.lengthSec * s.speed).toDouble() * rate < samples.size / 2
            val curve = curve(s, count, rate, cutAtStart = s.trimSec > 0f || s.reverse, cutAtEnd = stopsEarly)
            val start = (s.startSec.toDouble() * rate).toInt().coerceAtLeast(0) * 2
            out.add(AudioMath.PlacedEffect(start, source, if (curve == null) s.gain else 1f, from * 2, count * 2, curve))
        }
        return out
    }

    private fun curve(s: MediaSound, frames: Int, rate: Int, cutAtStart: Boolean, cutAtEnd: Boolean): AudioMath.GainCurve? {
        val len = frames.toFloat() / rate
        // a fade shorter than one frame cannot be drawn: left in, it would stretch into a ramp over the whole sound
        fun atLeastAFrame(v: Float) = if (v * rate >= 1f) v else 0f
        val fadeIn = atLeastAFrame(maxOf(s.fadeInSec, if (cutAtStart) DECLICK_SEC else 0f))
        val fadeOut = atLeastAFrame(maxOf(s.fadeOutSec, if (cutAtEnd) DECLICK_SEC else 0f))
        if (s.keys.isEmpty() && fadeIn <= 0f && fadeOut <= 0f) return null

        val times = ArrayList<Float>()
        times.add(0f)
        if (s.keys.isNotEmpty()) {
            var t = STEP_SEC
            while (t < len) { times.add(t); t += STEP_SEC }
            for ((k, _) in s.keys) if (k > 0f && k < len) times.add(k)
        }
        if (fadeIn > 0f && fadeIn < len) times.add(fadeIn)
        if (fadeOut > 0f && fadeOut < len) times.add(len - fadeOut)
        if (fadeIn > 0f && fadeOut > 0f && fadeIn + fadeOut > len) times.add(len * fadeIn / (fadeIn + fadeOut))
        times.add(len)
        times.sort()

        val pos = IntArray(times.size)
        val gains = FloatArray(times.size)
        var n = 0
        for ((i, t) in times.withIndex()) {
            val at = Math.round(t.toDouble() * rate).toInt().coerceIn(0, frames) * 2
            // two times on one frame: the first counts, except at the very end
            if (n > 0 && at <= pos[n - 1]) { if (i < times.size - 1) continue else n-- }
            var g = levelAt(s, t)
            if (fadeIn > 0f) g *= (t / fadeIn).coerceIn(0f, 1f)
            if (fadeOut > 0f) g *= ((len - t) / fadeOut).coerceIn(0f, 1f)
            pos[n] = at
            gains[n] = g
            n++
        }
        return AudioMath.GainCurve(pos.copyOf(n), gains.copyOf(n))
    }

    private fun finite(v: Float) = if (v.isFinite()) v else 0f

    private fun clampGain(v: Float) = if (v.isNaN()) 0f else v.coerceIn(0f, MAX_GAIN)
}
