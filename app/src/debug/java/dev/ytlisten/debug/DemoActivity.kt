package dev.ytlisten.debug

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.ytlisten.core.AudioSpectrum
import dev.ytlisten.core.ColorPalette
import dev.ytlisten.core.Settings
import dev.ytlisten.core.ThemeMode
import dev.ytlisten.ui.ChannelRoute
import dev.ytlisten.ui.HomeRoute
import dev.ytlisten.ui.LibraryRoute
import dev.ytlisten.ui.ListenApp
import dev.ytlisten.ui.PlaylistRoute
import dev.ytlisten.ui.SearchRoute
import dev.ytlisten.ui.SettingsRoute
import dev.ytlisten.ui.StatsRoute
import dev.ytlisten.ui.common.asStreamTrack
import dev.ytlisten.ui.preview.FakeContainer
import dev.ytlisten.ui.preview.SampleData

/**
 * DEBUG ONLY: the whole UI over sample data, no network or engine, with a synthetic spectrum feeding
 * the visualizer. For screenshots and design review:
 *
 *   adb shell am start -n dev.ytlisten.debug/dev.ytlisten.debug.DemoActivity \
 *     --es screen <home|search|library|settings|stats|channel|x|playlist|player|empty> \
 *     [--es theme <system|light|dark|black>] [--es palette <SLATE|GRAPHITE|...>] [--ez dither true]
 */
class DemoActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        val screen = intent.getStringExtra("screen") ?: "home"
        val theme = when (intent.getStringExtra("theme")) {
            "light" -> ThemeMode.LIGHT
            "black" -> ThemeMode.BLACK
            "system" -> ThemeMode.SYSTEM
            else -> ThemeMode.DARK
        }
        val palette = intent.getStringExtra("palette")?.let { name -> ColorPalette.entries.firstOrNull { it.name == name } } ?: ColorPalette.SLATE
        val settings = Settings(themeMode = theme, palette = palette, ditherAccents = intent.getBooleanExtra("dither", false))
        val deps = FakeContainer.create(this, empty = screen == "empty", settings = settings)
        if (screen == "live") {
            // An evening of a livestream, eight minutes behind it.
            deps.player.playQueue(listOf(SampleData.livestream.asStreamTrack()))
            deps.player.seekTo(3_120_000)
        }
        val route: Any = when (screen) {
            "search" -> SearchRoute
            "library" -> LibraryRoute
            "settings", "sync", "sync-code" -> SettingsRoute
            "stats" -> StatsRoute
            "channel" -> ChannelRoute("UCslowharbour000000000001")
            "x" -> ChannelRoute("x-slowharbour")
            "playlist" -> PlaylistRoute(1)
            else -> HomeRoute
        }
        setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                dev.ytlisten.ui.settings.LocalSyncDemo provides screen.takeIf { it == "sync" || it == "sync-code" },
            ) { ListenApp(deps, startRoute = route, startExpanded = screen == "player" || screen == "live") }
        }
    }

    // Only while this screen is showing, so the real app in the same process hears real audio.
    override fun onStart() {
        super.onStart()
        AudioSpectrum.simulated = true
    }

    override fun onStop() {
        AudioSpectrum.simulated = false
        super.onStop()
    }
}
