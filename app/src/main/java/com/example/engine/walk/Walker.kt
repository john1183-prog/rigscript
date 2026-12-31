package com.example.engine.walk

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Planted-foot walking and turning, ported from tools/acting_proto/walk_proto.py (the numbers there are the reference; see
 * WalkerTest). Every pose is a pure function of time. Units are figure units (1 = the figure scale dimension); x right, y up
 * (ground 0), z toward the viewer; yaw 0 faces the viewer, +90 faces screen right. Side 1 is the limb on screen right at yaw 0.
 */

data class V3(val x: Double, val y: Double, val z: Double) {
    operator fun plus(o: V3) = V3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: V3) = V3(x - o.x, y - o.y, z - o.z)
    operator fun times(k: Double) = V3(x * k, y * k, z * k)
    fun dot(o: V3) = x * o.x + y * o.y + z * o.z
    fun length() = sqrt(dot(this))
    fun norm(): V3 = length().let { if (it > 1e-12) this * (1.0 / it) else V3(0.0, 0.0, 1.0) }
    fun mix(o: V3, k: Double) = V3(x + (o.x - x) * k, y + (o.y - y) * k, z + (o.z - z) * k)

    /** Turned about the vertical axis by [yawDeg]. */
    fun yawed(yawDeg: Double): V3 {
        val c = cos(Math.toRadians(yawDeg))
        val s = sin(Math.toRadians(yawDeg))
        return V3(x * c + z * s, y, -x * s + z * c)
    }
}

object WalkMath {
    const val TORSO = 0.22
    const val NECK = 0.08
    const val UPPER_ARM = 0.12
    const val FOREARM = 0.10
    const val THIGH = 0.14
    const val SHIN = 0.14
    const val FOOT = 0.07
    const val LEG = THIGH + SHIN
    /** Hip height of a standing figure (legs at the rig's 80/85 degrees). */
    val H_REST = THIGH * sin(Math.toRadians(80.0)) + SHIN * sin(Math.toRadians(85.0))
    /** Half the standing stance, seen from the front. */
    val STANCE_W = THIGH * cos(Math.toRadians(80.0)) + SHIN * cos(Math.toRadians(85.0))
    const val WALK_W = 0.022

    fun clamp(v: Double, a: Double = 0.0, b: Double = 1.0) = if (v < a) a else if (v > b) b else v
    fun smooth(u: Double): Double = clamp(u).let { it * it * (3 - 2 * it) }
    /** Integral of [smooth]: the distance while the speed eases in, closed form so a seek is exact. */
    fun rampInt(u: Double): Double = if (u <= 0) 0.0 else if (u <= 1) u * u * u - u * u * u * u / 2 else u - 0.5
    fun bump(t: Double, a: Double, b: Double): Double = if (t > a && t < b) sin(PI * (t - a) / (b - a)).pow(2) else 0.0
    fun wrap(a: Double): Double = ((a + 180.0) % 360.0 + 360.0) % 360.0 - 180.0
    /** [b] as the same direction, written within half a turn of [a]. */
    fun near(a: Double, b: Double) = a + wrap(b - a)

    /** [h] eased so it never passes [cap] (C1): keeps the hips low enough for the legs to reach. */
    fun softCap(h: Double, cap: Double, k: Double = 0.006): Double = if (h <= cap - k) h else cap - k * exp(-(h - cap + k) / k)

    /** Middle joint and end of two bones from [root] toward [target], bending toward [pole]. */
    fun twoBone(root: V3, target: V3, a: Double, b: Double, pole: V3): Pair<V3, V3> {
        val d = target - root
        val n = d.norm()
        val length = clamp(d.length(), abs(a - b) + 1e-6, a + b - 1e-7)
        val along = (a * a - b * b + length * length) / (2 * length)
        val side = sqrt(max(a * a - along * along, 0.0))
        val perp = (pole - n * pole.dot(n)).norm()
        return (root + n * along + perp * side) to (root + n * length)
    }

    /** Direction of a limb bone: [abd] degrees out from hanging (front plane), [swing] degrees forward. */
    fun sag(side: Int, abd: Double, swing: Double): V3 {
        val a = Math.toRadians(abd)
        val s = Math.toRadians(swing)
        return V3(side * sin(a), -cos(a) * cos(s), cos(a) * sin(s))
    }
}

/** One footfall: where the foot is, where it points, when it leaves the previous place and lands. */
private class Plant(
    val pos: V3, val toe: V3, val tLand: Double, val tSwing: Double?, val style: WalkStyle, val feet: Boolean
)

