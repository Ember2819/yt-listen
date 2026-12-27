package dev.ytlisten.ui.components

import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsProperties
import dev.ytlisten.core.ColorPalette
import dev.ytlisten.ui.theme.variant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SeekBarTest {
    @Test
    fun unplayedLightTrackIsVisibleInNowPlayingAndOnTheSheet() {
        for (palette in ColorPalette.entries) {
            val colors = palette.variant(dark = false)
            val track = colors.seekBarTrackColor()
            for (background in listOf(colors.bg, colors.surface)) {
                val contrast = (background.luminance() + 0.05f) / (track.luminance() + 0.05f)
                assertTrue("$palette light track contrast is $contrast on $background", contrast >= 3f)
            }
        }
    }

    @Test
    fun enabledTrackExposesItsLabelAndAdjustableRange() {
        val targets = mutableListOf<Float>()
        val semantics = SemanticsConfiguration().apply {
            seekBarSemantics("Playback position", 0.25f, enabled = true) { targets.add(it) }
        }

        assertEquals(listOf("Playback position"), semantics[SemanticsProperties.ContentDescription])
        assertEquals(ProgressBarRangeInfo(0.25f, 0f..1f), semantics[SemanticsProperties.ProgressBarRangeInfo])
        assertFalse(SemanticsProperties.Disabled in semantics)
        val setProgress = checkNotNull(semantics[SemanticsActions.SetProgress].action)
        assertTrue(setProgress(0.5f))
        assertTrue(setProgress(-0.1f))
        assertTrue(setProgress(1.1f))
        assertEquals(listOf(0.5f, 0f, 1f), targets)
    }

    @Test
    fun disabledTrackHasNoSeekAction() {
        val semantics = SemanticsConfiguration().apply {
            seekBarSemantics("Playback position", 0f, enabled = false) { error("Unexpected seek") }
        }

        assertTrue(SemanticsProperties.Disabled in semantics)
        assertFalse(SemanticsActions.SetProgress in semantics)
    }
}
