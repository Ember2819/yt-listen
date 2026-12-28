package dev.ytlisten.ui.dither

import android.graphics.Bitmap
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.palette.graphics.Palette

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private class RuntimeReveal : RevealEffect {
    private val shader = RuntimeShader(REVEAL_SHADER)
    override fun at(progress: Float, cell: Float): androidx.compose.ui.graphics.RenderEffect {
        shader.setFloatUniform("progress", progress)
        shader.setFloatUniform("cell", cell)
        return RenderEffect.createRuntimeShaderEffect(shader, "content").asComposeRenderEffect()
    }
}

/** Null below API 33, which has no runtime shaders. */
internal fun revealEffect(): RevealEffect? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) RuntimeReveal() else null

/** The middle of the picture, scaled to a [size] pixel square. */
internal fun squareThumbnail(image: ImageBitmap, size: Int): ImageBitmap {
    val source = image.asAndroidBitmap()
    val side = minOf(source.width, source.height)
    val square = Bitmap.createBitmap(source, (source.width - side) / 2, (source.height - side) / 2, side, side)
    return Bitmap.createScaledBitmap(square, size, size, true).asImageBitmap()
}

/** The artwork's most characteristic colour as ARGB, if it has one. */
internal fun artworkHue(image: ImageBitmap): Int? {
    val palette = Palette.from(image.asAndroidBitmap()).maximumColorCount(16).generate()
    val swatch = palette.vibrantSwatch ?: palette.mutedSwatch
        ?: palette.darkMutedSwatch ?: palette.dominantSwatch
    return swatch?.rgb
}
