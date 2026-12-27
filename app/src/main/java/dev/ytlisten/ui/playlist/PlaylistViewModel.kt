package dev.ytlisten.ui.playlist

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ytlisten.core.Playlist
import dev.ytlisten.core.SortOrder
import dev.ytlisten.core.Track
import dev.ytlisten.ui.common.AppViewModel
import dev.ytlisten.ui.common.UiDeps
import dev.ytlisten.ui.common.plural
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.plus
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class PlaylistState(
    /** Null once the playlist no longer exists. */
    val playlist: Playlist?,
    val tracks: List<Track>,
    val trackMetadata: List<PlaylistTrackMetadata>,
    val totalDurationSec: Long,
    val downloads: PlaylistDownloadSummary,
    val downloadRefreshVersion: Long,
)

internal data class AddTrackOption(
    val id: String,
    val title: String,
    val channelName: String,
    val thumbnailUrl: String?,
    val durationSec: Long,
)

internal class PlaylistViewModel(
    private val id: Long,
    private val deps: UiDeps,
    private val app: AppViewModel,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val edits = Mutex()
    private val queueing = MutableStateFlow(false)
    val queueingDownloads: StateFlow<Boolean> = queueing
    private val downloadRefresh = MutableStateFlow(0L)
    val downloadRefreshVersion: StateFlow<Long> = downloadRefresh
    private val downloadCache = PlaylistDownloadCache(deps.library::hasOfflineAudio)
    private var trackMetadata = emptyList<PlaylistTrackMetadata>()
    private var totalDurationSec = 0L
    private val projectionScope = viewModelScope + dispatcher

    // The sheet shares the screen's Room query and projects its rows only while collected.
    private val library = deps.library.tracks(SortOrder.RECENTLY_ADDED)
        .conflate()
        .shareIn(projectionScope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), replay = 1)
    private val membership = deps.library.playlists()
        .map { playlists -> playlists.firstOrNull { it.id == id } }
        .distinctUntilChanged()
        .map { playlist -> playlist to playlist?.trackIds.orEmpty().toSet() }
    private val selected = combine(membership, library, app.hidden) { (playlist, members), all, hidden ->
        val rows = if (members.isEmpty()) emptyList() else all.filter { it.id in members && it.id !in hidden }
        playlist to rows
    }.distinctUntilChanged()

    // Deduplicate before publishing so Compose can use snapshot identity without comparing the rows.
    val state: StateFlow<PlaylistState?> = combine(selected, downloadRefresh.filter { it > 0L }) { (playlist, rows), refreshVersion ->
        val byId = rows.associateBy { it.id }
        val tracks = playlist?.trackIds.orEmpty().distinct().mapNotNull(byId::get)
        val metadata = tracks.playlistMetadata(trackMetadata)
        if (metadata !== trackMetadata) {
            trackMetadata = metadata
            totalDurationSec = metadata.sumOf { it.durationSec.coerceAtLeast(0) }
        }
        val downloads = downloadCache.summarize(tracks, refreshVersion)
        PlaylistState(playlist, tracks, trackMetadata, totalDurationSec, downloads, refreshVersion)
    }.stateIn(projectionScope, SharingStarted.WhileSubscribed(5000), null)

    val addTrackOptions: StateFlow<List<AddTrackOption>?> = combine(library, app.hidden) { all, hidden ->
        all.mapNotNull { track ->
            if (track.id in hidden) null else AddTrackOption(
                track.id, track.title, track.channelName, track.thumbnailUrl, track.durationSec,
            )
        }
    }.stateIn(projectionScope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), null)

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
            val ids = deps.library.playlistTrackIds(id) ?: return@perform
            val index = ids.indexOf(trackId)
            if (index < 0) return@perform
            deps.library.removeFromPlaylist(id, trackId)
            ids to index
        }
        app.message("Removed from playlist", "Undo", 4500) {
            app.perform("Couldn't add that track") {
                edits.withLock {
                    val currentIds = deps.library.playlistTrackIds(id) ?: return@withLock
                    if (trackId in currentIds) return@withLock
                    deps.library.addToPlaylist(id, trackId, playlistRestoreIndex(originalIds, index, currentIds))
                }
            }
        }
    }

    fun rename(name: String) = app.perform("Couldn't rename the playlist") { deps.library.renamePlaylist(id, name) }

    fun delete() = app.perform("Couldn't delete the playlist") {
        edits.withLock { deps.library.deletePlaylist(id) }
        app.message("Playlist deleted")
    }
}
