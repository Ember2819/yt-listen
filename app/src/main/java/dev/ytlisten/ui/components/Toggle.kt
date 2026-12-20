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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import dev.ytlisten.ui.common.rememberHaptics
import dev.ytlisten.ui.theme.LocalReduceMotion
import dev.ytlisten.ui.theme.Motion
import dev.ytlisten.ui.theme.Slate

/**
 * On/off, Material-switch style: a small hollow thumb when off grows into a filled disc carrying a
 * check when on, and swells further while held. Pass a null [onCheckedChange] when the
 * surrounding row is the control and this only shows its state.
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
    val travel = animateFloatAsState(if (checked) 1f else 0f, if (still) snap() else Motion.springy(), label = "toggle")
    val held = animateFloatAsState(if (pressed && !still) 1f else 0f, Motion.press(), label = "held")
    val track by animateColorAsState(if (checked) colors.accent else colors.tonal, label = "track")
    val line by animateColorAsState(if (checked) colors.accent else colors.hairlineStrong, label = "trackLine")
    val thumb by animateColorAsState(if (checked) colors.onAccent else colors.textTertiary, label = "thumb")
    val mark = colors.accent
    Box(
        modifier
            .size(60.dp, MinTouch)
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
        Canvas(Modifier.size(54.dp, 32.dp)) {
            val alpha = if (enabled) 1f else 0.4f
            val round = CornerRadius(size.height / 2)
            drawRoundRect(track, cornerRadius = round, alpha = alpha)
            val edge = 1.5.dp.toPx()
            drawRoundRect(line, Offset(edge / 2f, edge / 2f), Size(size.width - edge, size.height - edge), CornerRadius(size.height / 2 - edge / 2f), Stroke(edge), alpha = alpha)
            val t = travel.value
            val diameter = (16.dp.toPx() + 8.dp.toPx() * t.coerceIn(0f, 1.1f) + 4.dp.toPx() * held.value)
            val pad = (size.height - 24.dp.toPx()) / 2f
            val leftCenter = pad + 12.dp.toPx()
            val rightCenter = size.width - pad - 12.dp.toPx()
            val center = Offset(leftCenter + (rightCenter - leftCenter) * t, size.height / 2)
            drawCircle(thumb, diameter / 2f, center, alpha = alpha)
            val check = ((t - 0.45f) / 0.55f).coerceIn(0f, 1f)
            if (check > 0f) {
                val u = 12.dp.toPx() * (0.6f + 0.4f * check)
                val path = Path().apply {
                    moveTo(center.x - u * 0.36f, center.y + u * 0.02f)
                    lineTo(center.x - u * 0.1f, center.y + u * 0.28f)
                    lineTo(center.x + u * 0.38f, center.y - u * 0.26f)
                }
                drawPath(path, mark, alpha = alpha * check, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}
