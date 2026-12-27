package dev.ytlisten.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import dev.ytlisten.ui.common.rememberHaptics
import dev.ytlisten.ui.theme.LocalReduceMotion
import dev.ytlisten.ui.theme.Motion
import dev.ytlisten.ui.theme.Slate
import kotlin.math.roundToInt

/** Minimum painted height inside the [MinTouch] target. */
private val SegmentHeight = 44.dp
private val SegmentJoin = 8.dp
private val SegmentGap = 3.dp
private val LabelInset = 6.dp
private val BadgeGap = 5.dp
private val BadgeSize = 17.dp
private val BadgeInset = 4.dp

/** The most side padding a segment gets beyond its own slim margin. */
private val SegmentPad = 10.dp

/**
 * A connected button group. Every segment is tonal, the ends are round and the joins tight; the selected
 * segment fills with the accent, springs fully round and widens a little. Rows are sized from the
 * labels and badges at the current font scale, and segments share what room is left in each row.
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
    val textMeasurer = rememberTextMeasurer()
    val type = Slate.type
    val density = LocalDensity.current
    val badgeLabels = labels.indices.map { index ->
        badges[index]?.takeIf { it > 0 }?.let { if (it > 99) "99+" else it.toString() }
    }
    val gap = with(density) { SegmentGap.roundToPx() }
    val segmentWidths = with(density) {
        labels.mapIndexed { index, label ->
            val labelWidth = textMeasurer.measure(label, type.button, softWrap = false, maxLines = 1).size.width
            val badgeWidth = badgeLabels[index]?.let { text ->
                val textWidth = textMeasurer.measure(text, type.monoSmall, softWrap = false, maxLines = 1).size.width
                BadgeGap.roundToPx() + maxOf(BadgeSize.roundToPx(), textWidth + 2 * BadgeInset.roundToPx())
            } ?: 0
            maxOf(MinTouch.roundToPx(), labelWidth + badgeWidth + 2 * LabelInset.roundToPx())
        }
    }
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = inset, vertical = 4.dp),
    ) {
        val width = if (constraints.hasBoundedWidth) {
            constraints.maxWidth
        } else {
            segmentWidths.sum() + gap * labels.lastIndex.coerceAtLeast(0)
        }
        val rows = segmentRows(segmentWidths, width, gap)
        Layout(
            content = {
                labels.forEachIndexed { index, label ->
                    val row = rows.first { index in it }
                    Segment(
                        label = label,
                        badge = badgeLabels[index],
                        active = index == selected,
                        first = index == row.first,
                        last = index == row.last,
                        onClick = {
                            if (index != selected) haptics.tick()
                            onSelect(index)
                        },
                    )
                }
            },
            modifier = Modifier.selectableGroup(),
        ) { measurables, constraints ->
            val placeablesByRow = rows.map { row ->
                val count = row.last - row.first + 1
                val available = width - gap * (count - 1)
                val needed = row.sumOf { segmentWidths[it] }
                // A label wider than its own row can wrap at full width.
                val spare = (available - needed).coerceAtLeast(0)
                val pad = (spare / (2 * count)).coerceAtMost(SegmentPad.roundToPx())
                val extra = spare - 2 * pad * count
                val weights = row.map { 1f + grows[it].value * 1.2f }
                val weightSum = weights.sum()
                var weightSoFar = 0f
                var sharedSoFar = 0
                row.mapIndexed { offset, index ->
                    weightSoFar += weights[offset]
                    val shared = if (index == row.last) extra else (extra * weightSoFar / weightSum).roundToInt()
                    val naturalWidth = segmentWidths[index] + 2 * pad
                    val segmentWidth = (naturalWidth + shared - sharedSoFar).coerceAtMost(available)
                    sharedSoFar = shared
                    measurables[index].measure(Constraints.fixedWidth(segmentWidth))
                }
            }
            val heights = placeablesByRow.map { row -> row.maxOf { it.height } }
            val height = heights.sum() + gap * (rows.size - 1).coerceAtLeast(0)
            layout(width, constraints.constrainHeight(height)) {
                var y = 0
                placeablesByRow.forEachIndexed { index, row ->
                    val rowHeight = heights[index]
                    var x = 0
                    row.forEach {
                        it.placeRelative(x, y + (rowHeight - it.height) / 2)
                        x += it.width + gap
                    }
                    y += rowHeight + gap
                }
            }
        }
    }
}

/** Fit tabs in order, then balance the rows when the same number of rows can hold them. */
internal fun segmentRows(widths: List<Int>, available: Int, gap: Int): List<IntRange> {
    val packed = buildList {
        var start = 0
        var used = 0
        widths.forEachIndexed { index, width ->
            val next = if (index == start) width else used + gap + width
            if (index > start && next > available) {
                add(start until index)
                start = index
                used = width
            } else {
                used = next
            }
        }
        if (widths.isNotEmpty()) add(start until widths.size)
    }
    if (packed.size <= 1) return packed

    val tabsPerRow = widths.size / packed.size
    val extraRows = widths.size % packed.size
    var start = 0
    val balanced = List(packed.size) { index ->
        val count = tabsPerRow + if (index < extraRows) 1 else 0
        (start until start + count).also { start += count }
    }
    val fits = balanced.all { row ->
        row.first == row.last || row.sumOf { widths[it] } + gap * (row.last - row.first) <= available
    }
    return if (fits) balanced else packed
}

@Composable
private fun Segment(label: String, badge: String?, active: Boolean, first: Boolean, last: Boolean, onClick: () -> Unit) {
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
            .selectable(active, source, indication = null, role = Role.Tab, onClick = onClick)
            .heightIn(min = MinTouch),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = SegmentHeight)
                .pressScale(source, 0.95f)
                .clip(shape)
                .background(fill)
                .indication(source, LocalIndication.current)
                .padding(horizontal = LabelInset, vertical = 2.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                label,
                Modifier.weight(1f, fill = false),
                style = Slate.type.button,
                color = content,
                textAlign = TextAlign.Center,
            )
            if (badge != null) {
                Spacer(Modifier.width(BadgeGap))
                CountBadge(badge, inverted = active)
            }
        }
    }
}

/** A count in a small capsule: accent on a tonal segment, reversed on a filled one. */
@Composable
private fun CountBadge(count: String, inverted: Boolean) {
    val colors = Slate.colors
    val fill by animateColorAsState(if (inverted) colors.onAccent else colors.accent, label = "badgeFill")
    val text by animateColorAsState(if (inverted) colors.accent else colors.onAccent, label = "badgeText")
    Box(
        Modifier
            .heightIn(min = BadgeSize)
            .widthIn(min = BadgeSize)
            .clip(CircleShape)
            .background(fill)
            .padding(horizontal = BadgeInset),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            count,
            style = Slate.type.monoSmall,
            color = text,
            maxLines = 1,
            softWrap = false,
            textAlign = TextAlign.Center,
        )
    }
}
