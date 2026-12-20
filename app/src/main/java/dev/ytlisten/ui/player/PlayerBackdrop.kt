package dev.ytlisten.ui.player

import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import dev.ytlisten.core.AudioSpectrum
import dev.ytlisten.ui.dither.ArtSample
import dev.ytlisten.ui.dither.Bayer
import dev.ytlisten.ui.dither.VisualizerLevels
import dev.ytlisten.ui.theme.LocalDitherAccents
import dev.ytlisten.ui.theme.LocalWallpaper
import dev.ytlisten.ui.theme.Slate
import dev.ytlisten.ui.theme.WallpaperBackground
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A static, pre-blurred base and a separate spectrum layer. Neither needs a platform shader. Over the blurred
 * artwork, a scrim keeps the top bar and the controls legible, and one even wash of the artwork's tone ties the
 * two together, so the controls sit in the same colour as the art rather than on a plain band of background.
 */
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
    val wash by animateColorAsState(tint, tween(380), label = "albumTone")
    Box(modifier.fillMaxSize().background(colors.bg)) {
        if (wallpaper != null) {
            WallpaperBackground(wallpaper)
        } else {
            Crossfade(sample, animationSpec = tween(380), label = "albumColour") { art ->
                if (art != null) {
                    Image(
                        remember(art) { art.bitmap.asImageBitmap() }, null, Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop, alpha = if (colors.isDark) 0.46f else 0.3f,
                    )
                }
            }
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
            0f to colors.bg.copy(alpha = 0.42f),
            0.32f to Color.Transparent,
            0.66f to colors.bg.copy(alpha = 0.6f),
            1f to colors.bg.copy(alpha = 0.84f),
        )))
        if (wallpaper == null) {
            Box(Modifier.fillMaxSize().drawBehind { drawRect(wash, alpha = if (colors.isDark) 0.075f else 0.06f) })
        }
        Spectrum(levels, slot, tint)
    }
}

/**
 * The live spectrum: a grid of pixel cells under the artwork, bass on the left, running the full width of the
 * artwork's side of the screen. Each column is a dim bar under a bright top cell, so the spectrum's outline reads
 * first, and its foot fades into the backdrop. With dither accents on, bar tops dissolve into Bayer-scattered cells.
 * A cap above each bar marks its recent high and drops back under gravity.
 */
@Composable
private fun Spectrum(levels: VisualizerLevels, slot: Rect, tint: Color) {
    val colors = Slate.colors
    val dither = LocalDitherAccents.current
    Box(Modifier.fillMaxSize().drawWithCache {
        val landscape = size.width > size.height
        val room = spectrumSpace(landscape, size.height < 670.dp.toPx()).toPx()
        // Centred on the artwork and out to the screen's edge: the whole width in portrait, the artwork's half in
        // landscape.
        val half = min(slot.center.x, size.width - slot.center.x).coerceAtLeast(slot.width / 2f)
        val left = slot.center.x - half
        val right = slot.center.x + half
        val cell = 3.dp.roundToPx().coerceAtLeast(2)
        val gap = 1.5.dp.roundToPx().coerceAtLeast(1)
        // An end that stops short of the screen's edge (beside the controls, in landscape) tapers off.
        val taper = (SpectrumTaper.toPx() / (cell + gap)).roundToInt()
        val baseline = slot.bottom + room * 0.88f
        val height = room * 0.7f
        val grid = SpectrumGrid(
            left = left,
            width = right - left,
            baseline = baseline,
            height = height,
            cell = cell,
            gap = gap,
            dissolve = if (dither > 0f) 1.5f + 1.5f * dither else 0f,
            taperStart = if (left > cell + gap) taper else 0,
            taperEnd = if (right < size.width - cell - gap) taper else 0,
        )
        // Bars rise out of nothing: each column's foot fades into the backdrop, so the spectrum has no hard floor
        // line above the title.
        val bars = grid.paint(tint).footFade(tint, baseline, height)
        val heads = grid.paint(tint).footFade(tint, baseline, height)
        val caps = grid.paint(colors.text).footFade(colors.text, baseline, height)
        onDrawBehind {
            levels.frame // Invalidate only the drawing, never the player layout.
            val presence = (maxOf(levels.bands.max(), levels.peaks.max()) * 4f).coerceAtMost(1f)
            if (presence <= 0.005f) return@onDrawBehind
            grid.layout(levels)
            bars.alpha = (0.5f * presence * 255).roundToInt()
            heads.alpha = (0.95f * presence * 255).roundToInt()
            caps.alpha = (0.62f * presence * 255).roundToInt()
            drawIntoCanvas { canvas ->
                val native = canvas.nativeCanvas
                native.drawPoints(grid.bars, 0, grid.barCount, bars)
                native.drawPoints(grid.heads, 0, grid.headCount, heads)
                native.drawPoints(grid.caps, 0, grid.capCount, caps)
            }
        }
    })
}

