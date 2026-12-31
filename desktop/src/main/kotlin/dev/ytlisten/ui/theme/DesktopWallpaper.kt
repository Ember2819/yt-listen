package dev.ytlisten.ui.theme

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.roundToInt
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect

/** What the file dialog returns. */
typealias WallpaperFile = File

/** A wallpaper or preset thumbnail. Draw it through [previewBitmap]. */
typealias WallpaperBitmap = ImageBitmap

fun previewBitmap(image: WallpaperBitmap): ImageBitmap = image

internal fun ImageBitmap.asWallpaper(): WallpaperBitmap = this

// A file dialog can return anything. Refuse what would exhaust memory before reading or decoding it.
private const val MAX_BYTES = 128L * 1024 * 1024
private const val MAX_PIXELS = 128_000_000L

private fun file(context: File) = File(context, "wallpaper.png")

internal fun readWallpaper(context: File): WallpaperBitmap? =
    decode(file(context))?.use { it.toComposeImageBitmap() }

internal fun deleteWallpaper(context: File) {
    Files.deleteIfExists(file(context).toPath())
}

internal fun importWallpaper(context: File, source: WallpaperFile): WallpaperBitmap {
    val image = decode(source) ?: error("Cannot decode wallpaper")
    val bitmap = image.use {
        val scale = WALLPAPER_SIZE.toFloat() / maxOf(it.width, it.height)
        it.scaled(
            Rect.makeWH(it.width.toFloat(), it.height.toFloat()),
            (it.width * scale).roundToInt().coerceAtLeast(1),
            (it.height * scale).roundToInt().coerceAtLeast(1),
            MipmapMode.LINEAR,
        )
    }
    val png = Image.makeFromBitmap(bitmap).use { copy ->
        copy.encodeToData(EncodedImageFormat.PNG)?.use { it.bytes }
    } ?: error("Cannot encode wallpaper")
    replaceFile(file(context), png)
    return bitmap.asComposeImageBitmap()
}

/** Null if there is no file, or it isn't a picture we can open. Skia applies the camera's orientation. */
private fun decode(file: File): Image? {
    if (!file.isFile || file.length() > MAX_BYTES) return null
    val image = try {
        Image.makeFromEncoded(file.readBytes())
    } catch (_: IllegalArgumentException) {
        return null
    }
    if (image.width.toLong() * image.height <= MAX_PIXELS) return image
    image.close()
    return null
}

/** Writes a new file beside [file] and swaps it in, so a failure leaves the old one alone. */
private fun replaceFile(file: File, bytes: ByteArray) {
    val next = File(file.path + ".new")
    try {
        FileOutputStream(next).use {
            it.write(bytes)
            it.fd.sync()
        }
        try {
            Files.move(next.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(next.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    } finally {
        next.delete()
    }
}
