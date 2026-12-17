package dev.ytlisten.ui.components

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import design.dither.components.DitherDialog
import design.dither.components.DitherSheet
import design.dither.components.DitherTextField
import design.dither.components.Hairline
import design.dither.components.Overline
import design.dither.components.PillButton
import design.dither.components.PillStyle
import design.dither.components.SectionHeader
import design.dither.components.drawPolygon
import design.dither.components.pressScale
import design.dither.shapes.PolygonShape
import design.dither.shapes.Shapes
import design.dither.theme.Dither
import design.dither.theme.Motion
import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.Playlist
import dev.ytlisten.core.Track
import dev.ytlisten.core.VideoItem
import dev.ytlisten.ui.common.ClipboardMemory
import dev.ytlisten.ui.common.LocalApp
import dev.ytlisten.ui.common.LocalDeps
import dev.ytlisten.ui.common.LocalNav
import dev.ytlisten.ui.common.asVideo
import dev.ytlisten.ui.common.formatBytes
import dev.ytlisten.ui.common.formatDuration
import dev.ytlisten.ui.common.plural
import dev.ytlisten.ui.common.shareAudioFile
import dev.ytlisten.ui.common.shareLink
import dev.ytlisten.ui.common.url
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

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
    val colors = Dither.colors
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
        Text(label, Modifier.weight(1f), style = Dither.type.body, color = tint)
        if (detail != null) Text(detail, style = Dither.type.mono, color = colors.textTertiary)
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
            Text(title, style = Dither.type.bodyStrong, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = Dither.type.small, color = Dither.colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    Hairline(Modifier.padding(bottom = 6.dp))
}

