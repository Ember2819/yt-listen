package dev.ytlisten.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ytlisten.ui.SERVER_TAB
import dev.ytlisten.ui.common.rememberHaptics
import dev.ytlisten.ui.theme.LocalReduceMotion
import dev.ytlisten.ui.theme.Motion
import dev.ytlisten.ui.theme.Slate
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

private data class Destination(val label: String, val icon: ImageVector, val selectedIcon: ImageVector)

private val destinations = listOf(
    Destination("Home", Icons.Outlined.Home, Icons.Rounded.Home),
    Destination("Search", Icons.Outlined.Search, Icons.Rounded.Search),
    Destination("Library", Icons.Outlined.LibraryMusic, Icons.Rounded.LibraryMusic),
    Destination("Settings", Icons.Outlined.Settings, Icons.Rounded.Settings),
    Destination("Navidrome", Icons.Outlined.Dns, Icons.Rounded.Dns),
)
private val standardTabs = listOf(0, 1, 2, 3)
private val connectedTabs = listOf(0, 1, 2, SERVER_TAB, 3)

/** The lit pill behind the active icon. */
private val PillWidth = 58.dp
private val PillHeight = 32.dp
private val IconSize = 24.dp

/** The leading edge of the pill sets off first and the trailing edge follows, so it stretches as it travels. */
private fun leadSpring() = spring<Float>(dampingRatio = 0.78f, stiffness = 620f)
private fun trailSpring() = spring<Float>(dampingRatio = 0.86f, stiffness = Spring.StiffnessLow)

/**
 * Labelled tabs over the dock backdrop. The active tab sits on an accent-washed pill that slides,
 * stretching, from tab to tab. Fixed tab targets keep labels readable and avoid remeasuring the row
 * on every animation frame.
 */
@Composable
fun FloatingNav(selected: Int, onSelect: (Int) -> Unit, hasServer: Boolean, modifier: Modifier = Modifier) {
    val colors = Slate.colors
    val haptics = rememberHaptics()
    val still = LocalReduceMotion.current
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val side = dockSideInset(maxWidth)
        val tabs = if (hasServer) connectedTabs else standardTabs
        val rowWidth = maxWidth - side * 2
        val labelWidth = rowWidth / tabs.size / LocalDensity.current.fontScale
        val slot = tabs.indexOf(selected)

        // Pill edges in tab slots: 0 is the left edge of the first tab's pill.
        val left = remember { Animatable(slot.coerceAtLeast(0).toFloat()) }
        val right = remember { Animatable(slot.coerceAtLeast(0).toFloat()) }
        LaunchedEffect(slot, still) {
            if (slot < 0) return@LaunchedEffect
            val target = slot.toFloat()
            if (still) {
                left.snapTo(target)
                right.snapTo(target)
                return@LaunchedEffect
            }
            val forward = target > left.value
            coroutineScope {
                launch { left.animateTo(target, if (forward) trailSpring() else leadSpring()) }
                launch { right.animateTo(target, if (forward) leadSpring() else trailSpring()) }
            }
        }
        val pillAlpha by animateFloatAsState(if (slot >= 0) 1f else 0f, tween(160), label = "pillAlpha")
        var pressedSlot by remember { mutableIntStateOf(-1) }
        val squeeze by animateFloatAsState(
            if (pressedSlot == slot && slot >= 0 && !still) 0.9f else 1f,
            Motion.press(),
            label = "pillSqueeze",
        )

        Row(
            Modifier
                .align(Alignment.Center)
                .width(rowWidth)
                .height(Dock.NavHeight)
                .drawBehind {
                    if (pillAlpha <= 0f) return@drawBehind
                    val tab = size.width / tabs.size
                    val pill = Size(minOf(PillWidth.toPx(), tab - 6.dp.toPx()), PillHeight.toPx())
                    val start = left.value * tab + (tab - pill.width) / 2f
                    val end = right.value * tab + (tab + pill.width) / 2f
                    val width = (end - start) * squeeze
                    val x = (start + end - width) / 2f
                    val top = IconTop.toPx() - (pill.height - IconSize.toPx()) / 2f
                    val height = pill.height * (0.94f + 0.06f * squeeze)
                    drawRoundRect(
                        colors.accentWash,
                        Offset(x, top + (pill.height - height) / 2f),
                        Size(width, height),
                        CornerRadius(height / 2f),
                        alpha = pillAlpha,
                    )
                }
                .selectableGroup(),
        ) {
            tabs.forEachIndexed { position, index ->
                key(index) {
                    val destination = destinations[index]
                    val active = index == selected
                    val source = remember { MutableInteractionSource() }
                    val pressed by source.collectIsPressedAsState()
                    LaunchedEffect(pressed) {
                        if (pressed) pressedSlot = position
                        else if (pressedSlot == position) pressedSlot = -1
                    }
                    val iconTint by animateColorAsState(if (active) colors.accent else colors.textSecondary, tween(180), label = "tabIcon")
                    val labelTint by animateColorAsState(if (active) colors.text else colors.textSecondary, tween(180), label = "tabLabel")
                    val give by animateFloatAsState(if (pressed && !still) 0.86f else 1f, Motion.press(), label = "tabPress")
                    Column(
                        Modifier
                            .weight(1f)
                            .fillMaxSize()
                            .selectable(active, source, indication = null, role = Role.Tab) {
                                haptics.tick()
                                onSelect(index)
                            },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Top,
                    ) {
                        Box(Modifier.padding(top = IconTop).size(IconSize), contentAlignment = Alignment.Center) {
                            Icon(
                                if (active) destination.selectedIcon else destination.icon,
                                null,
                                Modifier.fillMaxSize().graphicsLayer {
                                    scaleX = give
                                    scaleY = give
                                },
                                tint = iconTint,
                            )
                        }
                        Text(
                            if (labelWidth < 60.dp && index == SERVER_TAB) "Server" else destination.label,
                            Modifier.padding(top = 8.dp),
                            style = Slate.type.small.copy(
                                fontSize = if (labelWidth < 68.dp) 11.sp else 12.sp,
                                lineHeight = 14.sp,
                                letterSpacing = 0.1.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            color = labelTint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/** Where the icon sits in the nav's height; the pill is centred on it. */
private val IconTop = 9.dp