/** A straight walk; distance [d] from the start gives the ground point. */
private class Line(val ax: Double, val bx: Double, val z: Double) {
    val length = max(abs(bx - ax), 1e-6)
    val yaw0 = if (bx >= ax) 90.0 else -90.0
    fun x(d: Double) = ax + (bx - ax) * (d / length)
    fun yaw(view: Double) = WalkMath.clamp(yaw0, -view, view)
}

/** Where one walk puts its steps and when. */
class Walk internal constructor(
    val tIn: Double, internal val ax: Double, internal val bx: Double, z: Double, val style: WalkStyle, val lead: Int,
    leadTime: Double, val view: Double, val feet: Boolean
) {
    private val line = Line(ax, bx, z)
    val period = 1.0 / style.cadence
    val swing = (1 - style.duty) * 2 * period
    val steps = max(1, (line.length / (style.stride * WalkMath.LEG)).roundToInt())
    val stepLength = line.length / steps
    val t0 = tIn + leadTime
    private val tA = t0 + swing / 2
    private val tB = t0 + steps * period + swing / 2
    val tLast: Double
    val tEnd: Double

    init {
        tLast = t0 + steps * period + swingTime(steps)
        tEnd = tLast + 0.35
    }

    /** Swing [k] (0..steps). The first and the last two never overlap the next one, so a run starts and stops on the ground. */
    fun swingTime(k: Int): Double = if (k == 0 || k >= steps - 1) min(swing, 0.92 * period) else swing

    private fun u(t: Double, b: Boolean) = (t - (if (b) tB else tA)) / period + 0.5

    fun distance(t: Double): Double {
        var d = stepLength / period * period * (WalkMath.rampInt(u(t, false)) - WalkMath.rampInt(u(t, true)))
        if (style.creep > 0) d -= style.creep * stepLength / (2 * PI) * sin(2 * PI * phase(t)) * amount(t)
        return d
    }

    /** 0 standing, 1 walking: the speed envelope. */
    fun amount(t: Double) = WalkMath.smooth(u(t, false)) - WalkMath.smooth(u(t, true))

    /** Steps since the first landing: a whole number is a contact. */
    fun phase(t: Double) = (t - (t0 + swing)) / period

    fun x(t: Double) = line.x(WalkMath.clamp(distance(t), 0.0, line.length))
    internal fun pointAt(d: Double) = line.x(d)
    internal val pathYaw get() = line.yaw(view)
}

/** The joints at one moment. Arrays are indexed 0 = side 1 (screen right at yaw 0), 1 = side -1. */
class WalkPose(
    val pelvis: V3, val neck: V3, val head: V3,
    val elbows: Array<V3>, val hands: Array<V3>, val knees: Array<V3>, val ankles: Array<V3>, val toes: Array<V3>,
    /** Planted point of each foot ("heel:3"), or null while it swings: that point must not move while named. */
    val contacts: Array<String?>,
    /** The ankle each leg was solved toward (the leg reaches it unless the target is out of reach). */
    val targets: Array<V3>,
    val yaw: Double, val headYaw: Double, val gaze: Double, val pitch: Double, val amount: Double, val phase: Double,
    /** Eyelids of the style (tired walks droop). */
    val eyeOpen: Double
)

private class Yaw(val t0: Double, val t1: Double, val a: Double, val b: Double)

/**
 * One figure's walking life: walks and turns added in time order, then [pose] at any time. Each walk or turn starts when
 * asked, or when the previous one is over if that is later.
 */
class Walker(startX: Double = 0.0, private val z: Double = 0.0, feet: Boolean = true) {
    var time = 0.0
        private set
    var x = startX
        private set
    var heading = 0.0
        private set
    private val plants = arrayOf(ArrayList<Plant>(), ArrayList<Plant>())
    private val walkList = ArrayList<Walk>()
    private val yaws = ArrayList<Yaw>()
    private val places = ArrayList<Pair<Double, Double>>()
    /** Times a turn in place runs (start, end). */
    private val turns = ArrayList<Pair<Double, Double>>()
    val walks: List<Walk> get() = walkList
    val turnWindows: List<Pair<Double, Double>> get() = turns

    init {
        for (s in 0..1) {
            val side = if (s == 0) 1 else -1
            plants[s].add(Plant(V3(startX + side * WalkMath.STANCE_W, 0.0, z), V3(side.toDouble(), 0.0, 0.0), -1e9, null, WalkStyle(), feet))
        }
        places.add(-1e9 to startX)
    }

    private fun idx(side: Int) = if (side == 1) 0 else 1

    /** Stay still until [t] (no-op if already later). */
    fun waitUntil(t: Double): Walker { if (t > time) time = t; return this }

