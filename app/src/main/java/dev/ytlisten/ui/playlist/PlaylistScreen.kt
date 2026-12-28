package dev.ytlisten.ui.playlist

import dev.ytlisten.platform.BackHandler
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.FormatListNumbered
import androidx.compose.material.icons.rounded.PersonOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SortByAlpha
import androidx.compose.material.icons.rounded.Timelapse
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import dev.ytlisten.platform.LocalPlatformContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ytlisten.core.Playlist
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
import dev.ytlisten.ui.components.CircleIconButton
import dev.ytlisten.ui.components.CircleStyle
import dev.ytlisten.ui.components.ConfirmDialog
import dev.ytlisten.ui.components.EmptyState
import dev.ytlisten.ui.components.MenuItem
import dev.ytlisten.ui.components.NameDialog
import dev.ytlisten.ui.components.PillButton
import dev.ytlisten.ui.components.PillStyle
import dev.ytlisten.ui.components.PopupMenu
import dev.ytlisten.ui.components.ScreenHeader
import dev.ytlisten.ui.components.SectionHeader
import dev.ytlisten.ui.components.SelectionBox
import dev.ytlisten.ui.components.SkeletonKind
import dev.ytlisten.ui.components.SkeletonRows
import dev.ytlisten.ui.components.SlateSheet
import dev.ytlisten.ui.components.SlateTextField
import dev.ytlisten.ui.components.SwipeToRemove
import dev.ytlisten.ui.components.TrackActionsSheet
import dev.ytlisten.ui.components.TrackRow
import dev.ytlisten.ui.components.appear
import dev.ytlisten.ui.components.pressScale
import dev.ytlisten.ui.components.rememberAppearance
import dev.ytlisten.ui.components.tappable
import dev.ytlisten.ui.components.tonal
import dev.ytlisten.ui.dither.Illustration
import dev.ytlisten.ui.dither.ditherScrollEdges
import dev.ytlisten.ui.library.PlaylistArt
import dev.ytlisten.ui.theme.Radius
import dev.ytlisten.ui.theme.Slate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun PlaylistScreen(playlistId: Long) {
    val model = depsViewModel(key = "playlist:$playlistId") { deps, app -> PlaylistViewModel(playlistId, deps, app) }
    val state by model.state.collectAsStateWithLifecycle()
    val queueing by model.queueingDownloads.collectAsStateWithLifecycle()
    val refreshVersion by model.downloadRefreshVersion.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_START) { model.refreshDownloads() }
    val app = LocalApp.current
    val nav = LocalNav.current
    val context = LocalPlatformContext.current
    val player = LocalDeps.current.player
    val playing by remember(player) { playbackMarker(player.state) }.collectAsStateWithLifecycle(PlaybackMarker())
    val playlistList = rememberLazyListState()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var searching by rememberSaveable(playlistId) { mutableStateOf(false) }
    var query by rememberSaveable(playlistId) { mutableStateOf("") }
    var requestSearchFocus by remember(playlistId) { mutableStateOf(false) }
    var sort by rememberSaveable(playlistId) { mutableStateOf(PlaylistSort.ORIGINAL) }
    var menu by remember { mutableStateOf<Track?>(null) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    var downloadRequest by remember(playlistId) { mutableStateOf<PlaylistDownloadRequest?>(null) }

    val playlist = state?.playlist
    val tracks = state?.tracks.orEmpty()
    val totalDurationSec = state?.totalDurationSec ?: 0
    val metadata = state?.trackMetadata.orEmpty()
    val needle = query.trim()
    val requestedSort = sort
    val sorted = remember(metadata, requestedSort) { lazy { metadata.sortedForPlaylist(requestedSort) } }
    val matches by produceState<PlaylistTrackMatches?>(null, sorted, needle) {
        value = if (requestedSort == PlaylistSort.ORIGINAL && needle.isEmpty()) null else withContext(Dispatchers.Default) {
            PlaylistTrackMatches(metadata, requestedSort, needle, sorted.value.findInPlaylist(needle))
        }
    }

    fun visibleTracks(current: PlaylistState?): List<Track>? {
        if (current?.playlist == null) return null
        val currentQuery = query.trim()
        if (sort == PlaylistSort.ORIGINAL && currentQuery.isEmpty()) return current.tracks
        return matches?.tracksFor(current.trackMetadata, current.tracks, sort, currentQuery)
    }

    val visible = visibleTracks(state)
    val downloads = state?.takeIf { it.downloadRefreshVersion == refreshVersion }?.downloads
    val filtering = needle.isNotEmpty()
    val gone = state != null && playlist == null
    LaunchedEffect(gone) { if (gone) nav.back() }

    fun finishTyping() {
        if (searching) {
            focus.clearFocus()
            keyboard?.hide()
        }
    }

    fun playVisible(trackId: String? = null, shuffle: Boolean = false) {
        val current = visibleTracks(model.state.value) ?: return
        if (current.isEmpty() || (trackId != null && current.none { it.id == trackId })) return
        finishTyping()
        app.playAvailable(current, trackId, shuffle)
    }

    fun closeSearch() {
        finishTyping()
        requestSearchFocus = false
        query = ""
        searching = false
    }

    fun openTrackMenu(trackId: String) {
        val track = visibleTracks(model.state.value)?.firstOrNull { it.id == trackId } ?: return
        finishTyping()
        menu = track
    }

    BackHandler(searching, onBack = ::closeSearch)
    val listState = if (searching) rememberLazyListState() else playlistList
    val ime = if (searching) WindowInsets.ime.asPaddingValues().calculateBottomPadding() else 0.dp
    val bottom = max(LocalBottomInset.current, ime)

    fun selectSort(selected: PlaylistSort) {
        sort = selected
        playlistList.requestScrollToItem(0)
        if (searching) listState.requestScrollToItem(0)
    }

    Column(Modifier.fillMaxSize()) {
        if (searching) {
            ScreenHeader("Find in playlist", onBack = ::closeSearch) {
                PlaylistSortButton(sort, onSelect = ::selectSort)
            }
            val field = remember { FocusRequester() }
            SlateTextField(
                query,
                {
                    query = it
                    listState.requestScrollToItem(0)
                },
                "Search by title or channel",
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                leading = Icons.Rounded.Search,
                focusRequester = field,
                imeAction = ImeAction.Search,
                onSubmit = ::finishTyping,
                autoCorrect = false,
            )
            LaunchedEffect(requestSearchFocus) {
                if (requestSearchFocus) {
                    requestSearchFocus = false
                    field.requestFocus()
                    keyboard?.show()
                }
            }
        } else {
            ScreenHeader("", onBack = nav::back) {
                if (playlist != null) {
                    CircleIconButton(Icons.Rounded.Share, "Share playlist", { sharePlaylist(context, playlist.name, tracks) }, tint = Slate.colors.textSecondary)
                    CircleIconButton(Icons.Rounded.DriveFileRenameOutline, "Rename playlist", { renaming = true }, tint = Slate.colors.textSecondary)
                    CircleIconButton(Icons.Rounded.DeleteOutline, "Delete playlist", { deleting = true }, tint = Slate.colors.textSecondary)
                }
            }
        }
        val appearance = rememberAppearance(searching)
        if (playlist == null || visible == null) {
            // Measuring a shorter loading list would clamp the saved index and discard the row key.
            SkeletonRows(SkeletonKind.Track, 6)
            return@Column
        }
        LazyColumn(Modifier.fillMaxSize().ditherScrollEdges(listState), listState, PaddingValues(bottom = bottom + 8.dp)) {
            if (!searching) item(key = "header") { PlaylistOverview(playlist, tracks, totalDurationSec) }
            item(key = "playback") {
                Row(
                    Modifier.padding(horizontal = 20.dp).padding(top = if (searching) 4.dp else 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PillButton(
                        "Play",
                        { playVisible() },
                        Modifier.weight(1f),
                        icon = Icons.Rounded.PlayArrow,
                        enabled = visible.isNotEmpty(),
                        compact = searching,
                    )
                    PillButton(
                        "Shuffle",
                        { playVisible(shuffle = true) },
                        Modifier.weight(1f),
                        PillStyle.Secondary,
                        Icons.Rounded.Shuffle,
                        enabled = visible.isNotEmpty(),
                        compact = searching,
                    )
                    CircleIconButton(Icons.Rounded.Add, "Add tracks", {
                        finishTyping()
                        adding = true
                    }, style = CircleStyle.Tonal)
                }
            }
            if (!searching && tracks.isNotEmpty()) item(key = "find") {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PillButton(
                        "Find in playlist",
                        {
                            requestSearchFocus = true
                            searching = true
                        },
                        Modifier.weight(1f),
                        style = PillStyle.Secondary,
                        icon = Icons.Rounded.Search,
                        compact = true,
                    )
                    PlaylistSortButton(sort, onSelect = ::selectSort)
                }
            }
            if (tracks.isNotEmpty()) item(key = "download") {
                PlaylistDownloadRow(downloads, queueing) {
                    if (downloads == null || refreshVersion != model.downloadRefreshVersion.value) return@PlaylistDownloadRow
                    val current = model.state.value ?: return@PlaylistDownloadRow
                    val includesHiddenResults = if (query.isBlank()) false else {
                        val currentVisible = visibleTracks(current) ?: return@PlaylistDownloadRow
                        currentVisible.size < current.tracks.size
                    }
                    finishTyping()
                    downloadRequest = PlaylistDownloadRequest(downloads, includesHiddenResults)
                }
            }
            item(key = "section") {
                SectionHeader(
                    if (filtering) "Results" else "Tracks",
                    Modifier.padding(top = if (searching) 0.dp else 6.dp),
                    count = if (filtering) "${visible.size} of ${tracks.size}" else tracks.size.toString(),
                )
            }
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
            } else if (visible.isEmpty()) {
                item(key = "noMatches") {
                    Text(
                        "No tracks match your search.",
                        Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                        style = Slate.type.body,
                        color = Slate.colors.textSecondary,
                    )
                }
            }
            items(visible, key = { it.id }, contentType = { "track" }) { track ->
                SwipeToRemove(onRemove = { model.removeWithUndo(track.id) }, modifier = Modifier.animateItem().appear(appearance, track.id)) {
                    TrackRow(
                        track,
                        onClick = { playVisible(track.id) },
                        onLongClick = { openTrackMenu(track.id) },
                        onMore = { openTrackMenu(track.id) },
                        isCurrent = playing.id == track.id,
                        isPlaying = playing.playing,
                    )
                }
            }
        }
    }

    menu?.let { track ->
        TrackActionsSheet(
            track,
            onDismiss = { menu = null },
            // The sheet closes asynchronously. The model rechecks membership by ID even if results are refreshing.
            onRemoveFromPlaylist = { model.removeWithUndo(track.id) },
            showQueueActions = visible?.any { it.id == track.id } == true,
        )
    }
    if (adding && playlist != null) AddTracksSheet(playlist, model) { adding = false }
    downloadRequest?.takeIf { playlist != null }?.let { request ->
        val batch = plural(request.summary.missing, "track")
        val total = plural(request.summary.total, "track")
        val scope = if (request.includesHiddenResults) " This includes tracks hidden by your search." else ""
        ConfirmDialog(
            "Download playlist?",
            "Queue $batch for offline listening. This applies to the whole playlist ($total).$scope",
            "Download",
            {
                if (downloadRequest === request) {
                    downloadRequest = null
                    model.download(request.summary.missingTrackIds)
                }
            },
            { downloadRequest = null },
        )
    }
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

