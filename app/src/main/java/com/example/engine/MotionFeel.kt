package com.example.engine

/**
 * How a pose change moves through time. Set per project (AmplitudeSettings.motionFeel) and, for a moment that calls for it,
 * per event (ScriptEvent.motion, carried forward).
 *
 * NATURAL: the authored ease over the authored duration, then a small overshoot that settles (when "spring on every move" is on).
 * CARTOON: a wind-up, a quick move past the target, one bounce, and squash and stretch of the body (see [stretch]).
 * SNAPPY: the behaviour before this setting existed: the spring runs over normalized progress, so a move lands in about the first
 * tenth of its duration. Exact old numbers (the goldens check it).
 */
enum class MotionFeel {
    NATURAL, CARTOON, SNAPPY;

    companion object {
        const val DEFAULT_NAME: String = "NATURAL"
        val NAMES: List<String> = values().map { it.name.lowercase() }

        /** Case-insensitive, trimmed; null, blank or unknown gives [fallback]. */
        fun parse(raw: String?, fallback: MotionFeel = NATURAL): MotionFeel {
            val s = raw?.trim()?.uppercase() ?: return fallback
            for (v in values()) if (v.name == s) return v
            return fallback
        }

        /** Where the natural shape reaches its peak, and the size of the overshoot (fraction of the move). */
        private const val PEAK_AT = 0.7f
        private const val NATURAL_OVERSHOOT = 0.035f

        /** Cartoon: the wind-up lasts this much of the move and goes this far the wrong way; the first peak and overshoot. */
        private const val WIND_UP = 0.18f
        private const val WIND_BACK = 0.10f
        private const val CARTOON_PEAK_AT = 0.55f
        private const val CARTOON_OVERSHOOT = 0.14f

        private fun smooth(u: Float): Float {
            val x = u.coerceIn(0f, 1f)
            return x * x * (3f - 2f * x)
        }

        /** Eases an author chose for their own overshoot or bounce; the feel never reshapes them. */
        private fun shapesItself(ease: String) = ease == "bounce" || ease == "elastic_out" || ease == "back"

        /**
         * Eased progress (0 = the old pose, 1 = the new one) of a move at progress [p] in 0..1.
         * [easeAll] is AmplitudeSettings.easeAllWithSpring ("spring on every move").
         */
        fun shape(feel: MotionFeel, ease: String, p: Float, easeAll: Boolean, stiffness: Float, damping: Float): Float {
            if (ease == "rigid") return 1f
            if (feel == SNAPPY) {
                return if (ease == "spring" || easeAll) EasingMath.springAnalytical(p, stiffness, damping) else EasingMath.ease(ease, p)
            }
            if (p <= 0f) return 0f
            if (p >= 1f) return 1f
            if (shapesItself(ease)) return EasingMath.ease(ease, p)
            // a spring the author asked for keeps its damping but fills the duration instead of landing in the first tenth
            if (ease == "spring") return fillingSpring(p, stiffness, damping)
            return when (feel) {
                CARTOON -> cartoon(p)
                else -> if (!easeAll) EasingMath.ease(ease, p) else {
                    val top = 1f + NATURAL_OVERSHOOT
                    if (p < PEAK_AT) EasingMath.ease(ease, p / PEAK_AT) * top
                    else top - NATURAL_OVERSHOOT * smooth((p - PEAK_AT) / (1f - PEAK_AT))
                }
            }
        }

        private fun cartoon(p: Float): Float {
            if (p < WIND_UP) {
                val s = kotlin.math.sin(Math.PI * (p / WIND_UP)).toFloat()
                return -WIND_BACK * s * s
            }
            val top = 1f + CARTOON_OVERSHOOT
            if (p < CARTOON_PEAK_AT) return top * smooth((p - WIND_UP) / (CARTOON_PEAK_AT - WIND_UP))
            // one bounce: down past the target, then home
            val u = (p - CARTOON_PEAK_AT) / (1f - CARTOON_PEAK_AT)
            val under = 1f - CARTOON_OVERSHOOT * 0.3f
            return if (u < 0.5f) top + (under - top) * smooth(u * 2f) else under + (1f - under) * smooth(u * 2f - 1f)
        }

        /** The damped spring of [EasingMath.springAnalytical] with time rescaled so it settles (to 1%) at p = 1. */
        private fun fillingSpring(p: Float, stiffness: Float, damping: Float): Float {
            val wn = kotlin.math.sqrt(stiffness.coerceAtLeast(1f).toDouble())
            val zeta = (damping / (2.0 * wn)).coerceIn(0.2, 0.999)
            val t = p * 4.6 / (zeta * wn)
            val wd = wn * kotlin.math.sqrt(1.0 - zeta * zeta)
            val env = kotlin.math.exp(-zeta * wn * t)
            val v = 1.0 - env * (kotlin.math.cos(wd * t) + zeta / kotlin.math.sqrt(1.0 - zeta * zeta) * kotlin.math.sin(wd * t))
            return if (p > 0.9f) (v + (1.0 - v) * smooth((p - 0.9f) / 0.1f)).toFloat() else v.toFloat()
        }

        /**
         * Cartoon squash and stretch of the body during a move: 1 = the figure's own shape, below 1 squashed, above 1 stretched.
         * [p] is the move's progress and [size] how big the move is (0..1, from the largest joint change). Always 1 for
         * other feels, at rest, and once the move is over.
         */
        fun stretch(feel: MotionFeel, p: Float, size: Float): Float {
            if (feel != CARTOON || p <= 0f || p >= 1f || size <= 0f) return 1f
            val a = size.coerceAtMost(1f)
            fun bump(from: Float, to: Float): Float =
                if (p <= from || p >= to) 0f else kotlin.math.sin(Math.PI * ((p - from) / (to - from))).toFloat().let { it * it }
            val s = -0.14f * bump(0f, WIND_UP * 1.3f) + 0.19f * bump(WIND_UP * 0.8f, CARTOON_PEAK_AT) -
                0.15f * bump(CARTOON_PEAK_AT * 0.85f, 0.82f) + 0.06f * bump(0.74f, 1f)
            return 1f + s * a
        }
    }
}
