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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class PlaylistState(
    /** Null once the playlist no longer exists. */
    val playlist: Playlist?,
    val tracks: List<Track>,
    val library: List<Track>,
    val downloads: PlaylistDownloadSummary,
)

internal class PlaylistViewModel(
    private val id: Long,
    private val deps: UiDeps,
    private val app: AppViewModel,
) : ViewModel() {
    private val edits = Mutex()
    private val queueing = MutableStateFlow(false)
    val queueingDownloads: StateFlow<Boolean> = queueing

    val state: StateFlow<PlaylistState?> = combine(
        deps.library.playlists(),
        deps.library.tracks(SortOrder.RECENTLY_ADDED),
        app.hidden,
    ) { playlists, all, hidden ->
        val playlist = playlists.firstOrNull { it.id == id }
        val library = all.filterNot { it.id in hidden }
        val byId = library.associateBy { it.id }
        val tracks = playlist?.trackIds.orEmpty().mapNotNull { byId[it] }.distinctBy { it.id }
        val downloads = withContext(Dispatchers.IO) { tracks.downloadSummary(deps.library::hasOfflineAudio) }
        PlaylistState(playlist, tracks, library, downloads)
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    fun download(confirmedTrackIds: Set<String>) {
        if (!queueing.compareAndSet(expect = false, update = true)) return
        app.perform("Couldn't start playlist downloads") {
            try {
                val queued = deps.library.downloadPlaylist(id, confirmedTrackIds - app.hidden.value)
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
