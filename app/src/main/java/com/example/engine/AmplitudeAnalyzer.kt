package com.example.engine

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.nio.ByteOrder

object AmplitudeAnalyzer {

    private const val TAG        = "AmplitudeAnalyzer"
    private const val TIMEOUT_US = 10_000L

    /** Fixed sampling rate for both envelopes — decoupled from export FPS. */
    const val AMPLITUDE_ANALYSIS_FPS = EnvelopeMath.FPS

    suspend fun analyze(audioFilePath: String): AmplitudeAnalysisResult =
        withContext(Dispatchers.Default) {
            runCatching { analyzeInternal(audioFilePath, AMPLITUDE_ANALYSIS_FPS) { isActive } }
                .getOrElse { e ->
                    // WP0.5 (B3): cancellation must reach the caller, not turn into an empty result.
                    if (e is CancellationException) throw e
                    Log.e(TAG, "Amplitude analysis failed", e)
                    AmplitudeAnalysisResult(FloatArray(0), IntArray(0), 0f)
                }
        }

    private fun analyzeInternal(path: String, fps: Int, stillActive: () -> Boolean): AmplitudeAnalysisResult {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(path)

            var audioTrack = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    audioTrack = i; format = f; break
                }
            }
            if (audioTrack < 0 || format == null) {
                Log.w(TAG, "No audio track found in $path")
                return AmplitudeAnalysisResult(FloatArray(0), IntArray(0), 0f)
            }
            extractor.selectTrack(audioTrack)

            val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channels   = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val framer     = EnvelopeMath.Framer(sampleRate, fps)

            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(format, null, null, 0)
            codec.start()

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone  = false
            var outputDone = false

            var idleSpins = 0
            while (!outputDone) {
                // WP0.5 (B3): stop when the caller cancels, and give up on a decoder that never delivers
                // end of stream (about 30 to 60 seconds without any input or output progress).
                if (!stillActive()) throw CancellationException("Amplitude analysis cancelled")
                check(idleSpins < 3000) { "Audio decoder stalled: no progress for about 30 seconds" }
                var progressed = false
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (inIdx >= 0) {
                        progressed = true
                        val buf  = codec.getInputBuffer(inIdx)!!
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

                val outIdx = codec.dequeueOutputBuffer(bufferInfo, TIMEOUT_US)
                if (outIdx != MediaCodec.INFO_TRY_AGAIN_LATER) progressed = true
                idleSpins = if (progressed) 0 else idleSpins + 1
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> { /* no-op */ }
                    outIdx >= 0 -> {
                        if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0)
                            outputDone = true
                        val buf = codec.getOutputBuffer(outIdx)
                        if (buf != null && bufferInfo.size > 0) {
                            buf.order(ByteOrder.LITTLE_ENDIAN)
                            val shorts = buf.asShortBuffer()
                            while (shorts.hasRemaining()) {
                                var mono = 0.0
                                for (c in 0 until channels) {
                                    mono += if (shorts.hasRemaining()) shorts.get() / 32768.0 else 0.0
                                }
                                framer.add(mono / channels)
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                    }
                }
            }

            return framer.finish()

        } finally {
            codec?.let { runCatching { it.stop() }; runCatching { it.release() } }
            runCatching { extractor.release() }
        }
    }
}
