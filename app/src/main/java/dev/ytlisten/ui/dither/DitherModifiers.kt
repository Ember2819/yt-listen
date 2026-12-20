package dev.ytlisten.ui.dither

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ytlisten.ui.theme.LocalDither
import dev.ytlisten.ui.theme.LocalDitherAccents
import dev.ytlisten.ui.theme.LocalReduceMotion
import dev.ytlisten.ui.theme.Slate
import kotlin.math.max
import kotlin.math.roundToInt

/** Size in device pixels of one dither cell for fine detail (fades, placeholders, progress). */
fun Density.fineCellPx(): Int = max(1, (1.5.dp.toPx()).roundToInt())

internal fun tileBrush(
    bitmap: android.graphics.Bitmap,
    x: TileMode = TileMode.Repeated,
    y: TileMode = TileMode.Repeated,
) = ShaderBrush(ImageShader(bitmap.asImageBitmap(), x, y))

/**
 * Dissolves the content into [color] along one edge using a Bayer ramp. Replaces the usual
 * gradient fade at scroll edges. [strength] is read in the draw phase.
 */
fun Modifier.ditherEdge(
    edge: DitherEdge,
    color: Color,
    length: Dp,
    intensity: Float,
    strength: () -> Boolean = { true },
): Modifier = if (intensity <= 0f) this else drawWithCache {
    val cell = fineCellPx()
    val cells = max(2, (length.toPx() * (0.5f + 0.5f * intensity) / cell).roundToInt())
    val vertical = edge == DitherEdge.Top || edge == DitherEdge.Bottom
    val brush = tileBrush(
        DitherTiles.ramp(color.toArgb(), cell, cells, edge),
        x = if (vertical) TileMode.Repeated else TileMode.Clamp,
        y = if (vertical) TileMode.Clamp else TileMode.Repeated,
    )
    val px = (cells * cell).toFloat()
    onDrawWithContent {
        drawContent()
        if (!strength()) return@onDrawWithContent
        val band = if (vertical) Size(size.width, px) else Size(px, size.height)
        val left = if (edge == DitherEdge.Right) size.width - px else 0f
        val top = if (edge == DitherEdge.Bottom) size.height - px else 0f
        translate(left, top) { drawRect(brush, size = band, alpha = 0.55f + 0.45f * intensity) }
    }
}

/** Dithered scroll-edge fades that only appear when there is content beyond that edge. */
fun Modifier.ditherScrollEdges(
    state: ScrollableState,
    top: Dp = 36.dp,
    bottom: Dp = 0.dp,
    color: Color = Color.Unspecified,
): Modifier = composed {
    val intensity = LocalDither.current
    val fill = if (color == Color.Unspecified) Slate.colors.bg else color
    var m: Modifier = Modifier
    if (top > 0.dp) m = m.ditherEdge(DitherEdge.Top, fill, top, intensity) { state.canScrollBackward }
    if (bottom > 0.dp) m = m.ditherEdge(DitherEdge.Bottom, fill, bottom, intensity) { state.canScrollForward }
    m
}

/** Horizontal variant for shelves. */
fun Modifier.ditherShelfEdges(state: ScrollableState, width: Dp = 44.dp): Modifier = composed {
    val intensity = LocalDitherAccents.current
    val fill = Slate.colors.bg
    Modifier
        .ditherEdge(DitherEdge.Left, fill, width, intensity) { state.canScrollBackward }
        .ditherEdge(DitherEdge.Right, fill, width, intensity) { state.canScrollForward }
}

/** A free-standing strip that fades from transparent (top) into [color] (bottom). */
@Composable
fun DitherFade(modifier: Modifier = Modifier, color: Color = Slate.colors.bg, height: Dp = 28.dp) {
    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .ditherEdge(DitherEdge.Bottom, color, height, LocalDither.current),
    )
}

/**
 * Fills the node with [color], solid along [edge] and dissolving across the node to nothing at the far side, so it
 * never ends in a line. [alpha] is read in the draw phase.
 */
fun Modifier.ditherRamp(edge: DitherEdge, color: Color, alpha: () -> Float = { 1f }): Modifier = drawWithCache {
    val vertical = edge == DitherEdge.Top || edge == DitherEdge.Bottom
    val length = if (vertical) size.height else size.width
    // Coarser cells on a long ramp: a tile holds at most 256 of them.
    val cell = max(fineCellPx(), kotlin.math.ceil(length / 256f).toInt())
    val cells = max(2, (length / cell).roundToInt())
    val brush = tileBrush(
        DitherTiles.ramp(color.toArgb(), cell, cells, edge),
        x = if (vertical) TileMode.Repeated else TileMode.Clamp,
        y = if (vertical) TileMode.Clamp else TileMode.Repeated,
    )
    // Anchor the ramp at its solid edge.
    val shift = length - cells * cell
    onDrawBehind {
        val a = alpha()
        if (a <= 0f) return@onDrawBehind
        when (edge) {
            DitherEdge.Right -> translate(left = shift) { drawRect(brush, Offset(-shift, 0f), size, alpha = a) }
            DitherEdge.Bottom -> translate(top = shift) { drawRect(brush, Offset(0f, -shift), size, alpha = a) }
            else -> drawRect(brush, alpha = a)
        }
    }
}

/** A flat, static dither texture. */
fun Modifier.ditherTexture(color: Color, density: Float): Modifier = drawWithCache {
    val brush = tileBrush(DitherTiles.density(color.toArgb(), fineCellPx(), density))
    onDrawBehind { drawRect(brush) }
}

