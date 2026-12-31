package dev.ytlisten.ui.components

import dev.ytlisten.core.isShareable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PersonOutline
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.TaskAlt
import androidx.compose.material3.Icon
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import dev.ytlisten.platform.LocalPlatformContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Path
import dev.ytlisten.ui.shapes.PolygonShape
import dev.ytlisten.ui.shapes.Shapes
import dev.ytlisten.ui.theme.Motion
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.NavidromeServer
import dev.ytlisten.core.Playlist
import dev.ytlisten.core.Track
import dev.ytlisten.core.VideoItem
import dev.ytlisten.core.isLiveStream
import dev.ytlisten.ui.common.ClipboardMemory
import dev.ytlisten.ui.common.LocalApp
import dev.ytlisten.ui.common.LocalDeps
import dev.ytlisten.ui.common.LocalNav
import dev.ytlisten.ui.common.asStreamTrack
import dev.ytlisten.ui.common.asVideo
import dev.ytlisten.ui.common.formatBytes
import dev.ytlisten.ui.common.formatDuration
import dev.ytlisten.ui.common.plural
import dev.ytlisten.ui.common.rememberHaptics
import dev.ytlisten.ui.common.shareAudioFile
import dev.ytlisten.ui.common.shareLink
import dev.ytlisten.ui.common.url
import dev.ytlisten.ui.dither.ditherScrollEdges
import dev.ytlisten.ui.server.ServerStatus
import dev.ytlisten.ui.theme.Slate
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.flow.first

@Composable
fun SheetAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    danger: Boolean = false,
    enabled: Boolean = true,
    detail: String? = null,
) {
    val colors = Slate.colors
    val tint = when {
        !enabled -> colors.textTertiary
        danger -> colors.danger
        else -> colors.text
    }
    // Every action wears its own soft shape, which gives a springy turn under the finger.
    val polygon = remember(label) { Shapes.mark(label) }
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val turn by animateFloatAsState(if (pressed) 45f else 0f, Motion.springy(), label = "actionTurn")
    val path = remember { Path() }
    val fill = if (danger) colors.danger.copy(alpha = 0.14f) else colors.accentWash
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .pressScale(source, 0.98f)
            .clickable(source, LocalIndication.current, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(40.dp).drawBehind { drawPolygon(polygon, fill, path, turn) },
            contentAlignment = Alignment.Center,
        ) {
            val glyph = if (danger) colors.danger else colors.accent
            Icon(icon, null, Modifier.size(19.dp), tint = if (enabled) glyph else glyph.copy(alpha = 0.45f))
        }
        Spacer(Modifier.width(14.dp))
        Text(label, Modifier.weight(1f), style = Slate.type.body, color = tint)
        if (detail != null) Text(detail, style = Slate.type.mono, color = colors.textTertiary)
    }
}

@Composable
fun SheetHeader(artwork: String?, title: String, subtitle: String) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(artwork, Modifier.size(52.dp), PolygonShape(Shapes.Cookie9))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = Slate.type.bodyStrong, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = Slate.type.small, color = Slate.colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    Hairline(Modifier.padding(bottom = 6.dp))
}

/** Long-press menu for a search or channel result. */
@Composable
fun VideoActionsSheet(video: VideoItem, onDismiss: () -> Unit, showChannelAction: Boolean = true) {
    val app = LocalApp.current
    val nav = LocalNav.current
    val context = LocalPlatformContext.current
    val inLibrary = rememberInLibrary(video.id)
    SlateSheet(onDismiss) { close ->
        val actions = buildList {
            add(SongAction(Icons.Rounded.PlayArrow, "Play now", { close { app.playNow(video) } }, short = "Play"))
            add(SongAction(Icons.AutoMirrored.Rounded.PlaylistPlay, "Play next", { close { app.playNext(video) } }))
            add(SongAction(Icons.AutoMirrored.Rounded.QueueMusic, "Add to queue", { close { app.enqueue(video) } }, short = "Queue"))
            if (inLibrary) {
                add(SongAction(Icons.Rounded.TaskAlt, "In your library", {}, short = "Saved", enabled = false))
            } else if (!video.isLive) {
                add(SongAction(Icons.Rounded.Add, "Add to library", { close { app.add(video) } }, short = "Save"))
            }
            val channelId = video.channelId
            if (channelId != null && showChannelAction) {
                add(SongAction(Icons.Rounded.PersonOutline, "Open channel", { close { nav.openChannel(channelId) } }))
            }
            if (isShareable(video.id)) {
                add(SongAction(Icons.Rounded.Link, "Copy link", {
                    close {
                        val copied = ClipboardMemory.copy(context, video.title, video.url)
                        app.message(if (copied) "Link copied" else "Couldn’t access the clipboard")
                    }
                }))
                add(SongAction(Icons.Rounded.Share, "Share", { close { shareLink(context, video.title, video.url) } }))
            }
        }
        val meta = listOfNotNull(
            if (video.isLive) "Live" else video.durationSec.takeIf { it > 0 }?.let(::formatDuration),
            if (inLibrary) "In your library" else "Streaming",
        ).joinToString(" · ")
        SongMenu(video.thumbnailUrl, video.id, video.title, video.channelName, meta, actions)
    }
}

