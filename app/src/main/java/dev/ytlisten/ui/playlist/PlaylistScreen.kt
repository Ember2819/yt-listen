package dev.ytlisten.ui.playlist

import dev.ytlisten.ui.components.rememberAppearance
import dev.ytlisten.ui.components.appear
import dev.ytlisten.ui.components.CircleStyle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ytlisten.core.Track
import dev.ytlisten.ui.common.LocalApp
import dev.ytlisten.ui.common.LocalBottomInset
import dev.ytlisten.ui.common.LocalDeps
import dev.ytlisten.ui.common.LocalNav
import dev.ytlisten.ui.common.PlaybackMarker
import dev.ytlisten.ui.common.depsViewModel
import dev.ytlisten.ui.common.formatDuration
import dev.ytlisten.ui.common.formatTotal
import dev.ytlisten.ui.common.playbackMarker
import dev.ytlisten.ui.common.plural
import dev.ytlisten.ui.common.rememberHaptics
import dev.ytlisten.ui.common.sharePlaylist
import dev.ytlisten.ui.components.Artwork
import dev.ytlisten.ui.components.PillStyle
import dev.ytlisten.ui.components.ConfirmDialog
import dev.ytlisten.ui.components.EmptyState
import dev.ytlisten.ui.components.NameDialog
import dev.ytlisten.ui.theme.Radius
import dev.ytlisten.ui.components.ScreenHeader
import dev.ytlisten.ui.components.SectionHeader
import dev.ytlisten.ui.components.SelectionBox
import dev.ytlisten.ui.components.SkeletonKind
import dev.ytlisten.ui.components.SkeletonRows
import dev.ytlisten.ui.components.PillButton
import dev.ytlisten.ui.components.CircleIconButton
import dev.ytlisten.ui.components.SlateSheet
import dev.ytlisten.ui.components.SlateTextField
import dev.ytlisten.ui.components.SwipeToRemove
import dev.ytlisten.ui.components.TrackActionsSheet
import dev.ytlisten.ui.components.TrackRow
import dev.ytlisten.ui.components.tappable
import dev.ytlisten.ui.dither.Illustration
import dev.ytlisten.ui.dither.ditherScrollEdges
import dev.ytlisten.ui.library.PlaylistArt
import dev.ytlisten.ui.theme.Slate

