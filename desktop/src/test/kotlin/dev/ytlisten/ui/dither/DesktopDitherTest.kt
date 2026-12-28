package dev.ytlisten.ui.dither

import androidx.compose.ui.graphics.asComposeImageBitmap
import dev.ytlisten.ui.theme.imageBitmapOf
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class DesktopDitherTest {
    private val red = 0xffff0000.toInt()

    /** How many of a 64 pixel square's pixels the reveal shows. */
    private fun revealed(progress: Float): Int {
        val bitmap = Bitmap().apply { allocN32Pixels(64, 64) }
        val paint = Paint().apply {
            color = red
            imageFilter = revealEffect()!!.at(progress, 2f).asSkiaImageFilter()
        }
        Canvas(bitmap).drawRect(Rect.makeWH(64f, 64f), paint)
        val pixels = IntArray(64 * 64).also { bitmap.asComposeImageBitmap().readPixels(it) }
        return pixels.count { it == red }
    }

    @Test fun contentDevelopsCellByCell() {
        assertEquals(0, revealed(0f))
        assertEquals(64 * 64 / 2, revealed(0.5f))
        assertEquals(64 * 64, revealed(1f))
    }

    @Test fun tilesFillTheirShareOfCells() {
        val tile = DitherTiles.density(red, 2, 0.25f)
        val pixels = IntArray(tile.width * tile.height).also { tile.readPixels(it) }
        assertEquals(16 to 16, tile.width to tile.height)
        assertEquals(16 * 16 / 4, pixels.count { it == red })
        assertEquals(16 * 16 * 3 / 4, pixels.count { it == 0 })
    }

    @Test fun thumbnailsTakeTheMiddle() {
        val green = 0xff00ff00.toInt()
        val wide = imageBitmapOf(IntArray(90 * 30) { if (it % 90 in 30 until 60) green else red }, 90, 30)
        val thumbnail = squareThumbnail(wide, 10)
        val pixels = IntArray(100).also { thumbnail.readPixels(it) }
        assertArrayEquals(IntArray(100) { green }, pixels)
    }
}
