package com.example.engine

import com.example.data.OverlayBehavior
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * Overlay behaviors (WP3.2): the closed-form, additive motions of [OverlayBehavior] other than `follow` (which needs the
 * other layers and lives in [OverlayResolver]). Pure functions of the seconds since the layer started, computed in
 * Double and narrowed by the caller, so a seek to any time gives the same result as playing up to it. Python twin:
 * `tools/acting_proto/behavior_proto.py`; change both together.
 *
 * Nothing here can throw or produce NaN for any input: every number is checked for finiteness and clamped to a range
 * that cannot push a layer absurdly far off screen, and unknown types or props add nothing.
 */
object OverlayBehaviors {
    const val OSCILLATE = "oscillate"
    const val ORBIT = "orbit"
    const val DRIFT = "drift"
    const val PULSE = "pulse"
    const val FOLLOW = "follow"

    val TYPES = setOf(OSCILLATE, ORBIT, DRIFT, PULSE, FOLLOW)
    val OSCILLATE_PROPS = setOf("x", "y", "scale", "rotationDeg", "opacity")
    val PULSE_PROPS = setOf("scale", "opacity")

    /** How many follows deep a chain is followed; a longer chain or a cycle is cut there. */
    const val MAX_FOLLOW_DEPTH = 8
    const val MAX_LAG_SEC = 5f
    const val MIN_PERIOD_SEC = 0.05f
    const val MAX_FOLLOW_GAIN = 10f

    private const val TAU = 2.0 * Math.PI

    private const val DEFAULT_ORBIT = 0.05
    private const val DEFAULT_DRIFT = 0.02
    private val DRIFT_WEIGHTS = doubleArrayOf(0.55, 0.30, 0.15)   // sum 1, so a drift never leaves its range
    private val DRIFT_FREQ = doubleArrayOf(1.0, 2.13, 3.71)       // relative to the fundamental, jittered +-10 % per layer

    /** A behavior's additive result. The resolver makes one per layer per call, only for a layer that has a behavior. */
    class Offsets {
        @JvmField var dx = 0.0
        @JvmField var dy = 0.0
        @JvmField var dScale = 0.0
        @JvmField var dRotationDeg = 0.0
        @JvmField var dOpacity = 0.0
    }

    /** Count and first message of behaviors that threw (they never should); the resolver then skips the behavior. */
    @Volatile var faultCount: Int = 0
        private set
    @Volatile var faultMessage: String? = null
        private set

    internal fun recordFault(e: Throwable) {
        faultCount += 1
        if (faultMessage == null) faultMessage = e::class.java.simpleName + ": " + (e.message ?: "")
    }

    private fun finite(v: Float?, fallback: Double): Double {
        if (v == null) return fallback
        val d = v.toDouble()
        return if (d.isNaN() || d.isInfinite()) fallback else d
    }

    private fun clamp(v: Double, lo: Double, hi: Double): Double = if (v < lo) lo else if (v > hi) hi else v

    private fun defaultPeriod(type: String): Double = when (type) {
        OSCILLATE -> 2.0
        ORBIT -> 4.0
        DRIFT -> 2.5
        else -> 1.0
    }

    private fun periodOf(b: OverlayBehavior): Double =
        maxOf(MIN_PERIOD_SEC.toDouble(), finite(b.periodSec, defaultPeriod(b.type)))

    /** Angle in [0, 2 pi) of the repeating motion [t] seconds in. */
    private fun cycle(t: Double, period: Double, phase: Float): Double {
        val u = t / period + finite(phase, 0.0)
        return TAU * (u - floor(u))
    }

    private fun oscillateDefault(prop: String): Double = when (prop) {
        "x", "y" -> 0.02
        "scale" -> 0.1
        "rotationDeg" -> 8.0
        else -> 0.2
    }

    private fun oscillateLimit(prop: String): Double = when (prop) {
        "x", "y", "opacity" -> 1.0
        "scale" -> 2.0
        else -> 360.0
    }

    private fun pulseDefault(prop: String): Double = if (prop == "scale") 0.15 else 0.3
    private fun pulseLimit(prop: String): Double = if (prop == "scale") 2.0 else 1.0

