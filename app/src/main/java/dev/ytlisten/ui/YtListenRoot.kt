package dev.ytlisten.ui

import android.Manifest
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import dev.ytlisten.core.AppContainer
import dev.ytlisten.core.Settings
import dev.ytlisten.ui.common.AppViewModel
import dev.ytlisten.ui.common.LocalApp
import dev.ytlisten.ui.common.LocalBottomInset
import dev.ytlisten.ui.common.LocalDeps
import dev.ytlisten.ui.common.LocalNav
import dev.ytlisten.ui.common.NavActions
import dev.ytlisten.ui.common.NotificationPermission
import dev.ytlisten.ui.common.ServerItem
import dev.ytlisten.ui.common.UiDeps
import dev.ytlisten.ui.common.attempt
import dev.ytlisten.ui.common.toUiDeps
import dev.ytlisten.ui.components.Dock
import dev.ytlisten.ui.components.DockBackdrop
import dev.ytlisten.ui.components.DockScrollState
import dev.ytlisten.ui.components.FloatingNav
import dev.ytlisten.ui.components.OverlayScaffold
import dev.ytlisten.ui.components.PillButton
import dev.ytlisten.ui.components.PillStyle
import dev.ytlisten.ui.components.SlateSheet
import dev.ytlisten.ui.components.ToastHost
import dev.ytlisten.ui.components.ToastState
import dev.ytlisten.ui.dither.DitherIllustration
import dev.ytlisten.ui.dither.Illustration
import dev.ytlisten.ui.player.MiniPlayerHeight
import dev.ytlisten.ui.player.PlayerHost
import dev.ytlisten.ui.player.PlayerOverlay
import dev.ytlisten.ui.player.PlayerSheetState
import dev.ytlisten.ui.player.rememberPlayerSheetState
import dev.ytlisten.ui.share.SharedLinkSheet
import dev.ytlisten.ui.server.ConnectServerSheet
import dev.ytlisten.ui.server.ServerStatus
import dev.ytlisten.ui.theme.LocalReduceMotion
import dev.ytlisten.ui.theme.LocalVisualizerEnabled
import dev.ytlisten.ui.theme.LocalWallpaper
import dev.ytlisten.ui.theme.Motion
import dev.ytlisten.ui.theme.Slate
import dev.ytlisten.ui.theme.SlateTheme
import dev.ytlisten.ui.theme.WallpaperBackground
import dev.ytlisten.ui.theme.rememberWallpaper
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull

/** How long a widget's "open Now playing" waits for a cold start to restore the queue. */
private const val OPEN_PLAYER_WAIT_MS = 5_000L

/** Entry composable. */
@Composable
fun YtListenRoot(
    container: AppContainer,
    sharedText: String? = null,
    onSharedTextConsumed: () -> Unit = {},
    updatesRequest: String? = null,
    onUpdatesRequestRouted: (String) -> Unit = {},
    openPlayer: Boolean = false,
    onOpenPlayerConsumed: () -> Unit = {},
) {
    val deps = remember(container) { container.toUiDeps() }
    ListenApp(deps, sharedText, onSharedTextConsumed, updatesRequest, onUpdatesRequestRouted, openPlayer = openPlayer, onOpenPlayerConsumed = onOpenPlayerConsumed)
}

/** The whole app over any [UiDeps], real or fake. */
@Composable
fun ListenApp(
    deps: UiDeps,
    sharedText: String? = null,
    onSharedTextConsumed: () -> Unit = {},
    updatesRequest: String? = null,
    onUpdatesRequestRouted: (String) -> Unit = {},
    /** Debug/demo only: a route to open first, and whether to open the player over it. */
    startRoute: Any? = null,
    startExpanded: Boolean = false,
    /** Show Now playing as soon as there's a track (the home screen widget asks for this). */
    openPlayer: Boolean = false,
    onOpenPlayerConsumed: () -> Unit = {},
) {
    val stored by remember(deps) { deps.settings.settings }
        .collectAsStateWithLifecycle(if (LocalInspectionMode.current) Settings() else null)
    // They're a frame or so away: YtListenApp starts reading them before there is a window. Drawing with the defaults
    // meanwhile would compose the whole app twice, the first time in the wrong colours.
    val settings = stored ?: return
    SlateTheme(
        mode = settings.themeMode,
        palette = settings.palette,
        ditherIntensity = settings.ditherIntensity,
        ditherAccents = settings.ditherAccents,
    ) {
        val app: AppViewModel = viewModel(factory = viewModelFactory { initializer { AppViewModel(deps) } })
        val context = LocalContext.current.applicationContext
        LaunchedEffect(app) {
            attempt { app.wallpaper.load(context) }.onFailure { app.message("Couldn’t load your wallpaper") }
        }
        val wallpaper = rememberWallpaper(app.wallpaper, settings.wallpaperStyle, settings.wallpaperBlur)
        CompositionLocalProvider(
            LocalDeps provides deps,
            LocalApp provides app,
            LocalWallpaper provides wallpaper,
            LocalVisualizerEnabled provides settings.visualizer,
        ) {
            Shell(sharedText, onSharedTextConsumed, updatesRequest, onUpdatesRequestRouted, startRoute, startExpanded, openPlayer, onOpenPlayerConsumed)
        }
    }
}

