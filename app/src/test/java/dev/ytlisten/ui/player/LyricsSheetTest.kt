package dev.ytlisten.ui.player

import androidx.compose.ui.graphics.luminance
import dev.ytlisten.core.ColorPalette
import dev.ytlisten.core.ThemeMode
import dev.ytlisten.ui.theme.slateColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsSheetTest {
    @Test
    fun timedLyricColorsKeepTheirHierarchyAndContrast() {
        for (palette in ColorPalette.entries) {
            for (mode in listOf(ThemeMode.LIGHT, ThemeMode.DARK, ThemeMode.BLACK)) {
                val colors = slateColors(palette, mode, systemDark = false)
                val active = 1..2
                val past = colors.timedLyricColor(index = 0, active = active)
                val current = colors.timedLyricColor(index = 1, active = active)
                val upcoming = colors.timedLyricColor(index = 3, active = active)
                assertEquals(colors.textTertiary, past)
                assertEquals(colors.accent, current)
                assertEquals(current, colors.timedLyricColor(index = 2, active = active))
                assertEquals(colors.textSecondary, upcoming)
                assertEquals(upcoming, colors.timedLyricColor(index = 0, active = IntRange.EMPTY))

                val background = colors.surface.luminance()
                for (tint in listOf(past, current, upcoming)) {
                    assertEquals(1f, tint.alpha, 0f)
                    val foreground = tint.luminance()
                    val contrast = (maxOf(foreground, background) + 0.05f) / (minOf(foreground, background) + 0.05f)
                    assertTrue("$palette $mode lyric contrast is $contrast for $tint", contrast >= 4.5f)
                }
            }
        }
    }
}
