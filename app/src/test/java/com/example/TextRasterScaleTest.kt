package com.example

import com.example.engine.TextRasterScale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** WP1.4 / R2 and R5, P0.7: the scale a GLES text bitmap is rasterized at. */
class TextRasterScaleTest {

    @Test
    fun unscaledTextIsRasterizedExactlyAsBefore() {
        assertEquals(1f, TextRasterScale.rasterScale(1f), 0f)
        assertTrue(TextRasterScale.isOneToOne(1f, 1f))
    }

    @Test
    fun theScaleIsTheOnScreenScaleItself() {
        // P0.7: 1.3 used to become 1.414 (a quarter octave), so text at rest was resampled by about 8 percent.
        for (v in listOf(0.5f, 0.7f, 1f, 1.05f, 1.15f, 1.3f, 1.5f, 1.625f, 2f, 3.2f, 4f)) {
            assertEquals("scale $v", v, TextRasterScale.rasterScale(v), 0f)
        }
    }

    @Test
    fun textAtRestIsAlwaysOneToOne() {
        var s = 0.25f
        while (s <= 4f) {
            assertTrue("scale $s", TextRasterScale.isOneToOne(s, TextRasterScale.rasterScale(s)))
            s *= 1.0037f
        }
    }

    @Test
    fun theScaleIsKeptInsideTheSupportedRange() {
        assertEquals(4f, TextRasterScale.rasterScale(10f), 1e-6f)
        assertEquals(4f, TextRasterScale.rasterScale(Float.MAX_VALUE), 1e-6f)
        assertEquals(0.25f, TextRasterScale.rasterScale(0.01f), 1e-6f)
    }

    @Test
    fun brokenInputsFallBackToOne() {
        for (bad in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertEquals("scale $bad", 1f, TextRasterScale.rasterScale(bad), 0f)
        }
    }

    @Test
    fun theScaleNeverGoesBackwardsAsTheTextGrows() {
        var previous = 0f
        var s = 0.2f
        while (s <= 5f) {
            val r = TextRasterScale.rasterScale(s)
            assertTrue("scale $s", r >= previous)
            previous = r
            s += 0.002f
        }
    }

    @Test
    fun oneToOneNeedsTheScreenSizeToMatchTheBitmap() {
        assertTrue(TextRasterScale.isOneToOne(2f, 2f))
        assertTrue(TextRasterScale.isOneToOne(2.001f, 2f))
        assertFalse(TextRasterScale.isOneToOne(2.1f, 2f))
        assertFalse(TextRasterScale.isOneToOne(1f, 1.1892f))
        assertFalse(TextRasterScale.isOneToOne(1f, 0f))
    }

    @Test
    fun aBitmapThatIsTooBigIsRefused() {
        assertTrue(TextRasterScale.fits(1080, 600))
        assertTrue(TextRasterScale.fits(4096, 2048))
        assertFalse(TextRasterScale.fits(4097, 100))
        assertFalse(TextRasterScale.fits(100, 4097))
        assertFalse(TextRasterScale.fits(4096, 4096))        // 16.7 MP
        assertFalse(TextRasterScale.fits(0, 10))
    }
}