@Composable
private fun Shell(
    sharedText: String?,
    onSharedTextConsumed: () -> Unit,
    updatesRequest: String?,
    onUpdatesRequestRouted: (String) -> Unit,
    startRoute: Any?,
    startExpanded: Boolean,
    openPlayer: Boolean,
    onOpenPlayerConsumed: () -> Unit,
) {
    val deps = LocalDeps.current
    val app = LocalApp.current
    val controller = rememberNavController()
    val sheet = rememberPlayerSheetState()
    val playerOverlay = rememberSaveable { mutableStateOf(PlayerOverlay.None) }
    val focus = LocalFocusManager.current
    val colors = Slate.colors
    val server by app.serverStatus.collectAsStateWithLifecycle()
    var connecting by rememberSaveable { mutableStateOf(false) }
    val nav = remember(controller, sheet, app) {
        object : NavActions {
            override fun openChannel(channelId: String) {
                sheet.collapse()
                focus.clearFocus()
                val top = controller.currentBackStackEntry
                val showing = top != null && top.destination.hasRoute<ChannelRoute>() && top.toRoute<ChannelRoute>().id == channelId
                if (!showing) controller.navigate(ChannelRoute(channelId))
            }

            override fun openPlaylist(id: Long) = controller.navigate(PlaylistRoute(id))

            override fun openSettings() {
                controller.switchTab(3)
            }

            override fun openStats() {
                controller.navigate(StatsRoute) { launchSingleTop = true }
            }

            override fun openSearch() {
                controller.switchTab(1)
                app.searchFocus.value += 1
            }

            override fun openLibrary(tab: Int) {
                app.libraryTab.value = tab
                controller.switchTab(2)
            }

            override fun openServer() {
                sheet.collapse()
                if (app.serverStatus.value is ServerStatus.Connected) controller.switchTab(SERVER_TAB)
                else connecting = true
            }

            override fun openServerItem(item: ServerItem) {
                sheet.collapse()
                focus.clearFocus()
                controller.navigate(ServerItemRoute(item.kind.name, item.id))
            }

            override fun back() {
                controller.popBackStack()
            }
        }
    }

    // Which tab is lit: the last tab root visited, so pushed screens keep their parent lit.
    val entry by controller.currentBackStackEntryAsState()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val rootTab = entry?.destination?.let(::tabIndexOf)
    LaunchedEffect(entry) {
        if (rootTab != null) tab = rootTab
        else if (entry?.destination?.hasRoute<ServerItemRoute>() == true) tab = SERVER_TAB
    }
    LaunchedEffect(server) {
        if (server == ServerStatus.None) {
            // Forget saved album, mix and search state before a different account can sign in.
            controller.popBackStack(ServerRoute, inclusive = true)
            controller.clearBackStack(ServerRoute)
        }
    }

    // Tapping the "update available" notification lands on Settings → Updates.
    val graphReady = entry != null
    LaunchedEffect(updatesRequest, graphReady) {
        if (updatesRequest != null && graphReady) {
            playerOverlay.value = PlayerOverlay.None
            sheet.collapse()
            focus.clearFocus()
            if (controller.currentDestination?.hasRoute<SettingsRoute>() != true) {
                nav.openSettings()
                // Switching tabs can restore Listening stats on top of Settings.
                controller.popBackStack(SettingsRoute, inclusive = false)
            }
            val settings = controller.currentBackStackEntry ?: return@LaunchedEffect
            if (!settings.destination.hasRoute<SettingsRoute>()) return@LaunchedEffect
            settings.requestUpdatesFocus(updatesRequest)
            onUpdatesRequestRouted(updatesRequest)
        }
    }

    LaunchedEffect(graphReady) {
        if (!graphReady) return@LaunchedEffect
        when (startRoute) {
            null, HomeRoute -> Unit
            SearchRoute -> nav.openSearch()
            LibraryRoute -> nav.openLibrary(0)
            SettingsRoute -> nav.openSettings()
            else -> controller.navigate(startRoute)
        }
        if (startExpanded) {
            delay(400)
            sheet.expand()
        }
    }

    LaunchedEffect(sharedText) {
        if (!sharedText.isNullOrBlank()) {
            sheet.collapse()
            app.openLink(sharedText)
            onSharedTextConsumed()
        }
    }

    val playerState = deps.player.state
    val hasPlayer by remember(playerState) { playerState.map { it.current != null } }
        .collectAsStateWithLifecycle(remember(playerState) { playerState.value.current != null })

    // With nothing to play there is no sheet to be open (the tab bar must not stay tucked away).
    LaunchedEffect(hasPlayer) { if (!hasPlayer && sheet.expanded) sheet.collapse() }

    // Tapping the home screen widget opens Now playing. A cold start restores the queue a moment after the UI
    // is up, so wait a little for a track; if none comes, just stay where the app opened.
    LaunchedEffect(openPlayer, graphReady) {
        if (!openPlayer || !graphReady) return@LaunchedEffect
        val ready = withTimeoutOrNull(OPEN_PLAYER_WAIT_MS) { snapshotFlow { hasPlayer }.first { it } } == true
        focus.clearFocus()
        if (ready) sheet.expand()
        onOpenPlayerConsumed()
    }

    val density = LocalDensity.current
    val reduceMotion = LocalReduceMotion.current
    val navigationInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val ime = WindowInsets.ime
    val imeOpen by remember(ime, density) { derivedStateOf { ime.getBottom(density) > 0 } }
    val docked = app.dockedBars > 0

    // The dock, from the screen edge up: system bar, gap, nav, gap, mini player.
    val navBottom = navigationInset + Dock.BottomGap
    val navTravel = Dock.NavHeight + Dock.Gap
    val miniBottom = navBottom + navTravel
    // Not animated: every screen reads it while composing, so each step would recompose the whole app.
    val bottomInset = navBottom + Dock.NavHeight + Dock.Clearance + if (hasPlayer) Dock.Gap + MiniPlayerHeight else 0.dp

    val dock = remember(density) { DockScrollState(with(density) { 32.dp.toPx() }) }
    LaunchedEffect(entry?.id) { dock.show() }
    // Someone exploring by touch should not have controls move away under them.
    val exploring = rememberTouchExploration()
    val navWanted = !imeOpen && (!dock.hidden || docked || exploring)
    val navShown = animateFloatAsState(
        if (navWanted) 1f else 0f,
        if (reduceMotion) snap() else Motion.gentle(),
        label = "navShown",
    )
    val restingMiniBottomPx = with(density) { miniBottom.toPx() }
    val navBottomPx = with(density) { navBottom.toPx() }
    val navTravelPx = with(density) { navTravel.toPx() }
    // The nav has to clear the screen edge, not just move down by its own height.
    val navHidePx = navBottomPx + with(density) { (Dock.NavHeight + 4.dp).toPx() }

    CompositionLocalProvider(LocalNav provides nav) {
        Box(Modifier.fillMaxSize().background(colors.bg)) {
            LocalWallpaper.current?.let { WallpaperBackground(it) }
            OverlayScaffold(
                // Above sheets and modals, so a message is never hidden by what caused it.
                foreground = { blocked ->
                    Toasts(
                        app.toasts, sheet, miniBottom, navTravel, hasPlayer, blocked,
                        onOpenQueue = { playerOverlay.value = PlayerOverlay.Queue },
                        navShown = { navShown.value },
                    )
                },
            ) {
                CompositionLocalProvider(LocalBottomInset provides bottomInset) {
                    ListenNavHost(controller, Modifier.fillMaxSize().nestedScroll(dock.connection))
                }
                // Solid up to just above the topmost floating control (the mini player, or the nav).
                // An action bar sits one gap higher still and carries the dissolve itself.
                RisingDockBackdrop(
                    height = bottomInset - Dock.Clearance + Dock.Lip,
                    ramp = if (docked) 0.dp else Dock.Ramp,
                    Modifier.align(Alignment.BottomCenter).graphicsLayer {
                        translationY = (1f - navShown.value) * navTravelPx
                    },
                )
                PlayerHost(
                    sheet,
                    dockBottom = { navBottomPx + navShown.value * navTravelPx },
                    restingDockBottom = restingMiniBottomPx,
                    overlayState = playerOverlay,
                )
                FloatingNav(
                    selected = tab,
                    hasServer = server is ServerStatus.Connected,
                    onSelect = { index ->
                        focus.clearFocus()
                        dock.show()
                        if (index == tab) {
                            // Back to the tab's root first; a tap there goes to the top.
                            if (!controller.popToTab(index)) app.reselected.tryEmit(index)
                        } else {
                            tab = index
                            controller.switchTab(index)
                        }
                    },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = navBottom)
                        .graphicsLayer {
                            val opening = if (hasPlayer) (sheet.progress * 1.6f).coerceAtMost(1f) else 0f
                            translationY = maxOf(1f - navShown.value, opening) * navHidePx
                        }
                        .then(if (sheet.expanded || imeOpen) Modifier.clearAndSetSemantics {} else Modifier),
                )
                SharedLinkSheet()
                if (connecting) ConnectServerSheet({ connecting = false }) { controller.switchTab(SERVER_TAB) }
                NotificationPrompt()
            }
        }
    }
}

