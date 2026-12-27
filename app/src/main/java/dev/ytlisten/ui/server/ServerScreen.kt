package dev.ytlisten.ui.server

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ytlisten.core.AlbumSort
import dev.ytlisten.core.ServerAlbum
import dev.ytlisten.core.ServerMix
import dev.ytlisten.core.VideoItem
import dev.ytlisten.ui.SERVER_TAB
import dev.ytlisten.ui.common.LocalApp
import dev.ytlisten.ui.common.LocalBottomInset
import dev.ytlisten.ui.common.LocalDeps
import dev.ytlisten.ui.common.LocalNav
import dev.ytlisten.ui.common.OnNearEnd
import dev.ytlisten.ui.common.OnReselect
import dev.ytlisten.ui.common.PlaybackMarker
import dev.ytlisten.ui.common.ServerItem
import dev.ytlisten.ui.common.ServerItemKind
import dev.ytlisten.ui.common.asStreamTrack
import dev.ytlisten.ui.common.depsViewModel
import dev.ytlisten.ui.common.formatTotal
import dev.ytlisten.ui.common.playbackMarker
import dev.ytlisten.ui.common.plural
import dev.ytlisten.ui.components.Artwork
import dev.ytlisten.ui.components.ChannelRow
import dev.ytlisten.ui.components.Chip
import dev.ytlisten.ui.components.CircleIconButton
import dev.ytlisten.ui.components.EmptyState
import dev.ytlisten.ui.components.ErrorState
import dev.ytlisten.ui.components.InlineError
import dev.ytlisten.ui.components.LoadingIndicator
import dev.ytlisten.ui.components.ScreenHeader
import dev.ytlisten.ui.components.SectionHeader
import dev.ytlisten.ui.components.SegmentedTabs
import dev.ytlisten.ui.components.SkeletonKind
import dev.ytlisten.ui.components.SkeletonRows
import dev.ytlisten.ui.components.SlateTextField
import dev.ytlisten.ui.components.VideoActionsSheet
import dev.ytlisten.ui.components.tappable
import dev.ytlisten.ui.dither.Illustration
import dev.ytlisten.ui.dither.ditherScrollEdges
import dev.ytlisten.ui.theme.Slate

private val sections = ServerSection.entries.map { it.label }

/** The listener's Navidrome tab. Sign-in is handled by the app shell. */
@Composable
fun ServerScreen() {
    val model = depsViewModel { deps, app -> ServerViewModel(deps, app) }
    val status = model.status
    Column(Modifier.fillMaxSize()) {
        val connected = status as? ServerStatus.Connected
        ScreenHeader("Navidrome", large = true) {
            if (connected != null) {
                CircleIconButton(Icons.Rounded.Refresh, "Reload", model::refresh, tint = Slate.colors.textSecondary)
                CircleIconButton(Icons.Rounded.Shuffle, "Shuffle songs from the server", model::shuffleAll, enabled = !model.shuffling)
            }
        }
        when (status) {
            ServerStatus.Unknown -> SkeletonRows(SkeletonKind.Track, 6, Modifier.padding(top = 12.dp))
            ServerStatus.None -> Unit
            is ServerStatus.Connected -> key(model.accountVersion) { ServerLibrary(model) }
        }
    }
}

@Composable
private fun ServerLibrary(model: ServerViewModel) {
    val focus = LocalFocusManager.current
    var menu by remember { mutableStateOf<VideoItem?>(null) }
    Column(Modifier.fillMaxSize()) {
        SlateTextField(
            model.query,
            model::onQueryChange,
            "Search your server",
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp),
            leading = Icons.Rounded.Search,
            imeAction = ImeAction.Search,
            onSubmit = { focus.clearFocus() },
            height = 46.dp,
        )
        val searching = model.query.isNotBlank()
        AnimatedContent(searching, transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(90)) }, label = "serverMode") { showSearch ->
            if (showSearch) {
                SearchResults(model) { menu = it }
            } else {
                Column(Modifier.fillMaxSize()) {
                    SegmentedTabs(sections, model.section.ordinal, { model.selectSection(ServerSection.entries[it]) })
                    when (model.section) {
                        ServerSection.MIXES -> MixesSection(model)
                        ServerSection.ALBUMS -> AlbumsSection(model)
                        ServerSection.ARTISTS -> ArtistsSection(model)
                        ServerSection.PLAYLISTS -> PlaylistsSection(model)
                    }
                }
            }
        }
    }
    menu?.let { VideoActionsSheet(it, onDismiss = { menu = null }, showChannelAction = false) }
}

