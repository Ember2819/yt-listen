package dev.ytlisten.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.offset
import dev.ytlisten.ui.common.rememberHaptics
import dev.ytlisten.ui.theme.Slate
import dev.ytlisten.ui.theme.SlateColors

/** The smallest area anything tappable occupies, whatever it looks like. */
val MinTouch = 48.dp

/**
 * The fill of tonal controls (secondary buttons, unselected segments, tonal circles): one step up from the
 * surface, leaning a little toward the accent so it carries the palette. No outline needed.
 */
val SlateColors.tonal: Color
    get() = lerp(high, accent, if (isDark) 0.07f else 0.05f)

enum class CircleSize(val diameter: Dp, val icon: Dp) {
    S(36.dp, 18.dp),
    M(44.dp, 22.dp),
    L(60.dp, 32.dp),
}

enum class CircleStyle {
    /** Accent disc, dark glyph. One per view. */
    Filled,

    /** A tonal disc, no outline: legible over artwork and texture. */
    Tonal,

    /** A thin ring only. */
    Outline,

    /** Just the glyph. */
    Ghost,
}

private data class CircleColors(val fill: Color, val line: Color, val content: Color)

@Composable
private fun circleColors(style: CircleStyle, active: Boolean, enabled: Boolean): CircleColors {
    val colors = Slate.colors
    val base = when {
        active -> CircleColors(colors.accentWash, colors.accent, colors.accent)
        style == CircleStyle.Filled ->
            if (enabled) CircleColors(colors.accent, colors.accent, colors.onAccent)
            else CircleColors(colors.high, colors.high, colors.textTertiary)
        style == CircleStyle.Tonal -> CircleColors(colors.tonal, Color.Transparent, colors.text)
        style == CircleStyle.Outline -> CircleColors(Color.Transparent, colors.hairlineStrong, colors.text)
        else -> CircleColors(Color.Transparent, Color.Transparent, colors.text)
    }
    return if (enabled) base else base.copy(content = base.content.copy(alpha = 0.34f))
}

/**
 * The round button everything circular is built on. It looks [diameter] wide but always answers
 * to at least [MinTouch]. [content] receives the colour its glyph should take.
 */
@Composable
fun CircleButtonFrame(
    description: String,
    onClick: () -> Unit,
    diameter: Dp,
    modifier: Modifier = Modifier,
    style: CircleStyle = CircleStyle.Ghost,
    active: Boolean = false,
    enabled: Boolean = true,
    haptic: Boolean = true,
    stateText: String? = null,
    onClickLabel: String? = null,
    content: @Composable (Color) -> Unit,
) {
    val haptics = rememberHaptics()
    val source = remember { MutableInteractionSource() }
    val target = circleColors(style, active, enabled)
    val fill by animateColorAsState(target.fill, label = "circleFill")
    val line by animateColorAsState(target.line, label = "circleLine")
    val tint by animateColorAsState(target.content, label = "circleTint")
    Box(
        modifier
            .size(max(diameter, MinTouch))
            .clickable(source, indication = null, enabled = enabled, role = Role.Button, onClickLabel = onClickLabel) {
                if (haptic) haptics.tick()
                onClick()
            }
            .semantics {
                contentDescription = description
                if (stateText != null) stateDescription = stateText
            },
        contentAlignment = Alignment.Center,
    ) {
        // Toggled buttons square off; every button squares off a little more under the finger.
        val shape = rememberMorphShape(source, pressedPercent = 28f, selected = active, selectedPercent = 30f)
        Box(
            Modifier
                .size(diameter)
                .pressScale(source, 0.9f)
                .clip(shape)
                .background(fill)
                .border(if (style == CircleStyle.Outline && !active) 1.dp else Dp.Hairline, line, shape)
                .indication(source, LocalIndication.current),
            contentAlignment = Alignment.Center,
        ) { content(tint) }
    }
}

@Composable
fun CircleIconButton(
    icon: ImageVector,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = Color.Unspecified,
    size: CircleSize = CircleSize.M,
    style: CircleStyle = CircleStyle.Ghost,
    iconSize: Dp = size.icon,
    enabled: Boolean = true,
    haptic: Boolean = true,
) {
    CircleButtonFrame(description, onClick, size.diameter, modifier, style, enabled = enabled, haptic = haptic) { content ->
        val glyph = if (tint.isSpecified && enabled) tint else content
        Icon(icon, null, Modifier.size(iconSize), tint = glyph)
    }
}

