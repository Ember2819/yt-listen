package dev.ytlisten.ui.player

import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import dev.ytlisten.ui.theme.LocalReduceMotion
import dev.ytlisten.core.PlayerState
import dev.ytlisten.core.Track
import dev.ytlisten.ui.common.LocalDeps
import dev.ytlisten.ui.common.rememberHaptics
import dev.ytlisten.ui.components.CircleButtonFrame
import dev.ytlisten.ui.components.CircleIconButton
import dev.ytlisten.ui.components.CircleSize
import dev.ytlisten.ui.components.CircleStyle
import dev.ytlisten.ui.components.PlayPauseIcon
import dev.ytlisten.ui.components.tappable
import dev.ytlisten.ui.theme.Motion
import dev.ytlisten.ui.theme.Slate
import kotlin.math.abs

/**
 * The contents of the floating card. The host draws the card itself and the artwork; this row
 * leaves room for the latter.
 */
@Composable
internal fun MiniPlayer(
    state: PlayerState,
    track: Track,
    clock: PlaybackClock,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val player = LocalDeps.current.player
    val colors = Slate.colors
    val haptics = rememberHaptics()
    var offset by remember { mutableFloatStateOf(0f) }
    var width by remember { mutableFloatStateOf(1f) }
    val latest by rememberUpdatedState(state)
    val drag = rememberDraggableState { offset += it }
    val threshold = with(LocalDensity.current) { 72.dp.toPx() }

    Box(modifier) {
        Row(
            Modifier
                .fillMaxSize()
                .tappable(onExpand, scale = 1f, onClickLabel = "Open player")
                .draggable(
                    drag,
                    Orientation.Horizontal,
                    onDragStopped = { velocity ->
                        val direction = swipeDirection(offset, velocity, threshold, 1400f)
                        if (direction != 0 && latest.canSkip(forward = direction < 0)) {
                            haptics.confirm()
                            player.swipeSkip(forward = direction < 0)
                            offset = -direction * threshold
                        }
                        animate(offset, 0f, animationSpec = Motion.snappy()) { value, _ -> offset = value }
                    },
                )
                .semantics {
                    customActions = listOf(
                        CustomAccessibilityAction("Next track") { player.next(); true },
                        CustomAccessibilityAction("Previous track") { player.previous(); true },
                    )
                }
                .padding(start = 66.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clipToBounds()
                    .graphicsLayer {
                        width = size.width.coerceAtLeast(1f)
                        translationX = offset * 0.6f
                        alpha = 1f - (abs(offset) / width).coerceIn(0f, 0.8f)
                    },
                verticalArrangement = Arrangement.Center,
            ) {
                Text(track.title, style = Slate.type.bodyStrong, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    if (state.isBuffering) "Buffering…" else track.channelName,
                    style = Slate.type.small,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(6.dp))
            val going = state.isPlaying || state.isBuffering
            Box(contentAlignment = Alignment.Center) {
                // Progress runs round the play button; buffering turns it into a spinning arc.
                val track = colors.hairlineStrong
                val accent = colors.accent
                val spin = if (state.isBuffering && !LocalReduceMotion.current) {
                    rememberInfiniteTransition(label = "miniBuffer").animateFloat(
                        0f, 360f, infiniteRepeatable(tween(1100, easing = LinearEasing)), label = "miniSpin",
                    )
                } else null
                Canvas(Modifier.size(46.dp)) {
                    val stroke = 2.5.dp.toPx()
                    val inset = stroke / 2
                    val arc = Size(size.width - stroke, size.height - stroke)
                    drawArc(track, 0f, 360f, false, Offset(inset, inset), arc, style = Stroke(stroke))
                    if (spin != null) {
                        drawArc(accent, spin.value - 90f, 90f, false, Offset(inset, inset), arc, style = Stroke(stroke, cap = StrokeCap.Round))
                    } else {
                        val sweep = clock.fraction.coerceIn(0f, 1f) * 360f
                        if (sweep > 0f) drawArc(accent, -90f, sweep, false, Offset(inset, inset), arc, style = Stroke(stroke, cap = StrokeCap.Round))
                    }
                }
                CircleButtonFrame(
                    if (going) "Pause" else "Play",
                    {
                        haptics.confirm()
                        player.playPause()
                    },
                    36.dp,
                    style = CircleStyle.Filled,
                    haptic = false,
                ) { tint -> PlayPauseIcon(going, tint, size = 22.dp) }
            }
            CircleIconButton(Icons.Rounded.SkipNext, "Next track", player::next, size = CircleSize.S, iconSize = 26.dp)
        }
    }
}
