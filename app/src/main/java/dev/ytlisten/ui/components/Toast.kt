package dev.ytlisten.ui.components

import androidx.compose.foundation.layout.widthIn
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ytlisten.ui.common.UiMessage
import dev.ytlisten.ui.common.UiMessageAction
import dev.ytlisten.ui.theme.LocalReduceMotion
import dev.ytlisten.ui.theme.Motion
import dev.ytlisten.ui.theme.Slate
import kotlin.math.abs

/** The message on screen. Each showing is its own object, so a repeat animates in again. */
class Toast(val message: UiMessage)

@Stable
class ToastState {
    var current by mutableStateOf<Toast?>(null)
        private set

    fun show(message: UiMessage): Toast = Toast(message).also { current = it }

    fun dismiss(toast: Toast) {
        if (current === toast) current = null
    }

    internal fun activate(toast: Toast, onOpenQueue: () -> Unit) {
        if (current !== toast) return
        dismiss(toast)
        when (val action = toast.message.action) {
            UiMessageAction.OpenQueue -> onOpenQueue()
            is UiMessageAction.Callback -> action.onAction?.invoke()
            null -> Unit
        }
    }
}

/** A floating capsule above the dock. Swipe it sideways or down to be rid of it. */
@Composable
fun ToastHost(state: ToastState, modifier: Modifier = Modifier, onOpenQueue: () -> Unit) {
    val still = LocalReduceMotion.current
    AnimatedContent(
        state.current,
        modifier.fillMaxWidth(),
        transitionSpec = {
            val enter = if (still) EnterTransition.None
            else slideInVertically(Motion.snappy()) { it / 2 } + fadeIn(tween(140)) + scaleIn(Motion.snappy(), initialScale = 0.92f)
            val exit = if (still) ExitTransition.None else slideOutVertically(tween(160)) { it / 3 } + fadeOut(tween(120))
            (enter togetherWith exit) using SizeTransform(clip = false)
        },
        contentAlignment = Alignment.BottomCenter,
        label = "toast",
    ) { toast ->
        if (toast == null) Box(Modifier.fillMaxWidth())
        else Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
            ToastPill(toast, state, onOpenQueue)
        }
    }
}

@Composable
private fun ToastPill(toast: Toast, state: ToastState, onOpenQueue: () -> Unit) {
    val colors = Slate.colors
    val density = LocalDensity.current
    var x by remember { mutableFloatStateOf(0f) }
    var y by remember { mutableFloatStateOf(0f) }
    val dragX = rememberDraggableState { x += it }
    val dragY = rememberDraggableState { y = (y + it).coerceAtLeast(0f) }
    val farX = with(density) { 96.dp.toPx() }
    val farY = with(density) { 28.dp.toPx() }
    val shape = RoundedCornerShape(26.dp)
    val action = toast.message.action
    Row(
        Modifier
            .padding(horizontal = 16.dp)
            .widthIn(max = Dock.MaxWidth)
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .graphicsLayer {
                translationX = x
                translationY = y
                alpha = 1f - (abs(x) / (farX * 2.5f) + y / (farY * 4f)).coerceIn(0f, 0.9f)
            }
            .draggable(
                dragX,
                Orientation.Horizontal,
                onDragStopped = { velocity ->
                    if (abs(x) > farX || abs(velocity) > 1400f) {
                        val end = if (x + velocity * 0.1f < 0f) -farX * 5f else farX * 5f
                        animate(x, end, velocity, tween(160)) { value, _ -> x = value }
                        state.dismiss(toast)
                    } else {
                        animate(x, 0f, velocity, Motion.snappy()) { value, _ -> x = value }
                    }
                },
            )
            .draggable(
                dragY,
                Orientation.Vertical,
                onDragStopped = { velocity ->
                    if (y > farY || velocity > 900f) state.dismiss(toast)
                    else animate(y, 0f, velocity, Motion.snappy()) { value, _ -> y = value }
                },
            )
            .clip(shape)
            .background(colors.high)
            .border(Dp.Hairline, colors.hairlineStrong, shape)
            .semantics {
                liveRegion = LiveRegionMode.Polite
                dismiss {
                    state.dismiss(toast)
                    true
                }
            }
            .padding(start = 20.dp, end = if (action != null) 8.dp else 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            toast.message.text,
            Modifier.weight(1f).padding(vertical = 10.dp),
            style = Slate.type.body,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (action != null) {
            Spacer(Modifier.width(10.dp))
            PillButton(
                action.label,
                { state.activate(toast, onOpenQueue) },
                compact = true,
            )
        }
    }
}
