package dev.ytlisten.ui.theme

import dev.ytlisten.data.readWallpaperBlur
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class WallpaperTest {
    @Test fun existingPhotosKeepTheirBlurWhenUpdating() {
        assertEquals(0.09f, readWallpaperBlur(null, "SOFT"))
        assertEquals(0.28f, readWallpaperBlur(null, "MEDIUM"))
        assertEquals(0.65f, readWallpaperBlur(null, "STRONG"))
        assertEquals(0.37f, readWallpaperBlur(0.37f, "STRONG"))
        assertEquals(0.28f, readWallpaperBlur(Float.NaN, "future"))
        assertEquals(1f, readWallpaperBlur(7f, null))
    }

    @Test fun sliderAllowsUnblurredImagesAndScalesWithSize() {
        assertEquals(0, blurRadius(480, 0f))
        assertEquals(1, blurRadius(1, 0.01f))
        assertEquals(24, blurRadius(480, 0.50f))
        assertEquals(48, blurRadius(480, 1f))
        assertEquals(16, blurRadius(160, 1f))
    }

    @Test fun blurClampsEdgesAndTransposesWithoutLeakingBetweenRows() {
        val black = 0xff000000.toInt()
        val blue = 0xff0000ff.toInt()
        val red = 0xffff0000.toInt()
        val src = intArrayOf(blue, black, black, red, red, red)
        val dst = IntArray(src.size)
        blurRows(src, dst, width = 3, height = 2, radius = 1)
        assertArrayEquals(intArrayOf(black + 170, red, black + 85, red, black, red), dst)
    }

    @Test fun blurSupportsVeryNarrowImages() {
        val src = intArrayOf(0xff123456.toInt(), 0xfffedcba.toInt())
        val dst = IntArray(src.size)
        blurRows(src, dst, width = 1, height = 2, radius = 24)
        assertArrayEquals(src, dst)
    }
}
