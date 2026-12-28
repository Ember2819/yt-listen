package dev.ytlisten.ui.player

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.Density
import dev.ytlisten.core.AudioSpectrum
import dev.ytlisten.core.ThemeMode
import dev.ytlisten.ui.dither.VisualizerLevels
import dev.ytlisten.ui.theme.SlateTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerBackdropTest {
    private val width = 360
    private val height = 760
    private val artwork = Rect(24f, 100f, 336f, 412f)

    @After fun stopSimulating() {
        AudioSpectrum.simulated = false
    }

    private fun render(levels: VisualizerLevels, accents: Boolean): IntArray {
        val scene = ImageComposeScene(width, height, Density(1f)) {
            SlateTheme(ThemeMode.DARK, ditherAccents = accents) { PlayerBackdrop(null, levels, artwork) }
        }
        try {
            val image = scene.render().use { it.toComposeImageBitmap() }
            return IntArray(width * height).also { image.readPixels(it) }
        } finally {
            scene.close()
        }
    }

    @Test fun theSpectrumIsDrawnUnderTheArtworkOnly() {
        AudioSpectrum.simulated = true
        val levels = VisualizerLevels()
        for (frame in 1..30) levels.update(frame * 16_000_000L, live = true)
        for (accents in listOf(false, true)) {
            val still = render(VisualizerLevels(), accents)
            val playing = render(levels, accents)
            val changed = still.indices.filter { still[it] != playing[it] }.map { it / width }
            assertTrue("${changed.size} pixels", changed.size > 1_000)
            assertEquals(0, changed.count { it < artwork.bottom || it > artwork.bottom + 72 })
        }
    }
}
