package com.example.engine

import com.example.data.PoseDef
import kotlin.math.max
import kotlin.math.sin

/** How the figure is posed and drawn: NATURAL (these poses, grounded feet, head over the upper arms) or CLASSIC (as before). */
enum class FigureStyle {
    NATURAL, CLASSIC;

    companion object {
        const val DEFAULT_NAME: String = "NATURAL"
        fun parse(raw: String?): FigureStyle = if (raw?.trim().equals("classic", ignoreCase = true)) CLASSIC else NATURAL
    }
}

/**
 * The built-in poses redrawn so each reads as its name from the front: raised arms clear the face, hands go where the pose
 * says, legs stay believable. The numbers come from `tools/figure_audit/pose_proto.py` (designed as screen angles there; change
 * them there and print with `--kotlin`). Poses not listed (point_right, point_left, shrug, open_hands, custom poses) are
 * used as they are.
 */
object NaturalPoses {

    private val JOINTS: Map<String, Map<String, Float>> = mapOf(
        "stand_straight" to mapOf("upper_arm_r" to -8f, "lower_arm_r" to 6f, "upper_arm_l" to 8f, "lower_arm_l" to -6f),
        "wave" to mapOf("torso" to -2f, "head" to 7f, "upper_arm_r" to -62f, "lower_arm_r" to -92f, "upper_arm_l" to 6f, "lower_arm_l" to -4f),
        "think" to mapOf("torso" to 2f, "head" to 8f, "upper_arm_r" to -32f, "lower_arm_r" to -150f, "upper_arm_l" to -12f, "lower_arm_l" to -84f),
        "explain" to mapOf("head" to -4f, "upper_arm_r" to -18f, "lower_arm_r" to -76f, "upper_arm_l" to 14f, "lower_arm_l" to 74f),
        "walk_a" to mapOf("upper_arm_r" to -14f, "lower_arm_r" to -28f, "upper_arm_l" to 6f, "lower_arm_l" to 2f, "upper_leg_r" to -1f, "lower_leg_r" to 3f, "upper_leg_l" to 21f, "lower_leg_l" to -48f),
        "walk_b" to mapOf("upper_arm_r" to -6f, "lower_arm_r" to -2f, "upper_arm_l" to 14f, "lower_arm_l" to 28f, "upper_leg_r" to -21f, "lower_leg_r" to 48f, "upper_leg_l" to 1f, "lower_leg_l" to -3f),
        "jog_a" to mapOf("head" to 3f, "upper_arm_r" to -22f, "lower_arm_r" to -106f, "upper_arm_l" to 12f, "lower_arm_l" to -50f, "upper_leg_r" to -2f, "lower_leg_r" to 5f, "upper_leg_l" to 32f, "lower_leg_l" to -71f),
        "jog_b" to mapOf("head" to -3f, "upper_arm_r" to -12f, "lower_arm_r" to 50f, "upper_arm_l" to 22f, "lower_arm_l" to 106f, "upper_leg_r" to -32f, "lower_leg_r" to 71f, "upper_leg_l" to 2f, "lower_leg_l" to -5f),
        "jump" to mapOf("upper_arm_r" to -108f, "lower_arm_r" to -38f, "upper_arm_l" to 108f, "lower_arm_l" to 38f, "upper_leg_r" to -20f, "lower_leg_r" to 45f, "upper_leg_l" to 20f, "lower_leg_l" to -45f),
        "tired" to mapOf("torso" to 11f, "head" to 17f, "upper_arm_r" to -1f, "lower_arm_r" to 4f, "upper_arm_l" to -19f, "lower_arm_l" to -2f, "upper_leg_r" to -8f, "lower_leg_r" to 18f, "upper_leg_l" to 8f, "lower_leg_l" to -17f),
        "lazy" to mapOf("torso" to 6f, "head" to -10f, "upper_arm_r" to -36f, "lower_arm_r" to 81f, "upper_arm_l" to -12f, "lower_arm_l" to 1f, "upper_leg_r" to 3f, "lower_leg_r" to -1f, "upper_leg_l" to 13f, "lower_leg_l" to -18f),
        "sleepy" to mapOf("torso" to 7f, "head" to 27f, "upper_arm_r" to 7f, "upper_arm_l" to -13f, "lower_arm_l" to -2f, "upper_leg_r" to -2f, "lower_leg_r" to 4f, "upper_leg_l" to 2f, "lower_leg_l" to -4f),
        "confused" to mapOf("torso" to -2f, "head" to -11f, "upper_arm_r" to -66f, "lower_arm_r" to -130f, "upper_arm_l" to 4f, "lower_arm_l" to -2f),
        "excited" to mapOf("upper_arm_r" to -78f, "lower_arm_r" to -78f, "upper_arm_l" to 82f, "lower_arm_l" to 70f, "upper_leg_r" to -8f, "lower_leg_r" to 5f, "upper_leg_l" to 8f, "lower_leg_l" to -5f),
        "point_up" to mapOf("head" to -6f, "upper_arm_r" to -108f, "lower_arm_r" to -52f, "upper_arm_l" to 4f, "lower_arm_l" to -2f),
        "celebrate" to mapOf("upper_arm_r" to -98f, "lower_arm_r" to -37f, "upper_arm_l" to 98f, "lower_arm_l" to 37f, "upper_leg_r" to -10f, "lower_leg_r" to 5f, "upper_leg_l" to 10f, "lower_leg_l" to -5f),
        "sit" to mapOf("upper_arm_r" to -12f, "lower_arm_r" to 6f, "upper_arm_l" to 12f, "lower_arm_l" to -6f, "upper_leg_r" to -60f, "lower_leg_r" to 69f, "upper_leg_l" to 60f, "lower_leg_l" to -69f),
        "present" to mapOf("head" to 7f, "upper_arm_r" to -46f, "lower_arm_r" to -56f, "upper_arm_l" to 2f, "lower_arm_l" to -10f),
        "point_self" to mapOf("head" to 6f, "upper_arm_r" to -10f, "lower_arm_r" to 143f, "upper_arm_l" to 4f, "lower_arm_l" to -3f)
    )

