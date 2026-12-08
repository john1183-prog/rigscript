package com.example.engine

import kotlin.math.sqrt

/**
 * WP5.2: where the optional hands and feet go and how big they are, in canvas pixels, from the end point of the lower arm and
 * lower leg bones (the FK result). Both renderers and the contact sheet call these functions, so the shapes cannot differ.
 * Nothing here is used unless `AppearanceSettings.showHands` or `showFeet` is on (both default to off, so every existing
 * script and export is unchanged).
 *
 * A hand is a filled circle at the wrist. A foot is a short line from the ankle toward the toe, drawn with the bone stroke so
 * it reads as the leg bending at the ankle; the toe points away from the body (the right leg to its own side, the left leg to
 * the other) and turns with the shin.
 */
object LimbEnds {
    const val NONE = 0
    const val HAND = 1
    const val FOOT = 2

    /** Which end a bone carries: [HAND] for the two lower arms, [FOOT] for the two lower legs, otherwise [NONE]. */
    fun kindOf(boneId: String): Int = when (boneId) {
        "lower_arm_r", "lower_arm_l" -> HAND
        "lower_leg_r", "lower_leg_l" -> FOOT
        else -> NONE
    }

    /** +1 for a bone of the right side (id ends with `_r`), -1 for the left side. */
    fun sideOf(boneId: String): Int = if (boneId.endsWith("_l")) -1 else 1

    /** Radius of a hand in pixels. */
    fun handRadius(handRadiusNormalized: Float, figureScaleDim: Float): Float = handRadiusNormalized * figureScaleDim

    /** The toe end of a foot as x then y, for an ankle at ([ankleX], [ankleY]) reached from ([kneeX], [kneeY]). */
    fun toe(kneeX: Float, kneeY: Float, ankleX: Float, ankleY: Float, side: Int, lengthPx: Float): FloatArray {
        var dx = ankleX - kneeX
        var dy = ankleY - kneeY
        val len = sqrt(dx * dx + dy * dy)
        if (len < 1e-6f) { dx = 0f; dy = 1f } else { dx /= len; dy /= len }
        // a quarter turn of the shin direction, chosen so a hanging shin gives a toe on the leg's own side
        val px = if (side >= 0) dy else -dy
        val py = if (side >= 0) -dx else dx
        return floatArrayOf(ankleX + px * lengthPx, ankleY + py * lengthPx)
    }
}
