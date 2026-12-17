package dev.ytlisten.ui.player

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.ytlisten.ui.dither.ArtSample
import dev.ytlisten.ui.dither.Bayer
import kotlin.math.abs
import kotlin.math.hypot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One pixel per dither cell. Only a change of cover or geometry requires a new mask. */
@Composable
internal fun rememberDitherHalo(sample: ArtSample, cover: Int, reach: Int): ImageBitmap? {
    val mask by produceState<ImageBitmap?>(null, sample, cover, reach) {
        value = withContext(Dispatchers.Default) {
            val side = cover + 2 * reach
            val art = Bitmap.createScaledBitmap(sample.bitmap, side, side, true)
            val pixels = IntArray(side * side)
            art.getPixels(pixels, 0, side, 0, 0, side, side)
            ditherHalo(pixels, cover, reach)
            Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888).asImageBitmap()
        }
    }
    return mask
}

/** Follow the rounded sleeve, letting brighter parts of the cover cast a wider spray of dots. */
internal fun ditherHalo(pixels: IntArray, cover: Int, reach: Int) {
    val side = cover + 2 * reach
    val radius = minOf(8f, cover * 0.5f)
    val half = cover * 0.5f
    val center = side * 0.5f
    for (y in 0 until side) {
        val outside = abs(y + 0.5f - center) - half
        val dy = (outside + radius).coerceAtLeast(0f)
        // Leave the header and spectrum clear. A 96 dp halo extends only 16 dp up and 24 dp down.
        val verticalReach = if (y < center) reach / 6f else reach / 4f
        val fade = 1f - (outside / verticalReach).coerceIn(0f, 1f)
        for (x in 0 until side) {
            val i = y * side + x
            val pixel = pixels[i]
            val light = (0.299f * (pixel shr 16 and 255) + 0.587f * (pixel shr 8 and 255) +
                0.114f * (pixel and 255)) / 255f
            val dx = (abs(x + 0.5f - center) - half + radius).coerceAtLeast(0f)
            val distance = (hypot(dx, dy) - radius).coerceAtLeast(0f)
            val falloff = (1f - distance / (reach * (0.56f + 0.44f * light))).coerceAtLeast(0f)
            val density = (0.28f + 0.38f * light) * falloff * falloff * fade
            pixels[i] = if (Bayer.threshold(x, y) < density) (255 * fade).toInt() shl 24 else 0
        }
    }
}