/** The dock's backdrop, following the mini player up and down. */
@Composable
private fun RisingDockBackdrop(height: Dp, ramp: Dp, modifier: Modifier = Modifier) {
    val shown by animateDpAsState(height, Motion.gentle(), label = "dockBackdrop")
    DockBackdrop(shown.coerceAtLeast(0.dp), ramp, modifier)
}

/** Where messages appear: above the dock, or at the top while a sheet or modal owns the bottom. */
@Composable
private fun BoxScope.Toasts(
    state: ToastState,
    sheet: PlayerSheetState,
    miniBottom: Dp,
    navTravel: Dp,
    hasPlayer: Boolean,
    blocked: Boolean,
    onOpenQueue: () -> Unit,
    navShown: () -> Float,
) {
    if (blocked) {
        ToastHost(state, Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 8.dp), onOpenQueue)
        return
    }
    val app = LocalApp.current
    val ime = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
    val navigation = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val above = (if (hasPlayer) MiniPlayerHeight + Dock.Gap else 0.dp) + if (app.dockedBars > 0) 72.dp else 0.dp
    val resting = if (sheet.expanded) navigation + 112.dp else miniBottom + above
    val raised = ime > 0.dp && ime + 10.dp > resting
    val bottom by animateDpAsState(if (raised) ime + 10.dp else resting, Motion.gentle(), label = "toastBottom")
    ToastHost(
        state,
        Modifier
            .align(Alignment.BottomCenter)
            .padding(bottom = bottom.coerceAtLeast(0.dp))
            // Follows the dock down when the nav tucks itself away.
            .graphicsLayer { translationY = if (sheet.expanded || raised) 0f else (1f - navShown()) * navTravel.toPx() },
        onOpenQueue = onOpenQueue,
    )
}

