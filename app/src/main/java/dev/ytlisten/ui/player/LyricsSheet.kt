package dev.ytlisten.ui.player

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ytlisten.core.Lrc
import dev.ytlisten.core.LyricLine
import dev.ytlisten.core.Lyrics
import dev.ytlisten.core.NavidromeId
import dev.ytlisten.core.Track
import dev.ytlisten.ui.common.LocalDeps
import dev.ytlisten.ui.common.LocalApp
import dev.ytlisten.ui.server.ServerStatus
import dev.ytlisten.ui.common.attempt
import dev.ytlisten.ui.common.rememberHaptics
import dev.ytlisten.ui.components.Artwork
import dev.ytlisten.ui.components.PillButton
import dev.ytlisten.ui.components.PillStyle
import dev.ytlisten.ui.components.SlateSheet
import dev.ytlisten.ui.components.tappable
import dev.ytlisten.ui.dither.ditherScrollEdges
import dev.ytlisten.ui.theme.LocalReduceMotion
import dev.ytlisten.ui.theme.Motion
import dev.ytlisten.ui.theme.Slate
import dev.ytlisten.ui.theme.SlateColors

/** Keep playback controls and the sheet open across track changes, but reset the lookup and scroll position. */
@Composable
internal fun LyricsSheet(track: Track, clock: PlaybackClock, playing: Boolean, onDismiss: () -> Unit) {
    val deps = LocalDeps.current
    val haptics = rememberHaptics()
    SlateSheet(onDismiss) { close ->
        key(track.id, track.title, track.channelName, track.durationSec) {
            var result by remember { mutableStateOf<Result<Lyrics?>?>(null) }
            var retry by remember { mutableIntStateOf(0) }
            LaunchedEffect(retry) {
                result = null
                result = attempt { deps.lyrics.lookup(track) }
            }
            val lyrics = result?.getOrNull()
            val source = lyrics?.source ?: if (NavidromeId.isSong(track.id)) "Navidrome" else "LRCLIB"
            Column(Modifier.fillMaxWidth().fillMaxHeight(0.88f)) {
                PlayerSheetHeader("Lyrics", "From $source") {
                    PillButton("Done", { close {} }, style = PillStyle.Ghost, compact = true)
                }
                Row(
                    Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Artwork(track.thumbnailUrl, Modifier.size(44.dp))
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Text(track.title, style = Slate.type.bodyStrong, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(track.channelName, style = Slate.type.small, color = Slate.colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    PlayButton(playing, buffering = false, size = 44.dp) {
                        haptics.tick()
                        deps.player.playPause()
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    when {
                        result == null -> CircularProgressIndicator(Modifier.size(32.dp), color = Slate.colors.accent)
                        lyrics == null -> Column(
                            Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            val failed = result?.isFailure == true
                            val serverStatus by LocalApp.current.serverStatus.collectAsStateWithLifecycle()
                            val signedOut = NavidromeId.isSong(track.id) && serverStatus == ServerStatus.None
                            Text(
                                when {
                                    !failed -> "No lyrics found for this track."
                                    signedOut ->
                                        "Connect your Navidrome server in Settings to see lyrics for this track."
                                    else -> "Couldn’t reach $source."
                                },
                                style = Slate.type.body, color = Slate.colors.textSecondary, textAlign = TextAlign.Center,
                            )
                            if (failed && !signedOut) PillButton("Try again", { retry++ }, Modifier.padding(top = 12.dp), PillStyle.Secondary)
                        }
                        lyrics.instrumental -> Text("Instrumental", style = Slate.type.title, color = Slate.colors.textSecondary)
                        lyrics.synced.isNotEmpty() -> TimedLyrics(lyrics.synced, clock)
                        else -> {
                            val lines = remember(lyrics) { lyrics.plain.orEmpty().lines() }
                            val plain = rememberLazyListState()
                            LazyColumn(
                                Modifier.fillMaxSize().ditherScrollEdges(plain, top = 28.dp, bottom = 28.dp, color = Slate.colors.surface),
                                plain,
                                contentPadding = PaddingValues(20.dp),
                            ) {
                                items(lines) { line -> Text(line, Modifier.padding(vertical = 3.dp), style = Slate.type.title) }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun SlateColors.timedLyricColor(index: Int, active: IntRange) = when {
    index in active -> accent
    !active.isEmpty() && index < active.first -> textTertiary
    else -> textSecondary
}

@Composable
private fun TimedLyrics(lines: List<LyricLine>, clock: PlaybackClock) {
    val player = LocalDeps.current.player
    val active by remember(lines, clock) {
        derivedStateOf(structuralEqualityPolicy()) { Lrc.activeRows(lines, clock.positionMs) }
    }
    val list = rememberLazyListState()
    val dragging by list.interactionSource.collectIsDraggedAsState()
    var follow by remember { mutableStateOf(true) }
    val reduceMotion = LocalReduceMotion.current
    LaunchedEffect(dragging) { if (dragging) follow = false }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val above = with(LocalDensity.current) { (maxHeight / 3).roundToPx() }
        LaunchedEffect(active, follow, above) {
            if (!follow) return@LaunchedEffect
            val target = if (active.isEmpty()) 0 else active.first
            // Jump on a seek or initial open. Animate short advances only.
            if (reduceMotion || target !in list.firstVisibleItemIndex..(list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1)) {
                list.scrollToItem(target, -above)
            } else {
                list.animateScrollToItem(target, -above)
            }
        }
        LazyColumn(
            Modifier.fillMaxSize().ditherScrollEdges(list, top = 28.dp, bottom = 28.dp, color = Slate.colors.surface),
            state = list,
            contentPadding = PaddingValues(top = 12.dp, bottom = maxHeight * 0.6f),
        ) {
            itemsIndexed(lines) { index, line ->
                val current = index in active
                // Current lines are full size in accent, with past lines farther back than upcoming ones.
                val tint by animateColorAsState(
                    Slate.colors.timedLyricColor(index, active),
                    if (reduceMotion) snap() else tween(240),
                    label = "lyricTint",
                )
                val scale by animateFloatAsState(
                    if (current || reduceMotion) 1f else 0.93f,
                    if (reduceMotion) snap() else Motion.gentle(),
                    label = "lyricScale",
                )
                Text(
                    line.text.ifBlank { "♪" },
                    Modifier.fillMaxWidth().semantics { selected = current }
                        .tappable({
                            val position = if (clock.durationMs > 0) line.timeMs.coerceAtMost(clock.durationMs) else line.timeMs
                            player.seekTo(position)
                            clock.positionMs = position
                            follow = true
                        }, onClickLabel = "Seek to this line")
                        .heightIn(min = 48.dp).padding(horizontal = 20.dp, vertical = 8.dp)
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            transformOrigin = TransformOrigin(0f, 0.5f)
                        },
                    style = Slate.type.headline,
                    color = tint,
                )
            }
        }
        if (!follow) {
            PillButton("Follow lyrics", { follow = true }, Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp))
        }
    }
}
