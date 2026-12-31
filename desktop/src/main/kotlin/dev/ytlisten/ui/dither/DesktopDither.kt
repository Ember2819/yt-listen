package dev.ytlisten.ui.dither

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.asSkiaBitmap
import dev.ytlisten.ui.theme.scaled
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder

/** AGSL is SkSL with Android's name on it, so the phone's shader runs here unchanged. */
private class RuntimeReveal : RevealEffect {
    private val shader = RuntimeShaderBuilder(RuntimeEffect.makeForShader(REVEAL_SHADER))
    override fun at(progress: Float, cell: Float): RenderEffect {
        shader.uniform("progress", progress)
        shader.uniform("cell", cell)
        return ImageFilter.makeRuntimeShader(shader, "content", null).asComposeRenderEffect()
    }
}

internal fun revealEffect(): RevealEffect? = RuntimeReveal()

/** The middle of the picture, scaled to a [size] pixel square. */
internal fun squareThumbnail(image: ImageBitmap, size: Int): ImageBitmap {
    val side = minOf(image.width, image.height)
    val left = ((image.width - side) / 2).toFloat()
    val top = ((image.height - side) / 2).toFloat()
    val square = Rect.makeXYWH(left, top, side.toFloat(), side.toFloat())
    return Image.makeFromBitmap(image.asSkiaBitmap()).use {
        it.scaled(square, size, size, MipmapMode.NONE).asComposeImageBitmap()
    }
}

/** The artwork's most characteristic colour as ARGB, if it has one. */
internal fun artworkHue(image: ImageBitmap): Int? {
    val pixels = IntArray(image.width * image.height)
    image.readPixels(pixels)
    return ArtworkPalette.hue(pixels, image.width, image.height)
}