/** Menu for a track in the library, a playlist, the queue or the player. */
@Composable
fun TrackActionsSheet(
    track: Track,
    onDismiss: () -> Unit,
    onSelect: (() -> Unit)? = null,
    onRemoveFromPlaylist: (() -> Unit)? = null,
    showQueueActions: Boolean = true,
) {
    val app = LocalApp.current
    val nav = LocalNav.current
    val library = LocalDeps.current.library
    val context = LocalPlatformContext.current
    val haptics = rememberHaptics()
    // The link action needs the current library row, even when the menu opens from a stale snapshot.
    val initial = remember(track) { track.copy(needsServerLink = false) }
    val live by remember(track.id) { library.track(track.id) }.collectAsStateWithLifecycle(initial)
    val saved = rememberInLibrary(track.id) && live != null
    val current = remember(track, live, saved) {
        // An entry can outlive its library row. Keep its identity without the old file and download status.
        live?.takeIf { saved } ?: track.asVideo().asStreamTrack()
    }
    var picking by rememberSaveable { mutableStateOf(false) }
    var details by rememberSaveable { mutableStateOf(false) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    var pendingServerLink by remember(track.id) { mutableStateOf<Pair<Track, NavidromeServer>?>(null) }

    val link = pendingServerLink
    if (link != null) {
        val (target, server) = link
        ConfirmDialog(
            title = "Link server account?",
            body = "“${target.title}” will use ${server.user} on ${server.url} for future streaming. " +
                "Confirm only if this is the original account. Any local downloads will stay on this device.",
            confirmLabel = "Link account",
            onConfirm = confirm@{
                if (pendingServerLink != link) return@confirm
                app.perform("Couldn't link the server account") {
                    if (library.linkServerTrack(target.id, server)) {
                        app.message("Server account linked")
                    } else {
                        app.message("The track or server account changed. Reopen the track menu to try again.", durationMs = 4800)
                    }
                }
            },
            onDismiss = {
                pendingServerLink = null
                onDismiss()
            },
        )
        return
    }
    if (renaming) {
        NameDialog(
            title = "Rename track",
            confirmLabel = "Rename",
            onConfirm = { name ->
                app.perform("Couldn't rename the track") { library.renameTrack(current.id, name) }
            },
            onDismiss = onDismiss,
            initial = current.title,
            placeholder = "Title",
        )
        return
    }
    if (picking) {
        PlaylistPickerSheet(listOf(current), onDismiss)
        return
    }
    if (details) {
        TrackDetailsDialog(current, onDismiss)
        return
    }
    SlateSheet(onDismiss) { close ->
        val channelId = current.channelId
        val shareable = isShareable(current.id)
        val downloaded = current.downloadState == DownloadState.DONE
        val streaming = current.downloadState == DownloadState.STREAMING
        // In order of use: the first four become the tiles.
        val actions = buildList {
            if (saved) {
                val favourite = current.favorite
                add(SongAction(
                    if (favourite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    if (favourite) "Remove from favourites" else "Add to favourites",
                    {
                        // Stays open: the tile shows the change.
                        haptics.toggle(!favourite)
                        app.perform { library.setFavorite(current.id, !favourite) }
                    },
                    short = "Favourite",
                    description = "Favourite",
                    active = favourite,
                ))
            } else if (!current.isLiveStream) {
                add(SongAction(Icons.Rounded.Add, "Add to library", { close { app.add(current.asVideo()) } }, short = "Save"))
            }
            if (saved || !current.isLiveStream) add(SongAction(Icons.AutoMirrored.Rounded.PlaylistAdd, "Add to playlist", { picking = true }, short = "Playlist"))
            if (saved && streaming) {
                add(SongAction(Icons.Rounded.ArrowDownward, "Download for offline listening", { close { app.download(current) } }, short = "Download"))
            }
            if (shareable) {
                add(SongAction(Icons.Rounded.Share, "Share link", { close { shareLink(context, current.title, current.url) } }, short = "Share"))
            }
            if (showQueueActions) {
                add(SongAction(Icons.AutoMirrored.Rounded.PlaylistPlay, "Play next", { close { app.playNextTrack(current) } }))
                add(SongAction(Icons.AutoMirrored.Rounded.QueueMusic, "Add to queue", { close { app.enqueueTrack(current) } }, short = "Queue"))
            }
            if (channelId != null) {
                add(SongAction(Icons.Rounded.PersonOutline, "Open channel", { close { nav.openChannel(channelId) } }, short = "Channel"))
            }
            if (shareable) {
                add(SongAction(Icons.Rounded.Link, "Copy link", {
                    close {
                        val copied = ClipboardMemory.copy(context, current.title, current.url)
                        app.message(if (copied) "Link copied" else "Couldn’t access the clipboard")
                    }
                }))
            }
            if (downloaded) {
                add(SongAction(Icons.Rounded.MusicNote, "Share audio file", {
                    close {
                        // The sheet is gone by the time a large file finishes copying.
                        app.perform("Couldn't share the audio file") {
                            if (!shareAudioFile(context, current)) app.message("This track is no longer downloaded.")
                        }
                    }
                }))
            }
            if (saved && (downloaded || streaming)) {
                add(SongAction(Icons.Rounded.DriveFileRenameOutline, "Rename", { renaming = true }))
            }
            add(SongAction(Icons.Rounded.Info, "Details", { details = true }))
            if (saved && current.needsServerLink) {
                add(SongAction(Icons.Rounded.Link, "Link server account", linkAccount@{
                    if (pendingServerLink != null) return@linkAccount
                    when (val status = app.serverStatus.value) {
                        is ServerStatus.Connected -> pendingServerLink = current to status.server
                        ServerStatus.None -> close {
                            app.message(
                                "In Settings, go to Navidrome and connect to the original account, then try again.",
                                durationMs = 5500,
                            )
                        }
                        ServerStatus.Unknown -> close {
                            app.message("Wait for your Navidrome sign-in to load, then try again.")
                        }
                    }
                }, short = "Link"))
            }
            if (onSelect != null) add(SongAction(Icons.Rounded.CheckCircle, "Select", { close(onSelect) }))
        }
        val danger = buildList {
            if (onRemoveFromPlaylist != null) {
                add(SongAction(Icons.Rounded.DeleteOutline, "Remove from this playlist", { close(onRemoveFromPlaylist) }, danger = true))
            }
            if (saved) {
                add(SongAction(Icons.Rounded.DeleteOutline, "Remove from library", { close { app.removeTracks(listOf(current)) } }, danger = true))
            }
        }
        val meta = listOfNotNull(
            current.durationSec.takeIf { it > 0 }?.let(::formatDuration),
            if (saved) downloadStatusText(current) else if (current.isLiveStream) "Live" else "Streaming",
        ).joinToString(" · ")
        SongMenu(current.thumbnailUrl, current.id, current.title, current.channelName, meta, actions, danger)
    }
}

@Composable
fun PlaylistPickerSheet(tracks: List<Track>, onDismiss: () -> Unit, onDone: () -> Unit = {}) {
    val app = LocalApp.current
    val library = LocalDeps.current.library
    val playlists by remember { library.playlists() }.collectAsStateWithLifecycle(emptyList())
    var creating by rememberSaveable { mutableStateOf(false) }

    suspend fun addAll(playlistId: Long) {
        tracks.forEach { track ->
            // Streaming tracks must be in the library before a playlist can hold them.
            if (!library.isInLibrary(track.id).first()) library.addVideo(track.asVideo())
            library.addToPlaylist(playlistId, track.id)
        }
    }

    fun addTo(playlist: Playlist) {
        app.perform("Couldn't add to playlist") {
            addAll(playlist.id)
            app.message("Added to ${playlist.name}")
        }
        onDone()
    }

    SlateSheet(onDismiss) { close ->
        Column(Modifier.navigationBarsPadding()) {
            SectionHeader("Add to playlist", count = plural(tracks.size, "track"))
            SheetAction(Icons.Rounded.Add, "New playlist", { creating = true })
            Hairline()
            val list = rememberLazyListState()
            LazyColumn(
                Modifier.heightIn(max = 360.dp).ditherScrollEdges(list, top = 28.dp, bottom = 28.dp, color = Slate.colors.surface),
                list,
            ) {
                items(playlists, key = { it.id }) { playlist ->
                    val containsAll = tracks.all { it.id in playlist.trackIds }
                    SheetAction(
                        if (containsAll) Icons.Rounded.TaskAlt else Icons.AutoMirrored.Rounded.QueueMusic,
                        playlist.name,
                        { close { addTo(playlist) } },
                        enabled = !containsAll,
                        detail = playlist.trackIds.size.toString(),
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
        }
    }
    if (creating) {
        NameDialog(
            title = "New playlist",
            confirmLabel = "Create",
            onDismiss = { creating = false },
            onConfirm = { name ->
                app.perform("Couldn't create the playlist") {
                    addAll(library.createPlaylist(name))
                    app.message("Added to $name")
                }
                onDone()
                onDismiss()
            },
        )
    }
}

@Composable
fun ConfirmDialog(
    title: String,
    body: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    danger: Boolean = false,
    options: (@Composable () -> Unit)? = null,
) {
    SlateModal(
        onDismiss,
        title,
        buttons = {
            PillButton("Cancel", onDismiss, Modifier.weight(1f), PillStyle.Secondary)
            PillButton(
                confirmLabel,
                {
                    onConfirm()
                    onDismiss()
                },
                Modifier.weight(1f),
                if (danger) PillStyle.Danger else PillStyle.Primary,
            )
        },
    ) {
        Text(body, style = Slate.type.body, color = Slate.colors.textSecondary)
        options?.invoke()
    }
}

@Composable
fun NameDialog(
    title: String,
    confirmLabel: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    initial: String = "",
    placeholder: String = "Name",
    allowEmpty: Boolean = false,
    hint: String? = null,
    error: (String) -> String? = { null },
) {
    var value by rememberSaveable { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    val problem = error(value.trim())
    val valid = (allowEmpty || value.isNotBlank()) && problem == null
    fun submit() {
        if (!valid) return
        onConfirm(value.trim())
        onDismiss()
    }
    SlateModal(
        onDismiss,
        title,
        buttons = {
            PillButton("Cancel", onDismiss, Modifier.weight(1f), PillStyle.Secondary)
            PillButton(confirmLabel, ::submit, Modifier.weight(1f), enabled = valid)
        },
    ) {
        SlateTextField(value, { value = it }, placeholder, Modifier.fillMaxWidth(), focusRequester = focus, onSubmit = ::submit)
        val note = problem ?: hint
        if (note != null) {
            Text(
                note,
                Modifier.padding(top = 10.dp, start = 4.dp),
                style = Slate.type.small,
                color = if (problem != null) Slate.colors.danger else Slate.colors.textTertiary,
            )
        }
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}

@Composable
fun TrackDetailsDialog(track: Track, onDismiss: () -> Unit) {
    // Figures and ids in mono; names and words in the text face.
    val rows = buildList {
        add(Triple("Channel", track.channelName, false))
        add(Triple("Length", formatDuration(track.durationSec), true))
        add(Triple("Status", downloadStatusText(track), false))
        if (track.fileSizeBytes > 0) add(Triple("Size", formatBytes(track.fileSizeBytes), true))
        track.sourceUsed?.let { add(Triple("Source", it, false)) }
        if (track.addedAt > 0) add(Triple("Added", DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(track.addedAt)), false))
        add(Triple("Plays", track.playCount.toString(), true))
        add(Triple("Video id", track.id, true))
    }
    SlateModal(
        onDismiss,
        "Details",
        buttons = { PillButton("Close", onDismiss, Modifier.weight(1f), PillStyle.Secondary) },
    ) {
        Column {
            Text(track.title, style = Slate.type.bodyStrong, color = Slate.colors.text)
            Spacer(Modifier.height(12.dp))
            rows.forEach { (label, value, figure) ->
                Hairline()
                Row(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                    Text(label, Modifier.width(88.dp).alignByBaseline(), style = Slate.type.small, color = Slate.colors.textTertiary)
                    Text(
                        value,
                        Modifier.weight(1f).alignByBaseline(),
                        style = if (figure) Slate.type.mono else Slate.type.small,
                        color = Slate.colors.text,
                    )
                }
            }
        }
    }
}
