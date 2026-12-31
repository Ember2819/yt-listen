package dev.ytlisten.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.Track
import dev.ytlisten.core.VideoItem
import dev.ytlisten.ui.common.LocalApp
import dev.ytlisten.ui.common.LocalDeps
import dev.ytlisten.ui.common.formatCount
import dev.ytlisten.ui.common.formatDuration
import dev.ytlisten.ui.dither.DitherProgressBar
import dev.ytlisten.ui.theme.Slate

/** Live "is this saved?" state for a video, taking pending removals into account. */
@Composable
fun rememberInLibrary(videoId: String): Boolean {
    val app = LocalApp.current
    val saved by app.savedIds.collectAsStateWithLifecycle()
    val hidden by app.hidden.collectAsStateWithLifecycle()
    // Derived, so saving one video doesn't recompose the rows of all the others.
    val shown by remember(app, videoId) { derivedStateOf { videoId in saved && videoId !in hidden } }
    return shown
}

@Composable
fun DurationBadge(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier
            .clip(RoundedCornerShape(50))
            .background(Slate.colors.bg.copy(alpha = 0.86f))
            .padding(horizontal = 7.dp, vertical = 2.dp),
        style = Slate.type.monoSmall,
        color = Slate.colors.text,
    )
}

@Composable
fun SelectionBox(selected: Boolean, modifier: Modifier = Modifier) {
    val colors = Slate.colors
    val fill by animateColorAsState(if (selected) colors.accent else colors.bg.copy(alpha = 0f), label = "check")
    Box(
        modifier
            .size(22.dp)
            .clip(CircleShape)
            .background(fill)
            .border(Dp.Hairline, if (selected) colors.accent else colors.hairlineStrong, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) Icon(Icons.Rounded.Check, null, Modifier.size(16.dp), tint = colors.onAccent)
    }
}

@Composable
private fun RowScope.SelectionSlot(visible: Boolean, selected: Boolean) {
    AnimatedVisibility(visible, enter = expandHorizontally(), exit = shrinkHorizontally()) {
        Row {
            SelectionBox(selected)
            Spacer(Modifier.width(14.dp))
        }
    }
}

fun videoMeta(video: VideoItem): String = buildList {
    if (video.viewCount >= 0) add("${formatCount(video.viewCount)} views")
    video.uploadedText?.let { add(it) }
}.joinToString(" · ")