@Composable
private fun ServerList(content: LazyListScope.() -> Unit) {
    val state = rememberLazyListState()
    OnReselect(SERVER_TAB) { state.animateScrollToItem(0) }
    val bottom = LocalBottomInset.current
    LazyColumn(Modifier.fillMaxSize().ditherScrollEdges(state), state, PaddingValues(bottom = bottom + 8.dp), content = content)
}

/** Shows [load] once ready; meanwhile skeleton rows, or the error with a retry. */
private fun <T> LazyListScope.loaded(load: Load<T>, kind: SkeletonKind, retry: () -> Unit, content: LazyListScope.(T) -> Unit) {
    when (load) {
        Load.Loading -> item(key = "loading") { SkeletonRows(kind, 6, Modifier.padding(top = 8.dp)) }
        is Load.Failed -> item(key = "error") { ErrorState(load.message, retry, title = "Couldn't reach the server") }
        is Load.Ready -> content(load.value)
    }
}

@Composable
private fun MixesSection(model: ServerViewModel) {
    val nav = LocalNav.current
    ServerList {
        item { SectionHeader("Made for you", Modifier.padding(top = 8.dp)) }
        items(ServerMix.entries.chunked(2)) { row ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { kind ->
                    MixTile(kind, Modifier.weight(1f)) {
                        nav.openServerItem(ServerItem(ServerItemKind.MIX, kind.name))
                    }
                }
            }
        }
        item {
            SectionHeader(model.sort.label, Modifier.padding(top = 10.dp), actionLabel = "Albums",
                onAction = { model.selectSection(ServerSection.ALBUMS) })
        }
        loaded(model.albums, SkeletonKind.Track, model::loadAlbums) { albums ->
            albumGrid(albums.take(4)) { nav.openServerItem(ServerItem(ServerItemKind.ALBUM, it.id)) }
            if (albums.isEmpty()) item { EmptyState(Illustration.Disc, "No albums yet", "New albums will appear here.") }
        }
    }
}

@Composable
private fun AlbumsSection(model: ServerViewModel) {
    val nav = LocalNav.current
    val state = rememberLazyListState()
    OnReselect(SERVER_TAB) { state.animateScrollToItem(0) }
    val bottom = LocalBottomInset.current
    val albums = (model.albums as? Load.Ready)?.value.orEmpty()
    OnNearEnd(state, albums.size) { if (model.albumPageError == null) model.loadMoreAlbums() }
    LazyColumn(Modifier.fillMaxSize().ditherScrollEdges(state), state, PaddingValues(bottom = bottom + 8.dp)) {
        item(key = "sort") {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AlbumSort.entries.forEach { sort -> Chip(sort.label, model.sort == sort, { model.selectSort(sort) }) }
            }
        }
        loaded(model.albums, SkeletonKind.Track, model::loadAlbums) { list ->
            if (list.isEmpty()) {
                item(key = "empty") { EmptyState(Illustration.Disc, "No albums here", "Albums show up once the server has scanned some music.") }
            }
            albumGrid(list) { nav.openServerItem(ServerItem(ServerItemKind.ALBUM, it.id)) }
            if (list.isNotEmpty() && !model.albumsEnded) {
                item(key = "more") {
                    val error = model.albumPageError
                    if (error != null) {
                        InlineError(error, model::loadMoreAlbums)
                    } else {
                        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.Center) { LoadingIndicator(size = 28.dp) }
                    }
                }
            }
        }
    }
}

