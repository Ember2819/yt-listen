package dev.ytlisten.ui.server

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ytlisten.core.VideoItem
import dev.ytlisten.ui.common.LocalApp
import dev.ytlisten.ui.common.LocalBottomInset
import dev.ytlisten.ui.common.LocalDeps
import dev.ytlisten.ui.common.LocalNav
import dev.ytlisten.ui.common.PlaybackMarker
import dev.ytlisten.ui.common.ServerItem
import dev.ytlisten.ui.common.ServerItemKind
import dev.ytlisten.ui.common.asStreamTrack
import dev.ytlisten.ui.common.depsViewModel
import dev.ytlisten.ui.common.formatTotal
import dev.ytlisten.ui.common.playbackMarker
import dev.ytlisten.ui.common.plural
import dev.ytlisten.ui.components.Artwork
import dev.ytlisten.ui.components.CircleIconButton
import dev.ytlisten.ui.components.EmptyState
import dev.ytlisten.ui.components.ErrorState
import dev.ytlisten.ui.components.NameDialog
import dev.ytlisten.ui.theme.Radius
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import dev.ytlisten.ui.components.PillButton
import dev.ytlisten.ui.components.PillStyle
import dev.ytlisten.ui.components.ScreenHeader
import dev.ytlisten.ui.components.SectionHeader
import dev.ytlisten.ui.components.SkeletonKind
import dev.ytlisten.ui.components.SkeletonRows
import dev.ytlisten.ui.components.VideoActionsSheet
import dev.ytlisten.ui.dither.Illustration
import dev.ytlisten.ui.dither.ditherScrollEdges
import dev.ytlisten.ui.theme.Slate

/** Songs from a server album, artist, playlist or generated mix. */
@Composable
fun ServerItemScreen(item: ServerItem) {
    val model = depsViewModel(key = "server:${item.kind}:${item.id}") { deps, app -> ServerItemViewModel(item, deps, app) }
    val app = LocalApp.current
    val nav = LocalNav.current
    val player = LocalDeps.current.player
    val playing by remember(player) { playbackMarker(player.state) }.collectAsStateWithLifecycle(PlaybackMarker())
    val listState = rememberLazyListState()
    val bottom = LocalBottomInset.current
    var menu by remember(model.accountUnavailable) { mutableStateOf<VideoItem?>(null) }
    val mix = model.mix
    val state = model.state
    val readySongs = (state as? Load.Ready)?.value?.songs.orEmpty()
    val tracks = remember(readySongs) { readySongs.map { it.asStreamTrack() } }
    var naming by rememberSaveable { mutableStateOf(false) }
    if (naming && mix != null && state is Load.Ready) {
        NameDialog("Save to Navidrome", "Save", model::save, { naming = false },
            initial = mix.title, hint = "Creates a new playlist on your server with these songs in this order.")
    }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(if (mix != null) "Made for you" else "", onBack = nav::back) {
            if (mix != null) {
                CircleIconButton(Icons.Rounded.Refresh, "Generate another mix", model::load,
                    enabled = !model.accountUnavailable && !model.saving && state !is Load.Loading)
            }
        }
        LazyColumn(Modifier.fillMaxSize().ditherScrollEdges(listState), listState, PaddingValues(bottom = bottom + 8.dp)) {
            when (state) {
                Load.Loading -> item { SkeletonRows(SkeletonKind.Track, 8) }
                is Load.Failed -> item {
                    if (model.accountUnavailable) {
                        ErrorState(state.message, onRetry = null, title = "Server account unavailable")
                    } else {
                        ErrorState(state.message, model::load, title = "Couldn't reach the server")
                    }
                }
                is Load.Ready -> {
                    val collection = state.value
                    val songs = collection.songs
                    item(key = "header") {
                        Column(Modifier.padding(horizontal = 20.dp).padding(top = 4.dp)) {
                            val shape = if (item.kind == ServerItemKind.ARTIST) CircleShape else RoundedCornerShape(Radius.l)
                            if (mix != null) MixArt(mix, Modifier.size(184.dp))
                            else Artwork(collection.coverUrl, Modifier.size(184.dp), shape)
                            Spacer(Modifier.height(20.dp))
                            Text(
                                collection.name,
                                Modifier.semantics { heading() },
                                style = Slate.type.display,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val length = songs.sumOf { it.durationSec.coerceAtLeast(0) }
                            val meta = buildList {
                                if (collection.subtitle.isNotBlank()) add(collection.subtitle)
                                add(plural(songs.size, "song") + if (length > 0) " · ${formatTotal(length)}" else "")
                            }
                            meta.forEachIndexed { i, line ->
                                Text(
                                    line,
                                    Modifier.padding(top = if (i == 0) 4.dp else 0.dp),
                                    style = Slate.type.small,
                                    color = Slate.colors.textSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Spacer(Modifier.height(20.dp))
                            if (tracks.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                PillButton("Play", { app.play(tracks) }, Modifier.weight(1f), icon = Icons.Rounded.PlayArrow)
                                if (mix != null) {
                                    val saved = model.savedName != null
                                    PillButton(if (saved) "Saved" else "Save", { naming = true }, Modifier.weight(1f),
                                        PillStyle.Secondary, if (saved) Icons.Rounded.Check else Icons.AutoMirrored.Rounded.PlaylistAdd,
                                        enabled = !saved, loading = model.saving)
                                } else PillButton(
                                    "Shuffle", { app.play(tracks, shuffle = true) }, Modifier.weight(1f), PillStyle.Secondary, Icons.Rounded.Shuffle,
                                )
                            }
                        }
                    }
                    if (collection.albums.isNotEmpty()) {
                        item(key = "albumsHeader") { SectionHeader("Albums", Modifier.padding(top = 10.dp), count = "${collection.albums.size}") }
                        albumGrid(collection.albums, showArtist = false) { nav.openServerItem(ServerItem(ServerItemKind.ALBUM, it.id)) }
                    }
                    item(key = "songsHeader") { SectionHeader("Songs", Modifier.padding(top = 10.dp)) }
                    if (songs.isEmpty()) {
                        item(key = "empty") { EmptyState(Illustration.Stack, "No songs", mix?.empty ?: "There's nothing to play here yet.") }
                    }
                    itemsIndexed(songs, key = { index, song -> "$index:${song.id}" }) { index, song ->
                        ServerSongRow(
                            song,
                            onClick = { app.play(tracks, index) },
                            onMore = { menu = song },
                            isCurrent = playing.id == song.id,
                            isPlaying = playing.playing,
                            number = if (item.kind == ServerItemKind.ALBUM) index + 1 else null,
                        )
                    }
                }
            }
        }
    }
    menu?.let { VideoActionsSheet(it, onDismiss = { menu = null }, showChannelAction = false) }
}
