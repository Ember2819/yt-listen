package dev.ytlisten.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import dev.ytlisten.ui.theme.LocalReduceMotion
import kotlin.math.PI
import kotlin.math.sin
import dev.ytlisten.ui.common.rememberHaptics
import dev.ytlisten.ui.dither.DitherTiles
import dev.ytlisten.ui.dither.tileBrush
import dev.ytlisten.ui.theme.LocalDither
import dev.ytlisten.ui.theme.Motion
import dev.ytlisten.ui.theme.Slate
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Seek bar and slider, expressive style: a tall narrow thumb set in a gap in the track. With
 * [wave] above zero the played part ripples as a travelling wave, flattening out when it drops
 * to zero (pause) or while scrubbing. [fraction], [buffered] and [wave] are read while drawing,
 * so playback ticks never recompose.
 */
@Composable
fun SeekBar(
    fraction: () -> Float,
    onSeek: (Float) -> Unit,
    description: String,
    modifier: Modifier = Modifier,
    buffered: () -> Float = { 0f },
    onScrub: (Float?) -> Unit = {},
    enabled: Boolean = true,
    accent: Color = Slate.colors.accent,
    wave: (() -> Float)? = null,
) {
    val colors = Slate.colors
    val haptics = rememberHaptics()
    val dither = LocalDither.current
    var held by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    var scrub by remember { mutableFloatStateOf(0f) }
    var width by remember { mutableFloatStateOf(1f) }
    val grow = animateFloatAsState(if (held || dragging) 1f else 0f, Motion.springy(), label = "thumb")
    val still = LocalReduceMotion.current
    val phase = if (wave != null && !still) {
        rememberInfiniteTransition(label = "wave").animateFloat(
            0f,
            1f,
            infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Restart),
            label = "wavePhase",
        )
    } else null
    // Scrubbing calms the wave so the position is easy to read.
    val calm = animateFloatAsState(if (dragging) 0f else 1f, Motion.gentle(), label = "calm")
    val wavePath = remember { Path() }
    val seek by rememberUpdatedState(onSeek)
    val scrubbed by rememberUpdatedState(onScrub)
    val current by rememberUpdatedState(fraction)
    val inset = 10.dp

    fun toFraction(x: Float, insetPx: Float) = ((x - insetPx) / max(1f, width - insetPx * 2)).coerceIn(0f, 1f)

    var insetPx by remember { mutableFloatStateOf(0f) }
    val drag = rememberDraggableState { delta ->
        scrub = (scrub + delta / max(1f, width - insetPx * 2)).coerceIn(0f, 1f)
        scrubbed(scrub)
    }

    Canvas(
        modifier
            .fillMaxWidth()
            .height(40.dp)
            .semantics {
                contentDescription = description
                progressBarRangeInfo = ProgressBarRangeInfo(current().coerceIn(0f, 1f), 0f..1f)
                if (enabled) setProgress { seek(it.coerceIn(0f, 1f)); true } else disabled()
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures(
                    onPress = {
                        held = true
                        tryAwaitRelease()
                        held = false
                    },
                    onTap = {
                        haptics.tick()
                        seek(toFraction(it.x, inset.toPx()))
                    },
                )
            }
            .draggable(
                state = drag,
                orientation = Orientation.Horizontal,
                enabled = enabled,
                onDragStarted = { start ->
                    dragging = true
                    scrub = toFraction(start.x, insetPx)
                    scrubbed(scrub)
                    haptics.tick()
                },
                onDragStopped = {
                    seek(scrub)
                    scrubbed(null)
                    dragging = false
                    haptics.tick()
                },
            )
            .drawWithCache {
                width = size.width
                insetPx = inset.toPx()
                val cell = max(1, 1.dp.toPx().roundToInt())
                val speckle = tileBrush(DitherTiles.density(colors.textTertiary.toArgb(), cell, 0.5f))
                onDrawBehind {
                    val pad = inset.toPx()
                    val span = size.width - pad * 2
                    val thickness = 4.dp.toPx()
                    val mid = size.height / 2
                    val value = if (dragging) scrub else current().coerceIn(0f, 1f)
                    val x = pad + span * value
                    val gap = 5.dp.toPx() + 1.dp.toPx() * grow.value
                    val thumbWidth = 4.dp.toPx() + 2.dp.toPx() * grow.value
                    val thumbHeight = 22.dp.toPx() + 6.dp.toPx() * grow.value
                    val played = if (enabled) accent else colors.textTertiary
                    // Unplayed track, from the thumb's gap to the end, with a stop dot at the end.
                    val restStart = (x + thumbWidth / 2 + gap).coerceAtMost(pad + span)
                    if (restStart < pad + span) {
                        drawLine(colors.hairlineStrong, Offset(restStart, mid), Offset(pad + span, mid), thickness, StrokeCap.Round)
                        val loaded = buffered().coerceIn(0f, 1f)
                        val loadedEnd = pad + span * loaded
                        if (loadedEnd > restStart) {
                            // Buffered audio reads as a half-tone between played and unplayed.
                            val top = mid - thickness / 2
                            if (dither > 0f) drawRect(speckle, Offset(restStart, top), Size(loadedEnd - restStart, thickness))
                            else drawRect(colors.textTertiary, Offset(restStart, top), Size(loadedEnd - restStart, thickness), alpha = 0.5f)
                        }
                        drawCircle(played, 2.dp.toPx(), Offset(pad + span - 1.dp.toPx(), mid))
                    }
                    // Played track up to the gap, waving when asked to.
                    val playedEnd = x - thumbWidth / 2 - gap
                    if (playedEnd > pad) {
                        val amplitude = (wave?.invoke() ?: 0f).coerceIn(0f, 1f) * calm.value * 3.dp.toPx()
                        if (amplitude > 0.2f) {
                            val length = 30.dp.toPx()
                            val shift = (phase?.value ?: 0f) * length
                            wavePath.reset()
                            var px = pad
                            wavePath.moveTo(px, mid + amplitude * sin(((px - shift) / length) * 2f * PI.toFloat()))
                            val step = 2.dp.toPx()
                            while (px < playedEnd) {
                                px = (px + step).coerceAtMost(playedEnd)
                                // The wave tapers into the thumb so it meets the gap flat.
                                val taper = ((playedEnd - px) / (length * 0.5f)).coerceIn(0f, 1f)
                                wavePath.lineTo(px, mid + amplitude * taper * sin(((px - shift) / length) * 2f * PI.toFloat()))
                            }
                            drawPath(wavePath, played, style = Stroke(thickness, cap = StrokeCap.Round, join = StrokeJoin.Round))
                        } else {
                            drawLine(played, Offset(pad, mid), Offset(playedEnd, mid), thickness, StrokeCap.Round)
                        }
                    }
                    if (enabled) {
                        drawRoundRect(
                            accent,
                            Offset(x - thumbWidth / 2, mid - thumbHeight / 2),
                            Size(thumbWidth, thumbHeight),
                            CornerRadius(thumbWidth / 2),
                        )
                    }
                }
            },
    ) {}
}
