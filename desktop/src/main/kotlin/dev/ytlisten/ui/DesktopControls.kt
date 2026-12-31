package dev.ytlisten.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import dev.ytlisten.platform.LocalPlatformContext
import dev.ytlisten.platform.macOS
import dev.ytlisten.playback.DesktopPlayer
import dev.ytlisten.ui.common.ClipboardMemory
import dev.ytlisten.ui.common.LocalApp
import dev.ytlisten.ui.common.sharedLinks
import dev.ytlisten.ui.components.CircleIconButton
import dev.ytlisten.ui.components.CircleSize
import dev.ytlisten.ui.components.LocalOverlayHost
import dev.ytlisten.ui.components.OverlayHostState
import dev.ytlisten.ui.components.PillButton
import dev.ytlisten.ui.components.PillStyle
import dev.ytlisten.ui.components.SeekBar
import dev.ytlisten.ui.components.SlateSheet
import dev.ytlisten.ui.settings.DeviceSyncSheet
import dev.ytlisten.ui.settings.SyncVisibility
import kotlinx.coroutines.CompletableDeferred
import dev.ytlisten.ui.theme.Slate
import kotlinx.coroutines.channels.Channel
import kotlin.math.roundToInt

internal enum class Shortcut { Home, Search, Library, Settings, Server, Player, Sync, Volume, Help, Mute, Louder, Quieter }

internal class DesktopControls(val player: DesktopPlayer, val startedAt: Long) {
    var statusNotifier by mutableStateOf(false)
    val syncVisibility = SyncVisibility(false)
    val contentReady = CompletableDeferred<Unit>()
    val commands = Channel<Shortcut>(Channel.BUFFERED)
    private var audibleVolume = 1f

    fun toggleMute() {
        if (player.volume > 0f) {
            audibleVolume = player.volume
            player.volume = 0f
        } else player.volume = audibleVolume
    }

    private var editor: Any? = null
    private var holdingSpace = false
    var overlays: OverlayHostState? = null

    fun editing(field: Any, focused: Boolean) {
        if (focused) editor = field else if (field === editor) editor = null
    }

    fun resetHeldKeys() {
        holdingSpace = false
    }

    private fun seekBy(delta: Long) {
        player.seekTo((player.state.value.positionMs + delta).coerceAtLeast(0L))
    }

    /** Space controls playback even if a mouse click left focus on a track or a transport button.
     * Text entry and modal controls retain their usual keyboard behaviour. */
    fun previewKey(event: KeyEvent, quit: () -> Unit): Boolean {
        if (event.key == Key.Q && (event.isCtrlPressed || macOS && event.isMetaPressed) && !event.isAltPressed) {
            if (event.type == KeyEventType.KeyDown) quit()
            return true
        }
        if (event.key != Key.Spacebar) return false
        if (event.type == KeyEventType.KeyUp && holdingSpace) {
            holdingSpace = false
            return true
        }
        if (event.type != KeyEventType.KeyDown || event.isAltPressed || event.isCtrlPressed || event.isMetaPressed ||
            editor != null || overlays?.blocking == true
        ) return false
        if (!holdingSpace) player.playPause()
        holdingSpace = true
        return true
    }

    /** Remaining shortcuts run after the focused field or button has handled the key. */
    fun key(event: KeyEvent): Boolean {
        if (event.type != KeyEventType.KeyDown || event.isAltPressed) return false
        if (event.isCtrlPressed || (macOS && event.isMetaPressed)) {
            when (event.key) {
                Key.One -> commands.trySend(Shortcut.Home)
                Key.Two, Key.F -> commands.trySend(Shortcut.Search)
                Key.Three -> commands.trySend(Shortcut.Library)
                Key.Four, Key.Comma -> commands.trySend(Shortcut.Settings)
                Key.Five -> commands.trySend(Shortcut.Server)
                Key.P -> commands.trySend(Shortcut.Player)
                Key.D -> commands.trySend(Shortcut.Sync)
                Key.M -> commands.trySend(Shortcut.Mute)
                Key.Equals, Key.Plus, Key.NumPadAdd, Key.DirectionUp -> commands.trySend(Shortcut.Louder)
                Key.Minus, Key.NumPadSubtract, Key.DirectionDown -> commands.trySend(Shortcut.Quieter)
                Key.DirectionLeft, Key.DirectionRight -> {
                    if (editor != null || overlays?.blocking == true) return false
                    val forward = event.key == Key.DirectionRight
                    if (event.isShiftPressed) seekBy(if (forward) 10_000 else -10_000)
                    else if (forward) player.next() else player.previous()
                }
                else -> return false
            }
        } else when (event.key) {
            Key.F1 -> commands.trySend(Shortcut.Help)
            Key.MediaPrevious -> player.previous()
            Key.MediaNext -> player.next()
            Key.MediaRewind -> player.seekTo((player.state.value.positionMs - 10_000).coerceAtLeast(0))
            Key.MediaFastForward -> player.seekTo(player.state.value.positionMs + 10_000)
            Key.MediaPlay -> player.setPlaying(true)
            Key.MediaPause -> player.setPlaying(false)
            Key.MediaStop -> player.stopPlayback()
            Key.MediaPlayPause -> player.playPause()
            else -> return false
        }
        return true
    }
}

internal val LocalDesktopControls = staticCompositionLocalOf<DesktopControls> { error("Missing desktop controls") }

