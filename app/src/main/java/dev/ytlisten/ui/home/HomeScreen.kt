@file:OptIn(ExperimentalMaterial3Api::class)

package dev.ytlisten.ui.home

import dev.ytlisten.platform.InputHints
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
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
import dev.ytlisten.ui.components.SkeletonKind
import dev.ytlisten.ui.components.SkeletonRows
import dev.ytlisten.ui.components.TrackActionsSheet
import dev.ytlisten.ui.components.TrackRow
import dev.ytlisten.ui.components.tappable
import dev.ytlisten.ui.dither.Illustration
import dev.ytlisten.ui.dither.ditherScrollEdges
import dev.ytlisten.ui.dither.ditherShelfEdges
import dev.ytlisten.ui.library.PlaylistArt
import dev.ytlisten.ui.library.PlaylistPin
import dev.ytlisten.ui.theme.Radius
import dev.ytlisten.ui.theme.Slate
import java.util.Calendar
import androidx.compose.foundation.border
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import dev.ytlisten.ui.components.CircleSize
import dev.ytlisten.ui.components.CircleStyle
import dev.ytlisten.ui.dither.DitherEdge
import dev.ytlisten.ui.dither.DitherTiles
import dev.ytlisten.ui.dither.tileBrush
import dev.ytlisten.ui.theme.LocalDitherAccents
import kotlin.math.max
import kotlin.math.roundToInt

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
                            // Sits right under the primary action as its quieter alternative, not a separate block.
                            Box(Modifier.fillMaxWidth().offset(y = (-28).dp), contentAlignment = Alignment.Center) {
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
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            if (entry.pinned) PlaylistPin()
                                            Text(plural(entry.count, "track"), style = Slate.type.small, color = Slate.colors.textSecondary)
                                        }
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
                                    if (offline) "Download tracks to play them without a connection." else "${InputHints.tap} the heart on a saved track to keep it here.",
                                    actionLabel = "Open Library", onAction = { nav.openLibrary(if (offline) 3 else 0) },
                                )
                            } else {
                                item { ShelfTitle(plural(tracks.size, "track"), "Shuffle") { app.playAll(tracks, shuffle = true) } }
                                items(tracks, key = { it.id }, contentType = { "track" }) { track ->
                                    val current = playing.id == track.id
                                    TrackRow(track, { app.playAvailable(tracks, track.id, shuffle = false) }, onMore = { menu = track },
                                        onLongClick = { menu = track }, isCurrent = current, isPlaying = current && playing.playing)
                                }
                            }
                        }
                        else -> {
                            if (home.shortcuts.isNotEmpty() || home.playlistShortcuts.isNotEmpty()) {
                                item("shortcuts") { Shortcuts(home.shortcuts, home.playlistShortcuts, playing, showMenu) }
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
                            if (home.rediscover.isNotEmpty()) {
                                item("rediscover") {
                                    ShelfTitle("Rediscover", "Shuffle") { model.playRediscover(home.rediscover) }
                                    TrackShelf(
                                        home.rediscover, playing, showMenu,
                                        localArtworkOnly = true,
                                        onPlay = { model.playRediscover(home.rediscover, it.id) },
                                    )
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
                                    TrackRow(
                                        track,
                                        onClick = { app.playAvailable(listOf(track), track.id, shuffle = false) },
                                        onLongClick = { menu = track },
                                    )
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
    val colors = Slate.colors
    val (lead, time) = when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
        in 5..11 -> "Good" to "morning"
        in 12..17 -> "Good" to "afternoon"
        else -> "Good" to "evening"
    }
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 6.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Two weights, one line: the quiet "Good" lets the time of day carry the header.
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(color = colors.textSecondary, fontWeight = FontWeight.Medium)) { append(lead) }
                append(' ')
                append(time)
            },
            Modifier.weight(1f).semantics { heading() },
            style = Slate.type.display.copy(fontSize = 27.sp, lineHeight = 34.sp, letterSpacing = (-0.6).sp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        CircleIconButton(
            Icons.Rounded.BarChart, "Listening stats", nav::openStats,
            size = CircleSize.S, style = CircleStyle.Tonal, iconSize = 19.dp,
        )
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
            val fill by animateColorAsState(if (active) colors.accent else colors.accent.copy(alpha = 0f), tween(180), label = "filter")
            val line by animateColorAsState(if (active) colors.accent.copy(alpha = 0f) else colors.hairlineStrong, tween(180), label = "filterLine")
            val tint by animateColorAsState(if (active) colors.onAccent else colors.textSecondary, tween(180), label = "filterText")
            Box(
                Modifier.heightIn(min = 48.dp)
                    .tappable({ haptics.tick(); select(item) }, role = Role.Tab, scale = 0.94f)
                    .semantics { selected = active },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    item.label,
                    Modifier.clip(CircleShape).background(fill).border(1.dp, line, CircleShape)
                        .padding(horizontal = if (narrow) 11.dp else 15.dp, vertical = 7.dp),
                    style = Slate.type.small.copy(fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium),
                    color = tint,
                )
            }
        }
    }
}

