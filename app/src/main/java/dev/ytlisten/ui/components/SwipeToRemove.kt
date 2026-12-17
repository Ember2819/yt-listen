package dev.ytlisten.ui.components

import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.ytlisten.ui.common.rememberHaptics
import dev.ytlisten.ui.dither.ditherTexture
import dev.ytlisten.ui.theme.LocalDither
import dev.ytlisten.ui.theme.Motion
import dev.ytlisten.ui.theme.Slate
import kotlin.math.abs
import kotlinx.coroutines.delay

/** Swipe a row to the left to remove it. The caller is expected to offer undo. */
@Composable
fun SwipeToRemove(
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    label: String = "Remove",
    content: @Composable () -> Unit,
) {
    val colors = Slate.colors
    val haptics = rememberHaptics()
    val dither = LocalDither.current
    var offset by remember { mutableFloatStateOf(0f) }
    var width by remember { mutableFloatStateOf(1f) }
    val armed by remember { derivedStateOf { -offset > width * 0.36f } }
    val revealing by remember { derivedStateOf { offset < -0.5f } }
    val remove by rememberUpdatedState(onRemove)
    val drag = rememberDraggableState { delta ->
        val wasArmed = armed
        offset = (offset + delta).coerceIn(-width, 0f)
        if (armed != wasArmed) haptics.tick()
    }

    Box(
        modifier
            .clipToBounds()
            .onSizeChanged { width = it.width.toFloat().coerceAtLeast(1f) }
            .semantics {
                if (enabled) customActions = listOf(CustomAccessibilityAction(label) { remove(); true })
            },
    ) {
        if (revealing) {
            Box(
                Modifier
                    .matchParentSize()
                    .drawWithContent {
                        clipRect(left = (size.width + offset).coerceAtLeast(0f)) {
                            this@drawWithContent.drawContent()
                        }
                    }
                    .background(colors.surface)
                    .ditherTexture(if (armed) colors.danger.copy(alpha = 0.28f) else colors.hairline, if (dither > 0f) 0.35f else 0f),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Row(Modifier.padding(end = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                    val tint = if (armed) colors.danger else colors.textTertiary
                    Text(label, style = Slate.type.button, color = tint)
                    Spacer(Modifier.width(8.dp))
                    Icon(Icons.Rounded.DeleteOutline, null, Modifier.size(20.dp), tint = tint)
                }
            }
        }
        Box(
            Modifier
                .graphicsLayer { translationX = offset }
                .draggable(
                    state = drag,
                    orientation = Orientation.Horizontal,
                    enabled = enabled,
                    onDragStopped = { velocity ->
                        val commit = armed || (velocity < -2200f && abs(offset) > width * 0.12f)
                        animate(offset, if (commit) -width else 0f, velocity, Motion.gentle()) { value, _ ->
                            offset = value.coerceIn(-width, 0f)
                        }
                        if (commit) {
                            remove()
                            // If the row survives (nothing removed it), bring it back.
                            delay(900)
                            offset = 0f
                        }
                    },
                ),
        ) { content() }
    }
}
