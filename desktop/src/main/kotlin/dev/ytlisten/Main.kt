package dev.ytlisten

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.isTraySupported
import androidx.compose.ui.window.rememberWindowState
import dev.ytlisten.data.Engine
import dev.ytlisten.media.serveMediaControls
import dev.ytlisten.tray.serveStatusNotifier
import dev.ytlisten.platform.AppLog
import dev.ytlisten.platform.DesktopProfile
import dev.ytlisten.platform.LocalPlatformContext
import dev.ytlisten.platform.dataDirectory
import dev.ytlisten.platform.macOS
import dev.ytlisten.ui.DesktopControls
import dev.ytlisten.ui.ListenApp
import dev.ytlisten.ui.LocalDesktopControls
import dev.ytlisten.ui.Shortcut
import dev.ytlisten.ui.VolumeButton
import dev.ytlisten.ui.common.LocalVolumeButton
import dev.ytlisten.ui.common.findSupportedLink
import dev.ytlisten.ui.components.installArtworkLoader
import dev.ytlisten.ui.theme.DesktopAppearance
import java.awt.Dimension
import java.awt.Frame
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.awt.event.WindowStateListener
import javax.swing.SwingUtilities
import java.awt.GraphicsEnvironment
import java.io.IOException
import java.util.concurrent.FutureTask
import javax.swing.JOptionPane
import kotlin.system.exitProcess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking

fun main(args: Array<String>) {
    val startedAt = System.nanoTime()
    System.setProperty("apple.awt.application.name", "Listen")
    System.setProperty("awt.useSystemAAFontSettings", "on")
    val link = args.firstNotNullOfOrNull { findSupportedLink(it.take(16_384)) }
    val profile = try {
        DesktopProfile.acquire(dataDirectory(), link) ?: return
    } catch (error: Exception) {
        AppLog.e("Startup", "Couldn’t open the data directory", error)
        JOptionPane.showMessageDialog(null, "Listen couldn’t open its data folder. Check that it’s writable and has free space.",
            "Listen", JOptionPane.ERROR_MESSAGE)
        return
    }
    profile.use {
        DesktopAppearance.preload()
        val engine = Engine(profile.root)
        // Both window quit and a simultaneous OS shutdown must wait for the final queue write.
        val shutdown = FutureTask {
            runBlocking {
                try {
                    profile.save(engine.player.volume)
                } catch (e: IOException) {
                    AppLog.w("Window", "Couldn’t save window preferences", e)
                } finally {
                    engine.shutdown()
                }
            }
        }
        fun finish() {
            shutdown.run()
            shutdown.get()
        }
        val hook = Thread(::finish, "listen-stop")
        Runtime.getRuntime().addShutdownHook(hook)
        try {
            engine.start()
            installArtworkLoader(profile.root)
            val controls = DesktopControls(engine.player, startedAt)
            engine.player.volume = profile.volume
            application(exitProcessOnExit = false) { ListenWindow(engine, profile, controls, link) }
        } finally {
            finish()
            runCatching { Runtime.getRuntime().removeShutdownHook(hook) }
        }
    }
    // Third-party networking libraries can keep the JVM alive after all windows have gone.
    exitProcess(0)
}