    /** Jump to [newX] without walking (a cut: an event that sets figureX). */
    fun moveTo(t: Double, newX: Double): Walker {
        waitUntil(t)
        val dx = newX - x
        if (abs(dx) < 1e-9) return this
        for (s in 0..1) {
            val last = plants[s].last()
            plants[s].add(Plant(V3(last.pos.x + dx, last.pos.y, last.pos.z), last.toe, time, time - 1e-6, last.style, last.feet))
        }
        x = newX
        places.add(time to newX)
        return this
    }

    fun walk(toX: Double, style: WalkStyle = WalkStyle(), endYaw: Double = 0.0, feet: Boolean = true, leadTime: Double = 0.34,
             view: Double = 74.0): Walker {
        val yawIn0 = if (toX >= x) view else -view
        val lead = if (sin(Math.toRadians(yawIn0)) >= 0) 1 else -1
        val w = Walk(time, x, toX, z, style, lead, leadTime, view, feet)
        for (k in 0..w.steps) {
            val side = if (k % 2 == 0) lead else -lead
            val tSwing = w.t0 + k * w.period
            val tLand = tSwing + w.swingTime(k)
            if (k < w.steps - 1) {
                val yaw = w.pathYaw
                val off = V3(side * WalkMath.WALK_W, 0.0, 0.0).yawed(yaw)
                plants[idx(side)].add(Plant(V3(w.pointAt((k + 1) * w.stepLength) + off.x, 0.0, z + off.z),
                    V3(0.0, 0.0, 1.0).yawed(yaw), tLand, tSwing, style, feet))
            } else {                                   // the last two steps end in the standing stance, facing endYaw
                val off = V3(side * WalkMath.STANCE_W, 0.0, 0.0).yawed(endYaw)
                plants[idx(side)].add(Plant(V3(toX + off.x, 0.0, z + off.z), V3(side.toDouble(), 0.0, 0.0).yawed(endYaw),
                    tLand, tSwing, style, feet))
            }
        }
        // the head leads the turn, the body follows through the first step, and turns back as the last foot lands
        val yawIn = WalkMath.near(heading, yawIn0)
        val yawOut = WalkMath.near(yawIn, w.pathYaw)
        val end = WalkMath.near(yawOut, endYaw)
        yaws.add(Yaw(w.tIn + 0.06, w.t0 + 0.22, heading, yawIn))
        yaws.add(Yaw(w.tLast - 0.16, w.tLast + 0.30, yawOut, end))
        heading = end
        walkList.add(w)
        x = toX
        places.add(w.tEnd to toX)
        time = w.tEnd
        return this
    }

    /** Turn in place by [degrees] over [duration] with small steps, so no planted foot twists or slides. */
    fun turn(degrees: Double, duration: Double, feet: Boolean = true, lift: Double = 0.022): Walker {
        val dur = max(duration, 0.3)
        val steps = max(2, ceil(abs(degrees) / 55.0).toInt())
        val step = dur / (steps + 1)
        val start = heading
        val lead = if (degrees > 0) -1 else 1
        val st = WalkStyle(lift = lift, rise = 8.0, strike = 0.0)
        for (i in 0..steps) {
            val side = if (i % 2 == 0) lead else -lead
            val yaw = start + degrees * min(1.0, (i + 1.0) / steps)
            val off = V3(side * WalkMath.STANCE_W, 0.0, 0.0).yawed(yaw)
            plants[idx(side)].add(Plant(V3(x + off.x, 0.0, z + off.z), V3(side.toDouble(), 0.0, 0.0).yawed(yaw),
                time + i * step + 0.86 * step, time + i * step, st, feet))
        }
        yaws.add(Yaw(time, time + dur * 0.92, start, start + degrees))
        heading = start + degrees
        turns.add(time to time + dur)
        time += dur
        return this
    }

    fun active(t: Double): Walk? = walkList.firstOrNull { t >= it.tIn && t < it.tEnd }

    /** Horizontal position in figure units. */
    fun place(t: Double): Double {
        active(t)?.let { return it.x(t) }
        var best = places[0].second
        for ((pt, px) in places) if (pt <= t) best = px
        return best
    }

    fun yaw(t: Double): Double {
        var value = 0.0
        for (y in yaws) {
            if (t >= y.t1) value = y.b
            else if (t > y.t0) value = y.a + (y.b - y.a) * WalkMath.smooth((t - y.t0) / (y.t1 - y.t0))
        }
        return value
    }

