package dev.ytlisten.ui.dither

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtworkPaletteTest {
    private val blue = 0xff2040e0.toInt()
    private val grey = 0xff808080.toInt()

    private fun hue(width: Int, height: Int, pixel: (Int, Int) -> Int): Int? =
        ArtworkPalette.hue(IntArray(width * height) { pixel(it % width, it / width) }, width, height)

    @Test fun aVividPatchBeatsAGreyMajority() {
        assertEquals(blue, hue(100, 100) { x, _ -> if (x < 10) blue else grey })
        assertEquals(blue, hue(300, 200) { x, _ -> if (x < 30) blue else grey })
    }

    @Test fun blackAndWhiteHaveNoHue() {
        assertNull(hue(40, 40) { x, _ -> if (x < 20) 0xff000000.toInt() else 0xffffffff.toInt() })
    }

    @Test fun manyShadesAreCutDownToOneOfThem() {
        val color = hue(128, 64) { x, y -> (255 shl 24) or (20 shl 16) or ((40 + y) shl 8) or (128 + x) }!!
        val hsl = FloatArray(3).also { colorToHsl(color, it) }
        assertTrue("hue ${hsl[0]}", hsl[0] in 185f..245f)
    }
}
