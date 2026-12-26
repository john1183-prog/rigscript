package com.example.engine.media

/**
 * Brightness (-1 to 1, added), contrast (0 to 3, around mid grey) and saturation (0 to 3) of a picture or video (L4.7),
 * as one 3 x 3 matrix and offset so Canvas and GLES do the same arithmetic. Twin: `tools/acting_proto/shape_proto.py`.
 */
data class ColorAdjust(val brightness: Float, val contrast: Float, val saturation: Float) {
    /** Three rows of [r factor, g factor, b factor, offset], colours and offset in 0..1. */
    fun rows(): FloatArray {
        val luma = floatArrayOf(0.2126f, 0.7152f, 0.0722f)
        val offset = 0.5f * (1f - contrast) + brightness
        val out = FloatArray(12)
        for (row in 0..2) {
            for (col in 0..2) out[row * 4 + col] = contrast * (luma[col] * (1f - saturation) + if (row == col) saturation else 0f)
            out[row * 4 + 3] = offset
        }
        return out
    }

    /** The 4 x 5 matrix of Android's ColorMatrix (its offsets are in 0..255). */
    fun canvasMatrix(): FloatArray {
        val r = rows()
        val out = FloatArray(20)
        for (row in 0..2) {
            for (col in 0..2) out[row * 5 + col] = r[row * 4 + col]
            out[row * 5 + 4] = r[row * 4 + 3] * 255f
        }
        out[18] = 1f
        return out
    }

    companion object {
        const val MAX_FACTOR = 3f

        /** Null when nothing changes, so an untouched picture takes the untouched path. */
        fun of(brightness: Float, contrast: Float, saturation: Float): ColorAdjust? {
            val b = if (brightness.isFinite()) brightness.coerceIn(-1f, 1f) else 0f
            val c = if (contrast.isFinite()) contrast.coerceIn(0f, MAX_FACTOR) else 1f
            val s = if (saturation.isFinite()) saturation.coerceIn(0f, MAX_FACTOR) else 1f
            return if (b == 0f && c == 1f && s == 1f) null else ColorAdjust(b, c, s)
        }
    }
}
