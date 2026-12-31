package com.example.engine.walk

import com.example.data.AppearanceSettings
import com.example.engine.FaceGeometry
import com.example.engine.FaceOval
import com.example.engine.FigureDrawOrder
import com.example.engine.FigureOverrides
import com.example.engine.LimbEnds
import com.example.engine.ResolvedFace
import com.example.engine.StickFigureRig
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** One drawing primitive of the figure, in canvas pixels, colours as ARGB. Lines have round caps. */
sealed class FigurePrim {
    data class Line(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val width: Float, val color: Int) : FigurePrim()
    data class Circle(val cx: Float, val cy: Float, val r: Float, val color: Int) : FigurePrim()
    data class Oval(val cx: Float, val cy: Float, val halfWidth: Float, val halfHeight: Float, val rotationDeg: Float, val color: Int) : FigurePrim()
}

/** The whole figure for one frame: what to draw, in order, and where each bone ends (canvas fractions, for attached overlays). */
class FigureFrame(val prims: List<FigurePrim>, val anchors: Map<String, Pair<Float, Float>>)

/**
 * The figure of a script that walks or turns: the posed skeleton and the walker's skeleton, blended by how much is walking,
 * turned about the vertical axis and projected. Standing and facing front, every joint is where the plain renderer puts it.
 */
object FigureDraw {

    private val INDEX = StickFigureRig.BONE_INDEX
    private val REST = FloatArray(StickFigureRig.BONE_COUNT) { StickFigureRig.BONES[it].defaultAngleDegrees }

    /** How much an arm is doing something of its own (0 hanging, 1 a gesture): a gesture keeps the arm while walking. */
    private fun gesture(angles: FloatArray, upper: Int, lower: Int): Double {
        val d = maxOf(abs(WalkMath.wrap((angles[upper] - REST[upper]).toDouble())), abs(WalkMath.wrap((angles[lower] - REST[lower]).toDouble())))
        return WalkMath.smooth((d - 14.0) / 30.0)
    }

