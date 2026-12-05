package dev.ytlisten.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import dev.ytlisten.ui.common.rememberHaptics
import dev.ytlisten.ui.theme.LocalReduceMotion
import dev.ytlisten.ui.theme.Motion
import dev.ytlisten.ui.theme.Slate
import kotlin.math.roundToInt

/** Two quads that are the halves of a triangle when paused and two bars when playing. */
@Composable
fun PlayPauseIcon(playing: Boolean, color: Color, modifier: Modifier = Modifier, size: Dp = 24.dp) {
    val t = animateFloatAsState(if (playing) 1f else 0f, Motion.snappy(), label = "playPause")
    val path = remember { Path() }
    Canvas(modifier.size(size)) {
        val f = t.value
        val w = this.size.width
        val h = this.size.height
        fun mix(a: Float, b: Float) = a + (b - a) * f
        path.reset()
        // Left half.
        path.moveTo(w * mix(0.28f, 0.24f), h * mix(0.17f, 0.18f))
        path.lineTo(w * mix(0.565f, 0.42f), h * mix(0.33f, 0.18f))
        path.lineTo(w * mix(0.565f, 0.42f), h * mix(0.67f, 0.82f))
        path.lineTo(w * mix(0.28f, 0.24f), h * mix(0.83f, 0.82f))
        path.close()
        // Right half.
        path.moveTo(w * mix(0.555f, 0.58f), h * mix(0.325f, 0.18f))
        path.lineTo(w * mix(0.85f, 0.76f), h * mix(0.497f, 0.18f))
        path.lineTo(w * mix(0.85f, 0.76f), h * mix(0.503f, 0.82f))
        path.lineTo(w * mix(0.555f, 0.58f), h * mix(0.675f, 0.82f))
        path.close()
        drawPath(path, color)
    }
}

/** One-tap "add to library": the plus draws itself into a checkmark. */
@Composable
fun AddButton(added: Boolean, onAdd: () -> Unit, modifier: Modifier = Modifier, label: String = "Add to library") {
    val colors = Slate.colors
    val haptics = rememberHaptics()
    val progress = animateFloatAsState(if (added) 1f else 0f, tween(420, easing = FastOutSlowInEasing), label = "added")
    val pop = animateFloatAsState(if (added) 1f else 0f, Motion.bouncy(), label = "pop")
    val path = remember { Path() }
    Box(
        modifier
            .size(44.dp)
            .clip(CircleShape)
            .tappable(
                onClick = {
                    haptics.confirm()
                    onAdd()
                },
                enabled = !added,
                scale = 0.86f,
                role = Role.Button,
            )
            .semantics {
                contentDescription = if (added) "In library" else label
                stateDescription = if (added) "Added" else "Not added"
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(32.dp)) {
            val p = progress.value
            val s = size.width
            // Overshoot of the spring gives the circle a small pop as it fills.
            val grow = 1f + (pop.value - p).coerceIn(-0.12f, 0.16f)
            val radius = s / 2f - 1f
            drawCircle(colors.accentWash, radius * grow, alpha = p)
            drawCircle(colors.accent, radius * grow, style = Stroke(1.dp.toPx()), alpha = p * 0.45f)
            drawCircle(colors.hairlineStrong, radius, style = Stroke(1.dp.toPx()), alpha = 1f - p)
            val stroke = 1.8.dp.toPx()
            val plus = (1f - p * 2f).coerceAtLeast(0f)
            if (plus > 0f) rotate(p * 180f) {
                val arm = s * 0.17f * (0.4f + 0.6f * plus)
                drawLine(colors.text, Offset(s / 2 - arm, s / 2), Offset(s / 2 + arm, s / 2), stroke, StrokeCap.Round, alpha = plus)
                drawLine(colors.text, Offset(s / 2, s / 2 - arm), Offset(s / 2, s / 2 + arm), stroke, StrokeCap.Round, alpha = plus)
            }
            val check = ((p - 0.35f) / 0.65f).coerceIn(0f, 1f)
            if (check > 0f) {
                path.reset()
                path.moveTo(s * 0.31f, s * 0.52f)
                val first = (check / 0.4f).coerceAtMost(1f)
                path.lineTo(s * (0.31f + 0.13f * first), s * (0.52f + 0.13f * first))
                if (check > 0.4f) {
                    val second = (check - 0.4f) / 0.6f
                    path.lineTo(s * (0.44f + 0.26f * second), s * (0.65f - 0.28f * second))
                }
                drawPath(path, lerp(colors.text, colors.accent, p), style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}

/** The now-playing marker: little columns of square cells, in keeping with the dither grid. */
@Composable
fun Equalizer(playing: Boolean, modifier: Modifier = Modifier, color: Color = Slate.colors.accent, size: Dp = 18.dp) {
    val still = LocalReduceMotion.current
    val phase = if (playing && !still) {
        rememberInfiniteTransition(label = "eq").animateFloat(
            0f,
            1f,
            infiniteRepeatable(tween(1100, easing = androidx.compose.animation.core.LinearEasing), RepeatMode.Restart),
            label = "eqPhase",
        )
    } else null
    Canvas(modifier.size(size)) {
        val rows = 5
        val columns = 3
        val cellH = this.size.height / rows
        val cellW = this.size.width / (columns * 2 - 1)
        val p = phase?.value ?: 0.18f
        for (c in 0 until columns) {
            val wave = kotlin.math.sin((p * (c + 1) + c * 0.31f) * 2 * Math.PI).toFloat()
            val level = (1 + (wave + 1f) / 2f * (rows - 1)).roundToInt()
            for (r in 0 until level) {
                drawRect(color, Offset(c * 2 * cellW, this.size.height - (r + 1) * cellH), Size(cellW, cellH - 1f))
            }
        }
    }
}