@Composable
private fun Shortcuts(tracks: List<Track>, playlists: List<HomePlaylist>, playing: PlaybackMarker, onMenu: (Track) -> Unit) {
    val nav = LocalNav.current
    val app = LocalApp.current
    val total = tracks.size + playlists.size
    // The shortcut projection puts pinned playable playlists at the front of its playlist list.
    val pinnedCount = playlists.count { it.pinned && it.count > 0 }
    val colors = Slate.colors
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        val columns = when {
            maxWidth >= 600.dp -> 3
            maxWidth < 270.dp -> 1
            else -> 2
        }
        val artSize = if (maxWidth < 320.dp) 42.dp else 48.dp
        val inset = 5.dp
        val tile = RoundedCornerShape(Radius.s)
        // Concentric corners: the sleeve's radius is the tile's less the inset.
        val sleeve = RoundedCornerShape(Radius.s - inset)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (start in 0 until total step columns) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    repeat(columns) { offset ->
                        val index = start + offset
                        val trackIndex = index - pinnedCount
                        val track = tracks.getOrNull(trackIndex)
                        val entry = when {
                            index < pinnedCount -> playlists[index]
                            track == null -> playlists.getOrNull(index - tracks.size)
                            else -> null
                        }
                        if (track == null && entry == null) {
                            Spacer(Modifier.weight(1f))
                            return@repeat
                        }
                        val current = track != null && playing.id == track.id
                        Row(
                            Modifier.weight(1f).clip(tile)
                                .background(if (current) colors.accentWash else colors.raised.copy(alpha = 0.92f))
                                .tappable(
                                    onClick = {
                                        when {
                                            entry != null -> nav.openPlaylist(entry.playlist.id)
                                            track == null -> Unit
                                            track.isResumable() -> app.resume(track)
                                            else -> app.playAvailable(tracks, track.id, shuffle = false)
                                        }
                                    },
                                    onLongClick = track?.let { { onMenu(it) } },
                                    onLongClickLabel = "Track options",
                                )
                                .padding(inset),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (entry != null) PlaylistArt(entry.covers, Modifier.size(artSize), Radius.s - inset)
                            else Artwork(track?.thumbnailUrl, Modifier.size(artSize), sleeve)
                            Column(Modifier.weight(1f).padding(start = 11.dp, end = if (current) 4.dp else 6.dp)) {
                                Text(track?.title ?: entry?.playlist?.name.orEmpty(),
                                    style = Slate.type.button.copy(fontSize = 13.sp, lineHeight = 16.sp, letterSpacing = (-0.05).sp),
                                    color = if (current) colors.accent else colors.text,
                                    maxLines = if (entry != null) 1 else 2, overflow = TextOverflow.Ellipsis)
                                if (entry != null) {
                                    Row(
                                        Modifier.padding(top = 1.dp),
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (entry.pinned) PlaylistPin()
                                        Text("Playlist", style = Slate.type.small.copy(fontSize = 12.sp, lineHeight = 15.sp),
                                            color = colors.textSecondary, maxLines = 1)
                                    }
                                }
                            }
                            if (current) Equalizer(playing.playing, Modifier.padding(end = 7.dp), size = 14.dp)
                        }
                    }
                }
            }
        }
    }
}

/** One rhythm for every section: 16dp of air above, the title, then 4dp to what it heads. */
@Composable
private fun ShelfTitle(title: String, action: String? = null, onAction: () -> Unit = {}) {
    val colors = Slate.colors
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 10.dp, top = 16.dp, bottom = 4.dp).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title, Modifier.weight(1f).semantics { heading() },
            style = Slate.type.headline.copy(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp),
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (action != null) {
            Row(
                Modifier.heightIn(min = 48.dp).clip(CircleShape).tappable(onAction, role = Role.Button)
                    .padding(start = 10.dp, end = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(action, style = Slate.type.small.copy(fontWeight = FontWeight.Medium), color = colors.textSecondary)
                Icon(Icons.Rounded.ChevronRight, null, Modifier.padding(start = 1.dp).size(18.dp), tint = colors.textTertiary)
            }
        }
    }
}

