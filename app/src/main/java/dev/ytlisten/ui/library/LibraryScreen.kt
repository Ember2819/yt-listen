package dev.ytlisten.ui.library

import android.os.StatFs
import dev.ytlisten.ui.components.rememberAppearance
import dev.ytlisten.ui.components.appear
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.SortByAlpha
import androidx.compose.material.icons.rounded.Timelapse
import androidx.compose.ui.graphics.vector.ImageVector
import dev.ytlisten.ui.components.Dock
import dev.ytlisten.ui.components.DockedBar
import dev.ytlisten.ui.components.CircleToggle
import dev.ytlisten.ui.components.PopupMenu
import dev.ytlisten.ui.components.MenuItem
import dev.ytlisten.ui.components.CircleStyle
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PersonOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.ytlisten.core.Playlist
import dev.ytlisten.core.SavedChannel
import dev.ytlisten.core.SortOrder
import dev.ytlisten.core.Track
import dev.ytlisten.extract.YouTubeLinks
import dev.ytlisten.ui.common.LocalApp
import dev.ytlisten.ui.common.LocalBottomInset
import dev.ytlisten.ui.common.LocalDeps
import dev.ytlisten.ui.common.LocalNav
import dev.ytlisten.ui.common.OnReselect
import dev.ytlisten.ui.common.PlaybackMarker
import dev.ytlisten.ui.common.depsViewModel
import dev.ytlisten.ui.common.formatBytes
import dev.ytlisten.ui.common.formatTotal
import dev.ytlisten.ui.common.playbackMarker
import dev.ytlisten.ui.common.plural
import dev.ytlisten.ui.common.rememberHaptics
import dev.ytlisten.ui.common.sharePlaylist
import dev.ytlisten.ui.common.shareTracks
import dev.ytlisten.ui.components.PillStyle
import dev.ytlisten.ui.components.ChannelRow
import dev.ytlisten.ui.components.ConfirmDialog
import dev.ytlisten.ui.components.EmptyState
import dev.ytlisten.ui.components.Hairline
import dev.ytlisten.ui.components.NameDialog
import dev.ytlisten.ui.components.PlaylistPickerSheet
import dev.ytlisten.ui.components.SectionHeader
import dev.ytlisten.ui.components.SegmentedTabs
import dev.ytlisten.ui.components.SheetAction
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
import dev.ytlisten.ui.server.ServerStatus
import dev.ytlisten.ui.theme.Motion
import dev.ytlisten.ui.theme.Radius
import dev.ytlisten.ui.theme.Slate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val tabs = listOf("Tracks", "Channels", "Playlists", "Downloads")
private const val DOWNLOADS_TAB = 3

private val SortOrder.label: String
    get() = when (this) {
        SortOrder.RECENTLY_ADDED -> "Recently added"
        SortOrder.RECENTLY_PLAYED -> "Recently played"
        SortOrder.TITLE -> "Title"
        SortOrder.CHANNEL -> "Channel"
        SortOrder.DURATION -> "Duration"
        SortOrder.MOST_PLAYED -> "Most played"
    }