@Composable
fun PlaylistScreen(playlistId: Long) {
    val model = depsViewModel(key = "playlist:$playlistId") { deps, app -> PlaylistViewModel(playlistId, deps, app) }
    val state by model.state.collectAsStateWithLifecycle()
    val app = LocalApp.current
    val nav = LocalNav.current
    val context = LocalContext.current
    val player = LocalDeps.current.player
    val playing by remember(player) { playbackMarker(player.state) }.collectAsStateWithLifecycle(PlaybackMarker())
    val listState = rememberLazyListState()
    val bottom = LocalBottomInset.current
    var menu by remember { mutableStateOf<Track?>(null) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }

    val playlist = state?.playlist
    val gone = state != null && playlist == null
    LaunchedEffect(gone) { if (gone) nav.back() }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader("", onBack = nav::back) {
            if (playlist != null) {
                CircleIconButton(Icons.Rounded.Share, "Share playlist", { sharePlaylist(context, playlist.name, state?.tracks.orEmpty()) }, tint = Slate.colors.textSecondary)
                CircleIconButton(Icons.Rounded.DriveFileRenameOutline, "Rename playlist", { renaming = true }, tint = Slate.colors.textSecondary)
                CircleIconButton(Icons.Rounded.DeleteOutline, "Delete playlist", { deleting = true }, tint = Slate.colors.textSecondary)
            }
        }
        val appearance = rememberAppearance()
        LazyColumn(Modifier.fillMaxSize().ditherScrollEdges(listState), listState, PaddingValues(bottom = bottom + 8.dp)) {
            val current = state
            if (current == null || playlist == null) {
                item { SkeletonRows(SkeletonKind.Track, 6) }
                return@LazyColumn
            }
            val tracks = current.tracks
            item(key = "header") {
                Column(Modifier.padding(horizontal = 20.dp).padding(top = 4.dp)) {
                    PlaylistArt(tracks, Modifier.size(184.dp), radius = Radius.l)
                    Spacer(Modifier.height(20.dp))
                    Text(
                        playlist.name,
                        Modifier.semantics { heading() },
                        style = Slate.type.display,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val length = tracks.sumOf { it.durationSec.coerceAtLeast(0) }
                    Text(
                        plural(tracks.size, "track") + if (length > 0) " · ${formatTotal(length)}" else "",
                        Modifier.padding(top = 4.dp),
                        style = Slate.type.small,
                        color = Slate.colors.textSecondary,
                        maxLines = 1,
                    )
                    Spacer(Modifier.height(20.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        PillButton("Play", { app.playAll(tracks) }, Modifier.weight(1f), icon = Icons.Rounded.PlayArrow, enabled = tracks.isNotEmpty())
                        PillButton("Shuffle", { app.playAll(tracks, shuffle = true) }, Modifier.weight(1f), PillStyle.Secondary, Icons.Rounded.Shuffle, enabled = tracks.isNotEmpty())
                        CircleIconButton(Icons.Rounded.Add, "Add tracks", { adding = true }, style = CircleStyle.Tonal)
                    }
                }
            }
            item(key = "section") { SectionHeader("Tracks", Modifier.padding(top = 14.dp)) }
            if (tracks.isEmpty()) {
                item(key = "empty") {
                    EmptyState(
                        Illustration.Stack,
                        "This playlist is empty",
                        "Pick tracks from your library to fill it.",
                        actionLabel = "Add tracks",
                        onAction = { adding = true },
                    )
                }
            }
            items(tracks, key = { it.id }, contentType = { "track" }) { track ->
                SwipeToRemove(onRemove = { model.removeWithUndo(track) }, modifier = Modifier.animateItem().appear(appearance, track.id)) {
                    TrackRow(
                        track,
                        onClick = { app.play(tracks, tracks.indexOfFirst { it.id == track.id }) },
                        onLongClick = { menu = track },
                        onMore = { menu = track },
                        isCurrent = playing.id == track.id,
                        isPlaying = playing.playing,
                    )
                }
            }
        }
    }

    menu?.let { track ->
        TrackActionsSheet(track, onDismiss = { menu = null }, onRemoveFromPlaylist = { model.removeWithUndo(track) })
    }
    if (adding) state?.let { AddTracksSheet(it, model) { adding = false } }
    if (renaming && playlist != null) {
        NameDialog("Rename playlist", "Rename", { model.rename(it) }, { renaming = false }, initial = playlist.name)
    }
    if (deleting && playlist != null) {
        ConfirmDialog(
            "Delete “${playlist.name}”?",
            "The tracks stay in your library.",
            "Delete",
            { model.delete() },
            { deleting = false },
            danger = true,
        )
    }
}

@Composable
private fun AddTracksSheet(state: PlaylistState, model: PlaylistViewModel, onDismiss: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val haptics = rememberHaptics()
    val members = remember(state.playlist) { state.playlist?.trackIds?.toSet().orEmpty() }
    val visible = remember(state.library, query) {
        val needle = query.trim()
        if (needle.isEmpty()) state.library
        else state.library.filter { it.title.contains(needle, true) || it.channelName.contains(needle, true) }
    }
    SlateSheet(onDismiss) { close ->
        Column(Modifier.navigationBarsPadding()) {
            SectionHeader("Add tracks", count = "${members.size} in playlist", actionLabel = "Done", onAction = { close {} })
            SlateTextField(query, { query = it }, "Filter library", Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), leading = Icons.Rounded.Search, height = 44.dp)
            val list = rememberLazyListState()
            LazyColumn(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 240.dp, max = 460.dp)
                    .ditherScrollEdges(list, top = 28.dp, bottom = 28.dp, color = Slate.colors.surface),
                list,
            ) {
                if (visible.isEmpty()) {
                    item {
                        Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                            Text(
                                if (state.library.isEmpty()) "Your library is empty." else "Nothing matches.",
                                style = Slate.type.body,
                                color = Slate.colors.textSecondary,
                            )
                        }
                    }
                }
                items(visible, key = { it.id }) { track ->
                    val inside = track.id in members
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .tappable({
                                haptics.toggle(!inside)
                                if (inside) model.remove(track.id) else model.add(track.id)
                            }, scale = 0.98f, role = Role.Checkbox)
                            .padding(horizontal = 20.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Artwork(track.thumbnailUrl, Modifier.size(44.dp))
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(track.title, style = Slate.type.bodyStrong, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${track.channelName}  ·  ${formatDuration(track.durationSec)}", style = Slate.type.small, color = Slate.colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Spacer(Modifier.width(12.dp))
                        SelectionBox(inside)
                    }
                }
            }
        }
    }
}