    private fun mixColor(a: Int, b: Int, k: Double): Int {
        if (k <= 0.0) return a
        fun ch(shift: Int): Int {
            val x = (a ushr shift) and 0xFF
            val y = (b ushr shift) and 0xFF
            return (x + (y - x) * k + 0.5).toInt() and 0xFF
        }
        return (a and (0xFF shl 24)) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    fun build(
        moment: WalkMoment,
        angles: FloatArray,
        appearance: AppearanceSettings,
        overrides: FigureOverrides,
        canvasW: Int,
        canvasH: Int,
        figureScaleDim: Float,
        hipDrop: Float,
        mouthShape: Int,
        mouthOpenness: Float,
        expression: Int,
        eyeOpenness: Float,
        face: ResolvedFace?,
        showJoints: Boolean,
        backgroundColor: Int
    ): FigureFrame {
        val pose = moment.pose
        val unit = figureScaleDim * (overrides.scale ?: appearance.characterScale)
        val beta = moment.involvement
        val yaw = pose.yaw
        val stretch = overrides.stretch.toDouble()
        val frontness = cos(Math.toRadians(yaw)).let { it * it }

        // ── the posed skeleton: the engine's angles in the front plane, turned by yaw, standing at the walker's place ──
        val abs = DoubleArray(StickFigureRig.BONE_COUNT)
        fun bone(id: String): V3 {
            val i = INDEX.getValue(id)
            val b = StickFigureRig.BONES[i]
            val parent = b.parentId?.let { INDEX.getValue(it) }
            abs[i] = (parent?.let { abs[it] } ?: 0.0) + angles[i]
            var len = b.normalizedLength.toDouble()
            if (b.id == "head") len *= appearance.neckLengthMultiplier
            if (b.id == "torso") len *= stretch
            val a = Math.toRadians(abs[i])
            return V3(cos(a) * len, -sin(a) * len, 0.0)
        }
        // A gesture stays turned toward the viewer as the body turns side-on, or it would vanish into depth.
        val gestures = DoubleArray(2) { s ->
            gesture(angles, INDEX.getValue(if (s == 0) "upper_arm_r" else "upper_arm_l"), INDEX.getValue(if (s == 0) "lower_arm_r" else "lower_arm_l"))
        }
        // Standing side-on, a little stagger of feet and hands keeps the two legs and arms from collapsing into one line.
        val profile = sin(Math.toRadians(yaw)).let { it * it }
        val torso = bone("torso").yawed(yaw)
        val fkHead = bone("head").yawed(yaw)
        fun armYaw(s: Int) = WalkMath.wrap(yaw) * (1 - 0.75 * gestures[s])
        val upperFlat = arrayOf(bone("upper_arm_r"), bone("upper_arm_l"))
        val lowerFlat = arrayOf(bone("lower_arm_r"), bone("lower_arm_l"))
        val upper = Array(2) { s -> (upperFlat[s] + V3(0.0, 0.0, (if (s == 0) -0.018 else 0.018) * profile * (1 - gestures[s]))).yawed(armYaw(s)) }
        val lower = Array(2) { s -> (lowerFlat[s] + V3(0.0, 0.0, 0.028 * profile * (1 - gestures[s]))).yawed(armYaw(s)) }
        val thigh = Array(2) { s -> (bone(if (s == 0) "upper_leg_r" else "upper_leg_l") + V3(0.0, 0.0, (if (s == 0) 0.014 else -0.014) * profile)).yawed(yaw) }
        val shin = Array(2) { s -> (bone(if (s == 0) "lower_leg_r" else "lower_leg_l") + V3(0.0, 0.0, (if (s == 0) 0.014 else -0.014) * profile)).yawed(yaw) }

        val fkPelvis = V3(moment.place, WalkMath.H_REST - hipDrop, pose.pelvis.z)
        val pelvis = fkPelvis.mix(pose.pelvis, beta)
        val walkTorso = (pose.neck - pose.pelvis) * stretch
        val neck = pelvis + torso.mix(walkTorso, beta)
        val walkHead = (pose.head - pose.neck).norm() * (WalkMath.NECK / 1.6 * appearance.neckLengthMultiplier)
        val head = neck + fkHead.mix(walkHead, beta)

        val elbows = arrayOf(neck, neck)
        val hands = arrayOf(neck, neck)
        val knees = arrayOf(pelvis, pelvis)
        val ankles = arrayOf(pelvis, pelvis)
        val toes = arrayOf(pelvis, pelvis)
        val footShown = (if (moment.standingFeet || appearance.showFeet) 1.0 else 0.0).let {
            it + ((if (moment.movingFeet || appearance.showFeet) 1.0 else 0.0) - it) * beta
        }
        for (s in 0..1) {
            val side = if (s == 0) 1.0 else -1.0
            val arm = beta * (1 - gestures[s])
            elbows[s] = neck + upper[s].mix(pose.elbows[s] - pose.neck, arm)
            hands[s] = elbows[s] + lower[s].mix(pose.hands[s] - pose.elbows[s], arm)
            val fkKnee = fkPelvis + thigh[s]
            val fkAnkle = fkKnee + shin[s]
            knees[s] = fkKnee.mix(pose.knees[s], beta)
            ankles[s] = fkAnkle.mix(pose.ankles[s], beta)
            val standToe = V3(side * WalkMath.FOOT, 0.0, 0.0).yawed(yaw)
            val foot = standToe.mix(pose.toes[s] - pose.ankles[s], beta) * footShown
            // seen from the front a foot points mostly toward the viewer: draw it shorter, full length from the side
            toes[s] = ankles[s] + V3(foot.x * (1 - 0.35 * frontness), foot.y, foot.z)
        }

        // ── projection ──
        val anchorX = overrides.x ?: appearance.rootAnchorX
        val rootX = if (moment.governsX) canvasW * 0.5f + (moment.place * unit).toFloat() else canvasW * anchorX
        val rootY = canvasH * (overrides.y ?: appearance.rootAnchorY)
        fun sx(p: V3) = rootX + ((p.x - moment.place) * unit).toFloat()
        fun sy(p: V3) = rootY - ((p.y - WalkMath.H_REST) * unit).toFloat()

        val boneColor = (overrides.boneColor ?: appearance.boneColor).toInt()
        val headColor = (overrides.headColor ?: overrides.boneColor ?: appearance.headColor).toInt()
        val jointColor = (overrides.jointColor ?: overrides.boneColor ?: appearance.jointColor).toInt()
        val width = appearance.boneStrokeNormalized * figureScaleDim
        val jointR = appearance.jointRadiusNormalized * figureScaleDim

        fun far(mid: V3, end: V3): Double = WalkMath.clamp(-((mid.z * 2 + end.z) / 3 - pelvis.z) / 0.030) * 0.5
        val armFar = doubleArrayOf(far(elbows[0], hands[0]) * (1 - 0.8 * gestures[0]), far(elbows[1], hands[1]) * (1 - 0.8 * gestures[1]))
        val legFar = doubleArrayOf(far(knees[0], ankles[0]), far(knees[1], ankles[1]))

        class Item(val bucket: Long, val rank: Int, val prims: List<FigurePrim>)
        val order = FigureDrawOrder.of(appearance.figureStyle)
        val rank = IntArray(StickFigureRig.BONE_COUNT).also { r -> order.forEachIndexed { at, i -> r[i] = at } }
        val items = ArrayList<Item>()
        fun limb(id: String, a: V3, b: V3, shade: Double, extra: FigurePrim? = null) {
            val color = mixColor(boneColor, backgroundColor, shade)
            val prims = ArrayList<FigurePrim>(3)
            prims.add(FigurePrim.Line(sx(a), sy(a), sx(b), sy(b), width, color))
            if (extra != null) prims.add(extra)
            if (showJoints) prims.add(FigurePrim.Circle(sx(a), sy(a), jointR, jointColor))
            items.add(Item(Math.rint((a.z + b.z) / 2 / 0.006).toLong(), rank[INDEX.getValue(id)], prims))
        }
        limb("torso", pelvis, neck, 0.0)
        for (s in 0..1) {
            val sfx = if (s == 0) "_r" else "_l"
            limb("upper_arm$sfx", neck, elbows[s], armFar[s])
            val hand = if (appearance.showHands) FigurePrim.Circle(sx(hands[s]), sy(hands[s]),
                LimbEnds.handRadius(appearance.handRadiusNormalized, figureScaleDim), mixColor(boneColor, backgroundColor, armFar[s])) else null
            limb("lower_arm$sfx", elbows[s], hands[s], armFar[s], hand)
            limb("upper_leg$sfx", pelvis, knees[s], legFar[s])
            val foot = if (footShown > 0.02) FigurePrim.Line(sx(ankles[s]), sy(ankles[s]), sx(toes[s]), sy(toes[s]), width,
                mixColor(boneColor, backgroundColor, legFar[s])) else null
            limb("lower_leg$sfx", knees[s], ankles[s], legFar[s], foot)
        }

        // ── head and face ──
        val hx = sx(head)
        val hy = sy(head)
        val nx = sx(neck)
        val ny = sy(neck)
        val headScale = overrides.headScale ?: appearance.headScaleMultiplier
        val r = StickFigureRig.BONES[INDEX.getValue("head")].headNormalizedRadius * unit * headScale
        val headPrims = ArrayList<FigurePrim>(8)
        if (overrides.stretch == 1f) headPrims.add(FigurePrim.Circle(hx, hy, r, headColor))
        else {
            val k = sqrt(overrides.stretch)
            headPrims.add(FigurePrim.Oval(hx, hy, r / k, r * k, FaceGeometry.headRotationDeg(hx, hy, nx, ny), headColor))
        }
        addFace(headPrims, pose, beta, hx, hy, nx, ny, r, headScale, appearance, overrides, mouthShape, mouthOpenness, expression, eyeOpenness, face)
        items.add(Item(Math.rint(head.z / 0.006).toLong(), rank[INDEX.getValue("head")], headPrims))

        items.sortWith(compareBy<Item> { it.bucket }.thenBy { it.rank })

        val anchors = HashMap<String, Pair<Float, Float>>()
        fun anchor(id: String, p: V3) { anchors[id] = (sx(p) / canvasW) to (sy(p) / canvasH) }
        anchor("torso", neck); anchor("head", head)
        for (s in 0..1) {
            val sfx = if (s == 0) "_r" else "_l"
            anchor("upper_arm$sfx", elbows[s]); anchor("lower_arm$sfx", hands[s])
            anchor("upper_leg$sfx", knees[s]); anchor("lower_leg$sfx", ankles[s])
        }
        return FigureFrame(items.flatMap { it.prims }, anchors)
    }

    /** The plain renderer's face geometry, wrapped onto a sphere so it turns with the head and leaves at the edge. */
    private fun addFace(
        out: MutableList<FigurePrim>, pose: WalkPose, beta: Double, hx: Float, hy: Float, nx: Float, ny: Float, r: Float,
        headScale: Float, appearance: AppearanceSettings, overrides: FigureOverrides, mouthShape: Int, mouthOpenness: Float,
        expression: Int, eyeOpenness: Float, face: ResolvedFace?
    ) {
        val len = sqrt((nx - hx) * (nx - hx) + (ny - hy) * (ny - hy)).let { if (it < 0.0001f) 1f else it }
        val dX = (nx - hx) / len
        val dY = (ny - hy) / len
        val rX = dY
        val rY = -dX
        val turn = WalkMath.wrap(pose.headYaw)
        val yaw = Math.toRadians(turn - 13.0 * sin(Math.toRadians(turn)))        // the three-quarter cheat
        val drop = r * sin(Math.toRadians(pose.pitch * beta * 0.8)).toFloat()

        /** Moves a point of the flat face onto the turned head; null when it has gone round the side. */
        fun wrap(x: Float, y: Float, extra: Double): Triple<Float, Float, Float>? {
            val u = ((x - hx) * rX + (y - hy) * rY) / r
            val v = (x - hx) * dX + (y - hy) * dY + drop
            val az0 = asin(u.coerceIn(-0.93f, 0.93f).toDouble())
            val az = az0 + yaw + extra
            if (cos(az) <= 0.28) return null
            val nu = (r * sin(az)).toFloat()
            val squeeze = (cos(az) / cos(az0)).coerceIn(0.3, 1.15).toFloat()
            return Triple(hx + nu * rX + v * dX, hy + nu * rY + v * dY, squeeze)
        }
        fun oval(g: FaceOval, color: Int, extra: Double = 0.0, openness: Float = 1f) {
            val (x, y, squeeze) = wrap(g.cx, g.cy, extra) ?: return
            out.add(FigurePrim.Oval(x, y, g.halfWidth * squeeze, g.halfHeight * openness, g.rotationDeg, color))
        }

        if (appearance.showMouth) {
            val g0 = if (face != null) FaceGeometry.mouth(hx, hy, nx, ny, r, mouthShape, mouthOpenness, face, headScale)
                     else FaceGeometry.mouth(hx, hy, nx, ny, r, mouthShape, mouthOpenness, expression, headScale)
            val g = if (appearance.showEyes) FaceGeometry.mouthClearOfEyes(
                g0, hx, hy, nx, ny, r, face?.eyeRadiusFrac ?: FaceGeometry.legacyEyeRadiusFrac(expression), headScale, appearance
            ) else g0
            oval(g, (overrides.mouthColor ?: appearance.mouthColor).toInt())
        }
        if (appearance.showEyes) {
            val eyes = if (face != null) FaceGeometry.eyes(hx, hy, nx, ny, r, face, headScale, appearance)
                       else FaceGeometry.eyes(hx, hy, nx, ny, r, eyeOpenness, expression, headScale, appearance)
            val color = (overrides.eyeColor ?: appearance.eyeColor).toInt()
            val gaze = Math.toRadians(pose.gaze)
            val open = pose.eyeOpen.toFloat()
            oval(eyes.left, color, gaze, open)
            oval(eyes.right, color, gaze, open)
            val brows = if (face != null) FaceGeometry.brows(eyes, face) else FaceGeometry.brows(eyes, expression)
            if (brows != null) {
                val browColor = (overrides.eyebrowColor ?: appearance.eyebrowColor).toInt()
                for (l in listOf(brows.left, brows.right)) {
                    val a = wrap(l.sx, l.sy, gaze) ?: continue
                    val b = wrap(l.ex, l.ey, gaze) ?: continue
                    out.add(FigurePrim.Line(a.first, a.second, b.first, b.second, brows.halfWidth * 2f, browColor))
                }
            }
        }
    }
}
