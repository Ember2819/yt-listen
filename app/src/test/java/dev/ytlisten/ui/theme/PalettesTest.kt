package dev.ytlisten.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import dev.ytlisten.core.ColorPalette
import dev.ytlisten.core.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PalettesTest {
    private fun assertContrast(label: String, foreground: Color, background: Color, minimum: Float = 4.5f) {
        val fg = foreground.luminance()
        val bg = background.luminance()
        val ratio = (maxOf(fg, bg) + 0.05f) / (minOf(fg, bg) + 0.05f)
        assertTrue("$label contrast is $ratio, expected at least $minimum", ratio >= minimum)
    }

    private fun forEachTheme(check: (String, ColorPalette, SlateColors) -> Unit) {
        for (palette in ColorPalette.entries) {
            for (mode in ThemeMode.entries) {
                for (systemDark in listOf(false, true)) {
                    check("$palette $mode systemDark=$systemDark", palette, slateColors(palette, mode, systemDark))
                }
            }
        }
    }

    @Test
    fun everyPaletteResolvesInEveryMode() {
        for (palette in ColorPalette.entries) for (systemDark in listOf(false, true)) {
            val light = palette.variant(dark = false)
            val dark = palette.variant(dark = true)
            assertTrue(!light.isDark)
            assertTrue(dark.isDark)
            assertEquals(light, slateColors(palette, ThemeMode.LIGHT, systemDark))
            assertEquals(dark, slateColors(palette, ThemeMode.DARK, systemDark))
            assertEquals(if (systemDark) dark else light, slateColors(palette, ThemeMode.SYSTEM, systemDark))
            val black = slateColors(palette, ThemeMode.BLACK, systemDark)
            assertTrue(black.isDark)
            assertEquals(Color.Black, black.bg)
            assertEquals(dark.bg, black.surface)
            assertEquals(dark.surface, black.raised)
            assertEquals(dark.raised, black.high)
            assertEquals(dark.accent, black.accent)
        }
    }

    @Test
    fun textAndPlayerControlsAreReadableOnPaletteSurfaces() {
        forEachTheme { label, _, c ->
            val surfaces = listOf(
                "background" to c.bg,
                "surface" to c.surface,
                "raised" to c.raised,
                "high" to c.high,
                "selected" to c.accentWash,
            )
            for ((name, surface) in surfaces) {
                assertContrast("$label text on $name", c.text, surface, minimum = 7f)
                assertContrast("$label secondary text on $name", c.textSecondary, surface)
                assertContrast("$label tertiary text on $name", c.textTertiary, surface)
                assertContrast("$label accent on $name", c.accent, surface)
            }
            assertContrast("$label play button glyph", c.onAccent, c.accent)
            assertContrast("$label played vs unplayed seek track", c.accent, c.hairlineStrong, minimum = 3f)
        }
    }

    @Test
    fun materialForegroundsAreReadableOnTheirSurfaces() {
        forEachTheme { label, palette, c ->
            val scheme = c.toMaterial(palette)
            assertContrast("$label onSurface", scheme.onSurface, scheme.surface)
            assertContrast("$label onSurfaceVariant", scheme.onSurfaceVariant, scheme.surfaceVariant)
            assertContrast("$label onPrimary", scheme.onPrimary, scheme.primary)
            assertContrast("$label inverseOnSurface", scheme.inverseOnSurface, scheme.inverseSurface)
            assertContrast("$label inversePrimary", scheme.inversePrimary, scheme.inverseSurface)
        }
    }
}
