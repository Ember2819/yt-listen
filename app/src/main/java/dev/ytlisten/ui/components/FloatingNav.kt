package dev.ytlisten.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import dev.ytlisten.ui.theme.Motion
import dev.ytlisten.ui.theme.Slate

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

/** Fixed tab targets keep labels readable and avoid remeasuring the row on every animation frame. */
@Composable
fun FloatingNav(selected: Int, onSelect: (Int) -> Unit, hasServer: Boolean, modifier: Modifier = Modifier) {
    val colors = Slate.colors
    val haptics = rememberHaptics()
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val side = dockSideInset(maxWidth)
        val tabs = if (hasServer) connectedTabs else standardTabs
        val labelWidth = (maxWidth - side * 2) / tabs.size / LocalDensity.current.fontScale
        Row(
            Modifier.align(Alignment.Center).width(maxWidth - side * 2).height(Dock.NavHeight).selectableGroup(),
        ) {
            for (index in tabs) key(index) {
                val destination = destinations[index]
                val active = index == selected
                val tint by animateColorAsState(if (active) colors.accent else colors.textSecondary, tween(160), label = "tabTint")
                val lift = animateFloatAsState(if (active) 1f else 0f, Motion.snappy(), label = "tabLift")
                Column(
                    Modifier.weight(1f).fillMaxSize().clip(RoundedCornerShape(16.dp))
                        .selectable(active, role = Role.Tab) { haptics.tick(); onSelect(index) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        if (active) destination.selectedIcon else destination.icon,
                        null,
                        Modifier.size(25.dp).graphicsLayer {
                            translationY = -2.dp.toPx() * lift.value
                            scaleX = 1f + 0.08f * lift.value
                            scaleY = scaleX
                        },
                        tint = tint,
                    )
                    Text(
                        if (labelWidth < 60.dp && index == SERVER_TAB) "Server" else destination.label, Modifier.padding(top = 3.dp),
                        style = Slate.type.small.copy(fontSize = if (labelWidth < 68.dp) 11.sp else 12.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium),
                        color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