/** Long-press menu for a search or channel result. */
@Composable
fun VideoActionsSheet(video: VideoItem, onDismiss: () -> Unit, showChannelAction: Boolean = true) {
    val app = LocalApp.current
    val nav = LocalNav.current
    val context = LocalContext.current
    val inLibrary = rememberInLibrary(video.id)
    DitherSheet(onDismiss) { close ->
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            SheetHeader(video.thumbnailUrl, video.title, video.channelName)
            SheetAction(Icons.Rounded.PlayArrow, "Play now", { close { app.playNow(video) } }, detail = if (inLibrary) null else "STREAM")
            SheetAction(Icons.AutoMirrored.Rounded.PlaylistPlay, "Play next", { close { app.playNext(video) } })
            SheetAction(Icons.AutoMirrored.Rounded.QueueMusic, "Add to queue", { close { app.enqueue(video) } })
            if (inLibrary) {
                SheetAction(Icons.Rounded.TaskAlt, "In your library", {}, enabled = false)
            } else {
                SheetAction(Icons.Rounded.Add, "Add to library", { close { app.add(video) } })
            }
            val channelId = video.channelId
            if (channelId != null && showChannelAction) {
                SheetAction(Icons.Rounded.PersonOutline, "Open channel", { close { nav.openChannel(channelId) } })
            }
            SheetAction(Icons.Rounded.Link, "Copy link", {
                close {
                    ClipboardMemory.copy(context, video.title, video.url)
                    app.message("Link copied")
                }
            })
            SheetAction(Icons.Rounded.Share, "Share", { close { shareLink(context, video.title, video.url) } })
            Spacer(Modifier.height(10.dp))
        }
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
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val saved = rememberInLibrary(track.id)
    val live by remember(track.id) { library.track(track.id) }.collectAsStateWithLifecycle(track)
    val current = live ?: track
    var picking by rememberSaveable { mutableStateOf(false) }
    var details by rememberSaveable { mutableStateOf(false) }
    var renaming by rememberSaveable { mutableStateOf(false) }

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
    DitherSheet(onDismiss) { close ->
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            SheetHeader(current.thumbnailUrl, current.title, current.channelName)
            if (showQueueActions) {
                SheetAction(Icons.AutoMirrored.Rounded.PlaylistPlay, "Play next", { close { app.playNextTrack(current) } })
                SheetAction(Icons.AutoMirrored.Rounded.QueueMusic, "Add to queue", { close { app.enqueueTrack(current) } })
            }
            SheetAction(Icons.AutoMirrored.Rounded.PlaylistAdd, "Add to playlist", { picking = true })
            if (saved) {
                SheetAction(
                    if (current.favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    if (current.favorite) "Remove from favourites" else "Add to favourites",
                    { close { app.perform { library.setFavorite(current.id, !current.favorite) } } },
                )
            } else {
                SheetAction(Icons.Rounded.Add, "Add to library", { close { app.add(current.asVideo()) } })
            }
            val channelId = current.channelId
            if (channelId != null) {
                SheetAction(Icons.Rounded.PersonOutline, "Open channel", { close { nav.openChannel(channelId) } })
            }
            SheetAction(Icons.Rounded.Link, "Copy link", {
                close {
                    ClipboardMemory.copy(context, current.title, current.url)
                    app.message("Link copied")
                }
            })
            SheetAction(Icons.Rounded.Share, "Share link", { close { shareLink(context, current.title, current.url) } })
            if (current.downloadState == DownloadState.DONE) {
                SheetAction(Icons.Rounded.MusicNote, "Share audio file", {
                    close { scope.launch { shareAudioFile(context, current) } }
                })
            }
            if (saved && current.downloadState == DownloadState.DONE) {
                SheetAction(Icons.Rounded.DriveFileRenameOutline, "Rename", { renaming = true })
            }
            SheetAction(Icons.Rounded.Info, "Details", { details = true })
            if (onSelect != null) SheetAction(Icons.Rounded.CheckCircle, "Select", { close(onSelect) })
            if (onRemoveFromPlaylist != null) {
                SheetAction(Icons.Rounded.DeleteOutline, "Remove from this playlist", { close(onRemoveFromPlaylist) })
            }
            if (saved) {
                SheetAction(Icons.Rounded.DeleteOutline, "Remove from library", { close { app.removeTracks(listOf(current)) } }, danger = true)
            }
            Spacer(Modifier.height(10.dp))
        }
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

    DitherSheet(onDismiss) { close ->
        Column(Modifier.navigationBarsPadding()) {
            SectionHeader("Add to playlist", count = plural(tracks.size, "track"))
            SheetAction(Icons.Rounded.Add, "New playlist", { creating = true })
            Hairline()
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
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
) {
    DitherDialog(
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
        Text(body, style = Dither.type.body, color = Dither.colors.textSecondary)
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
    DitherDialog(
        onDismiss,
        title,
        buttons = {
            PillButton("Cancel", onDismiss, Modifier.weight(1f), PillStyle.Secondary)
            PillButton(confirmLabel, ::submit, Modifier.weight(1f), enabled = valid)
        },
    ) {
        DitherTextField(value, { value = it }, placeholder, Modifier.fillMaxWidth(), focusRequester = focus, onSubmit = ::submit)
        val note = problem ?: hint
        if (note != null) {
            Text(
                note,
                Modifier.padding(top = 10.dp, start = 4.dp),
                style = Dither.type.small,
                color = if (problem != null) Dither.colors.danger else Dither.colors.textTertiary,
            )
        }
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}

@Composable
fun TrackDetailsDialog(track: Track, onDismiss: () -> Unit) {
    val rows = buildList {
        add("Channel" to track.channelName)
        add("Length" to formatDuration(track.durationSec))
        add("Status" to downloadStatusText(track))
        if (track.fileSizeBytes > 0) add("Size" to formatBytes(track.fileSizeBytes))
        track.sourceUsed?.let { add("Source" to it) }
        if (track.addedAt > 0) add("Added" to DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(track.addedAt)))
        add("Plays" to track.playCount.toString())
        add("Video id" to track.id)
    }
    DitherDialog(
        onDismiss,
        "Details",
        buttons = { PillButton("Close", onDismiss, Modifier.weight(1f), PillStyle.Secondary) },
    ) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(track.title, style = Dither.type.bodyStrong, color = Dither.colors.text)
            Spacer(Modifier.height(12.dp))
            rows.forEach { (label, value) ->
                Hairline()
                Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                    Overline(label, Modifier.width(88.dp))
                    Text(value, Modifier.weight(1f), style = Dither.type.mono, color = Dither.colors.text)
                }
            }
        }
    }
}
