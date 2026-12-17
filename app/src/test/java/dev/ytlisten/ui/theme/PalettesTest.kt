package dev.ytlisten.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import design.dither.theme.ditherColors
import design.dither.theme.variant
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

    private fun colorsFor(palette: ColorPalette, mode: ThemeMode, systemDark: Boolean) =
        ditherColors(palette.toDither(), mode.toDither(), systemDark)

    @Test
    fun settingsMapToTheSameNamedDitherValues() {
        for (palette in ColorPalette.entries) assertEquals(palette.name, palette.toDither().name)
        for (mode in ThemeMode.entries) assertEquals(mode.name, mode.toDither().name)
    }

    @Test
    fun everyPaletteResolvesInEveryMode() {
        for (palette in ColorPalette.entries) {
            assertTrue(colorsFor(palette, ThemeMode.DARK, systemDark = false).isDark)
            assertTrue(!colorsFor(palette, ThemeMode.LIGHT, systemDark = true).isDark)
            assertEquals(true, colorsFor(palette, ThemeMode.SYSTEM, systemDark = true).isDark)
            val black = colorsFor(palette, ThemeMode.BLACK, systemDark = false)
            assertTrue(black.isDark)
            assertEquals(Color.Black, black.bg)
        }
    }

    @Test
    fun textAndAccentAreReadable() {
        for (palette in ColorPalette.entries) for (dark in listOf(true, false)) {
            val c = palette.toDither().variant(dark)
            assertTrue("$palette dark=$dark text", contrast(c.text, c.bg) >= 7f)
            assertTrue("$palette dark=$dark secondary", contrast(c.textSecondary, c.surface) >= 4.5f)
            assertTrue("$palette dark=$dark onAccent", contrast(c.onAccent, c.accent) >= 4.5f)
        }
    }
}
