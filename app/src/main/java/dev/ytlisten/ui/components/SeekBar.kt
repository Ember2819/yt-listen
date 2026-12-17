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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import dev.ytlisten.ui.common.rememberHaptics
import dev.ytlisten.ui.dither.rememberProgressDots
import dev.ytlisten.ui.theme.Motion
import dev.ytlisten.ui.theme.Slate
import kotlin.math.max

/** Read playback ticks in draw only. The thumb grows under the finger during a scrub. */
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
    dither: Float = 0f,
) {
    val colors = Slate.colors
    val dots = if (dither > 0f) rememberProgressDots(accent) else null
    val haptics = rememberHaptics()
    var held by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    var scrub by remember { mutableFloatStateOf(0f) }
    var width by remember { mutableFloatStateOf(1f) }
    val grow = animateFloatAsState(if (held || dragging) 1f else 0f, Motion.springy(), label = "thumb")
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
                onDrawBehind {
                    val pad = inset.toPx()
                    val span = size.width - pad * 2
                    val thickness = 4.dp.toPx()
                    val mid = size.height / 2
                    val value = if (dragging) scrub else current().coerceIn(0f, 1f)
                    val x = pad + span * value
                    val played = if (enabled) accent else colors.textTertiary
                    val radius = (5.5.dp + 3.dp * grow.value).toPx()
                    drawLine(colors.hairlineStrong, Offset(pad, mid), Offset(pad + span, mid), thickness, StrokeCap.Round)
                    if (dots != null) {
                        drawLine(dots, Offset(pad, mid), Offset(pad + span, mid), thickness, StrokeCap.Round, alpha = 0.22f * dither)
                    }
                    val loaded = buffered().coerceIn(0f, 1f)
                    if (loaded > value) {
                        val end = Offset(pad + loaded * span, mid)
                        drawLine(colors.textTertiary, Offset(x, mid), end, thickness, StrokeCap.Round, alpha = 0.55f * (1f - dither))
                        if (dots != null) {
                            drawLine(dots, Offset(x, mid), end, thickness, StrokeCap.Round, alpha = 0.54f * dither)
                        }
                    }
                    if (value > 0f) drawLine(played, Offset(pad, mid), Offset(x, mid), thickness, StrokeCap.Round)
                    if (enabled) drawCircle(accent, radius, Offset(x, mid))
                }
            },
    ) {}
}