/** Albums two to a row. */
fun LazyListScope.albumGrid(albums: List<ServerAlbum>, showArtist: Boolean = true, onOpen: (ServerAlbum) -> Unit) {
    items(albums.chunked(2), key = { row -> "albums:" + row.joinToString(",") { it.id } }) { row ->
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            row.forEach { album -> AlbumTile(album, { onOpen(album) }, Modifier.weight(1f), showArtist) }
            if (row.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
private fun ArtistsSection(model: ServerViewModel) {
    val nav = LocalNav.current
    ServerList {
        loaded(model.artists, SkeletonKind.Channel, model::loadArtists) { list ->
            if (list.isEmpty()) item(key = "empty") { EmptyState(Illustration.Disc, "No artists here", "Artists show up once the server has scanned some music.") }
            items(list, key = { it.id }) { artist ->
                ChannelRow(artist.name, artist.coverUrl, plural(artist.albumCount, "album"), { nav.openServerItem(ServerItem(ServerItemKind.ARTIST, artist.id)) })
            }
        }
    }
}

@Composable
private fun PlaylistsSection(model: ServerViewModel) {
    val nav = LocalNav.current
    ServerList {
        loaded(model.playlists, SkeletonKind.Track, model::loadPlaylists) { list ->
            if (list.isEmpty()) item(key = "empty") {
                EmptyState(Illustration.Stack, "No playlists yet", "Save a mix to listen to it here and on your other devices.",
                    actionLabel = "Browse mixes", onAction = { model.selectSection(ServerSection.MIXES) })
            }
            items(list, key = { it.id }) { playlist ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .tappable({ nav.openServerItem(ServerItem(ServerItemKind.PLAYLIST, playlist.id)) }, scale = 0.98f)
                        .padding(horizontal = 20.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Artwork(playlist.coverUrl, Modifier.size(52.dp))
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(playlist.name, style = Slate.type.bodyStrong, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val length = if (playlist.durationSec > 0) " · ${formatTotal(playlist.durationSec)}" else ""
                        Text(plural(playlist.songCount, "song") + length, style = Slate.type.small, color = Slate.colors.textSecondary, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchResults(model: ServerViewModel, onMenu: (VideoItem) -> Unit) {
    val app = LocalApp.current
    val nav = LocalNav.current
    val player = LocalDeps.current.player
    val playing by remember(player) { playbackMarker(player.state) }.collectAsStateWithLifecycle(PlaybackMarker())
    ServerList {
        loaded(model.results, SkeletonKind.Track, model::retrySearch) { results ->
            if (results.isEmpty) {
                item(key = "none") { EmptyState(Illustration.Search, "Nothing found", "No songs, albums or artists on the server match that.") }
                return@loaded
            }
            if (results.artists.isNotEmpty()) {
                item(key = "artistsHeader") { SectionHeader("Artists") }
                items(results.artists, key = { "artist:" + it.id }) { artist ->
                    ChannelRow(artist.name, artist.coverUrl, plural(artist.albumCount, "album"), { nav.openServerItem(ServerItem(ServerItemKind.ARTIST, artist.id)) })
                }
            }
            if (results.albums.isNotEmpty()) {
                item(key = "albumsHeader") { SectionHeader("Albums") }
                albumGrid(results.albums) { nav.openServerItem(ServerItem(ServerItemKind.ALBUM, it.id)) }
            }
            if (results.songs.isNotEmpty()) {
                item(key = "songsHeader") { SectionHeader("Songs") }
                val tracks = results.songs.map { it.asStreamTrack() }
                itemsIndexed(results.songs, key = { _, song -> "song:" + song.id }) { index, song ->
                    ServerSongRow(
                        song,
                        onClick = { app.play(tracks, index) },
                        onMore = { onMenu(song) },
                        isCurrent = playing.id == song.id,
                        isPlaying = playing.playing,
                    )
                }
            }
        }
    }
}
