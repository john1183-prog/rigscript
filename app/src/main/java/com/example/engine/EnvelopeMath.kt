package com.example.engine

import kotlin.math.sqrt

/** Coarse mouth classes, from loudness and zero-crossing rate. NARROW: sibilants; WIDE: loud open vowels; MID: the rest. */
object MouthShape {
    const val CLOSED = 0
    const val MID    = 1
    const val WIDE   = 2
    const val NARROW = 3
}

/**
 * Result of offline audio analysis. Both arrays share the same length and sampling rate ([EnvelopeMath.FPS]).
 *
 * [envelope]    Normalised (0..1) perceptual amplitude per frame: 95th-percentile normalisation, 3-frame smoothing, then a sqrt
 *               curve so quiet speech still drives visible motion beside a louder transient.
 * [mouthShapes] [MouthShape] per frame, classified from the smoothed amplitude before the sqrt and the zero-crossing rate.
 * [durationSec] envelope.size / FPS, NOT container metadata (absent or zero for some files).
 */
data class AmplitudeAnalysisResult(
    val envelope: FloatArray,
    val mouthShapes: IntArray,
    val durationSec: Float
)

/** Loudness and mouth classes of mono audio (-1 to 1). Pure; the narration analysis and imported sounds (L4.7b) share it. */
object EnvelopeMath {
    const val FPS = 30

    private const val SILENCE_THRESHOLD        = 0.06f
    private const val ZCR_SIBILANT_THRESHOLD   = 0.15f
    private const val WIDE_AMPLITUDE_THRESHOLD = 0.35f

    /** Feed samples one by one with [add], then [finish] once. */
    class Framer(sampleRate: Int, private val fps: Int = FPS) {
        private val samplesPerFrame = (sampleRate / fps).coerceAtLeast(1)
        private var amplitudes = FloatArray(1024)
        private var zcrs = FloatArray(1024)
        private var n = 0
        private var sum = 0.0
        private var samples = 0
        private var crossings = 0
        private var prevSign = 0

        fun add(mono: Double) {
            sum += mono * mono
            val sign = if (mono > 0.0) 1 else if (mono < 0.0) -1 else 0
            if (prevSign != 0 && sign != 0 && sign != prevSign) crossings++
            if (sign != 0) prevSign = sign
            samples++
            if (samples >= samplesPerFrame) close()
        }

        private fun close() {
            if (n == amplitudes.size) {
                amplitudes = amplitudes.copyOf(n * 2)
                zcrs = zcrs.copyOf(n * 2)
            }
            amplitudes[n] = sqrt(sum / samples).toFloat()
            zcrs[n] = crossings.toFloat() / samples
            n++
            sum = 0.0
            samples = 0
            crossings = 0
        }

        fun finish(): AmplitudeAnalysisResult {
            if (samples > 0) close()   // the partial trailing window
            if (n == 0) return AmplitudeAnalysisResult(FloatArray(0), IntArray(0), 0f)
            val arr = amplitudes.copyOf(n)

            // 1. 95th-percentile normalisation: one loud plosive must not push all quiet speech toward zero.
            val sorted = arr.copyOf().also { it.sort() }
            val nonZeroIdx = sorted.indexOfFirst { it > 0f }
            val peak = when {
                nonZeroIdx < 0      -> 1f
                n - nonZeroIdx < 20 -> sorted.last()
                else -> sorted[nonZeroIdx + ((n - nonZeroIdx) * 0.95f).toInt().coerceAtMost(n - 1)].coerceAtLeast(1e-6f)
            }
            for (i in 0 until n) arr[i] = (arr[i] / peak).coerceIn(0f, 1f)

            // 2. 3-frame smoothing (33 ms each side) against single-frame spikes.
            val smoothed = FloatArray(n)
            for (i in 0 until n) {
                val lo = (i - 1).coerceAtLeast(0)
                val hi = (i + 1).coerceAtMost(n - 1)
                smoothed[i] = (arr[lo] + arr[i] + arr[hi]) / 3f
            }

            // 3. Mouth classes on the linear values.
            val shapes = IntArray(n)
            for (i in 0 until n) {
                shapes[i] = when {
                    smoothed[i] < SILENCE_THRESHOLD         -> MouthShape.CLOSED
                    zcrs[i]     >= ZCR_SIBILANT_THRESHOLD   -> MouthShape.NARROW
                    smoothed[i] >= WIDE_AMPLITUDE_THRESHOLD -> MouthShape.WIDE
                    else                                    -> MouthShape.MID
                }
            }

            // 4. The sqrt curve after classification, so the thresholds stay calibrated.
            for (i in 0 until n) smoothed[i] = sqrt(smoothed[i])

            return AmplitudeAnalysisResult(smoothed, shapes, n / fps.toFloat())
        }
    }
}
