@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.ytlisten.ui.library

import dev.ytlisten.platform.AppLog
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ytlisten.core.ChannelItem
import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.Playlist
import dev.ytlisten.core.SavedChannel
import dev.ytlisten.core.SortOrder
import dev.ytlisten.core.Track
import dev.ytlisten.ui.common.AppViewModel
import dev.ytlisten.ui.common.UiDeps
import dev.ytlisten.ui.common.attempt
import dev.ytlisten.ui.common.plural
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext

class LibraryViewModel(private val deps: UiDeps, private val app: AppViewModel) : ViewModel() {
    private val sortState = MutableStateFlow(SortOrder.RECENTLY_ADDED)
    private val queryState = MutableStateFlow("")
    private val favouritesState = MutableStateFlow(false)
    private val projectionScope = viewModelScope + Dispatchers.Default

    val sort: StateFlow<SortOrder> = sortState.asStateFlow()
    val favouritesOnly: StateFlow<Boolean> = favouritesState.asStateFlow()
    var query by mutableStateOf("")
        private set

    private val sorted = sortState.flatMapLatest { deps.library.tracks(it) }

    private val present: StateFlow<List<Track>?> = combine(sorted, app.hidden) { all, hidden ->
        if (hidden.isEmpty()) all else all.filterNot { it.id in hidden }
    }.stateIn(projectionScope, SharingStarted.WhileSubscribed(5000), null)

    val tracks: StateFlow<TrackList?> = combine(present.filterNotNull(), queryState, favouritesState, ::filterLibraryTracks)
        .stateIn(projectionScope, SharingStarted.WhileSubscribed(), null)

    internal val overview = present.filterNotNull()
        .map { all -> LibraryOverview(all.size, all.count { it.downloadState.showInDownloadStatus }) }
        .stateIn(projectionScope, SharingStarted.WhileSubscribed(), LibraryOverview(0, 0))

    internal val downloads: StateFlow<LibraryDownloads?> = present.filterNotNull().map(::groupLibraryDownloads)
        .stateIn(projectionScope, SharingStarted.WhileSubscribed(), null)

    val channels: StateFlow<List<SavedChannel>?> = deps.library.channels()
        .map<List<SavedChannel>, List<SavedChannel>?> { it }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val playlists: StateFlow<List<Playlist>?> = deps.library.playlists()
        .map<List<Playlist>, List<Playlist>?> { it }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    private val playlistSummaries = combine(
        present.filterNotNull().distinctUntilChanged(::samePlaylistMetadata),
        playlists.filterNotNull(),
        ::summarizePlaylists,
    )

    internal val playlistRows: StateFlow<List<LibraryPlaylist>?> = combine(
        playlistSummaries,
        deps.settings.settings.map { it.pinnedPlaylistIds }.distinctUntilChanged(),
        ::orderLibraryPlaylists,
    ).stateIn(projectionScope, SharingStarted.WhileSubscribed(), null)

    val storage: StateFlow<Long> = deps.library.storageUsed()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0L)

    var selection by mutableStateOf<Set<String>>(emptySet())
        private set

    var refreshing by mutableStateOf(false)
        private set

    fun setSort(order: SortOrder) {
        sortState.value = order
    }

    fun onQueryChange(value: String) {
        query = value
        queryState.value = value.trim()
    }

    fun toggleFavouritesOnly() {
        favouritesState.value = !favouritesState.value
    }

    fun toggle(id: String) {
        selection = if (id in selection) selection - id else selection + id
    }

    fun clearSelection() {
        selection = emptySet()
    }

    fun selectAll() {
        val visible = tracks.value?.visible.orEmpty()
        selection = if (visible.all { it.id in selection }) emptySet() else visible.mapTo(HashSet()) { it.id }
    }

    /** Selected tracks in the order they are listed. */
    fun selectedTracks(): List<Track> = tracks.value?.total.orEmpty().filter { it.id in selection }

    internal suspend fun playlistTracks(playlist: Playlist): List<Track> = withContext(Dispatchers.Default) {
        val byId = present.value.orEmpty().associateBy { it.id }
        playlist.trackIds.mapNotNull(byId::get)
    }

    fun deleteSelected() {
        app.removeTracks(selectedTracks())
        clearSelection()
    }

    fun retryAll(failed: List<Track>) = app.perform("Couldn't retry") {
        failed.forEach { deps.library.retryDownload(it.id) }
    }

    internal fun refreshDownloads() {
        viewModelScope.launch {
            attempt { deps.library.reconcileCompletedDownloads() }
                .onFailure { AppLog.w("Library", "Couldn't reconcile completed downloads", it) }
        }
    }

    fun refreshChannels() {
        if (refreshing) return
        refreshing = true
        viewModelScope.launch {
            attempt { deps.library.refreshChannels() }.fold(
                onSuccess = { app.message(if (it == 0) "No new uploads" else "Added ${plural(it, "new upload")}") },
                onFailure = { app.message("Couldn't check your channels") },
            )
            refreshing = false
        }
    }

    fun removeChannel(channel: SavedChannel) = app.perform("Couldn't remove the channel") {
        deps.library.removeChannel(channel.id)
        app.message("Removed ${channel.name}", "Undo", 4500) {
            app.perform {
                deps.library.saveChannel(ChannelItem(channel.id, channel.name, channel.avatarUrl), channel.autoDownload)
            }
        }
    }

    fun setAutoAdd(channel: SavedChannel, enabled: Boolean) = app.perform {
        deps.library.setChannelAutoDownload(channel.id, enabled)
        app.message(if (enabled) "New uploads from ${channel.name} will be added" else "Auto-add off for ${channel.name}")
    }

    fun createPlaylist(name: String, then: (Long) -> Unit) = app.perform("Couldn't create the playlist") {
        then(deps.library.createPlaylist(name))
    }

    fun renamePlaylist(id: Long, name: String) = app.perform("Couldn't rename the playlist") {
        deps.library.renamePlaylist(id, name)
    }

    fun setPlaylistPinned(id: Long, pinned: Boolean) = app.perform(
        if (pinned) "Couldn't pin the playlist" else "Couldn't unpin the playlist",
    ) {
        updatePlaylistPin(id, pinned)
    }

    fun deletePlaylist(id: Long) = app.perform("Couldn't delete the playlist") {
        deps.library.deletePlaylist(id)
        // Deletion succeeded even if removing the now-unused preference fails.
        attempt { updatePlaylistPin(id, false) }
        app.message("Playlist deleted")
    }

    private suspend fun updatePlaylistPin(id: Long, pinned: Boolean) {
        deps.settings.update { settings ->
            val ids = settings.pinnedPlaylistIds
            when {
                pinned == (id in ids) -> settings
                pinned -> settings.copy(pinnedPlaylistIds = listOf(id) + ids)
                else -> settings.copy(pinnedPlaylistIds = ids - id)
            }
        }
    }

    fun isReady(track: Track) = track.downloadState == DownloadState.DONE
}