private data class PlaylistDownloadRequest(
    val summary: PlaylistDownloadSummary,
    val includesHiddenResults: Boolean,
)

@Composable
private fun PlaylistDownloadRow(summary: PlaylistDownloadSummary?, queueing: Boolean, onClick: () -> Unit) {
    val complete = summary != null && summary.offline == summary.total
    val title = when {
        queueing -> "Queueing downloads…"
        summary == null -> "Checking downloads…"
        complete -> "Playlist downloaded"
        summary.missing == 0 -> "Downloads in progress"
        else -> "Download playlist"
    }
    val haptics = rememberHaptics()
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(Radius.m))
            .background(Slate.colors.tonal)
            .tappable(
                {
                    haptics.tick()
                    onClick()
                },
                enabled = !queueing && summary != null && summary.missing > 0,
                role = Role.Button,
            )
            .heightIn(min = 48.dp)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (complete) Icons.Rounded.DownloadDone else Icons.Rounded.ArrowDownward,
            contentDescription = null,
            modifier = Modifier.size(22.dp),
            tint = Slate.colors.accent,
        )
        Column {
            Text(title, style = Slate.type.bodyStrong, color = Slate.colors.text)
            if (summary != null) {
                val status = "${summary.offline} of ${summary.total} offline" +
                    if (summary.inProgress > 0) " · ${summary.inProgress} in progress" else ""
                Text(status, style = Slate.type.small, color = Slate.colors.textSecondary)
            }
        }
    }
}