/** A finer grid for the two- and four-dp playback tracks. */
@Composable
internal fun rememberProgressDots(color: Color): ShaderBrush {
    val cell = with(LocalDensity.current) { 1.dp.roundToPx().coerceAtLeast(1) }
    return remember(color, cell) { tileBrush(DitherTiles.density(color.toArgb(), cell, 0.5f)) }
}

/** 0..1 phase shared by a group of skeleton blocks. Static when animations are removed. */
@Composable
fun rememberShimmerPhase(): State<Float> {
    if (LocalReduceMotion.current) return remember { mutableFloatStateOf(0.4f) }
    return rememberInfiniteTransition(label = "shimmer").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1500, easing = LinearEasing), RepeatMode.Restart),
        label = "phase",
    )
}

/** Loading placeholder: a dither wave travelling across a flat block. */
fun Modifier.ditherSkeleton(phase: State<Float>): Modifier = composed {
    val base = Slate.colors.surface
    val dot = Slate.colors.hairlineStrong
    val intensity = LocalDither.current
    if (intensity <= 0f) {
        Modifier.drawBehind {
            val pulse = 1f - kotlin.math.abs(phase.value - 0.5f) * 2f
            drawRect(base)
            drawRect(dot, alpha = 0.12f + 0.16f * pulse)
        }
    } else {
        Modifier.drawWithCache {
            val cell = fineCellPx()
            val brush = tileBrush(DitherTiles.shimmer(dot.toArgb(), cell))
            val period = (DitherTiles.SHIMMER_CELLS * cell).toFloat()
            onDrawBehind {
                drawRect(base)
                drawShimmer(brush, (phase.value * period / cell).toInt() * cell.toFloat(), 0.4f + 0.6f * intensity)
            }
        }
    }
}

private fun DrawScope.drawShimmer(brush: ShaderBrush, offset: Float, alpha: Float) {
    clipRect {
        translate(left = offset) {
            drawRect(brush, topLeft = Offset(-offset, 0f), size = size, alpha = alpha)
        }
    }
}

/**
 * Progress drawn as a solid bar whose leading edge breaks up into Bayer cells.
 * [progress] is read in the draw phase.
 */
@Composable
fun DitherProgressBar(
    progress: () -> Float,
    modifier: Modifier = Modifier,
    color: Color = Slate.colors.accent,
    trackColor: Color = Slate.colors.hairline,
    height: Dp = 4.dp,
    indeterminate: Boolean = false,
) {
    val intensity = LocalDither.current
    val phase = if (indeterminate) rememberShimmerPhase() else null
    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .drawWithCache {
                val cell = max(1, (1.dp.toPx()).roundToInt())
                val tailCells = max(2, (22.dp.toPx() / cell).roundToInt())
                val tail = (tailCells * cell).toFloat()
                val ramp = tileBrush(
                    DitherTiles.ramp(color.toArgb(), cell, tailCells, DitherEdge.Left),
                    x = TileMode.Clamp,
                )
                val speckle = tileBrush(DitherTiles.density(trackColor.toArgb(), cell, 0.5f))
                val wave = tileBrush(DitherTiles.shimmer(color.toArgb(), cell))
                val period = (DitherTiles.SHIMMER_CELLS * cell).toFloat()
                onDrawBehind {
                    if (intensity > 0f) drawRect(speckle) else drawRect(trackColor)
                    if (phase != null) {
                        val offset = (phase.value * period / cell).toInt() * cell.toFloat()
                        drawShimmer(wave, offset, 1f)
                        return@onDrawBehind
                    }
                    val p = progress()
                    val end = size.width * p.coerceIn(0f, 1f)
                    if (intensity <= 0f) {
                        drawRect(color, size = Size(end, size.height))
                        return@onDrawBehind
                    }
                    val t = minOf(tail, end)
                    drawRect(color, size = Size(end - t, size.height))
                    if (t > 0f) translate(left = end - t) {
                        clipRect(right = t) { drawRect(ramp, size = Size(tail, size.height)) }
                    }
                }
            },
    )
}

private const val REVEAL_SHADER = """
    uniform shader content;
    uniform float progress;
    uniform float cell;
    ${Bayer.AGSL}
    half4 main(float2 p) {
        if (bayer8(floor(p / cell)) > progress) { return half4(0.0); }
        return content.eval(p);
    }
"""

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private class RevealEffect {
    private val shader = RuntimeShader(REVEAL_SHADER)
    fun at(progress: Float, cell: Float): androidx.compose.ui.graphics.RenderEffect {
        shader.setFloatUniform("progress", progress)
        shader.setFloatUniform("cell", cell)
        return RenderEffect.createRuntimeShaderEffect(shader, "content").asComposeRenderEffect()
    }
}

/**
 * Develops the content in Bayer order (AGSL render effect, API 33+); a plain fade on older
 * devices or when dithering is off. [progress] is read in the layer block.
 */
fun Modifier.ditherReveal(progress: () -> Float): Modifier = composed {
    val dithered = LocalDither.current > 0f && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    val density = LocalDensity.current
    if (dithered && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val effect = remember { RevealEffect() }
        val cell = with(density) { 2.5.dp.toPx() }.roundToInt().coerceAtLeast(2).toFloat()
        Modifier.graphicsLayer {
            val p = progress()
            renderEffect = if (p >= 1f) null else effect.at(p, cell)
        }
    } else {
        Modifier.graphicsLayer { alpha = progress().coerceIn(0f, 1f) }
    }
}
