package dev.ytlisten.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import dev.ytlisten.core.ColorPalette
import dev.ytlisten.core.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PalettesTest {
    private fun contrast(a: Color, b: Color): Float {
        val (hi, lo) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (hi + 0.05f) / (lo + 0.05f)
    }

    @Test
    fun everyPaletteResolvesInEveryMode() {
        for (palette in ColorPalette.entries) {
            assertTrue(slateColors(palette, ThemeMode.DARK, systemDark = false).isDark)
            assertTrue(!slateColors(palette, ThemeMode.LIGHT, systemDark = true).isDark)
            assertEquals(true, slateColors(palette, ThemeMode.SYSTEM, systemDark = true).isDark)
            val black = slateColors(palette, ThemeMode.BLACK, systemDark = false)
            assertTrue(black.isDark)
            assertEquals(Color.Black, black.bg)
        }
    }

    @Test
    fun textAndAccentAreReadable() {
        for (palette in ColorPalette.entries) for (dark in listOf(true, false)) {
            val c = palette.variant(dark)
            assertTrue("$palette dark=$dark text", contrast(c.text, c.bg) >= 7f)
            assertTrue("$palette dark=$dark secondary", contrast(c.textSecondary, c.surface) >= 4.5f)
            assertTrue("$palette dark=$dark onAccent", contrast(c.onAccent, c.accent) >= 4.5f)
        }
    }
}