@Composable
fun LibraryScreen() {
    val model = depsViewModel { deps, app -> LibraryViewModel(deps, app) }
    val app = LocalApp.current
    val nav = LocalNav.current
    val haptics = rememberHaptics()
    val focus = LocalFocusManager.current
    val context = LocalContext.current
    val tab by app.libraryTab.collectAsStateWithLifecycle()
    val server by app.serverStatus.collectAsStateWithLifecycle()
    val overview by model.overview.collectAsStateWithLifecycle()
    val storage by model.storage.collectAsStateWithLifecycle()
    var menu by remember { mutableStateOf<Track?>(null) }
    var picking by remember { mutableStateOf<List<Track>?>(null) }
    val selecting = model.selection.isNotEmpty()
    val bottom = LocalBottomInset.current

    BackHandler(selecting) { model.clearSelection() }
    if (tab == DOWNLOADS_TAB) {
        LifecycleEventEffect(Lifecycle.Event.ON_START) { model.refreshDownloads() }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val ime = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
        // Keep the same lazy-list structure as the keyboard opens so typing retains focus.
        val shortWindow = maxHeight < 480.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.5f)
        val pinHeader = !shortWindow && maxHeight - ime >= 360.dp
        val header: @Composable () -> Unit = {
            AnimatedContent(selecting, transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(90)) }, label = "header") { inSelection ->
                if (inSelection) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 84.dp).padding(start = 12.dp, end = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircleIconButton(Icons.Rounded.Close, "Clear selection", model::clearSelection)
                        Text(
                            "${model.selection.size} selected",
                            Modifier.weight(1f).padding(start = 10.dp),
                            style = Slate.type.headline,
                        )
                        CircleIconButton(Icons.Rounded.DoneAll, "Select all", model::selectAll)
                    }
                } else {
                    Column(Modifier.fillMaxWidth().heightIn(min = 84.dp).padding(start = 20.dp, end = 10.dp, top = 6.dp)) {
                        // The server button sits on the title's line, not floating against the whole block.
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("Library", Modifier.weight(1f).semantics { heading() }, style = Slate.type.display)
                            if (server == ServerStatus.None) {
                                CircleIconButton(Icons.Rounded.Dns, "Connect to Navidrome", nav::openServer, tint = Slate.colors.textSecondary)
                            }
                        }
                        Text(
                            "${plural(overview.trackCount, "track")} · ${formatBytes(storage)} on device",
                            style = Slate.type.small,
                            color = Slate.colors.textSecondary,
                            maxLines = 1,
                        )
                    }
                }
            }
            SegmentedTabs(
                tabs,
                tab,
                {
                    focus.clearFocus()
                    model.clearSelection()
                    app.libraryTab.value = it
                },
                badges = mapOf(DOWNLOADS_TAB to overview.downloadBadgeCount),
            )
        }
        val layout = TabLayout(maxOf(ime, bottom), header.takeIf { shortWindow })
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            if (pinHeader) header()
            val holder = rememberSaveableStateHolder()
            AnimatedContent(
                tab,
                Modifier.fillMaxSize(),
                transitionSpec = {
                    val direction = if (targetState > initialState) 1 else -1
                    (fadeIn(tween(220, delayMillis = 40)) + slideInHorizontally(Motion.snappy()) { direction * it / 12 }) togetherWith
                        (fadeOut(tween(90)) + slideOutHorizontally(tween(120)) { -direction * it / 16 })
                },
                label = "libraryTab",
            ) { shown ->
                holder.SaveableStateProvider(shown) {
                    when (shown) {
                        0 -> TracksTab(model, layout, selecting) { menu = it }
                        1 -> ChannelsTab(model, layout, active = shown == tab)
                        2 -> PlaylistsTab(model, layout, active = shown == tab)
                        else -> DownloadsTab(model, storage, layout) { menu = it }
                    }
                }
            }
        }

        if (selecting) {
            DisposableEffect(Unit) {
                val undock = app.dockBar()
                onDispose { undock() }
            }
        }
        AnimatedVisibility(
            selecting,
            Modifier.align(Alignment.BottomCenter).padding(bottom = (bottom - Dock.Clearance + Dock.Gap).coerceAtLeast(0.dp)),
            enter = slideInVertically(Motion.snappy()) { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
        ) {
            DockedBar {
                PillButton("Play", {
                    app.playAll(model.selectedTracks())
                    model.clearSelection()
                }, Modifier.weight(1f), icon = Icons.Rounded.PlayArrow)
                PillButton("Playlist", { picking = model.selectedTracks() }, Modifier.weight(1f), PillStyle.Secondary, Icons.AutoMirrored.Rounded.PlaylistAdd)
                CircleIconButton(Icons.Rounded.Share, "Share selected", {
                    shareTracks(context, model.selectedTracks())
                    model.clearSelection()
                })
                CircleIconButton(
                    Icons.Rounded.DeleteOutline,
                    "Delete selected",
                    {
                        haptics.confirm()
                        model.deleteSelected()
                    },
                    tint = Slate.colors.danger,
                    style = CircleStyle.Outline,
                    haptic = false,
                )
            }
        }
    }

    menu?.let { track ->
        TrackActionsSheet(track, onDismiss = { menu = null }, onSelect = if (tab == 0) ({ model.toggle(track.id) }) else null)
    }
    picking?.let { chosen ->
        PlaylistPickerSheet(chosen, onDismiss = { picking = null }, onDone = { model.clearSelection() })
    }
}