    /** (ankle, toe, ground point name) of a foot standing on [p] with the heel raised [riseDeg] or the toe up [strikeDeg]. */
    private fun stance(p: Plant, riseDeg: Double, strikeDeg: Double): Triple<V3, V3, String?> {
        val alpha = max(riseDeg, p.style.tiptoe)
        val d = p.toe
        val heel = p.pos
        if (alpha > 0) {
            val tip = heel + d * WalkMath.FOOT
            val a = Math.toRadians(alpha)
            if (!p.feet) return Triple(heel + V3(0.0, 0.5 * WalkMath.FOOT * sin(a), 0.0), tip, null)
            return Triple(tip - d * (WalkMath.FOOT * cos(a)) + V3(0.0, WalkMath.FOOT * sin(a), 0.0), tip, "toe")
        }
        val b = Math.toRadians(max(strikeDeg, 0.0))
        return Triple(heel, heel + d * (WalkMath.FOOT * cos(b)) + V3(0.0, WalkMath.FOOT * sin(b), 0.0), "heel")
    }

    private fun foot(side: Int, t: Double): Triple<V3, V3, String?> {
        val chain = plants[idx(side)]
        var i = 0
        while (i + 1 < chain.size && t >= chain[i + 1].tLand) i++
        val cur = chain[i]
        val nxt = chain.getOrNull(i + 1)
        if (nxt == null || t < nxt.tSwing!!) {
            var rise = 0.0
            if (nxt != null) {
                val lead = 0.42 / cur.style.cadence
                rise = nxt.style.rise * WalkMath.smooth((t - (nxt.tSwing!! - lead)) / lead)
            }
            val strike = if (cur.tSwing != null) cur.style.strike * (1 - WalkMath.smooth((t - cur.tLand) / (0.16 / cur.style.cadence))) else 0.0
            val (ankle, toe, contact) = stance(cur, rise, strike)
            return Triple(ankle, toe, contact?.let { "$it:$i" })
        }
        val st = nxt.style
        val tSwing = nxt.tSwing!!
        val u = (t - tSwing) / (nxt.tLand - tSwing)
        val (a0, toe0, _) = stance(cur, if (cur.tSwing != null || st.tiptoe > 0) st.rise else 0.0, 0.0)
        val (a1, toe1, _) = stance(nxt, 0.0, st.strike)
        var eased = 0.5 - 0.5 * cos(PI * u)
        if (st.kick > 0) eased = 0.5 - 0.5 * cos(PI * u.pow(1.35))
        if (st.snap > 0) eased += (WalkMath.smooth(u * 1.3) - eased) * st.snap
        var ankle = a0.mix(a1, eased)
        val gamma = ln(0.5) / ln(st.liftPeak)
        val high = max(sin(PI * u.pow(gamma)), 0.0).pow(if (st.snap > 0) 0.65 else 1.0)
        var y = a0.y + (a1.y - a0.y) * u + st.lift * high
        if (st.kick > 0) {                       // a run: the heel kicks up behind before the leg comes through
            val back = sin(PI * u) * (1 - u)
            ankle -= nxt.toe * (0.11 * back * st.kick)
            y += 0.07 * back * st.kick
        }
        ankle = V3(ankle.x, y, ankle.z)
        val p0 = Math.toDegrees(atan2(toe0.y - a0.y, hypot(toe0.x - a0.x, toe0.z - a0.z)))
        val p1 = Math.toDegrees(atan2(toe1.y - a1.y, hypot(toe1.x - a1.x, toe1.z - a1.z)))
        val pitch = Math.toRadians(p0 + (p1 - p0) * WalkMath.smooth(u))
        val heading = cur.toe.mix(nxt.toe, WalkMath.smooth(u)).norm()
        val toe = ankle + heading * (WalkMath.FOOT * cos(pitch)) + V3(0.0, WalkMath.FOOT * sin(pitch), 0.0)
        return Triple(ankle, toe, null)
    }

