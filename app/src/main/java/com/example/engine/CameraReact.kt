package com.example.engine

import com.example.data.CameraReactWindow

/**
 * Camera reactivity (WP3.7, camera part): the script's top-level `cameraReact` is a list of windows in which the camera zoom or the
 * camera shake follows the loudness of the narration or the music. Direction (A4): the AI opens a window where the camera should
 * react; nothing here decides that it does. Evaluated in the shared engine ([PlaybackEngine] adds the result to the camera it
 * computed from the events, and every renderer reads that), so preview, Canvas export and GLES export agree (I3), and it is a pure
 * function of the time and the signal (I2). Pure: no clock, no random numbers, no Android types. Python twin:
 * `tools/acting_proto/camera_react_proto.py`.
 *
 * Per window: `level` (0..1, [AudioReactSource.level] with the window's band, smoothing and source) is gated exactly like an overlay
 * entry ([AudioReactions.gated]), and the offset is `amount * r * presence`. `presence` ramps 0 to 1 over [RAMP_SEC] at the start of
 * the window and back to 0 over the last [RAMP_SEC] (at most half the window each), so the camera never jumps when a window opens or
 * closes. `zoom` adds to the zoom (`amount` 0.08 by default, at most 0.5 either way), `shake` adds to the shake intensity (0.3 by
 * default, at most 1). The sums are clamped by the engine: zoom to [MIN_ZOOM]..[MAX_ZOOM], shake to 0..1. Windows add up; only the
 * first [MAX_WINDOWS] count. Nothing here can throw or produce NaN.
 */
object CameraReactions {
    const val MAX_WINDOWS = 16
    const val RAMP_SEC = 0.25
    const val MIN_ZOOM = 0.1f
    const val MAX_ZOOM = 5f
    val PROPS: List<String> = listOf("zoom", "shake")

    class Result {
        @JvmField var dZoom = 0.0
        @JvmField var dShake = 0.0
    }

    @Volatile var faultCount: Int = 0
        private set
    @Volatile var faultMessage: String? = null
        private set

    internal fun recordFault(e: Throwable) {
        faultCount += 1
        if (faultMessage == null) faultMessage = e::class.java.simpleName + ": " + (e.message ?: "")
    }

    fun isKnown(w: CameraReactWindow): Boolean =
        w.prop in PROPS && BandIds.indexOf(w.band) >= 0 && SmoothIds.indexOf(w.smooth) >= 0 && AudioReactSource.sourceIndexOf(w.source) >= 0

    fun defaultAmount(prop: String): Double = if (prop == "zoom") 0.08 else 0.3
    fun amountLimit(prop: String): Double = if (prop == "zoom") 0.5 else 1.0

    /** The source indexes the usable windows read. */
    fun sourcesUsed(windows: List<CameraReactWindow>?): Set<Int> {
        if (windows.isNullOrEmpty()) return emptySet()
        val out = HashSet<Int>(2)
        for (w in windows.take(MAX_WINDOWS)) if (isKnown(w)) out += AudioReactSource.sourceIndexOf(w.source)
        return out
    }

    /** 0 outside the window, ramping in and out over [RAMP_SEC] (at most half the window each) inside it. */
    fun presence(w: CameraReactWindow, timeSec: Double): Double {
        val s = w.startSec.toDouble(); val e = w.endSec.toDouble()
        if (s.isNaN() || e.isNaN() || e <= s || timeSec < s || timeSec >= e) return 0.0
        val ramp = minOf(RAMP_SEC, (e - s) / 2.0)
        return minOf(1.0, (timeSec - s) / ramp, (e - timeSec) / ramp).coerceIn(0.0, 1.0)
    }

    /** Adds the offsets of every usable window at [timeSec] to [out]. */
    fun accumulate(windows: List<CameraReactWindow>, timeSec: Double, source: AudioReactSource, out: Result) {
        for (k in 0 until minOf(windows.size, MAX_WINDOWS)) {
            val w = windows[k]
            if (!isKnown(w)) continue
            val p = presence(w, timeSec)
            if (p == 0.0) continue
            val level = source.level(AudioReactSource.sourceIndexOf(w.source), BandIds.indexOf(w.band), SmoothIds.indexOf(w.smooth), timeSec)
            val r = AudioReactions.gated(level.toDouble(), w.gate)
            if (r == 0.0) continue
            val a0 = w.amount?.toDouble()
            val limit = amountLimit(w.prop)
            val amount = (if (a0 == null || a0.isNaN() || a0.isInfinite()) defaultAmount(w.prop) else a0).coerceIn(-limit, limit)
            val v = amount * r * p
            if (w.prop == "zoom") out.dZoom += v else out.dShake += v
        }
    }
}
