@file:OptIn(ExperimentalMaterial3Api::class)

package dev.ytlisten.ui.home

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ytlisten.core.Track
import dev.ytlisten.ui.common.LocalApp
import dev.ytlisten.ui.common.LocalBottomInset
import dev.ytlisten.ui.common.LocalDeps
import dev.ytlisten.ui.common.LocalNav
import dev.ytlisten.ui.common.OnReselect
import dev.ytlisten.ui.common.PlaybackMarker
import dev.ytlisten.ui.common.depsViewModel
import dev.ytlisten.ui.common.formatTotal
import dev.ytlisten.ui.common.playbackMarker
import dev.ytlisten.ui.common.plural
import dev.ytlisten.ui.common.rememberHaptics
import dev.ytlisten.ui.components.Artwork
import dev.ytlisten.ui.components.Avatar
import dev.ytlisten.ui.components.CircleIconButton
import dev.ytlisten.ui.components.EmptyState
import dev.ytlisten.ui.components.Equalizer
import dev.ytlisten.ui.components.PillButton
import dev.ytlisten.ui.components.PillStyle
import dev.ytlisten.ui.components.ResumeBar
import dev.ytlisten.ui.components.SkeletonKind
import dev.ytlisten.ui.components.SkeletonRows
import dev.ytlisten.ui.components.TrackActionsSheet
import dev.ytlisten.ui.components.TrackRow
import dev.ytlisten.ui.components.tappable
import dev.ytlisten.ui.dither.Illustration
import dev.ytlisten.ui.dither.ditherScrollEdges
import dev.ytlisten.ui.dither.ditherShelfEdges
import dev.ytlisten.ui.library.PlaylistArt
import dev.ytlisten.ui.theme.Radius
import dev.ytlisten.ui.theme.Slate
import java.util.Calendar

private enum class Filter(val label: String) {
    All("All"), Favourites("Favourites"), Playlists("Playlists"), Offline("Offline")
}

