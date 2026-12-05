@file:OptIn(ExperimentalMaterial3Api::class)

package dev.ytlisten.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ytlisten.core.SavedChannel
import dev.ytlisten.core.Track
import dev.ytlisten.ui.common.LocalApp
import dev.ytlisten.ui.common.LocalBottomInset
import dev.ytlisten.ui.common.LocalDeps
import dev.ytlisten.ui.common.LocalNav
import dev.ytlisten.ui.common.OnReselect
import dev.ytlisten.ui.common.PlaybackMarker
import dev.ytlisten.ui.common.playbackMarker
import dev.ytlisten.ui.common.depsViewModel
import dev.ytlisten.ui.common.formatBytes
import dev.ytlisten.ui.common.formatTotal
import dev.ytlisten.ui.common.plural
import dev.ytlisten.ui.components.Artwork
import dev.ytlisten.ui.components.Avatar
import dev.ytlisten.ui.components.EmptyState
import dev.ytlisten.ui.components.Overline
import dev.ytlisten.ui.components.ResumeBar
import dev.ytlisten.ui.components.SectionHeader
import dev.ytlisten.ui.components.SkeletonKind
import dev.ytlisten.ui.components.SkeletonRows
import dev.ytlisten.ui.components.TrackActionsSheet
import dev.ytlisten.ui.components.TrackRow
import dev.ytlisten.ui.components.tappable
import dev.ytlisten.ui.dither.DitherProgressBar
import dev.ytlisten.ui.dither.Illustration
import dev.ytlisten.ui.dither.ditherScrollEdges
import dev.ytlisten.ui.dither.ditherShelfEdges
import dev.ytlisten.ui.theme.Radius
import dev.ytlisten.ui.theme.Slate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun HomeScreen() {
    val model = depsViewModel { deps, app -> HomeViewModel(deps, app) }
    val state by model.state.collectAsStateWithLifecycle()
    val app = LocalApp.current
    val nav = LocalNav.current
    val player = LocalDeps.current.player
    val playing by remember(player) { playbackMarker(player.state) }.collectAsStateWithLifecycle(PlaybackMarker())
    var menu by remember { mutableStateOf<Track?>(null) }
    val listState = rememberLazyListState()
    val pull = rememberPullToRefreshState()
    val bottom = LocalBottomInset.current
    OnReselect(0) { listState.animateScrollToItem(0) }

    PullToRefreshBox(
        isRefreshing = model.refreshing,
        onRefresh = model::refresh,
        modifier = Modifier.fillMaxSize(),
        state = pull,
        indicator = {
            val pulled = pull.distanceFraction > 0.02f
            if (model.refreshing || pulled) {
                Column(Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(horizontal = 20.dp, vertical = 4.dp)) {
                    DitherProgressBar({ pull.distanceFraction.coerceAtMost(1f) }, indeterminate = model.refreshing, height = 3.dp)
                }
            }
        },
    ) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            HomeHeader(state)
            LazyColumn(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { translationY = pull.distanceFraction.coerceAtMost(1.4f) * 28.dp.toPx() }
                    .ditherScrollEdges(listState),
                state = listState,
                contentPadding = PaddingValues(bottom = bottom + 8.dp),
            ) {
                val home = state
                if (home == null) {
                    item { SkeletonRows(SkeletonKind.Track, 7, Modifier.padding(top = 16.dp)) }
                } else if (home.isEmpty) {
                    item {
                        EmptyState(
                            Illustration.Disc,
                            "Nothing here yet",
                            "Find a video or a channel and add it. The audio is saved on this device. You can also share a link here from YouTube.",
                            Modifier.padding(top = 32.dp),
                            actionLabel = "Search YouTube",
                            onAction = nav::openSearch,
                        )
                    }
                } else {
                    if (home.continueListening.isNotEmpty()) {
                        item(key = "continueHeader") { SectionHeader("Continue listening", Modifier.padding(top = 8.dp).animateItem()) }
                        item(key = "continue") {
                            val row = rememberLazyListState()
                            LazyRow(
                                Modifier.animateItem().ditherShelfEdges(row),
                                state = row,
                                contentPadding = PaddingValues(horizontal = 20.dp),
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                items(home.continueListening, key = { it.id }) { track ->
                                    ContinueCard(track, { app.resume(track) }, { menu = track }, Modifier.animateItem())
                                }
                            }
                        }
                    }
                    if (home.downloads.isNotEmpty()) {
                        item(key = "downloadsHeader") {
                            SectionHeader(
                                "Downloading",
                                Modifier.padding(top = 14.dp).animateItem(),
                                count = home.downloads.size.toString(),
                                actionLabel = "All",
                                onAction = { nav.openLibrary(3) },
                            )
                        }
                        items(home.downloads.take(3), key = { "dl-" + it.id }) { track ->
                            TrackRow(
                                track,
                                onClick = { app.play(listOf(track)) },
                                modifier = Modifier.animateItem(),
                                onLongClick = { menu = track },
                            )
                        }
                    }
                    if (home.recent.isNotEmpty()) {
                        item(key = "recentHeader") {
                            SectionHeader(
                                "Recently added",
                                Modifier.padding(top = 14.dp).animateItem(),
                                actionLabel = "Library",
                                onAction = { nav.openLibrary(0) },
                            )
                        }
                        items(home.recent, key = { "r-" + it.id }) { track ->
                            TrackRow(
                                track,
                                onClick = { app.play(home.recent, home.recent.indexOf(track)) },
                                modifier = Modifier.animateItem(),
                                onLongClick = { menu = track },
                                onMore = { menu = track },
                                isCurrent = playing.id == track.id,
                                isPlaying = playing.playing,
                            )
                        }
                    }
                    if (home.favourites.isNotEmpty()) {
                        item(key = "favHeader") {
                            SectionHeader("Favourites", Modifier.padding(top = 14.dp).animateItem(), count = home.favourites.size.toString())
                        }
                        item(key = "favourites") {
                            val row = rememberLazyListState()
                            LazyRow(
                                Modifier.animateItem().ditherShelfEdges(row),
                                state = row,
                                contentPadding = PaddingValues(horizontal = 20.dp),
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                items(home.favourites, key = { it.id }) { track ->
                                    SquareTile(
                                        track,
                                        { app.play(home.favourites, home.favourites.indexOf(track)) },
                                        { menu = track },
                                        Modifier.animateItem(),
                                    )
                                }
                            }
                        }
                    }
                    if (home.channels.isNotEmpty()) {
                        item(key = "channelHeader") {
                            SectionHeader(
                                "Your channels",
                                Modifier.padding(top = 14.dp).animateItem(),
                                actionLabel = "All",
                                onAction = { nav.openLibrary(1) },
                            )
                        }
                        item(key = "channels") {
                            val row = rememberLazyListState()
                            LazyRow(
                                Modifier.animateItem().padding(top = 4.dp).ditherShelfEdges(row),
                                state = row,
                                contentPadding = PaddingValues(horizontal = 14.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                items(home.channels, key = { it.id }) { channel ->
                                    ChannelBubble(channel, { nav.openChannel(channel.id) }, Modifier.animateItem())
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
private fun HomeHeader(state: HomeState?) {
    val date = remember { SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(Date()) }
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 10.dp, top = 12.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Listen", Modifier.semantics { heading() }, style = Slate.type.display)
            val summary = buildList {
                add(date)
                if (state != null && state.trackCount > 0) {
                    add(plural(state.trackCount, "track"))
                    if (state.storageBytes > 0) add(formatBytes(state.storageBytes))
                }
            }.joinToString("  ·  ")
            Overline(summary, Modifier.padding(top = 2.dp))
        }
    }
}

@Composable
private fun ContinueCard(track: Track, onClick: () -> Unit, onLongClick: () -> Unit, modifier: Modifier = Modifier) {
    val total = track.durationSec * 1000
    val fraction = if (total > 0) track.lastPositionMs.toFloat() / total else 0f
    val left = ((total - track.lastPositionMs) / 1000).coerceAtLeast(0)
    Column(
        modifier
            .width(252.dp)
            .clip(RoundedCornerShape(Radius.m))
            .tappable(onClick, onLongClick, onClickLabel = "Resume"),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(Radius.m))) {
            Artwork(track.thumbnailUrl, Modifier.fillMaxSize(), RoundedCornerShape(Radius.m), trimLetterbox = false)
            ResumeBar(fraction, Modifier.align(Alignment.BottomCenter))
        }
        Spacer(Modifier.height(10.dp))
        Text(track.title, style = Slate.type.bodyStrong, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(3.dp))
        Overline(if (total > 0) "${formatTotal(left)} left · ${track.channelName}" else track.channelName)
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun SquareTile(track: Track, onClick: () -> Unit, onLongClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 128.dp) {
    Column(modifier.width(size).clip(RoundedCornerShape(Radius.m)).tappable(onClick, onLongClick)) {
        Artwork(track.thumbnailUrl, Modifier.size(size), RoundedCornerShape(Radius.m))
        Spacer(Modifier.height(8.dp))
        Text(track.title, style = Slate.type.small, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(track.channelName, style = Slate.type.monoSmall, color = Slate.colors.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun ChannelBubble(channel: SavedChannel, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier
            .width(86.dp)
            .clip(RoundedCornerShape(Radius.m))
            .tappable(onClick)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box {
            Avatar(channel.avatarUrl, Modifier.size(68.dp).border(Dp.Hairline, Slate.colors.hairlineStrong, CircleShape))
            if (channel.autoDownload) {
                // Marks channels whose new uploads arrive on their own.
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(Slate.colors.accent)
                        .border(2.dp, Slate.colors.bg, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Add, "Auto-adds new uploads", Modifier.size(13.dp), tint = Slate.colors.onAccent)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            channel.name,
            Modifier.padding(horizontal = 4.dp),
            style = Slate.type.small,
            color = Slate.colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}
