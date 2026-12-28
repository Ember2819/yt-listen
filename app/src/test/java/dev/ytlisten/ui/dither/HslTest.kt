package dev.ytlisten.ui.dither

import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HslTest {
    private fun hsl(color: Long) = FloatArray(3).also { colorToHsl(color.toInt(), it) }

    @Test fun convertsKnownColors() {
        assertArrayEquals(floatArrayOf(0f, 1f, 0.5f), hsl(0xffff0000), 0.001f)
        assertArrayEquals(floatArrayOf(210f, 0.5f, 0.4f), hsl(0xff336699), 0.001f)
        assertArrayEquals(floatArrayOf(300f, 1f, 0.5f), hsl(0xffff00ff), 0.001f)
        assertArrayEquals(floatArrayOf(0f, 0f, 1f), hsl(0xffffffff), 0.001f)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f), hsl(0xff000000), 0.001f)
    }

    @Test fun colorsSurviveARoundTrip() {
        for (r in 0..255 step 15) for (g in 0..255 step 15) for (b in 0..255 step 15) {
            val color = (0xff000000 or (r shl 16).toLong() or (g shl 8).toLong() or b.toLong())
            val back = hslToColor(hsl(color))
            for (shift in listOf(24, 16, 8, 0)) {
                val change = abs(((back ushr shift) and 255) - ((color.toInt() ushr shift) and 255))
                assertTrue("${color.toString(16)} became ${back.toUInt().toString(16)}", change <= 1)
            }
        }
    }
}
