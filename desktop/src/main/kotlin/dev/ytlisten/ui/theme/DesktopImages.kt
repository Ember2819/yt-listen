package dev.ytlisten.ui.theme

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.toBitmap
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorInfo
import org.jetbrains.skia.ColorSpace
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect

/** Wraps [pixels], unpremultiplied ARGB, as an image. AndroidImages.kt declares the same names for the phone. */
internal fun imageBitmapOf(pixels: IntArray, width: Int, height: Int): ImageBitmap {
    val bytes = ByteBuffer.allocate(pixels.size * 4).order(ByteOrder.LITTLE_ENDIAN)
    for (color in pixels) bytes.putInt(premultiplied(color))
    val info = ImageInfo(ColorInfo(ColorType.BGRA_8888, ColorAlphaType.PREMUL, ColorSpace.sRGB), width, height)
    val bitmap = Bitmap()
    check(bitmap.installPixels(info, bytes.array(), width * 4)) { "Cannot create a $width x $height image" }
    // Lets shaders share the pixels instead of copying them.
    bitmap.setImmutable()
    return bitmap.asComposeImageBitmap()
}

private fun premultiplied(color: Int): Int {
    val alpha = color ushr 24
    if (alpha == 255) return color
    fun channel(shift: Int) = ((((color ushr shift) and 255) * alpha + 127) / 255) shl shift
    return (alpha shl 24) or channel(16) or channel(8) or channel(0)
}

/** Loads an image, or returns null if it can't be fetched or decoded. Coil needs no data directory here. */
@Suppress("UNUSED_PARAMETER")
internal suspend fun loadImage(context: File, data: Any, configure: ImageRequest.Builder.() -> Unit): ImageBitmap? {
    val coil = coil3.PlatformContext.INSTANCE
    val request = ImageRequest.Builder(coil).data(data).apply(configure).build()
    val result = SingletonImageLoader.get(coil).execute(request) as? SuccessResult ?: return null
    return result.image.toBitmap().asComposeImageBitmap()
}

/** The [area] of the image, bilinearly scaled. [mipmaps] average the pixels a large reduction would skip. */
internal fun Image.scaled(area: Rect, width: Int, height: Int, mipmaps: MipmapMode): Bitmap {
    val image = this
    val bitmap = Bitmap()
    check(bitmap.allocPixels(ImageInfo.makeN32Premul(width, height, ColorSpace.sRGB))) {
        "Cannot create a $width x $height image"
    }
    Canvas(bitmap).use { canvas ->
        val target = Rect.makeWH(width.toFloat(), height.toFloat())
        canvas.drawImageRect(image, area, target, FilterMipmap(FilterMode.LINEAR, mipmaps), null, true)
    }
    bitmap.setImmutable()
    return bitmap
}
