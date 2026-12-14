package com.example.engine

import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils

/**
 * Android side of the shared caption breaks (P0.3). [plan] fits and breaks a caption once at the reference size
 * ([CaptionFit.plan]), [layout] draws those lines at the real size with no soft wrapping, so [RigRenderer.drawCaption] and
 * [GlesFrameRenderer] show the same line breaks at every export size. Plans are cached (the same caption is asked for on
 * every frame). NOT DEVICE-TESTED: the pure part is unit-tested, this is the StaticLayout glue.
 */
object CaptionLayouts {

    private const val CACHE_SIZE = 64

    private val cache = object : LinkedHashMap<String, CaptionFit.Plan>(CACHE_SIZE, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CaptionFit.Plan>?): Boolean = size > CACHE_SIZE
    }

    fun plan(
        text: String,
        paint: TextPaint,
        canvasW: Int,
        canvasH: Int,
        textSizeFraction: Float,
        maxWidthFraction: Float,
        bottomMarginFraction: Float,
        paddingFraction: Float,
        maxHeightFraction: Float,
        configuredMaxLines: Int
    ): CaptionFit.Plan {
        val refW = CaptionFit.referenceWidth(canvasW, canvasH)
        val key = "$refW|$text|$textSizeFraction|$maxWidthFraction|$bottomMarginFraction|$paddingFraction|$maxHeightFraction|$configuredMaxLines"
        synchronized(cache) { cache[key]?.let { return it } }
        val made = CaptionFit.plan(
            canvasW, canvasH, textSizeFraction, maxWidthFraction, bottomMarginFraction, paddingFraction, maxHeightFraction,
            configuredMaxLines,
            build = { size, maxLines, width -> breakLayout(text, paint, size, maxLines, width) },
            heightOf = { it.height },
            linesOf = { it.lineCount },
            lineTexts = { visibleLines(it, text) }
        )
        synchronized(cache) { cache[key] = made }
        return made
    }

    private fun breakLayout(text: String, paint: TextPaint, size: Float, maxLines: Int, width: Int): StaticLayout {
        paint.textSize = size
        val builder = StaticLayout.Builder
            .obtain(text, 0, text.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(0f, 1.1f)
        if (maxLines > 0) {
            builder.setMaxLines(maxLines)
            builder.setEllipsize(TextUtils.TruncateAt.END)
            builder.setEllipsizedWidth(width)
        }
        return builder.build()
    }

    private fun visibleLines(layout: StaticLayout, text: String): List<String> = (0 until layout.lineCount).map { i ->
        val start = layout.getLineStart(i)
        val end = layout.getLineEnd(i)
        val shown = if (layout.getEllipsisCount(i) > 0) {
            text.substring(start, start + layout.getEllipsisStart(i)) + "\u2026"
        } else {
            text.substring(start, end)
        }
        shown.trimEnd('\n', '\r', ' ')
    }

    /**
     * The planned lines at this canvas height: the plan's text size scaled by [canvasH], one hard line break between lines,
     * and a width of at least [minWidthPx] and at least the widest line, so nothing wraps a second time at this size.
     */
    fun layout(plan: CaptionFit.Plan, paint: TextPaint, canvasH: Int, minWidthPx: Int): StaticLayout {
        paint.textSize = CaptionFit.textSizeFor(plan, canvasH)
        val joined = plan.lines.joinToString("\n")
        val widest = plan.lines.maxOfOrNull { paint.measureText(it) } ?: 0f
        val width = maxOf(minWidthPx, kotlin.math.ceil(widest.toDouble()).toInt() + 1)
        return StaticLayout.Builder
            .obtain(joined, 0, joined.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(0f, 1.1f)
            .build()
    }
}