private class TabLayout(val bottom: Dp, val scrollingHeader: (@Composable () -> Unit)?)

@Composable
private fun TabList(
    layout: TabLayout,
    state: LazyListState = rememberLazyListState(),
    content: LazyListScope.() -> Unit,
) {
    val docked = LocalApp.current.dockedBars > 0
    OnReselect(2) { state.animateScrollToItem(0) }
    val header = layout.scrollingHeader
    val clearance = layout.bottom + if (docked) 76.dp else 8.dp
    // In a short pane, bring-into-view and accessibility scrolling must stop above the dock.
    val viewport = if (header != null) Modifier.padding(bottom = clearance) else Modifier
    LazyColumn(
        Modifier.fillMaxSize().then(viewport).ditherScrollEdges(state),
        state,
        PaddingValues(bottom = if (header == null) clearance else 0.dp),
    ) {
        if (header != null) item(key = "ui:library-header") { Column { header() } }
        content()
    }
}

@Composable
private fun <T> SearchableTabList(
    rows: List<T>?,
    name: (T) -> String,
    searchLabel: String,
    active: Boolean,
    layout: TabLayout,
    content: LazyListScope.(visible: List<T>, finishTyping: () -> Unit) -> Unit,
) {
    val all = rows.orEmpty()
    var query by rememberSaveable { mutableStateOf("") }
    // Filter edits scroll the results without moving the unfiltered list.
    val browseList = rememberLazyListState()
    val searchList = rememberLazyListState()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val filtering = all.isNotEmpty() && query.isNotBlank()
    val visible = remember(all, query) { all.filterLibraryNames(query, name) }

    fun finishTyping() {
        focus.clearFocus()
        keyboard?.hide()
    }

    BackHandler(active && all.isNotEmpty() && query.isNotEmpty()) {
        finishTyping()
        query = ""
    }
    // Drop any saved query when the last row is removed. A loading list can still return.
    if (rows?.isEmpty() == true) LaunchedEffect(Unit) { query = "" }

    val scrollFilter = layout.scrollingHeader != null
    val filter: @Composable () -> Unit = {
        if (all.isNotEmpty()) {
            SlateTextField(
                query,
                {
                    query = it
                    searchList.requestScrollToItem(if (scrollFilter) 1 else 0)
                },
                searchLabel,
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 2.dp),
                leading = Icons.Rounded.Search,
                imeAction = ImeAction.Search,
                onSubmit = ::finishTyping,
                height = 44.dp,
                autoCorrect = false,
            )
        }
    }
    Column(Modifier.fillMaxSize()) {
        if (!scrollFilter) filter()
        TabList(layout, if (filtering) searchList else browseList) {
            if (scrollFilter && all.isNotEmpty()) item(key = "ui:library-filter") { filter() }
            content(visible, ::finishTyping)
            if (filtering && visible.isEmpty()) {
                item(key = "noMatches") {
                    Text(
                        "Nothing matches your search.",
                        Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                        style = Slate.type.body,
                        color = Slate.colors.textSecondary,
                    )
                }
            }
        }
    }
}