@Composable
fun VideoRow(
    video: VideoItem,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    showChannel: Boolean = true,
    selectionMode: Boolean = false,
    selected: Boolean = false,
) {
    val app = LocalApp.current
    val inLibrary = rememberInLibrary(video.id)
    val colors = Slate.colors
    val rowFill by animateColorAsState(if (selected) colors.accentWash else colors.accentWash.copy(alpha = 0f), label = "rowFill")
    Row(
        modifier
            .fillMaxWidth()
            .background(rowFill)
            .tappable(onClick, onLongClick, scale = 0.98f, onLongClickLabel = "More options")
            .semantics { if (selectionMode) this.selected = selected }
            .padding(start = 20.dp, end = if (selectionMode) 20.dp else 10.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SelectionSlot(selectionMode, selected)
        Box(Modifier.size(120.dp, 68.dp)) {
            Artwork(video.thumbnailUrl, Modifier.fillMaxSize(), trimLetterbox = false)
            DurationBadge(
                if (video.isLive) "Live" else formatDuration(video.durationSec),
                Modifier.align(Alignment.BottomEnd).padding(4.dp),
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(video.title, style = Slate.type.bodyStrong, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (showChannel) {
                Text(video.channelName, style = Slate.type.small, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            val meta = videoMeta(video)
            if (meta.isNotEmpty()) {
                Text(meta, style = Slate.type.monoSmall, color = colors.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (!selectionMode) {
            Spacer(Modifier.width(4.dp))
            // Nothing to save until a stream has ended.
            if (video.isLive) Spacer(Modifier.width(10.dp)) else AddButton(inLibrary, { app.add(video) })
        } else if (inLibrary) {
            Spacer(Modifier.width(10.dp))
            Overline("Saved")
        }
    }
}

@Composable
fun TrackRow(
    track: Track,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    onMore: (() -> Unit)? = null,
    isCurrent: Boolean = false,
    isPlaying: Boolean = false,
    selectionMode: Boolean = false,
    selected: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
) {
    val colors = Slate.colors
    val library = LocalDeps.current.library
    val app = LocalApp.current
    val done = track.downloadState == DownloadState.DONE
    val rowFill by animateColorAsState(if (selected) colors.accentWash else colors.accentWash.copy(alpha = 0f), label = "rowFill")
    Column(
        modifier
            .fillMaxWidth()
            .background(rowFill)
            .tappable(
                onClick, onLongClick, scale = 0.98f, onLongClickLabel = "Select",
                onSecondaryClick = if (selectionMode) onLongClick else onMore ?: onLongClick,
            )
            .semantics { if (selectionMode) this.selected = selected }
            .padding(start = 20.dp, end = 8.dp, top = 9.dp, bottom = 9.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SelectionSlot(selectionMode, selected)
            Artwork(track.thumbnailUrl, Modifier.size(52.dp))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // The row that is playing says so with a small live equalizer ahead of its title, and leaves the
                    // artwork and the title's colour alone.
                    AnimatedVisibility(isCurrent, enter = expandHorizontally() + fadeIn(), exit = shrinkHorizontally() + fadeOut()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Equalizer(
                                isPlaying,
                                Modifier.semantics { contentDescription = if (isPlaying) "Now playing" else "Paused" },
                                size = 13.dp,
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                    }
                    Text(
                        track.title,
                        Modifier.weight(1f, fill = false),
                        style = Slate.type.bodyStrong,
                        color = colors.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (track.favorite) {
                        Icon(Icons.Rounded.Favorite, "Favourite", Modifier.size(11.dp), tint = colors.accent)
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        if (done || track.downloadState == DownloadState.STREAMING) track.channelName else downloadStatusText(track),
                        Modifier.weight(1f, fill = false),
                        style = Slate.type.small,
                        color = if (track.downloadState == DownloadState.FAILED) colors.danger else colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(formatDuration(track.durationSec), style = Slate.type.monoSmall, color = colors.textTertiary)
                    if (done && !selectionMode && trailing == null) {
                        // Downloaded is the usual state, so it is a quiet mark in the metadata, not a control.
                        Spacer(Modifier.width(6.dp))
                        Icon(Icons.Rounded.DownloadDone, "Downloaded", Modifier.size(13.dp), tint = colors.textTertiary)
                    }
                }
                if (track.downloadState == DownloadState.DOWNLOADING || track.downloadState == DownloadState.RESOLVING) {
                    // Progress arrives about once a second; ease between the steps.
                    val progress = animateFloatAsState(track.progress, tween(300), label = "downloadProgress")
                    DitherProgressBar(
                        { progress.value },
                        Modifier.padding(top = 2.dp, end = 8.dp),
                        height = 3.dp,
                        indeterminate = track.downloadState == DownloadState.RESOLVING,
                    )
                }
            }
            Spacer(Modifier.width(6.dp))
            if (trailing != null) {
                trailing()
            } else if (!selectionMode) {
                if (!done) {
                    DownloadIndicator(
                        track,
                        onRetry = { app.download(track) },
                        onCancel = { app.perform { library.cancelDownload(track.id) } },
                    )
                }
                if (onMore != null) {
                    CircleIconButton(Icons.Rounded.MoreVert, "More options for ${track.title}", onMore, tint = colors.textTertiary, size = CircleSize.S, iconSize = 18.dp)
                }
            } else {
                Spacer(Modifier.width(12.dp))
            }
        }
    }
}

@Composable
fun ChannelRow(
    name: String,
    avatarUrl: String?,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    trailing: @Composable () -> Unit = {},
) {
    Row(
        modifier
            .fillMaxWidth()
            .tappable(onClick, onLongClick, scale = 0.98f)
            .padding(start = 20.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(avatarUrl, Modifier.size(52.dp).border(Dp.Hairline, Slate.colors.hairlineStrong, CircleShape))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(name, style = Slate.type.bodyStrong, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = Slate.type.small, color = Slate.colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        trailing()
    }
}
