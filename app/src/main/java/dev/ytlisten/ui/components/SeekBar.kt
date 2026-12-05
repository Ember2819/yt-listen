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
import dev.ytlisten.ui.common.rememberHaptics
import dev.ytlisten.ui.dither.DitherTiles
import dev.ytlisten.ui.dither.tileBrush
import dev.ytlisten.ui.theme.LocalDither
import dev.ytlisten.ui.theme.Motion
import dev.ytlisten.ui.theme.Slate
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Seek bar and slider. [fraction] and [buffered] are read while drawing, so playback ticks never
 * recompose. The thumb grows while held.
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
) {
    val colors = Slate.colors
    val haptics = rememberHaptics()
    val dither = LocalDither.current
    var held by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    var scrub by remember { mutableFloatStateOf(0f) }
    var width by remember { mutableFloatStateOf(1f) }
    val grow = animateFloatAsState(if (held || dragging) 1f else 0f, Motion.bouncy(), label = "thumb")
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
            .height(36.dp)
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
                    val top = (size.height - thickness) / 2
                    val radius = CornerRadius(thickness / 2)
                    val value = if (dragging) scrub else current().coerceIn(0f, 1f)
                    drawRoundRect(colors.hairlineStrong, Offset(pad, top), Size(span, thickness), radius)
                    val loaded = buffered().coerceIn(0f, 1f)
                    if (loaded > value) {
                        // Buffered audio reads as a half-tone between played and unplayed.
                        if (dither > 0f) drawRect(speckle, Offset(pad + span * value, top), Size(span * (loaded - value), thickness))
                        else drawRect(colors.textTertiary, Offset(pad + span * value, top), Size(span * (loaded - value), thickness), alpha = 0.5f)
                    }
                    drawRoundRect(if (enabled) accent else colors.textTertiary, Offset(pad, top), Size(span * value, thickness), radius)
                    if (enabled) {
                        val thumb = 5.5.dp.toPx() + 4.dp.toPx() * grow.value
                        val center = Offset(pad + span * value, size.height / 2)
                        drawCircle(colors.bg, thumb + 2.dp.toPx(), center)
                        drawCircle(accent, thumb, center)
                    }
                }
            },
    ) {}
}