@Composable
private fun PlaylistOverview(playlist: Playlist, tracks: List<Track>, totalDurationSec: Long) {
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
        Text(
            plural(tracks.size, "track") + if (totalDurationSec > 0) " · ${formatTotal(totalDurationSec)}" else "",
            Modifier.padding(top = 4.dp),
            style = Slate.type.small,
            color = Slate.colors.textSecondary,
            maxLines = 1,
        )
    }
}

@Composable
private fun PlaylistSortButton(selected: PlaylistSort, onSelect: (PlaylistSort) -> Unit) {
    var open by remember { mutableStateOf(false) }
    PopupMenu(
        expanded = open,
        onDismiss = { open = false },
        items = PlaylistSort.entries.map { sort ->
            val icon = when (sort) {
                PlaylistSort.ORIGINAL -> Icons.Rounded.FormatListNumbered
                PlaylistSort.TITLE -> Icons.Rounded.SortByAlpha
                PlaylistSort.CHANNEL -> Icons.Rounded.PersonOutline
                PlaylistSort.DURATION -> Icons.Rounded.Timelapse
            }
            MenuItem(sort.label, icon, selected = sort == selected) { onSelect(sort) }
        },
    ) {
        CircleIconButton(
            Icons.AutoMirrored.Rounded.Sort,
            "Sort playlist, ${selected.label}",
            { open = true },
            style = CircleStyle.Tonal,
        )
    }
}

