package dev.ytlisten.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ytlisten.ui.common.rememberHaptics
import dev.ytlisten.ui.theme.LocalReduceMotion
import dev.ytlisten.ui.theme.Motion
import dev.ytlisten.ui.theme.Slate

/** A capsule of segments, sized to their labels, with a plate that slides between them. */
@Composable
fun SegmentedTabs(
    labels: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    badges: Map<Int, Int> = emptyMap(),
) {
    val colors = Slate.colors
    val haptics = rememberHaptics()
    val still = LocalReduceMotion.current
    val position = animateFloatAsState(selected.toFloat(), if (still) snap() else Motion.snappy(), label = "tab")
    // Longer labels get proportionally more room, so none of them has to shrink.
    val weights = labels.map { it.length + 5f }
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp)
            .height(MinTouch)
            .clip(CircleShape)
            .background(colors.surface)
            .border(Dp.Hairline, colors.hairline, CircleShape)
            .padding(4.dp)
            .selectableGroup()
            .drawBehind {
                val unit = size.width / weights.sum()
                val at = position.value.coerceIn(0f, labels.lastIndex.toFloat())
                val from = at.toInt()
                val to = (from + 1).coerceAtMost(labels.lastIndex)
                val t = at - from
                fun start(i: Int) = weights.take(i).sum() * unit
                val x = start(from) + (start(to) - start(from)) * t
                val w = (weights[from] + (weights[to] - weights[from]) * t) * unit
                val round = CornerRadius(size.height / 2)
                drawRoundRect(colors.high, Offset(x, 0f), Size(w, size.height), round)
            },
    ) {
        labels.forEachIndexed { index, label ->
            val active = index == selected
            val content by animateColorAsState(if (active) colors.text else colors.textTertiary, label = "tabText")
            Row(
                Modifier
                    .weight(weights[index])
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .tappable(
                        onClick = {
                            if (!active) haptics.tick()
                            onSelect(index)
                        },
                        scale = 0.94f,
                        role = Role.Tab,
                    )
                    .semantics { this.selected = active },
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(label, style = Slate.type.small, color = content, maxLines = 1, softWrap = false)
                val badge = badges[index] ?: 0
                if (badge > 0) {
                    Spacer(Modifier.width(4.dp))
                    Text(badge.toString(), style = Slate.type.monoSmall, color = colors.accent)
                }
            }
        }
    }
}