@Composable
private fun TracksTab(model: LibraryViewModel, layout: TabLayout, selecting: Boolean, onMenu: (Track) -> Unit) {
    val tracks by model.tracks.collectAsStateWithLifecycle()
    val list = tracks
    val appearance = rememberAppearance()
    val app = LocalApp.current
    val nav = LocalNav.current
    val player = LocalDeps.current.player
    val haptics = rememberHaptics()
    val focus = LocalFocusManager.current
    val playing by remember(player) { playbackMarker(player.state) }.collectAsStateWithLifecycle(PlaybackMarker())
    val sort by model.sort.collectAsStateWithLifecycle()
    val favourites by model.favouritesOnly.collectAsStateWithLifecycle()

    TabList(layout) {
        if (list == null) {
            item { SkeletonRows(SkeletonKind.Track, 8, Modifier.padding(top = 12.dp)) }
            return@TabList
        }
        if (list.total.isEmpty()) {
            item(key = "empty") {
                EmptyState(
                    Illustration.Disc,
                    "Your library is empty",
                    "Add videos from Search and their audio is kept here for offline listening.",
                    Modifier.padding(top = 24.dp),
                    actionLabel = "Search YouTube",
                    onAction = nav::openSearch,
                )
            }
            return@TabList
        }
        item(key = "filter") {
            Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                SlateTextField(
                    model.query,
                    model::onQueryChange,
                    "Filter library",
                    Modifier.weight(1f),
                    leading = Icons.Rounded.Search,
                    imeAction = ImeAction.Search,
                    onSubmit = { focus.clearFocus() },
                    height = 44.dp,
                )
                Spacer(Modifier.width(8.dp))
                CircleToggle(
                    favourites,
                    if (favourites) "Show all tracks" else "Show favourites only",
                    {
                        haptics.toggle(!favourites)
                        model.toggleFavouritesOnly()
                    },
                    haptic = false,
                ) { tint ->
                    Icon(
                        if (favourites) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        null,
                        Modifier.size(20.dp),
                        tint = tint,
                    )
                }
                Spacer(Modifier.width(8.dp))
                SortButton(sort, model::setSort)
            }
        }
        item(key = "playRow") {
            Row(Modifier.padding(horizontal = 16.dp).padding(top = 12.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton("Play all", { app.playAll(list.visible) }, Modifier.weight(1f), icon = Icons.Rounded.PlayArrow, enabled = list.visible.isNotEmpty())
                PillButton("Shuffle all", { app.playAll(list.visible, shuffle = true) }, Modifier.weight(1f), PillStyle.Secondary, Icons.Rounded.Shuffle, enabled = list.visible.isNotEmpty())
            }
        }
        item(key = "count") {
            SectionHeader(
                sort.label,
                Modifier.padding(top = 10.dp),
                count = if (list.visible.size == list.total.size) list.total.size.toString() else "${list.visible.size}/${list.total.size}",
            )
        }
        if (list.visible.isEmpty()) {
            item(key = "noMatch") {
                EmptyState(
                    Illustration.Search,
                    "Nothing matches",
                    if (favourites && model.query.isBlank()) "Mark tracks as favourites and they'll show up here." else "Try another filter.",
                )
            }
        }
        items(list.visible, key = { it.id }, contentType = { "track" }) { track ->
            val isCurrent = playing.id == track.id
            SwipeToRemove(
                onRemove = { app.removeTracks(listOf(track)) },
                modifier = Modifier.animateItem().appear(appearance, track.id),
                enabled = !selecting,
            ) {
                TrackRow(
                    track,
                    onClick = {
                        if (selecting) {
                            haptics.tick()
                            model.toggle(track.id)
                        } else {
                            focus.clearFocus()
                            app.playAvailable(list.visible, track.id, shuffle = false)
                        }
                    },
                    onLongClick = { model.toggle(track.id) },
                    onMore = { onMenu(track) },
                    isCurrent = isCurrent,
                    isPlaying = isCurrent && playing.playing,
                    selectionMode = selecting,
                    selected = track.id in model.selection,
                )
            }
        }
    }
}

private val SortOrder.icon: ImageVector
    get() = when (this) {
        SortOrder.RECENTLY_ADDED -> Icons.Rounded.Schedule
        SortOrder.RECENTLY_PLAYED -> Icons.Rounded.History
        SortOrder.TITLE -> Icons.Rounded.SortByAlpha
        SortOrder.CHANNEL -> Icons.Rounded.PersonOutline
        SortOrder.DURATION -> Icons.Rounded.Timelapse
        SortOrder.MOST_PLAYED -> Icons.AutoMirrored.Rounded.TrendingUp
    }

@Composable
private fun SortButton(selected: SortOrder, onSelect: (SortOrder) -> Unit) {
    var open by remember { mutableStateOf(false) }
    PopupMenu(
        expanded = open,
        onDismiss = { open = false },
        items = SortOrder.entries.map { order -> MenuItem(order.label, order.icon, selected = order == selected) { onSelect(order) } },
    ) {
        CircleIconButton(
            Icons.AutoMirrored.Rounded.Sort,
            "Sort: ${selected.label}",
            { open = true },
            // Tonal like the favourites toggle beside it, so the two read as one set of controls.
            style = CircleStyle.Tonal,
        )
    }
}