@Composable
internal fun keepDockVisible() = true

@Composable
internal fun VolumeButton() {
    val controls = LocalDesktopControls.current
    val level by controls.player.volumeChanges.collectAsState()
    CircleIconButton(
        when {
            level == 0f -> Icons.AutoMirrored.Rounded.VolumeOff
            level < 0.5f -> Icons.AutoMirrored.Rounded.VolumeDown
            else -> Icons.AutoMirrored.Rounded.VolumeUp
        },
        "Volume, ${percent(level)}", { controls.commands.trySend(Shortcut.Volume) }, size = CircleSize.S,
    )
}

private fun percent(level: Float) = "${(level * 100).roundToInt()}%"

@Composable
internal fun PlatformEffects(onTab: (Int) -> Unit, onPlayer: () -> Unit) {
    val app = LocalApp.current
    val controls = LocalDesktopControls.current
    val player = controls.player
    val overlay = LocalOverlayHost.current
    DisposableEffect(controls, overlay) {
        controls.overlays = overlay
        onDispose { controls.overlays = null }
    }
    val openTab by rememberUpdatedState(onTab)
    val togglePlayer by rememberUpdatedState(onPlayer)
    val context = LocalPlatformContext.current
    var panel by remember { mutableStateOf<Shortcut?>(null) }
    val share by sharedLinks.collectAsState()
    LaunchedEffect(controls) {
        withFrameNanos { }
        controls.contentReady.complete(Unit)
        if (System.getenv("LISTEN_STARTUP_TRACE") == "1") {
            println("Listen first content ${(System.nanoTime() - controls.startedAt) / 1_000_000} ms")
        }
        for (action in controls.commands) {
            if (action == Shortcut.Mute || action == Shortcut.Louder || action == Shortcut.Quieter) {
                if (action == Shortcut.Mute) controls.toggleMute()
                else player.volume += if (action == Shortcut.Louder) 0.05f else -0.05f
                if (panel != Shortcut.Volume) app.message("Volume ${percent(player.volume)}")
                continue
            }
            if (overlay.blocking) continue
            when (action) {
                Shortcut.Home -> openTab(0)
                Shortcut.Search -> openTab(1)
                Shortcut.Library -> openTab(2)
                Shortcut.Settings -> openTab(3)
                Shortcut.Server -> openTab(SERVER_TAB)
                Shortcut.Player -> togglePlayer()
                else -> panel = action
            }
        }
    }
    LaunchedEffect(player) { player.errors.collect { app.message(it) } }
    when (panel) {
        Shortcut.Sync -> DeviceSyncSheet { panel = null }
        Shortcut.Volume -> SlateSheet({ panel = null }) { close ->
            val current by player.volumeChanges.collectAsState()
            var preview by remember { mutableStateOf<Float?>(null) }
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Volume", Modifier.weight(1f), style = Slate.type.headline)
                    Text(percent(preview ?: current), style = Slate.type.monoSmall, color = Slate.colors.textSecondary)
                }
                SeekBar({ current }, { player.volume = it }, "Volume", Modifier.fillMaxWidth(), onScrub = {
                    preview = it
                    if (it != null) player.volume = it
                })
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PillButton(if (current == 0f) "Unmute" else "Mute", controls::toggleMute, Modifier.weight(1f), PillStyle.Ghost)
                    PillButton("Done", { close { panel = null } }, Modifier.weight(1f))
                }
            }
        }
        Shortcut.Help -> ShortcutSheet { panel = null }
        else -> Unit
    }
    share?.let { item ->
        SlateSheet({ sharedLinks.value = null }) { close ->
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(item.title, style = Slate.type.headline, maxLines = 2)
                SelectionContainer(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    Text(item.text, style = Slate.type.body, color = Slate.colors.textSecondary)
                }
                PillButton("Copy to clipboard", {
                    if (ClipboardMemory.copy(context, item.title, item.text)) {
                        close { sharedLinks.value = null }
                        app.message("Copied to clipboard")
                    } else app.message("Couldn’t access the clipboard")
                }, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun ShortcutSheet(dismiss: () -> Unit) {
    val mod = if (macOS) "⌘" else "Ctrl"
    SlateSheet(dismiss) { close ->
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("Keyboard shortcuts", style = Slate.type.headline)
            for ((action, keys) in listOf(
                "Home, Search, Library, Settings" to "$mod + 1–4",
                "Server" to "$mod + 5",
                "Search" to "$mod + F",
                "Device sync" to "$mod + D",
                "Now playing" to "$mod + P",
                "Play or pause" to "Space",
                "Previous or next" to "$mod + ← / →",
                "Seek 10 seconds" to "$mod + Shift + ← / →",
                "Volume" to "$mod + − / +",
                "Mute or unmute" to "$mod + M",
                "Move queue item" to "Alt + ↑ / ↓",
                "Remove queue item" to "Delete",
                "Back" to "Esc",
                "Keyboard shortcuts" to "F1",
                "Quit Listen" to "$mod + Q",
            )) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(action, Modifier.weight(1f), style = Slate.type.body)
                    Text(keys, style = Slate.type.monoSmall, color = Slate.colors.textSecondary)
                }
            }
            Text("Right-click a track to see its actions.", style = Slate.type.small, color = Slate.colors.textSecondary)
            PillButton("Done", { close(dismiss) }, Modifier.fillMaxWidth())
        }
    }
}
