package dev.ytlisten.ui.player

import org.junit.Assert.assertTrue
import org.junit.Test

class DitherHaloTest {
    private val cover = 120
    private val reach = 40
    private val side = cover + 2 * reach

    private fun mask(color: Int) = IntArray(side * side) { color }.also { ditherHalo(it, cover, reach) }

    @Test fun evenDarkCoversHaveDotsButBrighterCoversReachFurther() {
        val dark = mask(0xff000000.toInt())
        val bright = mask(0xffffffff.toInt())
        val above = 0 until side * reach
        val darkDots = above.count { dark[it] != 0 }
        assertTrue(darkDots > 0)
        assertTrue(above.count { bright[it] != 0 } > darkDots)
        assertTrue(above.all { dark[it] == 0 || dark[it] == bright[it] })
    }

    @Test fun maskFadesAtTheEdgesAndLeavesSpaceForTheSpectrum() {
        val pixels = mask(0xffffffff.toInt())
        assertTrue(pixels.take(side * reach * 5 / 6).all { it == 0 })
        assertTrue(pixels.takeLast(side * reach * 3 / 4).all { it == 0 })
        assertTrue((0 until side).all { pixels[it * side] == 0 && pixels[(it + 1) * side - 1] == 0 })
    }
}
