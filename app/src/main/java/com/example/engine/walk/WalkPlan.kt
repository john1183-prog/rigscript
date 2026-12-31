package com.example.engine.walk

/** One movement instruction from the script, in time order. A [MOVE] is an event that places the figure (figureX). */
data class WalkCommand(
    val time: Float, val kind: Int, val x: Float = 0.5f, val style: String? = null, val yaw: Float = 0f,
    val degrees: Float = 0f, val duration: Float? = null, val feet: Boolean? = null
) {
    companion object {
        const val WALK = 0
        const val TURN = 1
        const val FACE = 2
        const val MOVE = 3

        fun facingYaw(name: String?): Float? = when (name?.trim()?.lowercase()) {
            "front" -> 0f
            "right" -> 90f
            "left" -> -90f
            "back" -> 180f
            else -> null
        }
    }
}

/** A script's walk plan and the frame's time, handed to the renderers (which know the canvas shape). */
class WalkFrame(val plan: WalkPlan, val time: Float)

/** The walking state at one moment for one canvas geometry. */
class WalkMoment(
    val pose: WalkPose,
    /** The figure's horizontal position in figure units from the canvas centre. */
    val place: Double,
    /** True when walking decides where the figure is; false leaves it to the script's figureX. */
    val governsX: Boolean,
    /** 0 = the posed figure, 1 = the walking figure; eases across the start and end of a walk or turn. */
    val involvement: Double,
    /** Whether feet are drawn while posed and while walking (see [WalkPlan.moment]). */
    val standingFeet: Boolean,
    val movingFeet: Boolean
)

/**
 * All of a script's walks and turns. Positions are canvas fractions in the script, so the footsteps are planned per canvas
 * shape ([moment]'s widthUnits = canvas width in figure units) and cached; every answer is a pure function of time.
 */
class WalkPlan(val commands: List<WalkCommand>, private val customStyles: Map<String, Map<String, Float>>) {

    private class Span(val script: Double, val walker: Double, val rate: Double)
    private class Built(val walker: Walker, val spans: List<Span>, val walkFeet: List<Boolean>)

    private val cache = object : LinkedHashMap<Long, Built>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Built>) = size > 4
    }

    private fun build(widthUnits: Double, anchorX: Double, baseFeet: Boolean): Built {
        fun units(fraction: Double) = (fraction - 0.5) * widthUnits
        val w = Walker(units(anchorX), feet = baseFeet)
        val spans = arrayListOf(Span(0.0, 0.0, 1.0))
        val walkFeet = ArrayList<Boolean>()
        var free = 0.0                                              // script time when the previous movement ends
        fun toWalker(s: Double): Double {
            var hit = spans[0]
            for (sp in spans) if (sp.script <= s) hit = sp
            return hit.walker + (s - hit.script) * hit.rate
        }
        for (c in commands) {
            if (c.kind == WalkCommand.MOVE) {
                if (c.time >= free) w.moveTo(toWalker(c.time.toDouble()), units(c.x.toDouble()))
                continue
            }
            val start = maxOf(c.time.toDouble(), free)                // queued behind a movement still running
            val from = toWalker(start)
            w.waitUntil(from)
            val feet = c.feet ?: baseFeet
            var wanted = c.duration?.takeIf { it > 0f }?.toDouble()
            when (c.kind) {
                WalkCommand.WALK -> {
                    w.walk(units(c.x.toDouble()), WalkStyle.of(c.style, customStyles), c.yaw.toDouble(), feet)
                    walkFeet.add(feet)
                }
                else -> {
                    val degrees = if (c.kind == WalkCommand.TURN) c.degrees.toDouble() else WalkMath.wrap(c.yaw - w.heading)
                    if (kotlin.math.abs(degrees) < 0.5) continue
                    w.turn(degrees, wanted ?: maxOf(0.45, kotlin.math.abs(degrees) / 150.0), feet)
                    wanted = null
                }
            }
            val natural = w.time - from
            if (wanted != null) {                                     // a walk asked to take a set time is played faster or slower
                spans.add(Span(start, from, natural / wanted))
                spans.add(Span(start + wanted, from + natural, 1.0))
                free = start + wanted
            } else free = start + natural
        }
        return Built(w, spans, walkFeet)
    }

    private fun built(widthUnits: Double, anchorX: Double, baseFeet: Boolean): Built = synchronized(cache) {
        val key = Math.round(widthUnits * 1000) * 4_000_000L + Math.round(anchorX * 100_000) * 2 + if (baseFeet) 1 else 0
        cache.getOrPut(key) { build(widthUnits, anchorX, baseFeet) }
    }

    /**
     * The walking state at [time] on a canvas [widthUnits] figure units wide. [baseFeet] is the project's "feet on a figure
     * that walks"; a walk's own `feet` overrides it for that walk, easing in and out with it.
     */
    fun moment(time: Float, widthUnits: Float, anchorX: Float, baseFeet: Boolean): WalkMoment {
        val b = built(widthUnits.toDouble(), anchorX.toDouble(), baseFeet)
        var span = b.spans[0]
        for (sp in b.spans) if (sp.script <= time) span = sp
        val t = span.walker + (time - span.script) * span.rate
        val w = b.walker
        var involvement = 0.0
        var moving = baseFeet
        w.walks.forEachIndexed { i, k ->
            if (t > k.tIn && t < k.tEnd) {
                val v = WalkMath.smooth((t - k.tIn) / (k.t0 - k.tIn)) * (1 - WalkMath.smooth((t - k.tLast) / (k.tEnd - k.tLast)))
                if (v > involvement) involvement = v
                moving = b.walkFeet[i]
            }
        }
        for ((from, to) in w.turnWindows) {
            if (t > from && t < to) {
                val v = WalkMath.smooth((t - from) / 0.15) * (1 - WalkMath.smooth((t - (to - 0.15)) / 0.15))
                if (v > involvement) involvement = v
            }
        }
        var governs = false
        for (c in commands) {
            if (c.time > time) break
            if (c.kind == WalkCommand.WALK) governs = true else if (c.kind == WalkCommand.MOVE) governs = false
        }
        if (w.active(t) != null) governs = true
        return WalkMoment(w.pose(t), w.place(t), governs, involvement, baseFeet, moving)
    }
}
