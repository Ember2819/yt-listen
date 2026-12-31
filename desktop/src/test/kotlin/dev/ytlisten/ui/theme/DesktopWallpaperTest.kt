package dev.ytlisten.ui.theme

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import dev.ytlisten.core.WallpaperStyle
import java.io.File
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopWallpaperTest {
    @get:Rule val folder = TemporaryFolder()

    private val blue = 0xff2040e0.toInt()

    private fun ImageBitmap.pixels() = IntArray(width * height).also { readPixels(it) }

    private fun picture(width: Int, height: Int, format: EncodedImageFormat = EncodedImageFormat.PNG): ByteArray {
        val image = imageBitmapOf(IntArray(width * height) { blue }, width, height)
        return Image.makeFromBitmap(image.asSkiaBitmap()).encodeToData(format)!!.bytes
    }

    private fun file(name: String, bytes: ByteArray): File = folder.newFile(name).apply { writeBytes(bytes) }

    @Test fun pixelsSurviveTheTripThroughAnImage() {
        val pixels = intArrayOf(blue, 0xffffffff.toInt(), 0, 0x80ff0000.toInt())
        assertArrayEquals(pixels, imageBitmapOf(pixels, 2, 2).pixels())
    }

    @Test fun photosAreBoundedStoredAndRemoved() = runBlocking {
        val data = folder.newFolder("data")
        val wallpaper = Wallpaper()
        wallpaper.load(data)
        assertNull(wallpaper.source)

        wallpaper.replace(data, file("wide.png", picture(960, 480)))
        val stored = wallpaper.source!!
        assertEquals(480 to 240, stored.width to stored.height)
        assertEquals(blue, stored.pixels()[1000])
        assertEquals(listOf("wallpaper.png"), data.list()!!.toList())

        val reopened = Wallpaper()
        reopened.load(data)
        assertArrayEquals(stored.pixels(), reopened.source!!.pixels())

        wallpaper.replace(data, null)
        assertNull(wallpaper.source)
        assertTrue(data.list()!!.isEmpty())
    }

    @Test fun aBadFileKeepsThePreviousPhoto() = runBlocking {
        val data = folder.newFolder("data")
        val wallpaper = Wallpaper()
        wallpaper.replace(data, file("good.png", picture(48, 48)))
        val before = wallpaper.source

        val failure = runCatching { wallpaper.replace(data, file("notes.txt", "not a picture".toByteArray())) }
        assertTrue(failure.isFailure)
        assertFalse(wallpaper.busy)
        assertTrue(before === wallpaper.source)
        assertEquals(480, readWallpaper(data)!!.width)
    }

    @Test fun aDamagedStoredPhotoReadsAsNone() {
        val data = folder.newFolder("data")
        File(data, "wallpaper.png").writeText("damaged")
        assertNull(readWallpaper(data))
    }

    @Test fun cameraOrientationIsApplied() {
        val jpeg = picture(40, 20, EncodedImageFormat.JPEG)
        // An EXIF block whose only entry says "rotate a quarter turn", straight after the JPEG's start marker.
        val exif = intArrayOf(
            0xff, 0xe1, 0x00, 0x22, 'E'.code, 'x'.code, 'i'.code, 'f'.code, 0, 0,
            'I'.code, 'I'.code, 0x2a, 0, 8, 0, 0, 0,
            1, 0, 0x12, 0x01, 3, 0, 1, 0, 0, 0, 6, 0, 0, 0,
            0, 0, 0, 0,
        ).map { it.toByte() }.toByteArray()
        val turned = jpeg.copyOfRange(0, 2) + exif + jpeg.copyOfRange(2, jpeg.size)
        val image = importWallpaper(folder.newFolder("data"), file("turned.jpg", turned))
        assertEquals(240 to 480, image.width to image.height)
    }

    @Test fun presetsFillTheirCanvasAndDiffer() {
        val presets = listOf(WallpaperStyle.ECLIPSE, WallpaperStyle.DUNES, WallpaperStyle.TIDE, WallpaperStyle.PRISM)
            .map { drawPreset(it, 160) }
        for (preset in presets) {
            assertEquals(160 to 280, preset.width to preset.height)
            assertTrue(preset.pixels().all { it ushr 24 == 255 })
            assertTrue(preset.pixels().distinct().size > 100)
        }
        assertEquals(presets.size, presets.map { it.pixels().toList() }.distinct().size)
    }
}