@Composable
fun HomeScreen() {
    val model = depsViewModel { deps, app -> HomeViewModel(deps, app) }
    val state by model.state.collectAsStateWithLifecycle()
    val app = LocalApp.current
    val nav = LocalNav.current
    val player = LocalDeps.current.player
    val playing by remember(player) { playbackMarker(player.state) }.collectAsStateWithLifecycle(PlaybackMarker())
    var menu by remember { mutableStateOf<Track?>(null) }
    var filter by rememberSaveable { mutableStateOf(Filter.All) }
    val home = state
    val bottom = LocalBottomInset.current
    val showMenu: (Track) -> Unit = { menu = it }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        HomeHeader()
        if (home != null && !home.isEmpty) {
            Filters(filter) { filter = it }
        }
        val active = if (home?.isEmpty == true) Filter.All else filter
        // A filter starts at the top, independent of the scroll offset of the previous list.
        key(active) {
            val list = rememberLazyListState()
            OnReselect(0) { list.animateScrollToItem(0) }
            PullToRefreshBox(model.refreshing, model::refresh, Modifier.fillMaxSize()) {
                LazyColumn(
                    Modifier.fillMaxSize().ditherScrollEdges(list),
                    state = list,
                    contentPadding = PaddingValues(top = 10.dp, bottom = bottom + 12.dp),
                ) {
                    when {
                        home == null -> item { SkeletonRows(SkeletonKind.Track, 6) }
                        home.isEmpty -> item {
                            EmptyState(
                                Illustration.Disc, "Find your first track",
                                "Search YouTube or share a link to Listen. Your music and playlists will appear here.",
                                actionLabel = "Search YouTube", onAction = nav::openSearch,
                            )
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                PillButton("Browse Navidrome", nav::openServer, style = PillStyle.Ghost)
                            }
                        }
                        active == Filter.Playlists -> {
                            item { ShelfTitle("Your playlists", "Manage") { nav.openLibrary(2) } }
                            if (home.playlists.isEmpty()) item {
                                EmptyState(Illustration.Stack, "No playlists yet", "Create your first playlist in Library.",
                                    actionLabel = "Open Library", onAction = { nav.openLibrary(2) })
                            }
                            items(home.playlists, key = { it.playlist.id }) { entry ->
                                Row(
                                    Modifier.fillMaxWidth().tappable({ nav.openPlaylist(entry.playlist.id) })
                                        .padding(horizontal = 20.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    PlaylistArt(entry.covers, Modifier.size(60.dp))
                                    Column(Modifier.padding(start = 14.dp)) {
                                        Text(entry.playlist.name, style = Slate.type.bodyStrong, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(plural(entry.count, "track"), style = Slate.type.small, color = Slate.colors.textSecondary)
                                    }
                                }
                            }
                        }
                        active != Filter.All -> {
                            val offline = active == Filter.Offline
                            val tracks = if (offline) home.offline else home.favourites
                            if (tracks.isEmpty()) item {
                                EmptyState(
                                    Illustration.Disc,
                                    if (offline) "No downloads yet" else "No favourites yet",
                                    if (offline) "Download tracks to play them without a connection." else "Tap the heart on a saved track to keep it here.",
                                    actionLabel = "Open Library", onAction = { nav.openLibrary(if (offline) 3 else 0) },
                                )
                            } else {
                                item { ShelfTitle(plural(tracks.size, "track"), "Shuffle") { app.play(tracks, shuffle = true) } }
                                itemsIndexed(tracks, key = { _, it -> it.id }) { index, track ->
                                    TrackRow(track, { app.play(tracks, index) }, onMore = { menu = track },
                                        onLongClick = { menu = track }, isCurrent = playing.id == track.id, isPlaying = playing.playing)
                                }
                            }
                        }
                        else -> {
                            if (home.shortcuts.isNotEmpty() || home.playlistShortcuts.isNotEmpty()) {
                                item("shortcuts") { Shortcuts(home, playing, showMenu) }
                            }
                            if (home.continueListening.isNotEmpty()) {
                                item("resume") {
                                    ShelfTitle("Continue listening")
                                    TrackShelf(home.continueListening, playing, showMenu, resume = true)
                                }
                            }
                            if (home.recent.isNotEmpty()) {
                                item("recent") {
                                    ShelfTitle("Recently added", "Library") { nav.openLibrary(0) }
                                    TrackShelf(home.recent, playing, showMenu)
                                }
                            }
                            if (home.channels.isNotEmpty()) {
                                item("channels") {
                                    ShelfTitle("Your channels", "See all") { nav.openLibrary(1) }
                                    HomeShelf {
                                        items(home.channels, key = { it.id }) { channel ->
                                            Column(Modifier.width(106.dp).tappable({ nav.openChannel(channel.id) }),
                                                horizontalAlignment = Alignment.CenterHorizontally) {
                                                Avatar(channel.avatarUrl, Modifier.size(100.dp))
                                                Text(channel.name, Modifier.padding(top = 8.dp), style = Slate.type.button,
                                                    textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                            }
                                        }
                                    }
                                }
                            }
                            if (home.favourites.isNotEmpty()) {
                                item("favourites") {
                                    ShelfTitle("Favourites", "See all") { filter = Filter.Favourites }
                                    TrackShelf(home.favourites.take(12), playing, showMenu)
                                }
                            }
                            if (home.downloads.isNotEmpty()) {
                                item("downloads") { ShelfTitle("Downloads", "See all") { nav.openLibrary(3) } }
                                items(home.downloads.take(3), key = { "dl-" + it.id }) { track ->
                                    TrackRow(track, { app.play(listOf(track)) }, onLongClick = { menu = track })
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    menu?.let { TrackActionsSheet(it, onDismiss = { menu = null }) }
}

@Composable
private fun HomeHeader() {
    val nav = LocalNav.current
    val greeting = when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
        in 5..11 -> "Good morning"
        in 12..17 -> "Good afternoon"
        else -> "Good evening"
    }
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 10.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(greeting, Modifier.weight(1f).semantics { heading() },
            style = Slate.type.display.copy(fontSize = 29.sp, lineHeight = 35.sp))
        CircleIconButton(Icons.Rounded.Insights, "Listening stats", nav::openStats, iconSize = 25.dp)
    }
}

@Composable
private fun Filters(filter: Filter, select: (Filter) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        FilterRow(filter, select, narrow = maxWidth < 360.dp)
    }
}

@Composable
private fun FilterRow(filter: Filter, select: (Filter) -> Unit, narrow: Boolean) {
    val colors = Slate.colors
    val haptics = rememberHaptics()
    Row(Modifier.horizontalScroll(rememberScrollState()).selectableGroup().padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(if (narrow) 5.dp else 8.dp)) {
        Filter.entries.forEach { item ->
            val active = item == filter
            val fill by animateColorAsState(if (active) colors.accent else colors.high, tween(160), label = "filter")
            val tint by animateColorAsState(if (active) colors.onAccent else colors.text, tween(160), label = "filterText")
            Box(
                Modifier.heightIn(min = 48.dp).clip(CircleShape)
                    .tappable({ haptics.tick(); select(item) }, role = Role.Tab)
                    .semantics { selected = active },
                contentAlignment = Alignment.Center,
            ) {
                Text(item.label, Modifier.background(fill, CircleShape).padding(horizontal = if (narrow) 9.dp else 15.dp, vertical = 8.dp),
                    style = Slate.type.small.copy(fontWeight = FontWeight.SemiBold), color = tint)
            }
        }
    }
}

@Composable
private fun Shortcuts(home: HomeState, playing: PlaybackMarker, onMenu: (Track) -> Unit) {
    val nav = LocalNav.current
    val app = LocalApp.current
    val total = home.shortcuts.size + home.playlistShortcuts.size
    val colors = Slate.colors
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        val columns = when {
            maxWidth >= 600.dp -> 3
            maxWidth < 270.dp -> 1
            else -> 2
        }
        val artSize = if (maxWidth < 320.dp) 48.dp else 58.dp
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (start in 0 until total step columns) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    repeat(columns) { offset ->
                        val index = start + offset
                        val track = home.shortcuts.getOrNull(index)
                        val entry = home.playlistShortcuts.getOrNull(index - home.shortcuts.size)
                        if (track == null && entry == null) {
                            Spacer(Modifier.weight(1f))
                            return@repeat
                        }
                        val current = track != null && playing.id == track.id
                        Row(
                            Modifier.weight(1f).clip(RoundedCornerShape(Radius.xs))
                                .background(if (current) colors.accentWash else colors.raised.copy(alpha = 0.92f))
                                .tappable(
                                    onClick = {
                                        when {
                                            entry != null -> nav.openPlaylist(entry.playlist.id)
                                            track != null && track.isResumable() -> app.resume(track)
                                            else -> app.play(home.shortcuts, index)
                                        }
                                    },
                                    onLongClick = track?.let { { onMenu(it) } },
                                    onLongClickLabel = "Track options",
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(artSize)) {
                                if (entry != null) PlaylistArt(entry.covers, Modifier.fillMaxSize(), 0.dp)
                                else Artwork(track?.thumbnailUrl, Modifier.fillMaxSize(), RoundedCornerShape(0.dp))
                                if (current) {
                                    Box(Modifier.fillMaxSize().background(colors.bg.copy(alpha = 0.54f)), contentAlignment = Alignment.Center) {
                                        Equalizer(playing.playing)
                                    }
                                }
                            }
                            Column(Modifier.padding(horizontal = 9.dp, vertical = 4.dp)) {
                                Text(track?.title ?: entry?.playlist?.name.orEmpty(),
                                    style = Slate.type.button.copy(fontSize = 13.sp, lineHeight = 16.sp),
                                    color = if (current) colors.accent else colors.text,
                                    maxLines = if (entry != null) 1 else 2, overflow = TextOverflow.Ellipsis)
                                if (entry != null) {
                                    Text("Playlist", style = Slate.type.small, color = colors.textSecondary, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShelfTitle(title: String, action: String? = null, onAction: () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 14.dp).heightIn(min = 50.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f).semantics { heading() }, style = Slate.type.headline.copy(fontWeight = FontWeight.Bold))
        if (action != null) {
            Row(Modifier.heightIn(min = 48.dp).tappable(onAction, role = Role.Button).padding(start = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(action, style = Slate.type.small, color = Slate.colors.textSecondary)
                Icon(Icons.Rounded.ChevronRight, null, Modifier.size(18.dp), tint = Slate.colors.textSecondary)
            }
        }
    }
}

@Composable
private fun HomeShelf(content: LazyListScope.() -> Unit) {
    val state = rememberLazyListState()
    LazyRow(
        modifier = Modifier.ditherShelfEdges(state, width = 18.dp),
        state = state,
        contentPadding = PaddingValues(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        content = content,
    )
}

@Composable
private fun TrackShelf(tracks: List<Track>, playing: PlaybackMarker, onMenu: (Track) -> Unit, resume: Boolean = false) {
    val app = LocalApp.current
    val colors = Slate.colors
    val shape = RoundedCornerShape(Radius.xs)
    HomeShelf {
        itemsIndexed(tracks, key = { _, it -> it.id }) { index, track ->
            val width = if (resume) 212.dp else 148.dp
            Column(
                Modifier.width(width).tappable(
                    onClick = { if (resume) app.resume(track) else app.play(tracks, index) },
                    onLongClick = { onMenu(track) }, onClickLabel = if (resume) "Resume" else "Play",
                    onLongClickLabel = "Track options",
                ),
            ) {
                Box(Modifier.fillMaxWidth().height(if (resume) 122.dp else width).clip(shape)) {
                    Artwork(track.thumbnailUrl, Modifier.fillMaxSize(), shape, trimLetterbox = !resume)
                    if (resume) {
                        Box(Modifier.align(Alignment.BottomEnd).padding(10.dp).size(32.dp)
                            .background(colors.raised, CircleShape), contentAlignment = Alignment.Center) {
                            Icon(Icons.Rounded.PlayArrow, null, Modifier.size(22.dp), tint = colors.text)
                        }
                        if (track.durationSec > 0) ResumeBar(track.lastPositionMs / (track.durationSec * 1000f), Modifier.align(Alignment.BottomCenter))
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(track.title, style = Slate.type.button, color = if (track.id == playing.id) colors.accent else colors.text,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                val subtitle = if (resume && track.durationSec > 0) {
                    formatTotal(track.durationSec - track.lastPositionMs / 1000) + " left · " + track.channelName
                } else track.channelName
                Text(subtitle, Modifier.padding(top = 2.dp), style = Slate.type.small, color = colors.textSecondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
