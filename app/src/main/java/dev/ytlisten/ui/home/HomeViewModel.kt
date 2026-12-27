package dev.ytlisten.ui.home

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.Playlist
import dev.ytlisten.core.SavedChannel
import dev.ytlisten.core.SortOrder
import dev.ytlisten.core.Track
import dev.ytlisten.ui.common.AppViewModel
import dev.ytlisten.ui.common.UiDeps
import dev.ytlisten.ui.common.attempt
import dev.ytlisten.ui.common.plural
import java.util.PriorityQueue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus

data class HomePlaylist(val playlist: Playlist, val covers: List<Track>, val count: Int)

data class HomeState(
    val shortcuts: List<Track>,
    val playlistShortcuts: List<HomePlaylist>,
    val continueListening: List<Track>,
    val downloads: List<Track>,
    val offline: List<Track>,
    val recent: List<Track>,
    val favourites: List<Track>,
    val channels: List<SavedChannel>,
    val playlists: List<HomePlaylist>,
) {
    val isEmpty: Boolean get() = recent.isEmpty() && channels.isEmpty() && playlists.isEmpty()
}

private const val RESUME_MARGIN_MS = 15_000L

internal fun Track.isResumable(): Boolean =
    lastPositionMs > RESUME_MARGIN_MS &&
        (durationSec <= 0 || lastPositionMs < durationSec * 1000 - RESUME_MARGIN_MS)

// Keep only a shelf's worth of history, even when thousands of tracks have been played.
private fun List<Track>.lastHeard(limit: Int, include: (Track) -> Boolean): List<Track> {
    val order = compareBy<Track> { it.lastPlayedAt }.thenBy { it.addedAt }.thenBy { it.id }
    val top = PriorityQueue(limit, order)
    for (track in this) {
        if (!include(track)) continue
        if (top.size == limit) {
            if (order.compare(track, top.peek()) <= 0) continue
            top.poll()
        }
        top.add(track)
    }
    return top.sortedWith(order.reversed())
}

internal class HomePlaylistCache {
    private data class Membership(val playlist: Playlist, val coverIndices: List<Int>, val count: Int)

    private var previousTrackIds: List<String> = emptyList()
    private var previousPlaylists: List<Playlist> = emptyList()
    private var memberships: List<Membership> = emptyList()

    fun resolve(tracks: List<Track>, playlists: List<Playlist>): List<HomePlaylist> {
        if (playlists.isEmpty()) {
            previousTrackIds = emptyList()
            previousPlaylists = emptyList()
            memberships = emptyList()
            return emptyList()
        }
        // Reuse the member positions while progress updates leave the ordered track IDs intact.
        if (playlists != previousPlaylists || !sameTrackIds(tracks)) {
            val indexById = HashMap<String, Int>()
            tracks.forEachIndexed { index, track -> indexById[track.id] = index }
            memberships = playlists.map { playlist ->
                val coverIndices = ArrayList<Int>(4)
                var count = 0
                for (id in playlist.trackIds) {
                    val index = indexById[id] ?: continue
                    if (coverIndices.size < 4) coverIndices.add(index)
                    count++
                }
                Membership(playlist, coverIndices, count)
            }
            previousTrackIds = tracks.map { it.id }
            previousPlaylists = playlists
        }
        return memberships.map { membership ->
            HomePlaylist(membership.playlist, membership.coverIndices.map(tracks::get), membership.count)
        }
    }

    private fun sameTrackIds(tracks: List<Track>): Boolean {
        if (tracks.size != previousTrackIds.size) return false
        tracks.forEachIndexed { index, track -> if (track.id != previousTrackIds[index]) return false }
        return true
    }
}

/** [all] arrives in most-recently-added order. Keep that order for playback from each shelf. */
internal fun homeState(
    all: List<Track>,
    channels: List<SavedChannel>,
    playlists: List<Playlist>,
    hidden: Set<String>,
    playlistCache: HomePlaylistCache = HomePlaylistCache(),
): HomeState {
    val tracks = if (hidden.isEmpty()) all else all.filterNot { it.id in hidden }
    val collections = playlistCache.resolve(tracks, playlists)
    val playlistShortcuts = collections.asSequence().filter { it.count > 0 }.take(2).toList()
        .ifEmpty { collections.take(2) }
    val slots = 6 - playlistShortcuts.size
    val resume = tracks.lastHeard(10) { it.isResumable() }
    val offline = mutableListOf<Track>()
    val downloads = mutableListOf<Track>()
    val favourites = mutableListOf<Track>()
    for (track in tracks) {
        if (track.downloadState == DownloadState.DONE && track.localPath != null) offline.add(track)
        if (track.downloadState.showInDownloadStatus) downloads.add(track)
        if (track.favorite) favourites.add(track)
    }
    // Give finished tracks priority here. Incomplete ones already have a dedicated resume shelf.
    val history = tracks.lastHeard(slots + resume.size) { it.lastPlayedAt != null || it.playCount > 0 }
    val shortcuts = (
        history.asSequence().filterNot { it.isResumable() } +
            offline.asSequence().filter { it.favorite && !it.isResumable() } +
            history.asSequence() +
            offline.asSequence().drop(3)
        ).distinctBy { it.id }.take(slots).toList()
    return HomeState(
        shortcuts = shortcuts,
        playlistShortcuts = playlistShortcuts,
        continueListening = resume,
        downloads = downloads,
        offline = offline,
        recent = tracks.take(12),
        favourites = favourites,
        channels = channels,
        playlists = collections,
    )
}

class HomeViewModel(private val deps: UiDeps, private val app: AppViewModel) : ViewModel() {
    private val playlistCache = HomePlaylistCache()

    val state: StateFlow<HomeState?> = combine(
        deps.library.tracks(SortOrder.RECENTLY_ADDED),
        deps.library.channels(),
        deps.library.playlists(),
        app.hidden,
    ) { tracks, channels, playlists, hidden ->
        homeState(tracks, channels, playlists, hidden, playlistCache)
    }.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.WhileSubscribed(5000), null)

    var refreshing by mutableStateOf(false)
        private set

    fun refresh() {
        if (refreshing) return
        refreshing = true
        viewModelScope.launch {
            attempt { deps.library.refreshChannels() }.fold(
                onSuccess = {
                    app.message(if (it == 0) "No new uploads" else "Added ${plural(it, "new upload")}")
                },
                onFailure = { app.message("Couldn't check your channels") },
            )
            refreshing = false
        }
    }
}
