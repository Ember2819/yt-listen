package dev.ytlisten.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ytlisten.ui.common.rememberHaptics
import dev.ytlisten.ui.theme.Slate

/** A one-physical-pixel divider. */
@Composable
fun Hairline(modifier: Modifier = Modifier, color: Color = Slate.colors.hairline) {
    val px = with(LocalDensity.current) { 1.toDp() }
    Box(modifier.fillMaxWidth().height(px).background(color))
}

@Composable
fun Overline(text: String, modifier: Modifier = Modifier, color: Color = Slate.colors.textTertiary) {
    Text(text.uppercase(), modifier, color = color, style = Slate.type.overline, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
fun SectionHeader(
    label: String,
    modifier: Modifier = Modifier,
    count: String? = null,
    actionLabel: String? = null,
    onAction: () -> Unit = {},
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 44.dp).padding(start = 20.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Overline(label, Modifier.semantics { heading() }, Slate.colors.textSecondary)
        if (count != null) {
            Spacer(Modifier.width(10.dp))
            Overline(count)
        }
        Box(Modifier.weight(1f).padding(start = 14.dp, end = if (actionLabel == null) 12.dp else 6.dp)) { Hairline() }
        if (actionLabel != null) {
            PillButton(actionLabel, onAction, style = PillStyle.Ghost, compact = true)
        }
    }
}

@Composable
fun ScreenHeader(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    large: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .heightIn(min = 64.dp)
            .padding(start = if (onBack != null) 12.dp else 20.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            CircleIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back", onBack, style = CircleStyle.Tonal)
            Spacer(Modifier.width(10.dp))
        }
        Text(
            title,
            Modifier.weight(1f).semantics { heading() },
            style = if (large) Slate.type.display else Slate.type.headline,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        actions()
    }
}

@Composable
fun Chip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
) {
    val colors = Slate.colors
    val haptics = rememberHaptics()
    val source = remember { MutableInteractionSource() }
    val background by animateColorAsState(if (selected) colors.accent else Color.Transparent, label = "chipBg")
    val border by animateColorAsState(if (selected) colors.accent else colors.hairlineStrong, label = "chipBorder")
    val content by animateColorAsState(if (selected) colors.onAccent else colors.textSecondary, label = "chipText")
    Box(
        modifier
            .heightIn(min = MinTouch)
            .selectable(selected, source, indication = null, role = Role.Tab) {
                haptics.tick()
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier
                .pressScale(source, 0.94f)
                .height(36.dp)
                .clip(CircleShape)
                .background(background)
                .border(Dp.Hairline, border, CircleShape)
                .indication(source, LocalIndication.current)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Icon(icon, null, Modifier.size(16.dp), tint = content)
                Spacer(Modifier.width(6.dp))
            }
            Text(text, style = Slate.type.button, color = content, maxLines = 1)
        }
    }
}

@Composable
fun SlateTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    leading: ImageVector? = null,
    focusRequester: FocusRequester? = null,
    imeAction: ImeAction = ImeAction.Done,
    onSubmit: () -> Unit = {},
    onFocus: (Boolean) -> Unit = {},
    height: Dp = 48.dp,
) {
    val colors = Slate.colors
    var focused by remember { mutableStateOf(false) }
    val border by animateColorAsState(if (focused) colors.textTertiary else colors.hairline, label = "fieldBorder")
    val shape = CircleShape
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged {
                focused = it.isFocused
                onFocus(it.isFocused)
            }
            .semantics { contentDescription = placeholder },
        singleLine = true,
        textStyle = Slate.type.body.copy(color = colors.text),
        cursorBrush = SolidColor(colors.accent),
        keyboardOptions = KeyboardOptions(imeAction = imeAction),
        keyboardActions = KeyboardActions(onAny = { onSubmit() }),
        decorationBox = { inner ->
            Row(
                Modifier
                    .height(height)
                    .clip(shape)
                    .background(colors.surface)
                    .border(Dp.Hairline, border, shape)
                    .padding(start = 18.dp, end = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (leading != null) {
                    Icon(leading, null, Modifier.size(19.dp), tint = colors.textTertiary)
                    Spacer(Modifier.width(10.dp))
                }
                Box(Modifier.weight(1f)) {
                    if (value.isEmpty()) {
                        Text(placeholder, style = Slate.type.body, color = colors.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    inner()
                }
                if (value.isNotEmpty()) {
                    CircleIconButton(Icons.Rounded.Close, "Clear text", { onValueChange("") }, tint = colors.textSecondary, size = CircleSize.S)
                } else {
                    Spacer(Modifier.width(12.dp))
                }
            }
        },
    )
}