    fun pose(t: Double): WalkPose {
        val w = active(t)
        val st = w?.style ?: WalkStyle()
        val k = w?.amount(t) ?: 0.0
        val phi = w?.phase(t) ?: 0.0
        val lead = w?.lead ?: 1
        val yaw = yaw(t)
        val headYaw = yaw(t + 0.11)                                       // the head leads a turn
        val gaze = WalkMath.clamp((yaw(t + 0.24) - headYaw) * 0.25, -12.0, 12.0)   // and the eyes lead the head
        val fwd = V3(0.0, 0.0, 1.0).yawed(yaw)
        val out = V3(1.0, 0.0, 0.0).yawed(yaw)
        val px = place(t)
        var sway = st.sway * k * cos(PI * (phi - 0.45)) * lead             // weight over the standing foot
        val anticipate = if (w != null) WalkMath.bump(t, w.tIn, w.t0 + 0.08) else 0.0
        var settle = 0.0
        for (q in walkList) {                                             // follow-through after a stop
            val a = t - (q.tLast - 0.05)
            if (a >= 0 && a < 1.2) settle += exp(-a / 0.20) * sin(2 * PI * a / 0.55) * (if (q.style.cadence < 2.5) 1.0 else 1.6)
        }
        sway += -0.020 * anticipate * lead
        val pxz = V3(px + out.x * sway, 0.0, z + out.z * sway)
        val feet0 = foot(1, t)
        val feet1 = foot(-1, t)
        var h = WalkMath.H_REST - st.crouch * k + st.bob * k * cos(2 * PI * (phi - st.peak)) - 0.016 * anticipate
        h -= 0.006 * abs(settle)
        val free = h
        for (a in listOf(feet0.first, feet1.first)) {
            val reach2 = (WalkMath.LEG * 0.999).pow(2) - (a.x - pxz.x).pow(2) - (a.z - pxz.z).pow(2)
            h = WalkMath.softCap(h, a.y + sqrt(max(reach2, 0.01)))
        }
        // standing keeps the exact standing pose; the reach cap fades in with the walk so there is no pop at its ends
        val pelvis = V3(pxz.x, free + (h - free) * (if (w != null) WalkMath.clamp(k * 5) else 0.0), pxz.z)

        val knees = arrayOf(pelvis, pelvis)
        val ankles = arrayOf(pelvis, pelvis)
        val toes = arrayOf(pelvis, pelvis)
        val contacts = arrayOf<String?>(null, null)
        for (s in 0..1) {
            val side = if (s == 0) 1 else -1
            val (ankle, toe, contact) = if (s == 0) feet0 else feet1
            val pole = (fwd + out * (side * 0.22)).norm()
            val (knee, end) = WalkMath.twoBone(pelvis, ankle, WalkMath.THIGH, WalkMath.SHIN, pole)
            knees[s] = knee; ankles[s] = end; toes[s] = toe + (end - ankle); contacts[s] = contact
        }

        val lean = st.lean * k + 1.6 * k * cos(2 * PI * (phi - 0.12)) - 5.0 * anticipate + 6.0 * settle
        val tilt = st.tilt * k * sin(PI * (phi - 0.2)) * 0.5
        val torsoDir = V3(sin(Math.toRadians(tilt)), cos(Math.toRadians(lean)), sin(Math.toRadians(lean))).yawed(yaw)
        val neck = pelvis + torsoDir.norm() * WalkMath.TORSO
        val nod = st.nod * k * cos(2 * PI * (phi - 0.28))
        val pitch = lean * 0.45 + st.head * k + nod
        val headTilt = st.tilt * k * sin(PI * (phi - 0.35))
        val headDir = V3(sin(Math.toRadians(headTilt)), cos(Math.toRadians(pitch)), sin(Math.toRadians(pitch))).yawed(yaw)
        val head = neck + headDir.norm() * WalkMath.NECK

        val elbows = arrayOf(neck, neck)
        val hands = arrayOf(neck, neck)
        for (s in 0..1) {
            val side = if (s == 0) 1 else -1
            val mine = if (side == lead) 1.0 else -1.0
            val swing = -cos(PI * (phi - 0.10)) * mine                     // arms lag the legs a little
            val late = -cos(PI * (phi - 0.30)) * mine                      // forearms lag the upper arms
            val uAbd = 20 + (st.abd - 20) * k
            val fAbd = 10 + (st.abd * 0.6 - 10) * k
            val uSw = (st.armFwd + st.arm * swing) * k + 7.0 * settle * -mine
            val bend = (st.elbow + st.elbowSw * (0.5 + 0.5 * late)) * k + 5.0 * abs(settle)
            val elbow = neck + WalkMath.sag(side, uAbd, uSw).yawed(yaw) * WalkMath.UPPER_ARM
            elbows[s] = elbow
            hands[s] = elbow + WalkMath.sag(side, fAbd, uSw + bend).yawed(yaw) * WalkMath.FOREARM
        }
        val look = st.look * k * sin(2 * PI * t / 3.4)
        return WalkPose(pelvis, neck, head, elbows, hands, knees, ankles, toes, contacts, arrayOf(feet0.first, feet1.first),
            yaw, headYaw + look, gaze, pitch - 0.45 * lean, k, phi, 1.0 + (st.open - 1.0) * WalkMath.clamp(k * 2))
    }
}
