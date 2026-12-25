package com.example.engine.media

/**
 * Where a picture lands and which part of it shows (L4.4), shared by the Canvas and GLES renderers. [halfW] and [halfH]
 * are pixels around the layer's anchor; [u0] to [v1] are fractions of the picture.
 */
data class MediaRect(val halfW: Float, val halfH: Float, val u0: Float, val v0: Float, val u1: Float, val v1: Float)

object MediaGeometry {
    const val CONTAIN = "contain"
    const val COVER = "cover"
    const val STRETCH = "stretch"
    val FITS = setOf(CONTAIN, COVER, STRETCH)

    /** With neither side given, a picture is shown whole inside this share of the frame. */
    const val DEFAULT_BOX = 0.8f

    /**
     * [width] and [height] are fractions of the frame, either or both may be null. One side keeps the picture's shape.
     * With both, [fit] says how it fills that box: "contain" (whole picture, default), "cover" (box full, edges cut),
     * "stretch". Null when there is nothing to draw.
     */
    fun place(frameW: Int, frameH: Int, width: Float?, height: Float?, imageW: Int, imageH: Int, fit: String): MediaRect? {
        if (frameW <= 0 || frameH <= 0 || imageW <= 0 || imageH <= 0) return null
        val boxW = width?.let { it * frameW }
        val boxH = height?.let { it * frameH }
        if ((boxW != null && !(boxW > 0f)) || (boxH != null && !(boxH > 0f))) return null
        val iw = imageW.toFloat()
        val ih = imageH.toFloat()
        if (boxW == null && boxH == null) {
            val s = minOf(DEFAULT_BOX * frameW / iw, DEFAULT_BOX * frameH / ih)
            return whole(iw * s, ih * s)
        }
        if (boxH == null) return whole(boxW!!, boxW * ih / iw)
        if (boxW == null) return whole(boxH * iw / ih, boxH)
        return when (fit) {
            STRETCH -> whole(boxW, boxH)
            COVER -> {
                val s = maxOf(boxW / iw, boxH / ih)
                val du = (boxW / (iw * s)).coerceIn(0f, 1f)
                val dv = (boxH / (ih * s)).coerceIn(0f, 1f)
                MediaRect(boxW / 2f, boxH / 2f, (1f - du) / 2f, (1f - dv) / 2f, (1f + du) / 2f, (1f + dv) / 2f)
            }
            else -> {
                val s = minOf(boxW / iw, boxH / ih)
                whole(iw * s, ih * s)
            }
        }
    }

    private fun whole(w: Float, h: Float) = MediaRect(w / 2f, h / 2f, 0f, 0f, 1f, 1f)
}
