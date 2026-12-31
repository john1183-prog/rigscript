package com.example.engine.walk

/** Every number of a walk; all editable, so a custom style is just a base style with some of these changed. */
data class WalkStyle(
    val cadence: Double = 1.85, val stride: Double = 0.66, val duty: Double = 0.62, val crouch: Double = 0.010,
    val bob: Double = 0.011, val peak: Double = 0.62, val lean: Double = 4.0, val arm: Double = 26.0,
    val armFwd: Double = 0.0, val abd: Double = 9.0, val elbow: Double = 14.0, val elbowSw: Double = 20.0,
    val lift: Double = 0.038, val liftPeak: Double = 0.42, val kick: Double = 0.0, val snap: Double = 0.0,
    val creep: Double = 0.0, val tiptoe: Double = 0.0, val head: Double = 0.0, val nod: Double = 2.0,
    val tilt: Double = 0.0, val look: Double = 0.0, val sway: Double = 0.006, val rise: Double = 40.0,
    val strike: Double = 18.0, val open: Double = 1.0
) {
    /** This style with [changes] (the names above) applied; unknown names are ignored, values are kept sane. */
    fun tuned(changes: Map<String, Float>): WalkStyle {
        if (changes.isEmpty()) return this
        fun v(name: String, old: Double, lo: Double, hi: Double): Double =
            changes[name]?.takeIf { it.isFinite() }?.toDouble()?.coerceIn(lo, hi) ?: old
        return WalkStyle(
            cadence = v("cadence", cadence, 0.4, 4.0), stride = v("stride", stride, 0.15, 1.3),
            duty = v("duty", duty, 0.3, 0.85), crouch = v("crouch", crouch, 0.0, 0.08), bob = v("bob", bob, 0.0, 0.06),
            peak = v("peak", peak, 0.0, 1.0), lean = v("lean", lean, -20.0, 30.0), arm = v("arm", arm, 0.0, 90.0),
            armFwd = v("armFwd", armFwd, -40.0, 90.0), abd = v("abd", abd, 0.0, 60.0), elbow = v("elbow", elbow, 0.0, 120.0),
            elbowSw = v("elbowSw", elbowSw, 0.0, 60.0), lift = v("lift", lift, 0.0, 0.18),
            liftPeak = v("liftPeak", liftPeak, 0.15, 0.8), kick = v("kick", kick, 0.0, 1.5), snap = v("snap", snap, 0.0, 1.0),
            creep = v("creep", creep, 0.0, 0.8), tiptoe = v("tiptoe", tiptoe, 0.0, 45.0), head = v("head", head, -30.0, 35.0),
            nod = v("nod", nod, 0.0, 12.0), tilt = v("tilt", tilt, 0.0, 20.0), look = v("look", look, 0.0, 60.0),
            sway = v("sway", sway, 0.0, 0.03), rise = v("rise", rise, 0.0, 60.0), strike = v("strike", strike, -20.0, 35.0),
            open = v("open", open, 0.1, 1.0)
        )
    }

    companion object {
        val STYLES: Map<String, WalkStyle> = linkedMapOf(
            "normal" to WalkStyle(),
            "brisk" to WalkStyle(cadence = 2.25, stride = 0.80, duty = 0.58, bob = 0.013, lean = 9.0, arm = 34.0, elbow = 52.0, lift = 0.045),
            "stroll" to WalkStyle(cadence = 1.35, stride = 0.54, duty = 0.66, bob = 0.009, lean = -3.0, arm = 15.0, elbow = 10.0,
                elbowSw = 12.0, lift = 0.026, look = 22.0, head = -4.0),
            "tired" to WalkStyle(cadence = 1.10, stride = 0.40, duty = 0.72, crouch = 0.018, bob = 0.011, peak = 0.72, lean = 17.0,
                arm = 7.0, abd = 5.0, elbow = 4.0, elbowSw = 6.0, lift = 0.009, head = 24.0, nod = 5.0, rise = 16.0, strike = 3.0,
                open = 0.45, sway = 0.012),
            "happy" to WalkStyle(cadence = 2.15, stride = 0.64, duty = 0.56, crouch = 0.012, bob = 0.030, lean = -5.0, arm = 50.0,
                abd = 20.0, elbow = 24.0, elbowSw = 34.0, lift = 0.072, head = -9.0, tilt = 8.0, nod = 4.0),
            "sneak" to WalkStyle(cadence = 0.95, stride = 0.70, duty = 0.66, crouch = 0.050, bob = 0.030, lean = 21.0, arm = 10.0,
                armFwd = 48.0, abd = 16.0, elbow = 88.0, elbowSw = 8.0, lift = 0.105, liftPeak = 0.36, creep = 0.55, tiptoe = 30.0,
                head = 2.0, look = 14.0, rise = 45.0, strike = -14.0),
            "march" to WalkStyle(cadence = 1.90, stride = 0.58, duty = 0.55, crouch = 0.004, bob = 0.006, lean = -1.0, arm = 56.0,
                abd = 6.0, elbow = 5.0, elbowSw = 0.0, lift = 0.135, liftPeak = 0.55, snap = 1.0, rise = 22.0, strike = 8.0, nod = 0.0),
            "run" to WalkStyle(cadence = 2.75, stride = 1.12, duty = 0.38, crouch = 0.016, bob = 0.026, peak = 0.88, lean = 17.0,
                arm = 46.0, abd = 8.0, elbow = 88.0, elbowSw = 16.0, lift = 0.075, liftPeak = 0.36, kick = 1.0, rise = 46.0,
                strike = 6.0, head = -4.0)
        )

        val NAMES: List<String> = STYLES.keys.toList()

        /**
         * A style by name: a project's custom style (its "base" numbers over "normal", or over a built-in of the same name),
         * else a built-in, else normal.
         */
        fun of(name: String?, custom: Map<String, Map<String, Float>> = emptyMap()): WalkStyle {
            val key = name?.trim()?.lowercase().orEmpty()
            val mine = custom.entries.firstOrNull { it.key.trim().lowercase() == key }?.value
            val base = STYLES[key] ?: STYLES.getValue("normal")
            return if (mine == null) base else base.tuned(mine)
        }
    }
}
