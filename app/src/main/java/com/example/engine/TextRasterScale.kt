package com.example.engine

import kotlin.math.abs

/**
 * At what scale a GLES text bitmap is rasterized (WP1.4 / R2 and R5, changed by P0.7). Pure: no Android types.
 *
 * The already-wrapped layout is drawn into the bitmap under a canvas scale equal to the on-screen scale (the layer's
 * scale times the camera zoom), so Skia draws the glyphs at the final size, as Canvas does, and an upright quad can be
 * snapped to whole pixels and sampled one texel per pixel. WP1.4 rounded that scale to a quarter octave to keep the
 * number of bitmaps small during a zoom; that left text at rest (scale 1.3 became 1.414) resampled by about 8 percent
 * with bilinear filtering, which the device pass of 11 Dec 2026 measured as a sharpness ratio of 0.51 to 0.62 against
 * Canvas, against 0.99 for captions (always scale 1). Now the scale is exact; the price is one bitmap per distinct scale
 * while a zoom or a scale animation runs, which is the work Canvas does every frame anyway.
 */
object TextRasterScale {

    const val MIN_SCALE = 0.25f
    const val MAX_SCALE = 4f

    /** No bitmap side longer than this: a GL texture can be refused above the device's maximum (often 4096). */
    const val MAX_DIMENSION = 4096

    /** No bitmap with more pixels than this (32 MB as ARGB_8888). */
    const val MAX_PIXELS = 8_388_608L

    /**
     * The scale to rasterize at for text shown at [effectiveScale]: the same number, kept within [[MIN_SCALE],
     * [MAX_SCALE]]; 1 for anything that is not a positive finite number.
     */
    fun rasterScale(effectiveScale: Float): Float {
        if (!effectiveScale.isFinite() || effectiveScale <= 0f) return 1f
        return effectiveScale.coerceIn(MIN_SCALE, MAX_SCALE)
    }

    /** Whether a bitmap of this size may be made at all. */
    fun fits(widthPx: Int, heightPx: Int): Boolean =
        widthPx in 1..MAX_DIMENSION && heightPx in 1..MAX_DIMENSION && widthPx.toLong() * heightPx <= MAX_PIXELS

    /**
     * True when a bitmap rasterized at [rasterScale] lands on the screen pixel for pixel when the text is shown at
     * [effectiveScale] (to within a tenth of a percent), so an upright quad can be snapped to whole pixels and
     * sampled without blur.
     */
    fun isOneToOne(effectiveScale: Float, rasterScale: Float): Boolean =
        rasterScale > 0f && abs(effectiveScale - rasterScale) <= 1e-3f * rasterScale
}
