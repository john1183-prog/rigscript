package com.example.engine

/**
 * WP5.1: the frame shapes an export can have, in one place. [fraction] is width divided by height, the number the acting stage
 * and the figure scale are derived from; 9:16 and 16:9 give exactly the values the exporters used before presets existed
 * (9f / 16f and 16f / 9f), and an unknown label behaves as 9:16, like [com.example.data.ExportSettings.dimensions].
 * The dual export still means 9:16 plus 16:9 only.
 */
object ExportAspect {
    const val PORTRAIT = "9:16"
    const val LANDSCAPE = "16:9"
    const val SQUARE = "1:1"
    const val FEED = "4:5"

    /** The labels the settings panel offers for a single-aspect export, in display order. */
    val CHOICES: List<String> = listOf(PORTRAIT, LANDSCAPE, SQUARE, FEED)

    /** Width divided by height of the frame for [aspect]. */
    fun fraction(aspect: String): Float = when (aspect) {
        LANDSCAPE -> 16f / 9f
        SQUARE -> 1f
        FEED -> 4f / 5f
        else -> 9f / 16f
    }

    /**
     * The aspect handed to the acting stage. In a dual export the stage was always the portrait one (both files share one
     * timeline), which is kept; otherwise it is the chosen frame's [fraction].
     */
    fun stageFraction(dualAspectExport: Boolean, aspect: String): Float =
        if (dualAspectExport) fraction(PORTRAIT) else fraction(aspect)
}
