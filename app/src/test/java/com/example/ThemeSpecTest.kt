package com.example

import com.example.data.ThemeSettings
import com.example.engine.doc.ThemeSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** V3 close (O1, J3): every `app.theme` setting changes something the app draws, and the defaults are the look it always had. */
class ThemeSpecTest {
    @Test
    fun theDefaultsAreTodaysLook() {
        val p = ThemeSpec.resolve(ThemeSettings())
        assertEquals(
            ThemeSpec.Palette(
                true, 0xFF4D9FFFL, 0xFF000000L, 0xFF00E5A0L, 0xFF0D0D1AL, 0xFF1A1A2EL, 0xFF22223AL,
                0xFFE8E8F0L, 0xFFCCCCDDL, 0xFF3A3A5CL, 0xFFFF5252L, null, 1f
            ), p
        )
    }

    @Test
    fun unknownWordsReadAsTheDefaults() {
        assertEquals(ThemeSpec.resolve(ThemeSettings()), ThemeSpec.resolve(ThemeSettings(mode = "sepia", density = "tiny")))
    }

    @Test
    fun eachSettingChangesTheLook() {
        val d = ThemeSpec.resolve(ThemeSettings())
        assertTrue(!ThemeSpec.resolve(ThemeSettings(mode = "Light")).dark)
        assertEquals(0.9f, ThemeSpec.resolve(ThemeSettings(density = "compact")).scale)
        assertEquals(1.1f, ThemeSpec.resolve(ThemeSettings(density = "ROOMY")).scale)
        val red = ThemeSpec.resolve(ThemeSettings(accent = 0xFFFF5050L))
        assertEquals(0xFFFF5050L, red.primary)
        assertTrue("chosen chips follow the accent", red.container != null && red.primary != d.primary)
    }

    @Test
    fun anyAccentStaysVisibleInBothModes() {
        val random = java.util.Random(7)
        val accents = listOf(0L, 0xFFFFFFFFL, 0xFF000000L, 0xFF22223AL, 0xFFE8E8F2L, 0x004D9FFFL) +
            List(300) { random.nextInt().toLong() and 0xFFFFFFFFL }
        for (mode in listOf("dark", "light")) for (a in accents) {
            val p = ThemeSpec.resolve(ThemeSettings(accent = a, mode = mode))
            val label = "$mode ${java.lang.Long.toHexString(a)}"
            assertTrue(label, p.primary ushr 24 == 0xFFL)
            assertTrue(label, ThemeSpec.contrast(p.primary, p.surfaceVariant) >= ThemeSpec.ACCENT_CONTRAST)
            assertTrue(label, ThemeSpec.contrast(p.onPrimary, p.primary) >= 4.5)
            assertTrue(label, ThemeSpec.contrast(p.onSurface, p.surface) >= 4.5)
            assertTrue(label, ThemeSpec.contrast(p.secondary, p.surface) >= ThemeSpec.ACCENT_CONTRAST)
            p.container?.let { assertTrue("$label container", ThemeSpec.contrast(p.onBackground, it) >= ThemeSpec.ACCENT_CONTRAST) }
        }
    }
}
