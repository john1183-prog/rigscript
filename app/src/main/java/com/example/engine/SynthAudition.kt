package com.example.engine

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import com.example.engine.audio.SynthBank
import com.example.engine.audio.SynthCache
import com.example.engine.audio.SynthLimits
import com.example.engine.audio.sounds
import java.util.concurrent.atomic.AtomicInteger

/**
 * Plays one sound or piece of music of the bank by itself (the Sounds tab's Play button), with the same renderer as
 * preview and export. A new call or [stop] ends the one before. Fail-soft. NOT DEVICE-TESTED.
 */
class SynthAudition {
    private val cache = SynthCache()
    private val turn = AtomicInteger()

    fun play(bank: SynthBank, id: String, music: Boolean) {
        val mine = turn.incrementAndGet()
        Thread({
            var track: AudioTrack? = null
            try {
                val recipes = bank.sounds()
                val pcm = synchronized(cache) {
                    if (music) bank.music.firstOrNull { it.id == id }?.let { cache.music(it, recipes) }
                    else recipes[id]?.let { cache.get(it) }
                }?.samples ?: return@Thread
                if (mine != turn.get()) return@Thread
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
                t.play()
                var at = 0
                while (at < pcm.size && mine == turn.get()) {
                    val n = t.write(pcm, at, minOf(CHUNK, pcm.size - at))
                    if (n <= 0) break
                    at += n
                }
                // let what is buffered be heard before the track goes away
                val frames = at / 2
                while (mine == turn.get() && t.playbackHeadPosition < frames && t.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    val before = t.playbackHeadPosition
                    Thread.sleep(60)
                    if (t.playbackHeadPosition == before) break
                }
            } catch (e: Throwable) {
                Log.e("SynthAudition", "audition failed", e)
            } finally {
                runCatching { track?.release() }
            }
        }, "SynthAudition").start()
    }

    fun stop() {
        turn.incrementAndGet()
    }

    private companion object {
        const val CHUNK = 2048
    }
}
