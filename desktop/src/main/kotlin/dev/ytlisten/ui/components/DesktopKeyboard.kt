package dev.ytlisten.ui.components

import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import dev.ytlisten.ui.LocalDesktopControls
import dev.ytlisten.ui.theme.Slate

@Composable
internal fun Modifier.trackEditing(): Modifier {
    val controls = LocalDesktopControls.current
    val token = remember { Any() }
    DisposableEffect(controls, token) {
        onDispose { controls.editing(token, false) }
    }
    return onFocusChanged { controls.editing(token, it.isFocused) }
}

internal fun Modifier.coveredLayer(covered: Boolean) = focusProperties {
    onEnter = { if (covered) cancelFocusChange() }
}.focusGroup()

/** Keep keyboard focus in the topmost modal. Name fields can request focus themselves. */
@Composable
internal fun OverlayLayer(active: Boolean, content: @Composable () -> Unit) {
    val requester = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    Box(
        Modifier.fillMaxSize().focusRequester(requester).onFocusChanged { focused = it.hasFocus }
            .coveredLayer(!active),
    ) { content() }
    LaunchedEffect(active) {
        if (active) {
            withFrameNanos { }
            if (!focused) requester.requestFocus()
        }
    }
}

@Composable
internal fun Modifier.sliderKeys(enabled: Boolean, current: () -> Float, seek: (Float) -> Unit): Modifier {
    var focused by remember { mutableStateOf(false) }
    val ring = if (focused) Modifier.border(1.dp, Slate.colors.accent, RoundedCornerShape(8.dp)) else Modifier
    return then(ring)
        .onFocusChanged { focused = it.isFocused }
        .onKeyEvent { event ->
            if (!enabled || event.type != KeyEventType.KeyDown || event.isCtrlPressed || event.isAltPressed) {
                return@onKeyEvent false
            }
            val step = if (event.isShiftPressed) 0.01f else 0.05f
            val target = when (event.key) {
                Key.DirectionLeft, Key.DirectionDown -> current() - step
                Key.DirectionRight, Key.DirectionUp -> current() + step
                Key.MoveHome -> 0f
                Key.MoveEnd -> 1f
                else -> return@onKeyEvent false
            }
            seek(target.coerceIn(0f, 1f))
            true
        }.focusable(enabled)
}

internal fun Modifier.queueKeys(move: (Int) -> Unit, remove: () -> Unit) = onKeyEvent { event ->
    if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
    when {
        event.key == Key.Delete -> remove()
        event.isAltPressed && event.key == Key.DirectionUp -> move(-1)
        event.isAltPressed && event.key == Key.DirectionDown -> move(1)
        else -> return@onKeyEvent false
    }
    true
}