@Composable
private fun ChannelsTab(model: LibraryViewModel, layout: TabLayout, active: Boolean) {
    val channels by model.channels.collectAsStateWithLifecycle()
    val nav = LocalNav.current
    var menu by remember { mutableStateOf<SavedChannel?>(null) }
    val list = channels
    SearchableTabList(list, SavedChannel::name, "Search saved channels", active, layout) { visible, finishTyping ->
        if (list == null) {
            item { SkeletonRows(SkeletonKind.Channel, 6, Modifier.padding(top = 12.dp)) }
        } else if (list.isEmpty()) {
            item(key = "empty") {
                EmptyState(
                    Illustration.Wave,
                    "No saved channels",
                    "Save a channel to keep it close, and optionally add its new uploads automatically.",
                    Modifier.padding(top = 24.dp),
                    actionLabel = "Find channels",
                    onAction = nav::openSearch,
                )
            }
        } else {
            item(key = "refresh") {
                Column(Modifier.padding(horizontal = 16.dp).padding(top = 14.dp, bottom = 6.dp)) {
                    PillButton(
                        if (model.refreshing) "Checking…" else "Check for new uploads",
                        {
                            finishTyping()
                            model.refreshChannels()
                        },
                        Modifier.fillMaxWidth(),
                        PillStyle.Secondary,
                        Icons.Rounded.Refresh,
                        loading = model.refreshing,
                    )
                    if (model.refreshing) {
                        dev.ytlisten.ui.dither.DitherProgressBar({ 0f }, Modifier.padding(top = 8.dp), height = 3.dp, indeterminate = true)
                    }
                }
            }
            items(visible, key = { it.id }) { channel ->
                val openMenu = {
                    finishTyping()
                    menu = channel
                }
                ChannelRow(
                    channel.name,
                    channel.avatarUrl,
                    if (channel.autoDownload) "Auto-adds new uploads" else "Saved",
                    onClick = {
                        finishTyping()
                        nav.openChannel(channel.id)
                    },
                    modifier = Modifier.animateItem(),
                    onLongClick = openMenu,
                ) {
                    CircleIconButton(Icons.Rounded.MoreVert, "More options for ${channel.name}", openMenu, tint = Slate.colors.textTertiary)
                }
            }
        }
    }
    menu?.let { channel ->
        SlateSheet({ menu = null }) { close ->
            Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 10.dp)) {
                SectionHeader(channel.name)
                SheetAction(Icons.Rounded.PersonOutline, "Open channel", { close { nav.openChannel(channel.id) } })
                SheetAction(
                    if (channel.autoDownload) Icons.Rounded.Close else Icons.Rounded.Add,
                    if (channel.autoDownload) "Stop auto-adding uploads" else "Auto-add new uploads",
                    { close { model.setAutoAdd(channel, !channel.autoDownload) } },
                )
                SheetAction(Icons.Rounded.DeleteOutline, "Remove channel", { close { model.removeChannel(channel) } }, danger = true)
            }
        }
    }
}

