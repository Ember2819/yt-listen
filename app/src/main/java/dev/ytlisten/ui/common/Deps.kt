package dev.ytlisten.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.ytlisten.core.ChaptersRepository
import dev.ytlisten.core.LibraryRepository
import dev.ytlisten.core.LyricsRepository
import dev.ytlisten.core.NavidromeRepository
import dev.ytlisten.core.PlayerController
import dev.ytlisten.core.SearchRepository
import dev.ytlisten.core.SettingsRepository
import dev.ytlisten.core.UpdateManager
import dev.ytlisten.ui.preview.PreviewNavidrome
import dev.ytlisten.ui.preview.PreviewUpdateManager
import kotlinx.coroutines.flow.flowOf

/** Platform services used by the shared screens. Previews can replace them independently. */
class UiDeps(
    val settings: SettingsRepository,
    val search: SearchRepository,
    val library: LibraryRepository,
    val player: PlayerController,
    /** In-app updater (GitHub Releases). Defaults to an inert fake so previews need not pass one. */
    val updates: UpdateManager = PreviewUpdateManager(),
    /** The listener's Navidrome server. Defaults to a fake that is never signed in. */
    val navidrome: NavidromeRepository = PreviewNavidrome(),
    val lyrics: LyricsRepository = LyricsRepository { null },
    val chapters: ChaptersRepository = ChaptersRepository { flowOf(emptyList()) },
    val hasNetwork: () -> Boolean = { true },
)

val LocalDeps = staticCompositionLocalOf<UiDeps> { error("UiDeps not provided") }
val LocalApp = staticCompositionLocalOf<AppViewModel> { error("AppViewModel not provided") }
val LocalNav = staticCompositionLocalOf<NavActions> { error("NavActions not provided") }

/** Hosts with per-app volume can supply a control alongside playback. */
internal val LocalVolumeButton = staticCompositionLocalOf<(@Composable () -> Unit)?> { null }

/** Space taken at the bottom of every screen by the tab bar and mini player. */
val LocalBottomInset = compositionLocalOf<Dp> { 0.dp }

interface NavActions {
    fun openChannel(channelId: String)
    fun openPlaylist(id: Long)
    fun openSettings()
    fun openStats()
    fun openSearch()
    fun openLibrary(tab: Int)
    /** The Navidrome server's library (or the invitation to connect one). */
    fun openServer()
    fun openServerItem(item: ServerItem)
    fun back()
}

/** A ViewModel scoped to the current destination and built from [UiDeps]. */
@Composable
inline fun <reified VM : ViewModel> depsViewModel(
    key: String? = null,
    noinline create: (UiDeps, AppViewModel) -> VM,
): VM {
    val deps = LocalDeps.current
    val app = LocalApp.current
    return viewModel(key = key, factory = viewModelFactory { initializer { create(deps, app) } })
}

/** An album, artist or playlist on the Navidrome server, as a navigation target. */
enum class ServerItemKind { ALBUM, ARTIST, PLAYLIST, MIX }

data class ServerItem(val kind: ServerItemKind, val id: String)
