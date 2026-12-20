package dev.ytlisten.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ytlisten.ui.common.rememberHaptics
import dev.ytlisten.ui.theme.LocalReduceMotion
import dev.ytlisten.ui.theme.Motion
import dev.ytlisten.ui.theme.Slate
import kotlin.math.roundToInt

/** How tall a segment looks; it answers to the full [MinTouch]. */
private val SegmentHeight = 44.dp
private val SegmentJoin = 8.dp
private val SegmentGap = 3.dp

/** The most side padding a segment gets beyond its own slim margin. */
private val SegmentPad = 10.dp

/**
 * A connected button group. Every segment is tonal, the ends are round and the joins tight; the selected
 * segment fills with the accent, springs fully round and widens a little. Segments are as wide as their
 * labels need, badge included, and share what room is left, so a label never clips.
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
    val haptics = rememberHaptics()
    val still = LocalReduceMotion.current
    val grows = labels.indices.map { index ->
        animateFloatAsState(if (index == selected) 1f else 0f, if (still) snap() else Motion.springy(), label = "segGrow")
    }
    Layout(
        content = {
            labels.forEachIndexed { index, label ->
                Segment(
                    label = label,
                    badge = badges[index] ?: 0,
                    active = index == selected,
                    first = index == 0,
                    last = index == labels.lastIndex,
                    onClick = {
                        if (index != selected) haptics.tick()
                        onSelect(index)
                    },
                )
            }
        },
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = inset, vertical = 4.dp)
            .height(MinTouch)
            .selectableGroup(),
    ) { measurables, constraints ->
        val gap = SegmentGap.roundToPx()
        val total = constraints.maxWidth
        val height = constraints.maxHeight
        val count = measurables.size
        val available = (total - gap * (count - 1)).coerceAtLeast(0)
        // Each segment's label and badge, with only the slim margin the segment itself keeps.
        val content = measurables.map { it.maxIntrinsicWidth(height) }
        val needed = content.sum()
        val widths = if (needed <= available) {
            // Side padding gives way before any label does: generous when there is room, slim when there isn't.
            val pad = ((available - needed) / (2 * count)).coerceAtMost(SegmentPad.roundToPx())
            val natural = content.map { it + pad * 2 }
            // Whatever is still left over is shared out, the selected segment taking more as it springs in.
            val weights = grows.map { 1f + it.value * 1.2f }
            val sum = weights.sum()
            val spare = available - natural.sum()
            natural.mapIndexed { i, w -> w + (spare * weights[i] / sum).roundToInt() }
        } else {
            // Not even that fits (a large font): everything gives up the same share, and labels end in an ellipsis.
            content.map { (it * available.toFloat() / needed).toInt() }
        }.toMutableList()
        // Rounding never leaves a gap or an overflow at the end.
        if (widths.isNotEmpty()) widths[widths.lastIndex] += available - widths.sum()
        val placeables = measurables.mapIndexed { i, m -> m.measure(Constraints.fixed(widths[i].coerceAtLeast(0), height)) }
        layout(total, height) {
            var x = 0
            placeables.forEach {
                it.place(x, 0)
                x += it.width + gap
            }
        }
    }
}

@Composable
private fun Segment(label: String, badge: Int, active: Boolean, first: Boolean, last: Boolean, onClick: () -> Unit) {
    val colors = Slate.colors
    val still = LocalReduceMotion.current
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val full = SegmentHeight / 2
    // Inner corners are tight; they round out when selected, and part way under the finger.
    fun corner(end: Boolean): Dp = when {
        active || end -> full
        pressed && !still -> 15.dp
        else -> SegmentJoin
    }
    val spec: AnimationSpec<Dp> = if (still) snap() else if (pressed) Motion.press() else Motion.springy()
    val start by animateDpAsState(corner(first), spec, label = "segStart")
    val end by animateDpAsState(corner(last), spec, label = "segEnd")
    val shape = RoundedCornerShape(topStart = start, bottomStart = start, topEnd = end, bottomEnd = end)
    val fill by animateColorAsState(if (active) colors.accent else colors.tonal, label = "segFill")
    val content by animateColorAsState(if (active) colors.onAccent else colors.textSecondary, label = "segText")
    Box(
        Modifier
            .clickable(source, indication = null, role = Role.Tab, onClick = onClick)
            .semantics { this.selected = active },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(SegmentHeight)
                .pressScale(source, 0.95f)
                .clip(shape)
                .background(fill)
                .indication(source, LocalIndication.current)
                .padding(horizontal = 6.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                label,
                Modifier.weight(1f, fill = false),
                style = Slate.type.button,
                color = content,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
            if (badge > 0) {
                Spacer(Modifier.width(5.dp))
                CountBadge(badge, inverted = active)
            }
        }
    }
}

/** A count in a small capsule: accent on a tonal segment, reversed on a filled one. */
@Composable
private fun CountBadge(count: Int, inverted: Boolean) {
    val colors = Slate.colors
    val fill by animateColorAsState(if (inverted) colors.onAccent else colors.accent, label = "badgeFill")
    val text by animateColorAsState(if (inverted) colors.accent else colors.onAccent, label = "badgeText")
    Box(
        Modifier
            .heightIn(min = 17.dp)
            .widthIn(min = 17.dp)
            .clip(CircleShape)
            .background(fill)
            .padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (count > 99) "99+" else count.toString(),
            style = Slate.type.monoSmall,
            color = text,
            maxLines = 1,
            softWrap = false,
            textAlign = TextAlign.Center,
        )
    }
}
