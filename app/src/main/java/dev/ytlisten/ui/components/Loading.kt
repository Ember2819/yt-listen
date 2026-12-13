package dev.ytlisten.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import dev.ytlisten.ui.shapes.Shapes
import dev.ytlisten.ui.shapes.morphPath
import dev.ytlisten.ui.shapes.polygonPath
import dev.ytlisten.ui.theme.LocalReduceMotion
import dev.ytlisten.ui.theme.Slate
import kotlin.math.floor

private val loadingMorphs: List<Morph> by lazy {
    Shapes.Loading.indices.map { Morph(Shapes.Loading[it], Shapes.Loading[(it + 1) % Shapes.Loading.size]) }
}

/** Ease that holds at both ends, so every shape is seen whole before it turns into the next. */
private fun hold(t: Float): Float {
    val x = ((t - 0.18f) / 0.64f).coerceIn(0f, 1f)
    return x * x * x * (x * (x * 6f - 15f) + 10f)
}

/**
 * The loading indicator: a shape that turns as it morphs through the expressive set. With
 * [contained] it sits on a tonal disc. Reduced motion holds a single still shape.
 */
@Composable
fun LoadingIndicator(
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    color: Color = Slate.colors.accent,
    contained: Boolean = false,
    containerColor: Color = Slate.colors.accentWash,
    description: String? = "Loading",
) {
    val still = LocalReduceMotion.current
    val clock = if (still) null else rememberInfiniteTransition(label = "loading").animateFloat(
        0f,
        Shapes.Loading.size.toFloat(),
        infiniteRepeatable(tween(Shapes.Loading.size * 650, easing = LinearEasing), RepeatMode.Restart),
        label = "loadingClock",
    )
    val path = remember { Path() }
    Canvas(modifier.size(size).then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)) {
        val t = clock?.value ?: 0f
        val index = floor(t).toInt() % Shapes.Loading.size
        val local = hold(t - floor(t))
        // A steady turn, plus a quarter turn more during each morph.
        val degrees = t * 140f + local * 90f
        if (contained) drawCircle(containerColor)
        val inner = if (contained) this.size.minDimension * 0.62f else this.size.minDimension
        val offset = (this.size.minDimension - inner) / 2f
        translate(offset, offset) {
            morphPath(loadingMorphs[index], local, Size(inner, inner), degrees, path)
            drawPath(path, color)
        }
    }
}

/** Fills or strokes [polygon] across this draw scope, turned [degrees]. Reuses [path]. */
fun DrawScope.drawPolygon(
    polygon: RoundedPolygon,
    color: Color,
    path: Path,
    degrees: Float = 0f,
    stroke: Stroke? = null,
    alpha: Float = 1f,
) {
    val inset = (stroke?.width ?: 0f) / 2f
    val side = Size(size.width - inset * 2, size.height - inset * 2)
    translate(inset, inset) {
        polygonPath(polygon, side, degrees, path)
        if (stroke != null) drawPath(path, color, alpha, stroke) else drawPath(path, color, alpha)
    }
}

/** A slowly turning outlined shape, for decoration behind illustrations and empty states. */
@Composable
fun SpinningOutline(
    polygon: RoundedPolygon,
    modifier: Modifier = Modifier,
    color: Color = Slate.colors.hairlineStrong,
    strokeWidth: Dp = 1.5.dp,
    periodMs: Int = 24_000,
    reverse: Boolean = false,
) {
    val still = LocalReduceMotion.current
    val turn = if (still) null else rememberInfiniteTransition(label = "outline").animateFloat(
        0f,
        if (reverse) -360f else 360f,
        infiniteRepeatable(tween(periodMs, easing = LinearEasing), RepeatMode.Restart),
        label = "outlineTurn",
    )
    val path = remember { Path() }
    Canvas(modifier) {
        drawPolygon(polygon, color, path, turn?.value ?: 0f, Stroke(strokeWidth.toPx()))
    }
}

/** Degrees turned at [degreesPerSecond] while [running]; holds its angle when stopped. */
@Composable
fun rememberSpin(running: Boolean, degreesPerSecond: Float = 24f): androidx.compose.runtime.FloatState {
    val angle = remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    val still = LocalReduceMotion.current
    androidx.compose.runtime.LaunchedEffect(running && !still, degreesPerSecond) {
        if (!running || still) return@LaunchedEffect
        var last = androidx.compose.runtime.withFrameNanos { it }
        while (true) {
            val now = androidx.compose.runtime.withFrameNanos { it }
            angle.floatValue = (angle.floatValue + (now - last) / 1e9f * degreesPerSecond) % 360f
            last = now
        }
    }
    return angle
}
