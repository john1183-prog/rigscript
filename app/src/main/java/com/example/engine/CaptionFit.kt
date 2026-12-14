package com.example.engine

/**
 * Caption fitting (WP1.4 / R11), shared by both renderers so Canvas and GLES shrink and truncate a long caption the
 * same way. Before this the loop existed twice (RigRenderer.drawCaption and GlesFrameRenderer.ensureCaptionTexture)
 * and the only height limit was "everything above the bottom margin", so a very long caption could fill most of the
 * screen. The algorithm itself is the old one, unchanged; only the height it is given to fit is new. No Android
 * types: the layout is whatever the caller builds (a `StaticLayout`), reached through three small lambdas.
 */
object CaptionFit {

    /** Default for `AppearanceSettings.captionMaxHeightFraction`: the caption box may use this share of the canvas height. */
    const val DEFAULT_MAX_HEIGHT_FRACTION = 0.5f

    /**
     * The tallest the TEXT of a caption may be, in pixels. Two limits, the smaller wins: the room that was always
     * allowed (everything above the bottom margin, less the padding) and, new in R11, [maxHeightFraction] of the
     * canvas height for the whole box (text plus padding). A fraction that is not a positive number means "no cap"
     * (the old behaviour), so a damaged setting cannot make captions vanish.
     */
    fun maxLayoutHeight(canvasH: Int, boxBottom: Float, padding: Float, maxHeightFraction: Float): Float {
        val room = boxBottom - padding * 2f
        val cap = if (maxHeightFraction.isFinite() && maxHeightFraction > 0f) {
            canvasH * maxHeightFraction.coerceAtMost(1f) - padding * 2f
        } else {
            room
        }
        return minOf(room, cap).coerceAtLeast(0f)
    }

    /** The layout that fits and the text size it was built at. */
    class Fitted<L>(val layout: L, val textSize: Float)

    // ---------------------------------------------------------------------------------- one set of breaks (P0.3)

    /**
     * The height the line breaks are decided at, whatever size is exported. Text widths are not linear in the text size
     * (hinting and rounded advances), so breaking at each export's own size could wrap one caption differently at
     * 1088x1920 and at 720x1280 (device pass of 11 Dec 2026). Breaking once here, and drawing those lines at every size,
     * makes Canvas, GLES, the preview and every export size agree.
     */
    const val REFERENCE_HEIGHT = 1920

    private val STANDARD_ASPECTS = floatArrayOf(9f / 16f, 16f / 9f, 1f, 4f / 5f)

    /**
     * The reference width for a canvas of [w] x [h]: [REFERENCE_HEIGHT] times the canvas aspect, where an aspect within
     * 2 percent of a standard one (9:16, 16:9, 1:1, 4:5) counts as that one, so an encoder-aligned 1088x1920 breaks like
     * 1080x1920 and 720x1280. Anything else keeps its own aspect.
     */
    fun referenceWidth(w: Int, h: Int): Int {
        if (w <= 0 || h <= 0) return REFERENCE_HEIGHT
        val aspect = w.toFloat() / h
        val standard = STANDARD_ASPECTS.firstOrNull { kotlin.math.abs(aspect / it - 1f) <= 0.02f } ?: aspect
        return kotlin.math.round(REFERENCE_HEIGHT * standard).toInt().coerceAtLeast(1)
    }

    /** The caption as it is drawn at every size: the lines and the text size they were fitted at, both at the reference. */
    class Plan(val lines: List<String>, val referenceTextSize: Float, val referenceWidth: Int)

    /** The text size to draw a [Plan] at on a canvas [canvasH] pixels high. Linear in the height, like the fractions. */
    fun textSizeFor(plan: Plan, canvasH: Int): Float = plan.referenceTextSize * canvasH / REFERENCE_HEIGHT

    /**
     * Fits and breaks a caption once, on the reference canvas (the canvas scaled to [REFERENCE_HEIGHT] high, its aspect
     * snapped by [referenceWidth]), with the same [fit] algorithm as before. [build] makes a layout at a text size, a
     * line limit and a width in reference pixels; [lineTexts] reads the lines the layout shows (the last one with its
     * ellipsis when it was cut). The result does not depend on [canvasW] or [canvasH] beyond their aspect.
     */
    inline fun <L> plan(
        canvasW: Int,
        canvasH: Int,
        textSizeFraction: Float,
        maxWidthFraction: Float,
        bottomMarginFraction: Float,
        paddingFraction: Float,
        maxHeightFraction: Float,
        configuredMaxLines: Int,
        build: (size: Float, maxLines: Int, width: Int) -> L,
        heightOf: (L) -> Int,
        linesOf: (L) -> Int,
        lineTexts: (L) -> List<String>
    ): Plan {
        val refH = REFERENCE_HEIGHT
        val refW = referenceWidth(canvasW, canvasH)
        val maxWidth = (refW * maxWidthFraction).toInt().coerceAtLeast(1)
        val padding = refH * paddingFraction
        val boxBottom = refH - refH * bottomMarginFraction
        val fitted = fit(
            initialTextSize = refH * textSizeFraction,
            minTextSize = (refH * 0.01f).coerceAtLeast(1f),
            maxLayoutHeight = maxLayoutHeight(refH, boxBottom, padding, maxHeightFraction),
            configuredMaxLines = configuredMaxLines,
            build = { size, lines -> build(size, lines, maxWidth) },
            heightOf = heightOf,
            linesOf = linesOf
        )
        return Plan(lineTexts(fitted.layout), fitted.textSize, refW)
    }

    /**
     * Builds the caption layout so its height is at most [maxLayoutHeight]: first shrink the text by 10% steps (at
     * most 25 times, never below [minTextSize]), then, if it still does not fit and has several lines, cut the number
     * of lines until it does (the last visible line is ellipsized by the layout). [configuredMaxLines] is the user's
     * own line limit, 0 for none. [build] makes a layout at a text size and a line limit (0 = unlimited), [heightOf]
     * and [linesOf] read it.
     */
    inline fun <L> fit(
        initialTextSize: Float,
        minTextSize: Float,
        maxLayoutHeight: Float,
        configuredMaxLines: Int,
        build: (size: Float, maxLines: Int) -> L,
        heightOf: (L) -> Int,
        linesOf: (L) -> Int
    ): Fitted<L> {
        var textSize = initialTextSize
        var layout = build(textSize, configuredMaxLines)
        var iterations = 0
        while (heightOf(layout) > maxLayoutHeight && textSize > minTextSize && iterations++ < 25) {
            textSize = (textSize * 0.9f).coerceAtLeast(minTextSize)
            layout = build(textSize, configuredMaxLines)
            if (textSize == minTextSize) break
        }

        if (heightOf(layout) > maxLayoutHeight && linesOf(layout) > 1) {
            val avgLineHeight = (heightOf(layout).toFloat() / linesOf(layout)).coerceAtLeast(1f)
            var fittingLines = (maxLayoutHeight / avgLineHeight).toInt().coerceIn(1, linesOf(layout))
            if (configuredMaxLines > 0) {
                fittingLines = minOf(fittingLines, configuredMaxLines)
            }
            layout = build(textSize, fittingLines)
            while (heightOf(layout) > maxLayoutHeight && fittingLines > 1) {
                fittingLines--
                layout = build(textSize, fittingLines)
            }
        }
        return Fitted(layout, textSize)
    }
}