@Composable
private fun PlaylistsTab(model: LibraryViewModel, layout: TabLayout, active: Boolean) {
    val playlists by model.playlistRows.collectAsStateWithLifecycle()
    val app = LocalApp.current
    val nav = LocalNav.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var creating by rememberSaveable { mutableStateOf(false) }
    var importing by rememberSaveable { mutableStateOf(false) }
    var menuId by remember { mutableStateOf<Long?>(null) }
    var renaming by remember { mutableStateOf<Playlist?>(null) }
    var deleting by remember { mutableStateOf<Playlist?>(null) }

    val list = playlists
    SearchableTabList(list, { it.playlist.name }, "Search saved playlists", active, layout) { visible, finishTyping ->
        item(key = "new") {
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 14.dp, bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                PillButton("New playlist", {
                    finishTyping()
                    creating = true
                }, Modifier.weight(1f), PillStyle.Secondary, Icons.Rounded.Add)
                PillButton("Import link", {
                    finishTyping()
                    importing = true
                }, Modifier.weight(1f), PillStyle.Secondary, Icons.Rounded.Link)
            }
        }
        if (list == null) {
            item { SkeletonRows(SkeletonKind.Track, 5, Modifier.padding(top = 12.dp)) }
        } else if (list.isEmpty()) {
            item(key = "empty") {
                EmptyState(
                    Illustration.Stack,
                    "No playlists yet",
                    "Group tracks from your library or import a playlist from YouTube.",
                    Modifier.padding(top = 24.dp),
                )
            }
        } else {
            items(visible, key = { it.playlist.id }) { entry ->
                val playlist = entry.playlist
                val openMenu = {
                    finishTyping()
                    menuId = playlist.id
                }
                Row(
                    Modifier
                        .animateItem()
                        .fillMaxWidth()
                        .tappable({
                            finishTyping()
                            nav.openPlaylist(playlist.id)
                        }, openMenu, scale = 0.98f)
                        .padding(start = 20.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PlaylistCoverArt(entry.covers, Modifier.size(60.dp))
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(playlist.name, style = Slate.type.bodyStrong, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (entry.pinned) PlaylistPin()
                            val length = entry.durationSec
                            Text(
                                plural(entry.count, "track") + if (length > 0) " · ${formatTotal(length)}" else "",
                                style = Slate.type.small,
                                color = Slate.colors.textSecondary,
                                maxLines = 1,
                            )
                        }
                    }
                    CircleIconButton(Icons.Rounded.MoreVert, "More options for ${playlist.name}", openMenu, tint = Slate.colors.textTertiary)
                }
            }
        }
    }

    if (creating) {
        NameDialog("New playlist", "Create", { name -> model.createPlaylist(name) { nav.openPlaylist(it) } }, { creating = false })
    }
    if (importing) {
        NameDialog(
            "Import YouTube playlist", "Preview",
            onConfirm = { YouTubeLinks.playlistId(it)?.let(app::openPlaylistLink) },
            onDismiss = { importing = false },
            placeholder = "Paste a playlist link",
            hint = "Use a public or unlisted playlist from YouTube or YouTube Music.",
            error = { if (it.isNotBlank() && YouTubeLinks.playlistId(it) == null) "Enter a YouTube playlist link." else null },
        )
    }
    menuId?.let { id -> playlists?.firstOrNull { it.playlist.id == id } }?.let { entry ->
        val playlist = entry.playlist
        SlateSheet({ menuId = null }) { close ->
            Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 10.dp)) {
                SectionHeader(playlist.name)
                if (entry.count > 0) {
                    SheetAction(Icons.AutoMirrored.Rounded.QueueMusic, "Add to queue", {
                        close { app.enqueuePlaylist { model.playlistTracks(playlist) } }
                    })
                }
                SheetAction(Icons.Rounded.PushPin, if (entry.pinned) "Unpin playlist" else "Pin playlist", {
                    close { model.setPlaylistPinned(playlist.id, !entry.pinned) }
                })
                SheetAction(Icons.Rounded.Share, "Share playlist", {
                    close {
                        scope.launch { sharePlaylist(context, playlist.name, model.playlistTracks(playlist)) }
                    }
                })
                SheetAction(Icons.Rounded.DriveFileRenameOutline, "Rename", { close { renaming = playlist } })
                SheetAction(Icons.Rounded.DeleteOutline, "Delete playlist", { close { deleting = playlist } }, danger = true)
            }
        }
    }
    renaming?.let { playlist ->
        NameDialog("Rename playlist", "Rename", { model.renamePlaylist(playlist.id, it) }, { renaming = null }, initial = playlist.name)
    }
    deleting?.let { playlist ->
        ConfirmDialog(
            "Delete “${playlist.name}”?",
            "The tracks stay in your library.",
            "Delete",
            { model.deletePlaylist(playlist.id) },
            { deleting = null },
            danger = true,
        )
    }
}

