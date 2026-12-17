package dev.ytlisten.ui.preview

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import dev.ytlisten.ui.ListenApp
import dev.ytlisten.ui.channel.ChannelScreen
import dev.ytlisten.ui.common.AppViewModel
import dev.ytlisten.ui.common.LocalApp
import dev.ytlisten.ui.common.LocalBottomInset
import dev.ytlisten.ui.common.LocalDeps
import dev.ytlisten.ui.common.LocalNav
import dev.ytlisten.ui.common.NavActions
import dev.ytlisten.ui.common.UiDeps
import dev.ytlisten.ui.components.AddButton
import dev.ytlisten.ui.components.OverlayScaffold
import dev.ytlisten.ui.dither.DitherIllustration
import dev.ytlisten.ui.dither.DitherProgressBar
import dev.ytlisten.ui.dither.Illustration
import dev.ytlisten.ui.home.HomeScreen
import dev.ytlisten.ui.library.LibraryScreen
import dev.ytlisten.ui.player.PlayerHost
import dev.ytlisten.ui.player.PlayerSheetState
import dev.ytlisten.ui.playlist.PlaylistScreen
import dev.ytlisten.ui.search.SearchScreen
import dev.ytlisten.ui.settings.SettingsScreen
import dev.ytlisten.ui.theme.Slate
import dev.ytlisten.ui.theme.SlateTheme
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalDensity

private object NoNavigation : NavActions {
    override fun openChannel(channelId: String) = Unit
    override fun openPlaylist(id: Long) = Unit
    override fun openSettings() = Unit
    override fun openStats() = Unit
    override fun openSearch() = Unit
    override fun openLibrary(tab: Int) = Unit
    override fun openServer() = Unit
    override fun openServerItem(item: dev.ytlisten.ui.common.ServerItem) = Unit
    override fun back() = Unit
}

/** Everything a screen expects from the shell, backed by fakes. */
@Composable
private fun PreviewHost(deps: UiDeps = remember { FakeContainer.create() }, content: @Composable () -> Unit) {
    val owner = remember {
        object : ViewModelStoreOwner {
            override val viewModelStore = ViewModelStore()
        }
    }
    SlateTheme {
        CompositionLocalProvider(
            LocalViewModelStoreOwner provides owner,
            LocalDeps provides deps,
            LocalApp provides remember(deps) { AppViewModel(deps) },
            LocalNav provides NoNavigation,
            LocalBottomInset provides 0.dp,
        ) {
            OverlayScaffold(Modifier.background(Slate.colors.bg)) { content() }
        }
    }
}

private const val PHONE = "spec:width=411dp,height=891dp,dpi=420"

@Preview(device = PHONE, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun AppPreview() = ListenApp(remember { FakeContainer.create() })

@Preview(device = PHONE, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun HomePreview() = PreviewHost { HomeScreen() }

@Preview(device = PHONE, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Composable
private fun HomeLightPreview() = PreviewHost { HomeScreen() }

@Preview(device = PHONE, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun HomeEmptyPreview() = PreviewHost(remember { FakeContainer.create(empty = true) }) { HomeScreen() }

@Preview(device = PHONE, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun SearchPreview() = PreviewHost { SearchScreen() }

@Preview(device = PHONE, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun ChannelPreview() = PreviewHost { ChannelScreen(SampleData.channels.first().id) }

@Preview(device = PHONE, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun LibraryPreview() = PreviewHost { LibraryScreen() }

@Preview(device = PHONE, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun PlaylistPreview() = PreviewHost { PlaylistScreen(1) }

@Preview(device = PHONE, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun SettingsPreview() = PreviewHost { SettingsScreen() }

@Composable
private fun PlayerPreviewContent(expanded: Boolean) {
    val scope = rememberCoroutineScope()
    val sheet = remember { PlayerSheetState(expanded, scope) {} }
    val dock = with(LocalDensity.current) { 84.dp.toPx() }
    PlayerHost(sheet, { dock }, dock)
}

@Preview(device = PHONE, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun NowPlayingPreview() = PreviewHost { PlayerPreviewContent(true) }

@Preview(device = PHONE, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun MiniPlayerPreview() = PreviewHost { PlayerPreviewContent(false) }

@Preview(widthDp = 360, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun DitherKitPreview() = SlateTheme {
    Column(Modifier.background(Slate.colors.bg).padding(24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Illustration.entries.forEach { DitherIllustration(it) }
        DitherProgressBar({ 0.6f })
        AddButton(false, {})
        AddButton(true, {})
    }
}