    /** How far the feet leave the ground while a pose is held, in figure-scale units (0 = standing on it). */
    private val LIFT: Map<String, Float> = mapOf(
        "jog_a" to 0.018f, "jog_b" to 0.018f, "jump" to 0.085f, "excited" to 0.025f, "celebrate" to 0.02f
    )

    private val POSES: Map<String, PoseDef> = JOINTS.mapValues { (id, joints) ->
        PoseDef(id, StickFigureRig.BUILT_IN_POSE_INDEX[id]?.name ?: id, "builtin", true, joints)
    }

    /** The redrawn pose, or null when the built-in one is kept. */
    fun of(id: String): PoseDef? = POSES[id]

    fun lift(id: String): Float = LIFT[id] ?: 0f

    /**
     * The pose lookup for a figure style: in NATURAL a built-in id gives its redrawn pose (a stored copy of a built-in does
     * too); a custom pose always wins over nothing and is never replaced.
     */
    fun resolver(style: FigureStyle, base: (String) -> PoseDef?): (String) -> PoseDef? =
        if (style == FigureStyle.CLASSIC) base
        else { id ->
            val found = base(id)
            if (found != null && !found.isBuiltIn) found else of(id) ?: found
        }

    private val IDX_UPPER_R = StickFigureRig.BONE_INDEX.getValue("upper_leg_r")
    private val IDX_LOWER_R = StickFigureRig.BONE_INDEX.getValue("lower_leg_r")
    private val IDX_UPPER_L = StickFigureRig.BONE_INDEX.getValue("upper_leg_l")
    private val IDX_LOWER_L = StickFigureRig.BONE_INDEX.getValue("lower_leg_l")

    private fun rad(deg: Float) = Math.toRadians(deg.toDouble())

    /** How far below the hip the lower of the knees and ankles is for these angles, in figure-scale units. */
    private fun legDepth(angles: FloatArray): Float {
        fun one(upper: Int, lower: Int): Float {
            val knee = StickFigureRig.BONES[upper].normalizedLength * sin(rad(angles[upper])).toFloat()
            val ankle = knee + StickFigureRig.BONES[lower].normalizedLength * sin(rad(angles[upper] + angles[lower])).toFloat()
            return max(knee, ankle)
        }
        return max(one(IDX_UPPER_R, IDX_LOWER_R), one(IDX_UPPER_L, IDX_LOWER_L))
    }

    private val STAND_DEPTH: Float = legDepth(FloatArray(StickFigureRig.BONE_COUNT) { StickFigureRig.BONES[it].defaultAngleDegrees })

    /**
     * How far to move the hips down (positive) so the lower foot rests where a standing figure's does, minus [lift]: bent or
     * spread legs never leave the figure floating or sinking.
     */
    fun groundOffset(angles: FloatArray, lift: Float): Float = STAND_DEPTH - legDepth(angles) - lift
}

/** Bone draw order for a figure style: natural puts the head over the upper arms and the forearms and hands over the head. */
object FigureDrawOrder {
    // torso, head, upper_arm_r, lower_arm_r, upper_arm_l, lower_arm_l, upper_leg_r, lower_leg_r, upper_leg_l, lower_leg_l
    private val NATURAL = intArrayOf(0, 6, 7, 8, 9, 2, 4, 1, 3, 5)
    private val CLASSIC = IntArray(StickFigureRig.BONE_COUNT) { it }

    fun of(figureStyle: String?): IntArray = if (FigureStyle.parse(figureStyle) == FigureStyle.NATURAL) NATURAL else CLASSIC
}
