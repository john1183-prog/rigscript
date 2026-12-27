package com.example.engine.doc

import com.example.data.ThemeSettings

/**
 * The app's own colours and spacing from `app.theme` (V3, J3). Pure, so it is tested without a screen: `ui/theme/Theme.kt` only turns
 * a [Palette] into a Material scheme. The defaults are exactly the look the app has always had. An unknown text value reads as the
 * default (I4), and an accent that would not be seen on its background is moved toward white or black until it is.
 */
object ThemeSpec {
    const val DEFAULT_ACCENT = 0xFF4D9FFFL
    private const val WHITE = 0xFFFFFFFFL
    private const val BLACK = 0xFF000000L

    /** Contrast the accent keeps against the surfaces it is drawn on (the usual minimum for controls). */
    const val ACCENT_CONTRAST = 3.0

    data class Palette(
        val dark: Boolean,
        val primary: Long,
        val onPrimary: Long,
        val secondary: Long,
        val background: Long,
        val surface: Long,
        val surfaceVariant: Long,
        val onBackground: Long,
        val onSurface: Long,
        val outline: Long,
        val error: Long,
        /** Fill of chosen chips and the like. Null keeps Material's own, which is today's look with today's accent. */
        val container: Long?,
        /** Multiplies the screen density of the app's own screens. */
        val scale: Float
    )

    fun resolve(t: ThemeSettings): Palette {
        val dark = !t.mode.equals("light", ignoreCase = true)
        val scale = when {
            t.density.equals("compact", ignoreCase = true) -> 0.9f
            t.density.equals("roomy", ignoreCase = true) -> 1.1f
            else -> 1f
        }
        // a colour is opaque on the app's own controls, whatever alpha it was written with
        val accent = (t.accent and 0xFFFFFFL) or BLACK
        val base = if (dark) Palette(
            true, accent, BLACK, 0xFF00E5A0L, 0xFF0D0D1AL, 0xFF1A1A2EL, 0xFF22223AL,
            0xFFE8E8F0L, 0xFFCCCCDDL, 0xFF3A3A5CL, 0xFFFF5252L, null, scale
        ) else Palette(
            false, accent, BLACK, 0xFF00704EL, 0xFFF7F7FCL, 0xFFFFFFFFL, 0xFFE8E8F2L,
            0xFF16162AL, 0xFF2A2A40L, 0xFFB4B4CCL, 0xFFC62828L, null, scale
        )
        val primary = readable(accent, base.surfaceVariant, if (dark) WHITE else BLACK)
        val onPrimary = if (contrast(primary, BLACK) >= contrast(primary, WHITE)) BLACK else WHITE
        val container = if (accent == DEFAULT_ACCENT) null else mix(base.surface, primary, 0.28)
        return base.copy(primary = primary, onPrimary = onPrimary, container = container)
    }

    /** [colour] moved toward [toward] in twentieths until it stands out against [against]. */
    private fun readable(colour: Long, against: Long, toward: Long): Long {
        for (i in 0..20) {
            val c = mix(colour, toward, i / 20.0)
            if (contrast(c, against) >= ACCENT_CONTRAST) return c
        }
        return toward
    }

    fun mix(a: Long, b: Long, share: Double): Long {
        fun channel(shift: Int): Long {
            val x = (a shr shift) and 0xFF
            val y = (b shr shift) and 0xFF
            return Math.round(x + (y - x) * share)
        }
        return BLACK or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    /** The WCAG contrast ratio of two opaque colours, 1 to 21. */
    fun contrast(a: Long, b: Long): Double {
        val x = luminance(a)
        val y = luminance(b)
        return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05)
    }

    private fun luminance(c: Long): Double {
        fun linear(shift: Int): Double {
            val v = ((c shr shift) and 0xFF) / 255.0
            return if (v <= 0.04045) v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * linear(16) + 0.7152 * linear(8) + 0.0722 * linear(0)
    }
}