/** Fades a paint out towards [baseline] over the lower part of the spectrum's [height]. */
private fun Paint.footFade(color: Color, baseline: Float, height: Float): Paint = apply {
    val solid = color.copy(alpha = 1f).toArgb()
    val clear = color.copy(alpha = 0f).toArgb()
    val half = color.copy(alpha = 0.3f).toArgb()
    shader = LinearGradient(
        0f, baseline, 0f, baseline - height * 0.66f,
        intArrayOf(clear, half, solid), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
    )
}

/** How far an end of the spectrum that stops short of the screen's edge takes to taper off. */
private val SpectrumTaper = 40.dp

/**
 * Where the spectrum's cells go, worked out afresh each frame into reusable arrays of cell centres, so the whole
 * spectrum is four point draws. Cells are whole device pixels, square, and never anti-aliased.
 */
private class SpectrumGrid(
    left: Float,
    width: Float,
    baseline: Float,
    height: Float,
    private val cell: Int,
    gap: Int,
    /** How many rows a bar's top dissolves over; 0 for solid bars. */
    private val dissolve: Float,
    /** Columns at each end over which bars shrink away to nothing; 0 for an end that runs to the screen's edge. */
    taperStart: Int = 0,
    taperEnd: Int = 0,
) {
    private val pitch = cell + gap
    private val columns = ((width + gap) / pitch).toInt().coerceAtLeast(2)
    private val rows = ((height + gap) / pitch).toInt().coerceAtLeast(3)
    private val x0 = (left + (width - (columns * pitch - gap)) / 2f).roundToInt()
    private val bottom = baseline.roundToInt()

    /** Each column's place on the band axis, low to high. */
    private val along = FloatArray(columns) { it * (AudioSpectrum.BANDS - 1f) / (columns - 1) }

    /** How much of its level each column shows: all of it, except within a taper. */
    private val reach = FloatArray(columns) { c ->
        val fromStart = if (taperStart > 0) (c + 0.5f) / taperStart else 1f
        val fromEnd = if (taperEnd > 0) (columns - c - 0.5f) / taperEnd else 1f
        val t = min(fromStart, fromEnd).coerceIn(0f, 1f)
        t * t * (3f - 2f * t)
    }

    val bars = FloatArray(columns * rows * 2)
    /** Each column's highest lit cell. */
    val heads = FloatArray(columns * 2)
    val caps = FloatArray(columns * 2)
    var barCount = 0
        private set
    var headCount = 0
        private set
    var capCount = 0
        private set

    fun paint(color: Color) = Paint().apply {
        this.color = color.toArgb()
        isAntiAlias = false
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.SQUARE
        strokeWidth = cell.toFloat()
    }

    private fun x(column: Int) = (x0 + column * pitch) + cell / 2f
    private fun y(row: Int) = (bottom - row * pitch - cell) + cell / 2f

    fun layout(levels: VisualizerLevels) {
        barCount = 0
        headCount = 0
        capCount = 0
        for (c in 0 until columns) {
            val height = smooth(levels.bands, along[c]) * rows * reach[c]
            val peak = smooth(levels.peaks, along[c]) * rows * reach[c]
            var top = -1
            for (r in 0 until rows) {
                val lit = if (dissolve > 0f) {
                    // Solid below, then scattered more thinly towards the top of the bar.
                    val cover = ((height - r) / dissolve).coerceIn(0f, 1f)
                    cover >= 1f || (cover > 0f && Bayer.threshold(c, r) < cover)
                } else {
                    height - r >= 0.5f
                }
                if (lit) {
                    bars[barCount++] = x(c)
                    bars[barCount++] = y(r)
                    top = r
                } else if (height - r < 0f) break
            }
            if (top >= 0) {
                // The column's last cell is its top: draw it bright instead.
                barCount -= 2
                heads[headCount++] = bars[barCount]
                heads[headCount++] = bars[barCount + 1]
            }
            // The cap sits just above the bar, once the bar has dropped away from it.
            val capRow = peak.toInt().coerceAtMost(rows - 1)
            if (peak >= 1f && capRow > top) {
                caps[capCount++] = x(c)
                caps[capCount++] = y(capRow)
            }
        }
    }

    /** Catmull-Rom through the band levels, so neighbouring columns follow one smooth curve. */
    private fun smooth(values: FloatArray, at: Float): Float {
        val last = values.size - 1
        val i = at.toInt().coerceIn(0, last - 1)
        val f = at - i
        val p0 = values[max(i - 1, 0)]
        val p1 = values[i]
        val p2 = values[i + 1]
        val p3 = values[min(i + 2, last)]
        val v = 0.5f * (2f * p1 + (p2 - p0) * f + (2f * p0 - 5f * p1 + 4f * p2 - p3) * f * f +
            (3f * p1 - p0 - 3f * p2 + p3) * f * f * f)
        return v.coerceIn(0f, 1f)
    }
}