    /**
     * The same hash [OverlayResolver] uses for particles, so a drift is reproducible for a given layer id (the seed is the
     * id's `hashCode`, the same 32-bit value the Python twin computes from the UTF-16 units).
     */
    private fun hash01(seed: Int, salt: Int): Double = OverlayResolver.hash01(seed, salt).toDouble()

    /** Smooth, bounded wander in [-1, 1]: three seeded sines, never stops. [u] = seconds / periodSec. */
    internal fun noise(seed: Int, axis: Int, u: Double): Double {
        var v = 0.0
        for (k in 0 until 3) {
            val salt = axis * 8 + k * 2
            val f = DRIFT_FREQ[k] * (0.9 + 0.2 * hash01(seed, salt))
            val ph = TAU * hash01(seed, salt + 1)
            v += DRIFT_WEIGHTS[k] * sin(TAU * f * u + ph)
        }
        return v
    }

    /** One-sided beat: 0 at rest, 1 at the peak, zero slope at both. [theta] in [0, 2 pi). */
    private fun pulseWave(theta: Double): Double {
        val w = 0.5 - 0.5 * cos(theta)
        return w * w
    }

    /**
     * Adds the offsets of one NON-follow behavior to [out] for a layer [layerId] that started [localT] seconds ago
     * (a negative time counts as 0). `follow`, an unknown type and an unknown prop add nothing here.
     */
    fun accumulate(b: OverlayBehavior, layerId: String, localT: Double, out: Offsets) {
        val t = if (localT < 0.0 || localT.isNaN()) 0.0 else localT
        when (b.type) {
            OSCILLATE -> {
                val prop = b.prop ?: "y"
                if (prop !in OSCILLATE_PROPS) return
                val limit = oscillateLimit(prop)
                val amt = clamp(finite(b.amount, oscillateDefault(prop)), -limit, limit)
                val v = amt * sin(cycle(t, periodOf(b), b.phase))
                when (prop) {
                    "x" -> out.dx += v
                    "y" -> out.dy += v
                    "scale" -> out.dScale += v
                    "rotationDeg" -> out.dRotationDeg += v
                    else -> out.dOpacity += v
                }
            }
            ORBIT -> {
                val rx = clamp(finite(b.amount, DEFAULT_ORBIT), -1.0, 1.0)
                val ry = clamp(finite(b.amountY, rx), -1.0, 1.0)
                val th = cycle(t, periodOf(b), b.phase)
                out.dx += rx * cos(th)
                out.dy += ry * sin(th) * (if (b.clockwise) 1.0 else -1.0)
            }
            DRIFT -> {
                val ax = clamp(finite(b.amount, DEFAULT_DRIFT), -1.0, 1.0)
                val ay = clamp(finite(b.amountY, ax), -1.0, 1.0)
                val u = t / periodOf(b)
                val seed = layerId.hashCode()
                out.dx += ax * noise(seed, 0, u)
                out.dy += ay * noise(seed, 1, u)
            }
            PULSE -> {
                val prop = b.prop ?: "scale"
                if (prop !in PULSE_PROPS) return
                val limit = pulseLimit(prop)
                val amt = clamp(finite(b.amount, pulseDefault(prop)), -limit, limit)
                val v = amt * pulseWave(cycle(t, periodOf(b), b.phase))
                if (prop == "scale") out.dScale += v else out.dOpacity += v
            }
        }
    }

    /** The follow gain and lag of [b], clamped (gain -10..10, default 1; lag 0..5 s, default 0.25). */
    fun followGain(b: OverlayBehavior): Double =
        clamp(finite(b.amount, 1.0), -MAX_FOLLOW_GAIN.toDouble(), MAX_FOLLOW_GAIN.toDouble())

    fun followLag(b: OverlayBehavior): Double = clamp(finite(b.lagSec, 0.25), 0.0, MAX_LAG_SEC.toDouble())

    /** True when this behavior has an effect worth drawing a layer for (used by the validator; unknown types do not). */
    fun isKnown(b: OverlayBehavior): Boolean = b.type in TYPES
}