@Composable
private fun DownloadsTab(model: LibraryViewModel, storage: Long, layout: TabLayout, onMenu: (Track) -> Unit) {
    val app = LocalApp.current
    val downloads by model.downloads.collectAsStateWithLifecycle()
    val list = downloads

    fun LazyListScope.group(label: String, tracks: List<Track>, action: String? = null, onAction: () -> Unit = {}) {
        if (tracks.isEmpty()) return
        item(key = "h-$label") {
            SectionHeader(label, Modifier.animateItem().padding(top = 6.dp), count = tracks.size.toString(), actionLabel = action, onAction = onAction)
        }
        items(tracks, key = { it.id }, contentType = { "track" }) { track ->
            SwipeToRemove(onRemove = { app.removeTracks(listOf(track)) }, modifier = Modifier.animateItem()) {
                TrackRow(
                    track,
                    onClick = { app.playAvailable(listOf(track), track.id, shuffle = false) },
                    onLongClick = { onMenu(track) },
                    onMore = { onMenu(track) },
                )
            }
        }
    }

    TabList(layout) {
        if (list == null) {
            item { SkeletonRows(SkeletonKind.Track, 6, Modifier.padding(top = 12.dp)) }
            return@TabList
        }
        val (trackCount, active, failed, paused, done) = list
        item(key = "storage") { StorageCard(storage, done.size) }
        if (active.isEmpty() && failed.isEmpty() && paused.isEmpty()) {
            item(key = "idle") {
                EmptyState(
                    Illustration.Download,
                    "Nothing downloading",
                    if (trackCount > done.size) "Tap the download arrow beside a track to keep it offline." else if (done.isEmpty()) "Downloads will appear here." else "Everything in your library is on this device.",
                )
            }
        }
        group("In progress", active)
        group("Failed", failed, "Retry all") { model.retryAll(failed) }
        group("Paused", paused, "Resume all") { model.retryAll(paused) }
        group("On device", done)
    }
}

@Composable
private fun StorageCard(bytes: Long, count: Int) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val completedBytes by rememberUpdatedState(bytes)
    var freeBytes by remember(context) { mutableStateOf<Long?>(null) }
    var resumeCount by remember(lifecycle) { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumeCount++ }
    LaunchedEffect(context, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // The first emission refreshes on start. A resume can also happen without a new start.
            snapshotFlow { completedBytes to resumeCount }.collect {
                freeBytes = withContext(Dispatchers.IO) {
                    try {
                        val directory = context.filesDir ?: return@withContext null
                        StatFs(directory.absolutePath).availableBytes.takeIf { it >= 0 }
                    } catch (_: IllegalArgumentException) {
                        null
                    } catch (_: SecurityException) {
                        null
                    }
                }
            }
        }
    }

    val colors = Slate.colors
    val free = freeBytes
    val shape = RoundedCornerShape(Radius.l)
    Column(
        Modifier
            .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surface)
            .padding(horizontal = 18.dp, vertical = 16.dp)
            .semantics(mergeDescendants = true) {},
    ) {
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Column(Modifier.alignByBaseline().padding(end = 12.dp)) {
                Text(formatBytes(bytes), style = Slate.type.monoLarge.copy(fontSize = 34.sp, lineHeight = 40.sp))
                Text("Storage used", style = Slate.type.small, color = colors.textSecondary)
            }
            Text(
                if (free == null) "Free space unavailable" else "${formatBytes(free)} free",
                Modifier.alignByBaseline(),
                style = Slate.type.mono,
                color = colors.textTertiary,
            )
        }
        Box(Modifier.padding(top = 14.dp).fillMaxWidth().height(6.dp).clip(RoundedCornerShape(50)).background(colors.hairline)) {
            if (bytes > 0 && free != null) {
                // Share of the currently used plus available space occupied by downloads.
                val share = (bytes / (bytes.toDouble() + free)).toFloat()
                Box(Modifier.fillMaxWidth(share.coerceIn(0.02f, 1f)).height(6.dp).clip(RoundedCornerShape(50)).background(colors.accent))
            }
        }
        Text(
            plural(count, "track") + " available offline",
            Modifier.padding(top = 10.dp),
            style = Slate.type.small,
            color = colors.textTertiary,
        )
    }
}
