package dev.ytlisten.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ytlisten.ui.common.rememberHaptics
import dev.ytlisten.ui.theme.LocalReduceMotion
import dev.ytlisten.ui.theme.Slate
import kotlin.math.roundToInt

data class MenuItem(
    val label: String,
    val icon: ImageVector,
    val selected: Boolean = false,
    val danger: Boolean = false,
    val onClick: () -> Unit,
)

private val MenuShape = RoundedCornerShape(24.dp)

/** A card of choices that grows out of [anchor]. Choosing, tapping outside or going back closes it. */
@Composable
fun PopupMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    items: List<MenuItem>,
    modifier: Modifier = Modifier,
    anchor: @Composable () -> Unit,
) {
    var bounds by remember { mutableStateOf(Rect.Zero) }
    val dismiss by rememberUpdatedState(onDismiss)
    Box(modifier.onGloballyPositioned { bounds = it.boundsInWindow() }) { anchor() }
    if (expanded) {
        Overlay { visible, remove -> MenuLayer(visible, remove, { dismiss() }, bounds, items) }
    }
}

@Composable
private fun MenuLayer(visible: Boolean, remove: () -> Unit, dismiss: () -> Unit, anchor: Rect, items: List<MenuItem>) {
    val colors = Slate.colors
    val still = LocalReduceMotion.current
    val haptics = rememberHaptics()
    val host = LocalOverlayHost.current
    val shown = remember { Animatable(0f) }
    var above by remember { mutableStateOf(false) }
    val latestDismiss by rememberUpdatedState(dismiss)
    val top = WindowInsets.statusBars
    val bars = WindowInsets.systemBars

    LaunchedEffect(visible) {
        val target = if (visible) 1f else 0f
        if (still) shown.snapTo(target)
        else if (visible) shown.animateTo(target, spring(dampingRatio = 0.74f, stiffness = 520f))
        else shown.animateTo(target, tween(120))
        if (!visible) remove()
    }
    BackHandler(visible) { latestDismiss() }

    Box(
        Modifier
            .fillMaxSize()
            .then(if (visible) Modifier.pointerInput(Unit) { detectTapGestures { latestDismiss() } } else Modifier),
    ) {
        Layout(
            content = {
                Column(
                    Modifier
                        .graphicsLayer {
                            val s = shown.value
                            transformOrigin = TransformOrigin(1f, if (above) 1f else 0f)
                            scaleX = 0.6f + 0.4f * s
                            scaleY = 0.6f + 0.4f * s
                            alpha = s.coerceIn(0f, 1f)
                        }
                        .width(IntrinsicSize.Max)
                        .widthIn(min = 232.dp, max = 320.dp)
                        .clip(MenuShape)
                        .background(colors.raised)
                        .border(Dp.Hairline, colors.hairlineStrong, MenuShape)
                        .pointerInput(Unit) { detectTapGestures { } }
                        .semantics {
                            isTraversalGroup = true
                            paneTitle = "Menu"
                        }
                        .verticalScroll(rememberScrollState())
                        .padding(6.dp),
                ) {
                    items.forEach { item ->
                        val tint = when {
                            item.danger -> colors.danger
                            item.selected -> colors.accent
                            else -> colors.text
                        }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = MinTouch)
                                .clip(CircleShape)
                                .background(if (item.selected) colors.accentWash else colors.raised)
                                .tappable(
                                    {
                                        haptics.tick()
                                        item.onClick()
                                        latestDismiss()
                                    },
                                    enabled = visible,
                                    role = Role.Button,
                                )
                                .semantics { selected = item.selected }
                                .padding(horizontal = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(item.icon, null, Modifier.size(19.dp), tint = if (item.selected || item.danger) tint else colors.textSecondary)
                            Spacer(Modifier.width(14.dp))
                            Text(item.label, Modifier.weight(1f), style = Slate.type.body, color = tint, maxLines = 1)
                            Spacer(Modifier.width(12.dp))
                            if (item.selected) Icon(Icons.Rounded.Check, null, Modifier.size(18.dp), tint = colors.accent)
                            else Spacer(Modifier.width(18.dp))
                        }
                    }
                }
            },
        ) { measurables, constraints ->
            val margin = 12.dp.roundToPx()
            val gap = 4.dp.roundToPx()
            val minY = top.getTop(this) + margin
            val maxY = constraints.maxHeight - bars.getBottom(this) - margin
            val anchorTop = (anchor.top - host.origin.y).roundToInt()
            val anchorBottom = (anchor.bottom - host.origin.y).roundToInt()
            val roomBelow = maxY - anchorBottom - gap
            val roomAbove = anchorTop - gap - minY
            val wanted = measurables.first().maxIntrinsicHeight(constraints.maxWidth)
            val flip = wanted > roomBelow && roomAbove > roomBelow
            val room = (if (flip) roomAbove else roomBelow).coerceAtLeast(MinTouch.roundToPx())
            val card = measurables.first().measure(
                Constraints(maxWidth = (constraints.maxWidth - margin * 2).coerceAtLeast(0), maxHeight = room),
            )
            above = flip
            val x = ((anchor.right - host.origin.x).roundToInt() - card.width)
                .coerceIn(margin, (constraints.maxWidth - card.width - margin).coerceAtLeast(margin))
            val y = if (flip) anchorTop - gap - card.height else anchorBottom + gap
            layout(constraints.maxWidth, constraints.maxHeight) { card.place(x, y) }
        }
    }
}
