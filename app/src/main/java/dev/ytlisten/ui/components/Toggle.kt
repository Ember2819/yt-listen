package dev.ytlisten.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.ytlisten.ui.common.rememberHaptics
import dev.ytlisten.ui.theme.LocalReduceMotion
import dev.ytlisten.ui.theme.Motion
import dev.ytlisten.ui.theme.Slate

/**
 * On/off: a round thumb that springs across a capsule and stretches while held. Pass a null
 * [onCheckedChange] when the surrounding row is the control and this only shows its state.
 */
@Composable
fun SlateToggle(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = Slate.colors
    val haptics = rememberHaptics()
    val still = LocalReduceMotion.current
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val travel = animateFloatAsState(if (checked) 1f else 0f, if (still) snap() else Motion.bouncy(), label = "toggle")
    val stretch = animateFloatAsState(if (pressed && !still) 1f else 0f, Motion.snappy(), label = "stretch")
    val track by animateColorAsState(if (checked) colors.accent else colors.bg, label = "track")
    val line by animateColorAsState(if (checked) colors.accent else colors.hairlineStrong, label = "trackLine")
    val thumb by animateColorAsState(if (checked) colors.onAccent else colors.textTertiary, label = "thumb")
    Box(
        modifier
            .size(56.dp, MinTouch)
            .then(
                if (onCheckedChange != null) {
                    Modifier.toggleable(checked, source, indication = null, enabled = enabled, role = Role.Switch) {
                        haptics.toggle(it)
                        onCheckedChange(it)
                    }
                } else Modifier,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(52.dp, 32.dp)) {
            val alpha = if (enabled) 1f else 0.4f
            val round = CornerRadius(size.height / 2)
            drawRoundRect(track, cornerRadius = round, alpha = alpha)
            drawRoundRect(line, Offset(0.5f, 0.5f), Size(size.width - 1f, size.height - 1f), round, Stroke(1f), alpha = alpha)
            val inset = 4.dp.toPx()
            val diameter = size.height - inset * 2
            val width = diameter + 5.dp.toPx() * stretch.value
            val left = inset + (size.width - inset * 2 - width) * travel.value.coerceIn(-0.06f, 1.06f)
            drawRoundRect(thumb, Offset(left, inset), Size(width, diameter), CornerRadius(diameter / 2), alpha = alpha)
        }
    }
}