@Suppress("DEPRECATION")
@Composable
private fun ApplicationScope.ListenWindow(engine: Engine, profile: DesktopProfile, controls: DesktopControls, link: String?) {
    val screen = remember { GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds }
    val launchSize = remember { Dimension(minOf(profile.width, screen.width), minOf(profile.height, screen.height)) }
    val restoreSize = remember {
        System.getProperty("os.name") == "Linux" && profile.hasSavedSize && !profile.maximized
    }
    val state = rememberWindowState(
        placement = if (profile.maximized) WindowPlacement.Maximized else WindowPlacement.Floating,
        position = WindowPosition(Alignment.Center),
        width = launchSize.width.dp,
        height = launchSize.height.dp,
    )
    val icon = painterResource("listen/icon.png")
    val deps = remember(engine) { engine.uiDeps() }
    val player = engine.player
    var visible by remember { mutableStateOf(true) }
    var incoming by remember { mutableStateOf(link) }
    var bringForward by remember { mutableStateOf(0) }

    fun show() {
        state.isMinimized = false
        visible = true
        bringForward++
    }

    LaunchedEffect(controls) {
        controls.contentReady.await()
        if (!System.getProperty("os.name").equals("Linux", ignoreCase = true) ||
            System.getenv("DBUS_SESSION_BUS_ADDRESS").isNullOrBlank()
        ) return@LaunchedEffect
        fun onDesktop(action: () -> Unit) = SwingUtilities.invokeLater { if (isActive) action() }
        fun service(name: String, serve: suspend () -> Unit) = launch {
            try {
                serve()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AppLog.w(name, "Desktop integration unavailable", error)
            } catch (error: LinkageError) {
                AppLog.w(name, "Desktop integration unavailable", error)
            }
        }
        service("MPRIS") {
            serveMediaControls(player,
                onRaise = { onDesktop(::show) },
                onQuit = { onDesktop(::exitApplication) },
                onLink = { text -> onDesktop {
                    show()
                    findSupportedLink(text)?.let { incoming = it }
                } },
            )
        }
        if (!isTraySupported) service("Tray") {
            fun available(value: Boolean) = onDesktop {
                controls.statusNotifier = value
                // A panel restart must never strand Listen in a hidden window.
                if (!value && !visible) show()
            }
            try {
                serveStatusNotifier(player,
                    onShow = { onDesktop(::show) },
                    onQuit = { onDesktop(::exitApplication) },
                    onSync = { onDesktop { show(); controls.commands.trySend(Shortcut.Sync) } },
                    onHelp = { onDesktop { show(); controls.commands.trySend(Shortcut.Help) } },
                    onAvailability = ::available,
                )
            } finally {
                available(false)
            }
        }
    }

    LaunchedEffect(profile) {
        launch {
            snapshotFlow { state.placement to state.size }.collect { (placement, size) ->
                profile.rememberMaximized(placement == WindowPlacement.Maximized)
                if (placement == WindowPlacement.Floating && size.width.value > 0 && size.height.value > 0) {
                    profile.rememberSize(size.width.value.toInt(), size.height.value.toInt())
                }
            }
        }
        try {
            profile.launches().collect { text ->
                show()
                findSupportedLink(text)?.let { incoming = it }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            AppLog.w("Window", "Couldn’t receive further launches", error)
        }
    }

    if (isTraySupported) {
        val now by remember(player) {
            player.state.map { it.current?.title to (it.isPlaying || it.isBuffering) }.distinctUntilChanged()
        }.collectAsState(null to false)
        Tray(icon, tooltip = now.first?.take(100) ?: "Listen", onAction = { show() }, menu = {
            Item("Show Listen", onClick = { show() })
            Separator()
            Item("Previous", enabled = now.first != null, onClick = player::previous)
            Item(if (now.second) "Pause" else "Play", enabled = now.first != null, onClick = player::playPause)
            Item("Next", enabled = now.first != null, onClick = player::next)
            Separator()
            Item("Device sync", onClick = { show(); controls.commands.trySend(Shortcut.Sync) })
            Item("Keyboard shortcuts", onClick = { show(); controls.commands.trySend(Shortcut.Help) })
            Item("Quit Listen", onClick = ::exitApplication)
        })
    }
    Window(
        onCloseRequest = {
            controls.syncVisibility.update(false)
            val current = player.state.value
            if ((isTraySupported || controls.statusNotifier) && (current.isPlaying || current.isBuffering || engine.downloads.hasPending)) {
                visible = false
            } else exitApplication()
        },
        title = "Listen",
        icon = icon,
        state = state,
        visible = visible,
        onPreviewKeyEvent = { controls.previewKey(it, ::exitApplication) },
        onKeyEvent = controls::key,
    ) {
        // Window focus can move to a firewall prompt while the code is still visible.
        // Use native events so minimising or hiding cancels even with a suspended frame clock.
        DisposableEffect(window) {
            fun refresh() = controls.syncVisibility.update(
                window.isShowing && window.extendedState and Frame.ICONIFIED == 0,
            )
            val changes = object : ComponentAdapter() {
                override fun componentHidden(event: ComponentEvent) = controls.syncVisibility.update(false)
                override fun componentShown(event: ComponentEvent) = refresh()
            }
            val placement = WindowStateListener { refresh() }
            val focus = object : WindowAdapter() {
                override fun windowLostFocus(event: WindowEvent) = controls.resetHeldKeys()
            }
            window.addWindowFocusListener(focus)
            window.addComponentListener(changes)
            window.addWindowStateListener(placement)
            refresh()
            onDispose {
                window.removeWindowFocusListener(focus)
                window.removeComponentListener(changes)
                window.removeWindowStateListener(placement)
                controls.syncVisibility.update(false)
            }
        }
        LaunchedEffect(window) {
            window.minimumSize = Dimension(minOf(350, screen.width), minOf(460, screen.height))
            if (restoreSize) {
                // X11 estimates frame insets before the window manager adds its decorations.
                // Reapply the saved outer size once with real insets to avoid drift on each launch.
                controls.contentReady.await()
                if (window.isShowing && !state.isMinimized && state.placement == WindowPlacement.Floating &&
                    window.size != launchSize
                ) window.size = launchSize
            }
            if (macOS && java.awt.Desktop.isDesktopSupported()) {
                val desktop = java.awt.Desktop.getDesktop()
                if (desktop.isSupported(java.awt.Desktop.Action.APP_QUIT_HANDLER)) {
                    desktop.setQuitHandler { _, response -> response.cancelQuit(); exitApplication() }
                }
                if (desktop.isSupported(java.awt.Desktop.Action.APP_EVENT_REOPENED)) {
                    desktop.addAppEventListener(java.awt.desktop.AppReopenedListener { show() })
                }
            }
        }
        LaunchedEffect(bringForward) {
            if (bringForward > 0) {
                // The focus owner is Compose’s content pane. Requesting focus on the frame steals its keys.
                window.toFront()
            }
        }
        CompositionLocalProvider(
            LocalPlatformContext provides engine.app,
            LocalDesktopControls provides controls,
            LocalVolumeButton provides { VolumeButton() },
        ) {
            ListenApp(deps, sharedText = incoming, onSharedTextConsumed = { incoming = null })
        }
    }
}
