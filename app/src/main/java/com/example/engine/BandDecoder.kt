package com.example.engine

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import kotlinx.coroutines.CancellationException
import java.nio.ByteOrder

/**
 * Decodes an audio file with [MediaCodec] and feeds it, mixed down to mono, to the pure [BandAnalyzer.Stream] (WP3.7). The decode
 * loop and its guards mirror [AmplitudeAnalyzer] (a no-progress watchdog of about 30 s, cancellation through [stillActive]); it assumes
 * 16-bit PCM output like that analyzer does. Android code: CI compiles it, nothing on the JVM runs it (NOT DEVICE-TESTED).
 */
object BandDecoder {
    private const val TAG = "BandDecoder"
    private const val TIMEOUT_US = 10_000L

    /** The bands of the audio at [path], or null when the file has no audio track or decodes to nothing. Throws on a decoder failure and on cancellation. */
    fun analyze(path: String, stamp: Long, stillActive: () -> Boolean): BandData? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(path)
            var track = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) { track = i; format = f; break }
            }
            if (track < 0 || format == null) {
                Log.w(TAG, "No audio track found in $path")
                return null
            }
            extractor.selectTrack(track)
            var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)

            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(format, null, null, 0)
            codec.start()

            var stream: BandAnalyzer.Stream? = null
            var mono = FloatArray(8192)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var idleSpins = 0
            while (!outputDone) {
                if (!stillActive()) throw CancellationException("Band analysis cancelled")
                check(idleSpins < 3000) { "Audio decoder stalled: no progress for about 30 seconds" }
                var progressed = false
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (inIdx >= 0) {
                        progressed = true
                        val buf = codec.getInputBuffer(inIdx)!!
                        val size = extractor.readSampleData(buf, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                if (outIdx != MediaCodec.INFO_TRY_AGAIN_LATER) progressed = true
                idleSpins = if (progressed) 0 else idleSpins + 1
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        // the decoder's real output format wins over the container's (only before the first samples are analysed)
                        if (stream == null) runCatching {
                            val out = codec.outputFormat
                            if (out.containsKey(MediaFormat.KEY_SAMPLE_RATE)) sampleRate = out.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            if (out.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels = out.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        }
                    }
                    outIdx >= 0 -> {
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                        val buf = codec.getOutputBuffer(outIdx)
                        if (buf != null && info.size > 0) {
                            buf.order(ByteOrder.LITTLE_ENDIAN)
                            val shorts = buf.asShortBuffer()
                            val frames = shorts.remaining() / channels
                            if (frames > 0) {
                                if (stream == null) stream = BandAnalyzer.Stream(sampleRate)
                                if (mono.size < frames) mono = FloatArray(frames)
                                for (f in 0 until frames) {
                                    var sum = 0f
                                    for (c in 0 until channels) sum += shorts.get()
                                    mono[f] = sum / channels / 32768f
                                }
                                stream.push(mono, frames)
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                    }
                }
            }
            return stream?.finish(stamp)
        } finally {
            codec?.let { runCatching { it.stop() }; runCatching { it.release() } }
            runCatching { extractor.release() }
        }
    }
}
