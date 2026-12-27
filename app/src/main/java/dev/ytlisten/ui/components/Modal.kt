package dev.ytlisten.ui.components

import androidx.compose.foundation.focusGroup
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ytlisten.ui.theme.LocalReduceMotion
import dev.ytlisten.ui.theme.Slate

private val ModalShape = RoundedCornerShape(28.dp)

/**
 * A centred card over a scrim. It scales and fades in, and out again once the caller stops
 * declaring it. [buttons] share the bottom row; give them a weight.
 */
@Composable
fun SlateModal(
    onDismiss: () -> Unit,
    title: String,
    buttons: @Composable RowScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val dismiss by rememberUpdatedState(onDismiss)
    Overlay { visible, remove -> ModalLayer(visible, remove, { dismiss() }, title, buttons, content) }
}

@Composable
private fun ModalLayer(
    visible: Boolean,
    remove: () -> Unit,
    dismiss: () -> Unit,
    title: String,
    buttons: @Composable RowScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = Slate.colors
    val still = LocalReduceMotion.current
    val shown = remember { Animatable(0f) }
    val focus = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    val latestDismiss by rememberUpdatedState(dismiss)

    LaunchedEffect(visible) {
        val target = if (visible) 1f else 0f
        if (!visible && focused) focus.clearFocus()
        if (still) shown.snapTo(target)
        else if (visible) shown.animateTo(target, spring(dampingRatio = 0.72f, stiffness = 460f))
        else shown.animateTo(target, tween(140))
        if (!visible) remove()
    }
    BackHandler(visible) { latestDismiss() }

    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .drawBehind { drawRect(ScrimColor, alpha = SCRIM_ALPHA * shown.value.coerceIn(0f, 1f)) }
                .then(if (visible) Modifier.pointerInput(Unit) { detectTapGestures { latestDismiss() } } else Modifier),
        )
        Box(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.ime))
                .padding(horizontal = 24.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier
                    .widthIn(max = 400.dp)
                    .fillMaxWidth()
                    .graphicsLayer {
                        val s = shown.value
                        scaleX = 0.9f + 0.1f * s
                        scaleY = 0.9f + 0.1f * s
                        alpha = s.coerceIn(0f, 1f)
                    }
                    .clip(ModalShape)
                    .background(colors.surface)
                    .border(Dp.Hairline, colors.hairlineStrong, ModalShape)
                    // Taps on the card must not fall through to the scrim.
                    .pointerInput(Unit) { detectTapGestures { } }
                    .onFocusChanged { focused = it.hasFocus }
                    .focusGroup()
                    .semantics {
                        isTraversalGroup = true
                        paneTitle = title
                        dismiss {
                            latestDismiss()
                            true
                        }
                    },
            ) {
                // The title and buttons alone can fill a short window with large text or an IME.
                // Keep the explanation, input and actions reachable in the same scroll container.
                Column(
                    Modifier.verticalScroll(rememberScrollState())
                        .padding(start = 22.dp, end = 22.dp, top = 24.dp, bottom = 16.dp),
                ) {
                    Text(title, Modifier.semantics { heading() }, style = Slate.type.headline)
                    Column(Modifier.padding(top = 12.dp), content = content)
                    FlowRow(
                        Modifier.fillMaxWidth().padding(top = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) { buttons() }
                }
            }
        }
    }
}
