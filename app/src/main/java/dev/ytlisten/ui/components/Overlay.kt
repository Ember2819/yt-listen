package dev.ytlisten.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics

/** Dims whatever a modal covers. The same in both themes. */
val ScrimColor = Color(0xFF05070A)
const val SCRIM_ALPHA = 0.66f

private typealias OverlayContent = @Composable (visible: Boolean, remove: () -> Unit) -> Unit

internal class OverlayEntry(val content: State<OverlayContent>) {
    /** The caller has gone; the overlay is playing its way out. */
    var leaving by mutableStateOf(false)
}

/** Sheets, modals and menus, stacked in the order they were opened. */
@Stable
class OverlayHostState {
    internal val entries = mutableStateListOf<OverlayEntry>()

    /** Position of the host in the window, for anchoring menus. */
    internal var origin by mutableStateOf(Offset.Zero)

    val blocking: Boolean get() = entries.any { !it.leaving }
}

val LocalOverlayHost = staticCompositionLocalOf<OverlayHostState> { error("OverlayScaffold missing") }

/**
 * Draws [content] and, above it, whatever [Overlay]s are declared anywhere inside. Overlays live
 * in this window, so insets, back gestures and animation behave like the rest of the app.
 * [foreground] sits above them all and is told whether something modal is open.
 */
@Composable
fun OverlayScaffold(
    modifier: Modifier = Modifier,
    foreground: @Composable BoxScope.(blocked: Boolean) -> Unit = {},
    content: @Composable BoxScope.() -> Unit,
) {
    val host = remember { OverlayHostState() }
    CompositionLocalProvider(LocalOverlayHost provides host) {
        Box(modifier.fillMaxSize().onGloballyPositioned { host.origin = it.positionInWindow() }) {
            // While something modal is up, what lies beneath is out of reach of screen readers.
            Box(
                Modifier.fillMaxSize().coveredLayer(host.blocking)
                    .then(if (host.blocking) Modifier.clearAndSetSemantics {} else Modifier),
                content = content,
            )
            val top = host.entries.lastOrNull { !it.leaving }
            host.entries.forEach { entry ->
                key(entry) {
                    OverlayLayer(active = entry === top) {
                        entry.content.value(!entry.leaving) { host.entries.remove(entry) }
                    }
                }
            }
            foreground(host.blocking)
        }
    }
}

/**
 * Declares a full-window layer for as long as this call stays in the composition. When it leaves,
 * the layer is told `visible = false` and stays until it calls `remove`, so it can animate out.
 */
@Composable
fun Overlay(content: @Composable (visible: Boolean, remove: () -> Unit) -> Unit) {
    val host = LocalOverlayHost.current
    val focus = LocalFocusManager.current
    val latest = rememberUpdatedState<OverlayContent>(content)
    DisposableEffect(host) {
        val entry = OverlayEntry(latest)
        focus.clearFocus()
        host.entries.add(entry)
        onDispose { entry.leaving = true }
    }
}
