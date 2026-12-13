package dev.ytlisten.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.ytlisten.ui.common.rememberHaptics
import dev.ytlisten.ui.theme.LocalReduceMotion
import dev.ytlisten.ui.theme.Motion
import dev.ytlisten.ui.theme.Slate

private data class Destination(val label: String, val icon: ImageVector, val selectedIcon: ImageVector)

private val destinations = listOf(
    Destination("Home", Icons.Outlined.Home, Icons.Rounded.Home),
    Destination("Search", Icons.Outlined.Search, Icons.Rounded.Search),
    Destination("Library", Icons.Outlined.LibraryMusic, Icons.Rounded.LibraryMusic),
    Destination("Settings", Icons.Outlined.Settings, Icons.Rounded.Settings),
)

private val Disc = 48.dp
private val Rim = 8.dp

/**
 * The floating navigation: a detached capsule of round buttons. A filled disc travels to the
 * selected one, stretching on the way, and opens into a short capsule that names it.
 */
@Composable
fun FloatingNav(selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val side = dockSideInset(maxWidth)
        NavCapsule(selected, onSelect, maxWidth - side * 2, Modifier.align(Alignment.Center))
    }
}

@Composable
private fun NavCapsule(selected: Int, onSelect: (Int) -> Unit, width: Dp, modifier: Modifier) {
    val colors = Slate.colors
    val haptics = rememberHaptics()
    val density = LocalDensity.current
    val still = LocalReduceMotion.current
    val labelStyle = Slate.type.monoSmall.copy(fontSize = Slate.type.overline.fontSize)
    val measurer = rememberTextMeasurer()
    val labels = remember(density, labelStyle, measurer) {
        destinations.map { with(density) { measurer.measure(it.label.uppercase(), labelStyle, maxLines = 1).size.width.toDp() } }
    }

    // Where every button belongs once things have settled.
    val inner = width - Rim * 2
    val wanted = labels[selected] + 18.dp
    val room = inner - Disc * destinations.size
    val extra = if (wanted <= room) wanted else 0.dp
    val gap = (room - extra) / (destinations.size - 1)
    val widths = destinations.indices.map { if (it == selected) Disc + extra else Disc }
    val starts = widths.runningFold(Rim) { x, w -> x + w + gap }.dropLast(1)

    // The disc's leading edge runs ahead of its trailing one, so it stretches as it travels.
    val history = remember { intArrayOf(selected, 1) }
    if (history[0] != selected) {
        history[1] = if (selected > history[0]) 1 else 0
        history[0] = selected
    }
    val forward = history[1] == 1
    val lead: AnimationSpec<Dp> = if (still) snap() else spring(dampingRatio = 0.78f, stiffness = 620f)
    val trail: AnimationSpec<Dp> = if (still) snap() else spring(dampingRatio = 0.86f, stiffness = 300f)
    val settle: AnimationSpec<Dp> = if (still) snap() else Motion.snappy()
    val left by animateDpAsState(starts[selected], if (forward) trail else lead, label = "discLeft")
    val right by animateDpAsState(starts[selected] + widths[selected], if (forward) lead else trail, label = "discRight")

    Box(
        modifier
            .width(width)
            .height(Dock.NavHeight)
            .clip(CircleShape)
            .background(colors.raised)
            .border(1.dp, colors.hairlineStrong, CircleShape)
            // The gaps between buttons belong to the capsule, not to the list underneath.
            .pointerInput(Unit) { detectTapGestures { } }
            .selectableGroup(),
    ) {
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .offset(x = left)
                .size((right - left).coerceAtLeast(Disc * 0.8f), Disc)
                .clip(CircleShape)
                .background(colors.accent),
        )
        destinations.forEachIndexed { index, destination ->
            val active = index == selected
            val x by animateDpAsState(starts[index], settle, label = "navX")
            val w by animateDpAsState(widths[index], settle, label = "navWidth")
            val tint by animateColorAsState(if (active) colors.onAccent else colors.textSecondary, label = "navTint")
            val press = {
                haptics.tick()
                onSelect(index)
            }
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .offset(x = x)
                    .size(w.coerceAtLeast(Disc), Disc)
                    .clip(CircleShape)
                    .tappable(press, scale = 0.86f)
                    .clearAndSetSemantics {
                        contentDescription = destination.label
                        role = Role.Tab
                        this.selected = active
                        onClick {
                            press()
                            true
                        }
                    },
            ) {
                Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                    // A newly selected icon pops in with a quarter spin.
                    val pop = remember { Animatable(1f) }
                    var seen by remember { mutableStateOf(active) }
                    LaunchedEffect(active) {
                        if (active && !seen && !still) {
                            pop.snapTo(0f)
                            pop.animateTo(1f, Motion.springy())
                        }
                        seen = active
                    }
                    Box(Modifier.size(Disc), contentAlignment = Alignment.Center) {
                        Icon(
                            if (active) destination.selectedIcon else destination.icon,
                            null,
                            Modifier.size(22.dp).graphicsLayer {
                                val p = pop.value
                                rotationZ = (1f - p) * -90f
                                scaleX = 0.55f + 0.45f * p
                                scaleY = 0.55f + 0.45f * p
                            },
                            tint = tint,
                        )
                    }
                    if (active && extra > 0.dp) {
                        Text(
                            destination.label.uppercase(),
                            Modifier.padding(end = 2.dp).graphicsLayer {
                                alpha = (((w - Disc) / extra - 0.4f) / 0.6f).coerceIn(0f, 1f)
                            },
                            style = labelStyle,
                            color = colors.onAccent,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
}
