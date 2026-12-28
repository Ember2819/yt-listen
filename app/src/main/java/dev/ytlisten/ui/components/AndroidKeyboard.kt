@file:Suppress("UNUSED_PARAMETER")

package dev.ytlisten.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

// Android handles text entry, touch navigation and accessibility through the existing components.
// The desktop counterparts supply the window keyboard bindings without adding Android focus nodes.
@Composable internal fun Modifier.trackEditing() = this
internal fun Modifier.coveredLayer(covered: Boolean) = this
@Composable internal fun OverlayLayer(active: Boolean, content: @Composable () -> Unit) = content()
@Composable internal fun Modifier.sliderKeys(enabled: Boolean, current: () -> Float, seek: (Float) -> Unit) = this
internal fun Modifier.queueKeys(move: (Int) -> Unit, remove: () -> Unit) = this
