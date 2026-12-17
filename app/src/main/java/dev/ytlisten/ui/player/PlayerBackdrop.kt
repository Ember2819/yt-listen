package dev.ytlisten.ui.player

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.ytlisten.ui.dither.ArtSample
import dev.ytlisten.ui.dither.DitherTiles
import dev.ytlisten.ui.dither.VisualizerLevels
import dev.ytlisten.ui.dither.fineCellPx
import dev.ytlisten.ui.dither.tileBrush
import dev.ytlisten.ui.theme.LocalDitherAccents
import dev.ytlisten.ui.theme.LocalWallpaper
import dev.ytlisten.ui.theme.Slate
import dev.ytlisten.ui.theme.WallpaperBackground
import kotlin.math.roundToInt

/** A static, pre-blurred base and a separate spectrum layer. Neither needs a platform shader. */
@Composable
internal fun PlayerBackdrop(
    sample: ArtSample?,
    levels: VisualizerLevels,
    slot: Rect,
    modifier: Modifier = Modifier,
) {
    val colors = Slate.colors
    val wallpaper = LocalWallpaper.current
    val tint = remember(sample, colors) { sample?.tone(colors) ?: colors.accent }
    Box(modifier.fillMaxSize().background(colors.bg)) {
        if (wallpaper != null) {
            WallpaperBackground(wallpaper)
        } else {
            Crossfade(sample, animationSpec = tween(380), label = "albumColour") { art ->
                if (art != null) {
                    Image(
                        remember(art) { art.bitmap.asImageBitmap() }, null, Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop, alpha = if (colors.isDark) 0.58f else 0.36f,
                    )
                }
            }
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
            0f to colors.bg.copy(alpha = 0.46f),
            0.35f to Color.Transparent,
            0.70f to colors.bg.copy(alpha = 0.78f),
            1f to colors.bg.copy(alpha = 0.96f),
        )))
        Spectrum(levels, slot, tint, sample)
    }
}

@Composable
private fun Spectrum(levels: VisualizerLevels, slot: Rect, tint: Color, sample: ArtSample?) {
    val colors = Slate.colors
    val dither = LocalDitherAccents.current
    val density = LocalDensity.current
    val cell = with(density) { 2.dp.roundToPx().coerceAtLeast(1) }
    val halo = if (dither > 0f && sample != null) {
        val cover = (slot.width / cell).roundToInt().coerceAtLeast(1)
        val reach = minOf(cover / 2, with(density) { (96.dp.toPx() / cell).roundToInt() }).coerceAtLeast(1)
        rememberDitherHalo(sample, cover, reach)
    } else null
    Box(Modifier.fillMaxSize().drawWithCache {
        val landscape = size.width > size.height
        val width = if (landscape) size.width * 0.5f else size.width
        val radius = width * 0.78f
        val light = Brush.radialGradient(listOf(tint, tint.copy(alpha = 0f)), Offset.Zero, radius)
        val accent = Brush.radialGradient(listOf(colors.accent, colors.accent.copy(alpha = 0f)), Offset.Zero, radius)
        val trace = Brush.horizontalGradient(listOf(tint, lerp(tint, colors.accent, 0.5f), colors.accent), endX = width)
        val ink = lerp(tint, colors.accent, 0.35f)
        val haloTint = halo?.let { ColorFilter.tint(ink) }
        val stipple = if (dither > 0f) tileBrush(DitherTiles.density(ink.toArgb(), fineCellPx(), 0.25f)) else null
        val path = Path()
        val front = Stroke(1.45.dp.toPx())
        val trailing = Stroke(0.85.dp.toPx())
        // Reserve the full range of the spectrum below the artwork, including the tails.
        val room = spectrumSpace(landscape, size.height < 670.dp.toPx()).toPx()
        val base = slot.bottom + room * 0.68f
        val amplitude = room * 0.61f
        val gap = room * 0.032f
        onDrawBehind {
            levels.frame // Invalidate only the drawing, never the player layout.
            val bands = levels.traces.first()
            val low = bands.mean(0, 5)
            val mid = bands.mean(5, 11)
            val high = bands.mean(11, bands.size)
            // Independent washes behind the left, top and right edges of the sleeve.
            fun glow(brush: Brush, x: Float, y: Float, strength: Float) {
                if (strength < 0.005f) return
                translate(x, y) {
                    scale(0.65f + strength * 0.55f, Offset.Zero) {
                        drawCircle(brush, radius, Offset.Zero, alpha = strength * 0.52f)
                    }
                }
            }
            glow(light, 0f, slot.center.y, low)
            glow(accent, slot.center.x, slot.top + slot.height * 0.16f, mid)
            glow(light, width, slot.center.y, high)
            if (halo != null) {
                // Keep the grid fixed to device pixels. Only its brightness follows the bass.
                val side = halo.width * cell
                drawImage(
                    halo,
                    dstOffset = IntOffset((slot.center.x - side / 2f).roundToInt(), (slot.center.y - side / 2f).roundToInt()),
                    dstSize = IntSize(side, side),
                    colorFilter = haloTint,
                    alpha = dither * (0.32f + 0.24f * low),
                    filterQuality = FilterQuality.None,
                )
            }
            for (line in levels.traces.indices.reversed()) {
                val values = levels.traces[line]
                val presence = (values.max() * 4f).coerceAtMost(1f)
                if (presence <= 0.005f) continue
                val floor = base + line * gap
                val gain = amplitude * (1f - line * 0.07f)
                val dx = width / (values.size - 1)
                // Smooth the measured band heights with quadratic splines, preserving the
                // frequency axis across the screen. Trailing lines are delayed measurements.
                path.rewind()
                var y = floor - values[0] * gain
                path.moveTo(0f, y)
                for (i in 1 until values.size) {
                    val next = floor - values[i] * gain
                    path.quadraticTo((i - 1) * dx, y, (i - 0.5f) * dx, (y + next) * 0.5f)
                    y = next
                }
                path.lineTo(width, y)
                drawPath(path, trace, alpha = presence * (if (line == 0) 0.82f else 0.44f - line * 0.057f),
                    style = if (line == 0) front else trailing)
                if (line == 0 && stipple != null) {
                    path.lineTo(width, floor)
                    path.lineTo(0f, floor)
                    path.close()
                    drawPath(path, stipple, alpha = 0.32f * presence * dither)
                }
            }
        }
    })
}

private fun FloatArray.mean(start: Int, end: Int): Float {
    var sum = 0f
    for (i in start until end) sum += this[i]
    return sum / (end - start)
}
