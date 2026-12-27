package dev.ytlisten.ui.playlist

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ytlisten.core.Playlist
import dev.ytlisten.core.SortOrder
import dev.ytlisten.core.Track
import dev.ytlisten.ui.common.AppViewModel
import dev.ytlisten.ui.common.UiDeps
import dev.ytlisten.ui.common.plural
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class PlaylistState(
    /** Null once the playlist no longer exists. */
    val playlist: Playlist?,
    val tracks: List<Track>,
    val trackMetadata: List<PlaylistTrackMetadata>,
    val library: List<Track>,
    val downloads: PlaylistDownloadSummary,
    val downloadRefreshVersion: Long,
)

internal class PlaylistViewModel(
    private val id: Long,
    private val deps: UiDeps,
    private val app: AppViewModel,
) : ViewModel() {
    private val edits = Mutex()
    private val queueing = MutableStateFlow(false)
    val queueingDownloads: StateFlow<Boolean> = queueing
    private val downloadRefresh = MutableStateFlow(0L)
    val downloadRefreshVersion: StateFlow<Long> = downloadRefresh
    private val downloadCache = PlaylistDownloadCache(deps.library::hasOfflineAudio)
    private var trackMetadata = emptyList<PlaylistTrackMetadata>()

    val state: StateFlow<PlaylistState?> = combine(
        deps.library.playlists(),
        deps.library.tracks(SortOrder.RECENTLY_ADDED),
        app.hidden,
        downloadRefresh.filter { it > 0L },
    ) { playlists, all, hidden, refreshVersion ->
        val playlist = playlists.firstOrNull { it.id == id }
        val library = if (hidden.isEmpty()) all else all.filterNot { it.id in hidden }
        val byId = library.associateBy { it.id }
        val tracks = playlist?.trackIds.orEmpty().mapNotNull { byId[it] }.distinctBy { it.id }
        trackMetadata = tracks.playlistMetadata(trackMetadata)
        val downloads = downloadCache.summarize(tracks, refreshVersion)
        PlaylistState(playlist, tracks, trackMetadata, library, downloads, refreshVersion)
    }.flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    fun refreshDownloads() {
        downloadRefresh.update { it + 1 }
    }

    fun download(confirmedTrackIds: Set<String>) {
        if (confirmedTrackIds.isEmpty() || !queueing.compareAndSet(expect = false, update = true)) return
        app.perform("Couldn't start playlist downloads") {
            try {
                val queued = deps.library.downloadPlaylist(id, confirmedTrackIds - app.hidden.value)
                if (queued > 0) app.requestNotifications()
                app.message(if (queued > 0) "Queued ${plural(queued, "track")} for download" else "No new downloads queued")
            } finally {
                queueing.value = false
            }
        }
    }

    fun add(trackId: String) = app.perform("Couldn't add that track") {
        edits.withLock { deps.library.addToPlaylist(id, trackId) }
    }

    fun remove(trackId: String) = app.perform("Couldn't remove that track") {
        edits.withLock { deps.library.removeFromPlaylist(id, trackId) }
    }

    fun removeWithUndo(trackId: String) = app.perform("Couldn't remove that track") {
        val (originalIds, index) = edits.withLock {
            val ids = storedTrackIds() ?: return@perform
            val index = ids.indexOf(trackId)
            if (index < 0) return@perform
            deps.library.removeFromPlaylist(id, trackId)
            ids to index
        }
        app.message("Removed from playlist", "Undo", 4500) {
            app.perform("Couldn't add that track") {
                edits.withLock {
                    val currentIds = storedTrackIds() ?: return@withLock
                    if (trackId in currentIds) return@withLock
                    deps.library.addToPlaylist(id, trackId, playlistRestoreIndex(originalIds, index, currentIds))
                }
            }
        }
    }

    private suspend fun storedTrackIds(): List<String>? =
        deps.library.playlists().first().firstOrNull { it.id == id }?.trackIds

    fun rename(name: String) = app.perform("Couldn't rename the playlist") { deps.library.renamePlaylist(id, name) }

    fun delete() = app.perform("Couldn't delete the playlist") {
        edits.withLock { deps.library.deletePlaylist(id) }
        app.message("Playlist deleted")
    }
}
