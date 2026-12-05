package dev.ytlisten.ui.dither

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ytlisten.ui.theme.LocalDither
import dev.ytlisten.ui.theme.LocalReduceMotion
import dev.ytlisten.ui.theme.Slate
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

enum class Illustration { Disc, Search, Wave, Signal, Stack, Download }

private const val GRID = 72

/**
 * Procedural 1-bit style artwork: each shape is a brightness field in -1..1 space that is
 * thresholded against the Bayer matrix into two slate tones.
 */
@Composable
fun DitherIllustration(kind: Illustration, modifier: Modifier = Modifier, size: Dp = 132.dp) {
    val colors = Slate.colors
    val intensity = LocalDither.current
    val density = LocalDensity.current
    val cell = with(density) { (size.toPx() / GRID).roundToInt().coerceAtLeast(1) }
    val dim = colors.hairlineStrong.toArgb()
    val bright = colors.textSecondary.toArgb()
    val accent = colors.accent.toArgb()
    val image = remember(kind, cell, dim, bright, accent, intensity > 0f) {
        val side = GRID * cell
        val pixels = IntArray(side * side)
        for (cy in 0 until GRID) for (cx in 0 until GRID) {
            val x = (cx + 0.5f) / GRID * 2f - 1f
            val y = (cy + 0.5f) / GRID * 2f - 1f
            val v = field(kind, x, y)
            if (v <= 0f) continue
            val tinted = kind == Illustration.Disc && hypot(x, y) < 0.33f
            val color = if (intensity > 0f) {
                when ((v * 2f + Bayer.threshold(cx, cy)).toInt()) {
                    0 -> continue
                    1 -> dim
                    else -> if (tinted) accent else bright
                }
            } else {
                // Dithering off: flat tones of the same shape.
                if (v < 0.2f) continue else if (v < 0.6f) dim else if (tinted) accent else bright
            }
            for (py in 0 until cell) {
                val row = (cy * cell + py) * side + cx * cell
                pixels.fill(color, row, row + cell)
            }
        }
        Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888).asImageBitmap()
    }

    val still = LocalReduceMotion.current || LocalInspectionMode.current
    val develop = remember(kind) { Animatable(if (still) 1f else 0f) }
    LaunchedEffect(kind) { develop.animateTo(1f, tween(900, easing = LinearEasing)) }

    Canvas(
        modifier
            .size(with(density) { (GRID * cell).toDp() })
            .ditherReveal { develop.value },
    ) {
        drawImage(image)
    }
}

private fun field(kind: Illustration, x: Float, y: Float): Float = when (kind) {
    Illustration.Disc -> disc(x, y)
    Illustration.Search -> lens(x, y)
    Illustration.Wave -> wave(x, y)
    Illustration.Signal -> signal(x, y)
    Illustration.Stack -> stack(x, y)
    Illustration.Download -> download(x, y)
}

private fun disc(x: Float, y: Float): Float {
    val r = hypot(x, y)
    if (r > 0.97f || r < 0.055f) return 0f
    val angle = atan2(y, x)
    if (r < 0.31f) return 0.92f - 0.3f * ((x + y + 0.62f) / 1.24f)
    if (r < 0.35f) return 0.04f
    if (r > 0.94f) return 0.62f
    val sheen = cos(angle + 0.85f).let { abs(it).pow(9) }
    val groove = 0.5f + 0.5f * sin(r * 74f)
    return 0.14f + 0.07f * groove + 0.62f * sheen * (0.75f + 0.25f * groove)
}

private fun lens(x: Float, y: Float): Float {
    val cx = x + 0.17f
    val cy = y + 0.17f
    val r = hypot(cx, cy)
    if (r in 0.5f..0.63f) return 0.55f + 0.45f * ((-cx - cy) / 0.9f + 0.5f).coerceIn(0f, 1f)
    if (r < 0.5f) return (0.04f + 0.42f * ((cx + cy + 0.7f) / 1.4f)).coerceAtLeast(0.02f)
    val d = segment(x, y, 0.29f, 0.29f, 0.76f, 0.76f)
    if (d < 0.1f) return 0.85f - d * 3.5f
    return 0f
}

private val waveHeights = floatArrayOf(0.12f, 0.2f, 0.36f, 0.28f, 0.55f, 0.82f, 0.62f, 0.4f, 0.7f, 0.5f, 0.3f, 0.44f, 0.22f, 0.12f)

private fun wave(x: Float, y: Float): Float {
    val t = (x + 0.95f) / 1.9f * waveHeights.size
    if (t < 0f || t >= waveHeights.size) return 0f
    val i = t.toInt()
    if (t - i > 0.62f) return 0f
    val h = waveHeights[i] * 0.85f
    if (abs(y) > h) return 0f
    return 0.95f - 0.75f * (abs(y) / h)
}

private fun signal(x: Float, y: Float): Float {
    val ox = x
    val oy = y - 0.55f
    val r = hypot(ox, oy)
    // A slash cuts the signal.
    val slash = segment(x, y, -0.7f, -0.62f, 0.7f, 0.74f)
    if (slash < 0.05f) return 0.95f
    if (slash < 0.13f) return 0f
    if (r < 0.13f) return 0.9f
    val angle = atan2(oy, ox)
    if (angle > -PI * 0.2f || angle < -PI * 0.8f) return 0f
    return when {
        r in 0.31f..0.45f -> 0.72f
        r in 0.62f..0.76f -> 0.46f
        r in 0.93f..1.07f -> 0.24f
        else -> 0f
    }
}

private fun stack(x: Float, y: Float): Float {
    fun box(cx: Float, cy: Float, half: Float): Float {
        val qx = abs(x - cx) - half + 0.1f
        val qy = abs(y - cy) - half + 0.1f
        return hypot(max(qx, 0f), max(qy, 0f)) + minOf(max(qx, qy), 0f) - 0.1f
    }
    val front = box(-0.18f, 0.18f, 0.55f)
    if (front < 0f) return if (front > -0.05f) 0.9f else 0.28f + 0.5f * ((x - y + 1.1f) / 2f).coerceIn(0f, 1f)
    if (front < 0.07f) return 0f
    val middle = box(0.03f, -0.03f, 0.55f)
    if (middle < 0f) return if (middle > -0.05f) 0.6f else 0.24f
    if (middle < 0.07f) return 0f
    val back = box(0.24f, -0.24f, 0.55f)
    if (back < 0f) return if (back > -0.05f) 0.36f else 0.1f
    return 0f
}

private fun download(x: Float, y: Float): Float {
    val shaft = abs(x) < 0.14f && y > -0.85f && y < 0.12f
    val head = y in 0.0f..0.46f && abs(x) < (0.46f - y)
    if (shaft || head) return 0.25f + 0.7f * ((y + 0.85f) / 1.31f)
    val tray = (y in 0.64f..0.78f && abs(x) < 0.72f) ||
        (y in 0.36f..0.78f && abs(x) in 0.58f..0.72f)
    return if (tray) 0.55f else 0f
}

private fun segment(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
    val dx = bx - ax
    val dy = by - ay
    val t = (((px - ax) * dx + (py - ay) * dy) / (dx * dx + dy * dy)).coerceIn(0f, 1f)
    return hypot(px - ax - t * dx, py - ay - t * dy)
}
