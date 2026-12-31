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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import dev.ytlisten.ui.common.rememberHaptics
import dev.ytlisten.ui.dither.DitherEdge
import dev.ytlisten.ui.dither.DitherTiles
import dev.ytlisten.ui.dither.rememberProgressDots
import dev.ytlisten.ui.dither.tileBrush
import dev.ytlisten.ui.theme.Motion
import dev.ytlisten.ui.theme.Slate
import dev.ytlisten.ui.theme.SlateColors
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/** How far the end of the buffered stretch takes to dissolve into the track. */
private val BUFFER_TAIL = 28.dp

/** How far the end of the played stretch takes to dissolve on its way to the thumb, at full dither. */
private val PLAYED_TAIL = 36.dp

/** The gap that parts two chapters, and the least there has to be between two gaps. */
private val GAP = 2.5.dp
private val MIN_PART = 6.dp

internal fun SlateColors.seekBarTrackColor(): Color =
    if (isDark) hairlineStrong else textTertiary.copy(alpha = 0.82f).compositeOver(surface)

internal fun SemanticsPropertyReceiver.seekBarSemantics(
    description: String,
    fraction: Float,
    enabled: Boolean,
    onSeek: (Float) -> Unit,
) {
    contentDescription = description
    progressBarRangeInfo = ProgressBarRangeInfo(fraction.coerceIn(0f, 1f), 0f..1f)
    if (enabled) {
        setProgress {
            onSeek(it.coerceIn(0f, 1f))
            true
        }
    } else {
        disabled()
    }
}

private fun marksPath(marks: List<Float>, left: Float, span: Float, height: Float, gap: Float, minPart: Float): Path? {
    val path = Path()
    var last = left
    for (mark in marks) {
        val x = left + span * mark
        if (x - last < minPart || left + span - x < minPart) continue
        path.addRect(Rect(x - gap / 2, 0f, x + gap / 2, height))
        last = x
    }
    return path.takeUnless { it.isEmpty }
}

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
    /** Where to part the bar, as fractions of it: the starts of a track's chapters. */
    marks: List<Float> = emptyList(),
) {
    val colors = Slate.colors
    val trackColor = colors.seekBarTrackColor()
    // The thinner light track stays distinct from the accent even when their luminance is close.
    val trackThickness = if (colors.isDark) 4.dp else 2.dp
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
            .sliderKeys(enabled, current, seek)
            .semantics {
                seekBarSemantics(description, current(), enabled) { seek(it) }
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
                // The buffered stretch's end dissolves into the track over a few cells instead of stopping dead.
                // One ramp per pattern phase, so it lines up with the dots wherever the end falls.
                val cell = max(1, 1.dp.roundToPx())
                val tailCells = max(2, (BUFFER_TAIL.toPx() / cell).roundToInt())
                val tails = if (dots != null) {
                    Array(8) { phase ->
                        tileBrush(DitherTiles.ramp(accent.toArgb(), cell, tailCells, DitherEdge.Left, peak = 0.5f, phase = phase), x = TileMode.Clamp)
                    }
                } else null
                // The played stretch breaks up the same way as it reaches the thumb.
                val playedCells = max(2, (PLAYED_TAIL.toPx() * (0.5f + 0.5f * dither) / cell).roundToInt())
                val playedTails = if (dots != null) {
                    Array(8) { phase ->
                        tileBrush(DitherTiles.ramp(accent.toArgb(), cell, playedCells, DitherEdge.Left, phase = phase), x = TileMode.Clamp)
                    }
                } else null
                val cap = 2.dp.toPx()
                val bar = Path().apply {
                    addRoundRect(RoundRect(insetPx - cap, size.height / 2 - cap, size.width - insetPx + cap, size.height / 2 + cap, CornerRadius(cap)))
                }
                val gaps = marksPath(marks, insetPx, size.width - insetPx * 2, size.height, GAP.toPx(), MIN_PART.toPx())
                val trackStroke = trackThickness.toPx()
                onDrawBehind {
                    val pad = inset.toPx()
                    val span = size.width - pad * 2
                    val thickness = 4.dp.toPx()
                    val mid = size.height / 2
                    val value = if (dragging) scrub else current().coerceIn(0f, 1f)
                    val x = pad + span * value
                    val played = if (enabled) accent else colors.textTertiary
                    val radius = (5.5.dp + 3.dp * grow.value).toPx()
                    val line: DrawScope.() -> Unit = {
                        drawLine(trackColor, Offset(pad, mid), Offset(pad + span, mid), trackStroke, StrokeCap.Round)
                        val loaded = buffered().coerceIn(0f, 1f)
                        if (loaded > value) {
                            val end = pad + loaded * span
                            if (dots == null || tails == null) {
                                drawLine(colors.textTertiary, Offset(x, mid), Offset(end, mid), thickness, StrokeCap.Round, alpha = 0.55f)
                            } else {
                                val alpha = 0.54f * (0.5f + 0.5f * dither)
                                val top = mid - thickness / 2
                                // Whole cells from the start of the bar, so the ramp's pattern continues the dots'.
                                val first = ((end - tailCells * cell) / cell).toInt().coerceAtLeast(0)
                                val tailStart = (first * cell).toFloat()
                                if (tailStart > x) drawRect(dots, Offset(x, top), Size(tailStart - x, thickness), alpha = alpha)
                                translate(left = tailStart) {
                                    drawRect(tails[first and 7], Offset(0f, top), Size(end - tailStart, thickness), alpha = alpha)
                                }
                            }
                        }
                        if (value > 0f) {
                            if (playedTails == null || !enabled) {
                                drawLine(played, Offset(pad, mid), Offset(x, mid), thickness, StrokeCap.Round)
                            } else {
                                val top = mid - thickness / 2
                                val left = pad - cap
                                // On the same cell grid as the dots, so the pattern holds still while the end moves over it.
                                val first = floor(x / cell).toInt() - playedCells
                                val tailStart = (first * cell).toFloat()
                                clipPath(bar) {
                                    if (tailStart > left) drawRect(played, Offset(left, top), Size(tailStart - left, thickness))
                                    translate(left = tailStart) {
                                        drawRect(playedTails[first and 7], Offset(0f, top), Size(x - tailStart, thickness))
                                    }
                                }
                            }
                        }
                    }
                    if (gaps == null) line() else clipPath(gaps, ClipOp.Difference) { line() }
                    if (enabled) {
                        val center = Offset(x, mid)
                        if (dots == null) {
                            drawCircle(accent, radius, center)
                        } else {
                            // A slightly smaller solid thumb whose rim breaks up into the same dots as the track.
                            drawCircle(dots, radius + 2.5.dp.toPx(), center, alpha = 0.5f + 0.5f * dither)
                            drawCircle(accent, radius - 1.dp.toPx(), center)
                        }
                    }
                }
            },
    ) {}
}
