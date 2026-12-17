package dev.ytlisten.ui.theme

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class WallpaperTest {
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