@Composable
private fun rememberTouchExploration(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    var exploring by remember { mutableStateOf(manager?.isTouchExplorationEnabled == true) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { exploring = it }
        manager?.addTouchExplorationStateChangeListener(listener)
        onDispose { manager?.removeTouchExplorationStateChangeListener(listener) }
    }
    return exploring
}

/** Explains why notifications matter the first time something is added or played. */
@Composable
private fun NotificationPrompt() {
    val app = LocalApp.current
    val context = LocalContext.current
    val wanted by app.wantsNotifications.collectAsStateWithLifecycle()
    var visible by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    LaunchedEffect(wanted) {
        if (!wanted) return@LaunchedEffect
        if (NotificationPermission.relevant && !NotificationPermission.granted(context) && !NotificationPermission.asked(context)) {
            visible = true
        }
        app.notificationsHandled()
    }
    if (!visible) return

    fun done() {
        NotificationPermission.markAsked(context)
        visible = false
    }
    SlateSheet(::done) { close ->
        Column(
            Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 24.dp).padding(top = 8.dp, bottom = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            DitherIllustration(Illustration.Wave, size = 104.dp)
            Spacer(Modifier.height(18.dp))
            Text("Controls where you need them", style = Slate.type.headline, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            Text(
                "Allow notifications to pause and skip from the lock screen and to follow downloads while the app is closed.",
                style = Slate.type.body,
                color = Slate.colors.textSecondary,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            Spacer(Modifier.height(22.dp))
            PillButton("Allow notifications", {
                launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                NotificationPermission.markAsked(context)
                close { done() }
            }, Modifier.fillMaxWidth())
            PillButton("Not now", { close { done() } }, Modifier.fillMaxWidth().padding(top = 6.dp), PillStyle.Ghost)
        }
    }
}