@Composable
private fun AddTracksSheet(playlist: Playlist, model: PlaylistViewModel, onDismiss: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    // The overlay is recreated with a new key. Save its scroll position with the owning screen.
    val list = rememberLazyListState()
    val haptics = rememberHaptics()
    val members = remember(playlist.trackIds) { playlist.trackIds.toSet() }
    val options by model.addTrackOptions.collectAsStateWithLifecycle()
    val library = options.orEmpty()
    val visible = remember(library, query) {
        val needle = query.trim()
        if (needle.isEmpty()) library
        else library.filter { it.title.contains(needle, true) || it.channelName.contains(needle, true) }
    }
    SlateSheet(onDismiss) { close ->
        Column(Modifier.navigationBarsPadding()) {
            SectionHeader("Add tracks", count = "${members.size} in playlist", actionLabel = "Done", onAction = { close {} })
            SlateTextField(
                query,
                {
                    query = it
                    list.requestScrollToItem(0)
                },
                "Filter library",
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                leading = Icons.Rounded.Search,
                height = 44.dp,
            )
            if (options == null) {
                // Keep the saved anchor while the shared library query restarts after backgrounding.
                SkeletonRows(SkeletonKind.Track, 3, Modifier.heightIn(min = 240.dp))
                return@Column
            }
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
                                if (library.isEmpty()) "Your library is empty." else "Nothing matches.",
                                style = Slate.type.body,
                                color = Slate.colors.textSecondary,
                            )
                        }
                    }
                }
                items(visible, key = { it.id }) { track ->
                    val inside = track.id in members
                    val presses = remember { MutableInteractionSource() }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .pressScale(presses, 0.98f)
                            .toggleable(inside, presses, LocalIndication.current, role = Role.Checkbox) { checked ->
                                haptics.toggle(checked)
                                if (checked) model.add(track.id) else model.remove(track.id)
                            }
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
