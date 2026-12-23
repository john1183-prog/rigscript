package com.example.engine

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import com.example.engine.audio.SynthBank
import com.example.engine.audio.SynthCache
import com.example.engine.audio.SynthCues
import com.example.engine.audio.SynthLimits
import com.example.engine.audio.SynthPlacement
import java.util.concurrent.Executors

/**
 * Live preview of the synthesized sounds: one stream that mixes the rendered placements with the export's own mixer
 * ([AudioMath.mixChunk]), following the playhead, so a scrub into the middle of a sound plays it from there.
 * Every call is fail-soft. NOT DEVICE-TESTED.
 */
class SynthPreviewPlayer {
    private val cache = SynthCache()
    private val renderer = Executors.newSingleThreadExecutor()
    @Volatile private var effects: List<AudioMath.PlacedEffect> = emptyList()
    @Volatile private var playing = false
    @Volatile private var seekTo = -1.0
    @Volatile private var released = false
    @Volatile private var generation = 0
    private var writer: Thread? = null
    private var lastSec = 0f
    private var lastNanos = 0L
    private var loaded: Pair<List<SynthPlacement>, SynthBank>? = null

    /** Renders off the calling thread; the newest load wins. */
    fun load(placements: List<SynthPlacement>, bank: SynthBank) {
        if (released || loaded?.let { it.first == placements && it.second == bank } == true) return
        loaded = placements to bank
        val mine = ++generation
        runCatching {
            renderer.execute {
                if (mine != generation) return@execute
                runCatching { SynthCues.render(placements, bank, cache, ArrayList()) }
                    .onSuccess { if (mine == generation) effects = it }
                    .onFailure { Log.e(TAG, "render failed", it) }
            }
        }
    }

    /** Call once per frame with the playhead. A pause stops the sound; a jump moves it. */
    fun sync(timeSec: Float, isPlaying: Boolean) {
        if (released) return
        val now = System.nanoTime()
        val expected = lastSec + (now - lastNanos) / 1e9f
        val on = isPlaying && effects.isNotEmpty()
        if (on && (!playing || kotlin.math.abs(timeSec - expected) > JUMP_SEC)) {
            seekTo = timeSec.toDouble().coerceAtLeast(0.0)
            lastSec = timeSec
            lastNanos = now
        }
        playing = on
        if (on && writer == null) writer = Thread({ stream() }, "SynthPreview").also { it.start() }
    }

    private fun stream() {
        var track: AudioTrack? = null
        try {
            val min = AudioTrack.getMinBufferSize(SynthLimits.SAMPLE_RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            val t = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(SynthLimits.SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(maxOf(min, CHUNK * 4))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            track = t
            val out = ShortArray(CHUNK)
            val scratch = IntArray(CHUNK)
            var cursor = 0
            var running = false
            while (!released) {
                if (!playing) {
                    if (running) { t.pause(); t.flush(); running = false }
                    Thread.sleep(30)
                    continue
                }
                val seek = seekTo
                if (seek >= 0.0) {
                    seekTo = -1.0
                    if (running) { t.pause(); t.flush(); running = false }
                    cursor = (seek * SynthLimits.SAMPLE_RATE).toInt() * 2
                }
                AudioMath.mixChunk(out, scratch, cursor, CHUNK, null, 0f, null, 0f, false, effects)
                if (!running) { t.play(); running = true }
                if (t.write(out, 0, CHUNK) < 0) break
                cursor += CHUNK
            }
        } catch (e: InterruptedException) {
            // released
        } catch (e: Throwable) {
            Log.e(TAG, "preview stream failed", e)
        } finally {
            runCatching { track?.release() }
        }
    }

    fun release() {
        released = true
        playing = false
        renderer.shutdownNow()
        writer?.interrupt()
        effects = emptyList()
    }

    private companion object {
        const val TAG = "SynthPreview"
        const val CHUNK = 2048
        const val JUMP_SEC = 0.25f
    }
}