@Composable
private fun HomeShelf(content: LazyListScope.() -> Unit) {
    val state = rememberLazyListState()
    LazyRow(
        modifier = Modifier.ditherShelfEdges(state),
        state = state,
        contentPadding = PaddingValues(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        content = content,
    )
}

@Composable
private fun TrackShelf(
    tracks: List<Track>,
    playing: PlaybackMarker,
    onMenu: (Track) -> Unit,
    resume: Boolean = false,
    localArtworkOnly: Boolean = false,
    onPlay: ((Track) -> Unit)? = null,
) {
    val app = LocalApp.current
    val colors = Slate.colors
    val shape = RoundedCornerShape(Radius.s)
    HomeShelf {
        items(tracks, key = { it.id }) { track ->
            val width = if (resume) 212.dp else 148.dp
            val current = track.id == playing.id
            Column(
                Modifier.width(width).tappable(
                    onClick = {
                        when {
                            onPlay != null -> onPlay(track)
                            resume -> app.resume(track)
                            else -> app.playAvailable(tracks, track.id, shuffle = false)
                        }
                    },
                    onLongClick = { onMenu(track) }, onClickLabel = if (resume) "Resume" else "Play",
                    onLongClickLabel = "Track options",
                ),
            ) {
                Box(Modifier.fillMaxWidth().height(if (resume) 120.dp else width)) {
                    val artwork = track.thumbnailUrl?.takeIf {
                        !localArtworkOnly || it.startsWith("file://") || it.startsWith('/')
                    }
                    Artwork(artwork, Modifier.fillMaxSize(), shape, trimLetterbox = !resume)
                    if (resume) {
                        Box(
                            Modifier.align(Alignment.BottomEnd).padding(8.dp).size(32.dp).background(colors.bg, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (current) Equalizer(playing.playing, size = 13.dp)
                            else Icon(Icons.Rounded.PlayArrow, null, Modifier.size(20.dp), tint = colors.accent)
                        }
                    }
                }
                if (resume && track.durationSec > 0) {
                    // Played so far, then what's left in figures: the line and the number read as one.
                    Row(Modifier.fillMaxWidth().padding(top = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                        ResumeLine(track.lastPositionMs / (track.durationSec * 1000f), Modifier.weight(1f))
                        Text(
                            formatTotal(track.durationSec - track.lastPositionMs / 1000) + " left",
                            Modifier.padding(start = 10.dp),
                            style = Slate.type.mono.copy(fontSize = 11.sp, lineHeight = 14.sp),
                            color = colors.textSecondary,
                            maxLines = 1,
                        )
                    }
                }
                Text(
                    track.title, Modifier.padding(top = if (resume) 7.dp else 9.dp),
                    style = Slate.type.button, color = if (current) colors.accent else colors.text,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(track.channelName, Modifier.padding(top = 2.dp), style = Slate.type.small, color = colors.textSecondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * How far into a track: a rounded line whose played part, with dither accents on, dissolves into the
 * rest at its head rather than stopping square.
 */
@Composable
private fun ResumeLine(fraction: Float, modifier: Modifier = Modifier) {
    val colors = Slate.colors
    val dither = LocalDitherAccents.current
    Spacer(
        modifier.fillMaxWidth().height(3.dp).drawWithCache {
            val r = CornerRadius(size.height / 2f)
            val track = Path().apply { addRoundRect(RoundRect(0f, 0f, size.width, size.height, r)) }
            val end = size.width * fraction.coerceIn(0f, 1f)
            val cell = max(1, 1.dp.toPx().roundToInt())
            val cells = max(2, (18.dp.toPx() / cell).roundToInt())
            val length = (cells * cell).toFloat()
            val head = if (dither > 0f) {
                tileBrush(DitherTiles.ramp(colors.accent.toArgb(), cell, cells, DitherEdge.Left), x = TileMode.Clamp)
            } else null
            onDrawBehind {
                drawPath(track, colors.hairlineStrong)
                if (end <= 0f) return@onDrawBehind
                if (head == null) {
                    drawRoundRect(colors.accent, size = Size(end.coerceAtLeast(size.height), size.height), cornerRadius = r)
                    return@onDrawBehind
                }
                // Whole pixels, so the solid part and the dissolve meet without a seam.
                val start = (end - minOf(length, end)).roundToInt().toFloat()
                val tail = end - start
                clipPath(track) {
                    drawRect(colors.accent, size = Size(start, size.height))
                    translate(left = start) {
                        clipRect(right = tail) { drawRect(head, size = Size(length, size.height)) }
                    }
                }
            }
        },
    )
}
