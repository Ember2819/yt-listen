package dev.ytlisten.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PaintingStyle
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RadialGradientShader
import androidx.compose.ui.graphics.rotate
import dev.ytlisten.core.WallpaperStyle
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Render small thumbnails independently. Only the active preset needs a full background bitmap. */
@Composable
internal fun rememberPreset(style: WallpaperStyle, width: Int): WallpaperBitmap? {
    val image by produceState<WallpaperBitmap?>(null, style, width) {
        value = withContext(Dispatchers.Default) { drawPreset(style, width).asWallpaper() }
    }
    return image
}

internal fun drawPreset(style: WallpaperStyle, width: Int): ImageBitmap {
    val bitmap = ImageBitmap(width, width * 7 / 4)
    val canvas = Canvas(bitmap)
    canvas.scale(width / 480f, width / 480f)
    val paint = Paint()
    paint.isAntiAlias = true
    paint.asFrameworkPaint().isDither = true
    val random = Random(141)
    fun solid(argb: Long) {
        paint.shader = null
        paint.color = Color(argb)
    }
    fun sky(vararg stops: Long) {
        paint.shader = LinearGradientShader(Offset.Zero, Offset(0f, 840f), stops.map { Color(it) })
        canvas.drawRect(0f, 0f, 480f, 840f, paint)
    }
    fun glow(x: Float, y: Float, radius: Float, color: Long) {
        paint.alpha = 1f
        paint.shader = RadialGradientShader(Offset(x, y), radius, listOf(Color(color), Color(color).copy(alpha = 0f)))
        canvas.drawCircle(Offset(x, y), radius, paint)
    }
    when (style) {
        WallpaperStyle.ECLIPSE -> {
            sky(0xff07051e, 0xff241658, 0xff080b26)
            repeat(310) {
                solid(if (it % 5 == 0) 0xaafffaff else 0x55aebaff)
                canvas.drawCircle(Offset(random.nextFloat() * 480, random.nextFloat() * 840), 0.3f + random.nextFloat(), paint)
            }
            glow(190f, 380f, 316f, 0xff7948ff)
            glow(339f, 432f, 213f, 0xff56dafa)
            solid(0xffd8e2ff)
            canvas.drawCircle(Offset(239f, 391f), 159f, paint)
            paint.shader = LinearGradientShader(Offset(100f, 230f), Offset(340f, 530f), listOf(Color(0xff080622), Color(0xff261459)))
            canvas.drawCircle(Offset(235f, 386f), 158f, paint)
            glow(368f, 485f, 88f, 0xffd1edff)
        }
        WallpaperStyle.DUNES -> {
            sky(0xff35103a, 0xffec4164, 0xffffac68, 0xff632044)
            glow(312f, 350f, 219f, 0xffffbc62)
            solid(0xffffe4a4)
            canvas.drawCircle(Offset(312f, 350f), 89f, paint)
            val ridges = listOf(0xffe56342, 0xffbd3854, 0xff812554, 0xff49173e, 0xff210e2d)
            ridges.forEachIndexed { i, color ->
                val y = 398f + i * 68f
                val slope = if (i % 2 == 0) 92f else -100f
                solid(color)
                val ridge = Path().apply {
                    moveTo(0f, y + slope / 2)
                    cubicTo(185f, y - slope, 305f, y + slope, 480f, y - slope / 2)
                    lineTo(480f, 840f)
                    lineTo(0f, 840f)
                    close()
                }
                canvas.drawPath(ridge, paint)
            }
        }
        WallpaperStyle.TIDE -> {
            sky(0xff061432, 0xff007a84, 0xff052541, 0xff060d29)
            glow(0f, 412f, 333f, 0xff61eabd)
            glow(476f, 313f, 279f, 0xff208ef4)
            paint.style = PaintingStyle.Stroke
            paint.strokeWidth = 1.45f
            repeat(120) { i ->
                val y = 62f + i * 6.2f
                val shift = sin(i * 0.052f) * 155f
                solid(if (i % 7 == 0) 0xa5bcfff2 else 0x50cafffb)
                canvas.drawPath(Path().apply {
                    moveTo(-10f, y + 75f)
                    cubicTo(156f, y - 260f + shift, 320f, y + 250f - shift, 490f, y - 85f)
                }, paint)
            }
        }
        WallpaperStyle.PRISM -> {
            sky(0xff090a0b, 0xff181a22, 0xff08070c)
            canvas.rotate(-32f, 240f, 420f)
            val colors = listOf(0xffbcff35, 0xfff2ffae, 0xff55c9e5, 0xff3e46ff, 0xff9454ff)
            colors.forEachIndexed { i, color ->
                val x = 50f + i * 77f
                val y = 250f + (i % 3) * 118f
                paint.shader = LinearGradientShader(Offset(x, y - 344f), Offset(x, y + 180f),
                    listOf(Color.Transparent, Color(color), Color(0xff090b10)), listOf(0f, 0.65f, 1f))
                canvas.drawRect(x, y - 344f, x + 77f, y + 180f, paint)
            }
        }
        else -> error("Only built-in backgrounds can be rendered")
    }
    return bitmap
}