/** A round toggle: hairline ring when off, accent wash and accent ring when on. */
@Composable
fun CircleToggle(
    active: Boolean,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    diameter: Dp = 44.dp,
    stateText: String? = if (active) "On" else "Off",
    enabled: Boolean = true,
    haptic: Boolean = true,
    onClickLabel: String? = null,
    content: @Composable (Color) -> Unit,
) {
    CircleButtonFrame(
        description,
        onClick,
        diameter,
        modifier,
        style = CircleStyle.Tonal,
        active = active,
        enabled = enabled,
        haptic = haptic,
        stateText = stateText,
        onClickLabel = onClickLabel,
        content = content,
    )
}

/**
 * One set of labelled buttons. [Primary] is filled with the accent (one per view), [Secondary] is tonal,
 * [Ghost] is the accent label alone and [Danger] is a tonal button tinted with the danger colour.
 */
enum class PillStyle { Primary, Secondary, Ghost, Danger }

/**
 * The labelled button: a capsule, optionally led by an icon, that squares off a little under the finger.
 * 48 dp tall, or 36 dp when [compact] (still answering to 48). [loading] swaps the icon for activity.
 */
@Composable
fun PillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: PillStyle = PillStyle.Primary,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    loading: Boolean = false,
    compact: Boolean = false,
    haptic: Boolean = true,
) {
    val colors = Slate.colors
    val haptics = rememberHaptics()
    val source = remember { MutableInteractionSource() }
    val usable = enabled && !loading
    val dim = !enabled && !loading
    val background by animateColorAsState(
        when (style) {
            PillStyle.Primary -> if (dim) colors.high else colors.accent
            PillStyle.Secondary -> colors.tonal
            PillStyle.Danger -> lerp(colors.tonal, colors.danger, if (colors.isDark) 0.16f else 0.09f)
            PillStyle.Ghost -> Color.Transparent
        },
        label = "pillFill",
    )
    val content = when (style) {
        PillStyle.Primary -> if (dim) colors.textTertiary else colors.onAccent
        PillStyle.Secondary -> colors.text
        PillStyle.Danger -> colors.danger
        PillStyle.Ghost -> colors.accent
    }
    val tint = if (dim) content.copy(alpha = 0.45f) else content
    Box(
        modifier
            .sizeIn(minWidth = MinTouch, minHeight = MinTouch)
            .clickable(source, indication = null, enabled = usable, role = Role.Button) {
                if (haptic) {
                    if (style == PillStyle.Primary) haptics.confirm() else haptics.tick()
                }
                onClick()
            }
            .semantics { if (loading) stateDescription = "Working" },
        contentAlignment = Alignment.Center,
        propagateMinConstraints = true,
    ) {
        val shape = rememberMorphShape(source, pressedPercent = 24f)
        Row(
            Modifier
                .padding(vertical = if (compact) 6.dp else 2.dp)
                .pressScale(source, 0.96f)
                .heightIn(min = if (compact) 36.dp else 48.dp)
                .clip(shape)
                .background(background)
                .indication(source, LocalIndication.current)
                .layout { measurable, constraints ->
                    // A weighted row already fixes the button width. Give the label the space
                    // inside the end caps before wrapping it on narrow or large-text displays.
                    val inset = when {
                        constraints.hasFixedWidth -> 10.dp
                        compact -> 16.dp
                        else -> 22.dp
                    }.roundToPx().coerceAtMost(constraints.maxWidth / 2)
                    val content = measurable.measure(constraints.offset(horizontal = -2 * inset))
                    layout(content.width + 2 * inset, content.height) { content.placeRelative(inset, 0) }
                },
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (loading) {
                LoadingIndicator(size = 18.dp, color = tint, description = null)
                Spacer(Modifier.width(10.dp))
            } else if (icon != null) {
                Icon(icon, null, Modifier.size(18.dp), tint = tint)
                Spacer(Modifier.width(8.dp))
            }
            Text(text, style = Slate.type.button, color = tint, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}
