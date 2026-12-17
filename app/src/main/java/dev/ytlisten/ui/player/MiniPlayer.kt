package dev.ytlisten.ui.player

import androidx.compose.animation.core.animate
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
import dev.ytlisten.ui.dither.rememberProgressDots
import dev.ytlisten.ui.theme.LocalDitherAccents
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
                CircleButtonFrame(
                    if (going) "Pause" else "Play",
                    {
                        haptics.confirm()
                        player.playPause()
                    },
                    36.dp,
                    style = CircleStyle.Ghost,
                    haptic = false,
                ) { tint -> PlayPauseIcon(going, tint, size = 28.dp) }
            }
            CircleIconButton(Icons.Rounded.SkipNext, "Next track", player::next, size = CircleSize.S, iconSize = 26.dp)
        }
        val dither = LocalDitherAccents.current
        val dots = if (dither > 0f) rememberProgressDots(colors.accent) else null
        Canvas(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 12.dp).height(2.dp)) {
            drawRect(colors.hairlineStrong)
            if (dots != null) drawRect(dots, alpha = 0.4f * dither)
            drawRect(colors.accent, size = Size(size.width * clock.fraction, size.height))
        }
    }
}
