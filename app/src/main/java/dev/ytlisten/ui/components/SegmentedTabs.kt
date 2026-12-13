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
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import dev.ytlisten.ui.common.rememberHaptics
import dev.ytlisten.ui.theme.LocalReduceMotion
import dev.ytlisten.ui.theme.Motion
import dev.ytlisten.ui.theme.Slate

/**
 * A connected button group: segments sized to their labels, joined by small gaps. The ends are
 * round, the joins are tight, and the selected segment springs fully round and fills.
 */
@Composable
fun SegmentedTabs(
    labels: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    badges: Map<Int, Int> = emptyMap(),
    inset: Dp = 16.dp,
) {
    val colors = Slate.colors
    val haptics = rememberHaptics()
    val still = LocalReduceMotion.current
    // Longer labels get proportionally more room, so none of them has to shrink.
    val weights = labels.map { it.length + 5f }
    val height = MinTouch
    val full = height / 2
    val join = 8.dp
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = inset, vertical = 4.dp)
            .height(height)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        labels.forEachIndexed { index, label ->
            val active = index == selected
            val spec = if (still) snap() else Motion.springy<Dp>()
            val start by animateDpAsState(if (active || index == 0) full else join, spec, label = "segStart")
            val end by animateDpAsState(if (active || index == labels.lastIndex) full else join, spec, label = "segEnd")
            val shape = RoundedCornerShape(topStart = start, bottomStart = start, topEnd = end, bottomEnd = end)
            val fill by animateColorAsState(if (active) colors.accent else colors.surface, label = "segFill")
            val line by animateColorAsState(if (active) colors.accent else colors.hairline, label = "segLine")
            val content by animateColorAsState(if (active) colors.onAccent else colors.textSecondary, label = "tabText")
            val grow by animateFloatAsState(if (active) 1f else 0f, if (still) snap() else Motion.springy(), label = "segGrow")
            Row(
                Modifier
                    .weight(weights[index] + grow * 2f)
                    .fillMaxHeight()
                    .clip(shape)
                    .background(fill)
                    .border(Dp.Hairline, line, shape)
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
                Text(label, style = Slate.type.button, color = content, maxLines = 1, softWrap = false)
                val badge = badges[index] ?: 0
                if (badge > 0) {
                    Spacer(Modifier.width(5.dp))
                    Text(badge.toString(), style = Slate.type.monoSmall, color = if (active) colors.onAccent else colors.accent)
                }
            }
        }
    }
}
