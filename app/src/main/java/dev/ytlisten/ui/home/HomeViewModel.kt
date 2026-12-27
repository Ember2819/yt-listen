package dev.ytlisten.ui.home

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ytlisten.core.Playlist
import dev.ytlisten.core.SavedChannel
import dev.ytlisten.core.SortOrder
import dev.ytlisten.core.Track
import dev.ytlisten.ui.common.AppViewModel
import dev.ytlisten.ui.common.UiDeps
import dev.ytlisten.ui.common.attempt
import dev.ytlisten.ui.common.plural
import dev.ytlisten.ui.library.prioritizePinnedPlaylists
import java.util.PriorityQueue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus

data class HomePlaylist(val playlist: Playlist, val covers: List<Track>, val count: Int, val pinned: Boolean = false)

internal data class HomePlaylists(val all: List<HomePlaylist>, val shortcuts: List<HomePlaylist>)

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
    val rediscover: List<Track> = emptyList(),
) {
    val isEmpty: Boolean get() = recent.isEmpty() && channels.isEmpty() && playlists.isEmpty()
}

private const val RESUME_MARGIN_MS = 15_000L

internal fun Track.isResumable(): Boolean =
    lastPositionMs > RESUME_MARGIN_MS && hasUnfinishedPosition()

internal fun Track.hasUnfinishedPosition(): Boolean =
    lastPositionMs > 0 &&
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
    private var previousPinnedIds: List<Long> = emptyList()
    private var pinnedIds: Set<Long> = emptySet()
    private var shortcutIndices: List<Int> = emptyList()

    fun resolve(tracks: List<Track>, playlists: List<Playlist>, pinnedPlaylistIds: List<Long> = emptyList()): HomePlaylists {
        if (playlists.isEmpty()) {
            previousTrackIds = emptyList()
            previousPlaylists = emptyList()
            memberships = emptyList()
            return HomePlaylists(emptyList(), emptyList())
        }
        // Reuse the member positions while progress updates leave the ordered track IDs intact.
        val membershipChanged = playlists != previousPlaylists || !sameTrackIds(tracks)
        if (membershipChanged) {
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
        // Pin edits can move shortcuts without walking playlist track references again.
        if (membershipChanged || pinnedPlaylistIds != previousPinnedIds) {
            previousPinnedIds = pinnedPlaylistIds
            pinnedIds = pinnedPlaylistIds.toHashSet()
            val nonempty = memberships.indices.filter { memberships[it].count > 0 }
            shortcutIndices = nonempty.prioritizePinnedPlaylists(pinnedPlaylistIds) { memberships[it].playlist.id }
                .take(2).ifEmpty { memberships.indices.take(2) }
        }
        val entries = memberships.map { membership ->
            HomePlaylist(
                membership.playlist,
                membership.coverIndices.map(tracks::get),
                membership.count,
                pinned = membership.playlist.id in pinnedIds,
            )
        }
        return HomePlaylists(entries, shortcutIndices.map(entries::get))
    }

    private fun sameTrackIds(tracks: List<Track>): Boolean {
        if (tracks.size != previousTrackIds.size) return false
        tracks.forEachIndexed { index, track -> if (track.id != previousTrackIds[index]) return false }
        return true
    }
}

/** [all] arrives in most-recently-added order, which the library shelves retain. */
internal fun homeState(
    all: List<Track>,
    channels: List<SavedChannel>,
    playlists: List<Playlist>,
    hidden: Set<String>,
    playlistCache: HomePlaylistCache = HomePlaylistCache(),
    pinnedPlaylistIds: List<Long> = emptyList(),
    trackShelfCache: HomeTrackShelfCache = HomeTrackShelfCache(),
): HomeState {
    val tracks = if (hidden.isEmpty()) all else all.filterNot { it.id in hidden }
    val (collections, playlistShortcuts) = playlistCache.resolve(tracks, playlists, pinnedPlaylistIds)
    val slots = 6 - playlistShortcuts.size
    val resume = tracks.lastHeard(10) { it.isResumable() }
    val (offline, downloads, favourites, rediscover) = trackShelfCache.resolve(tracks)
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
        rediscover = rediscover,
    )
}

class HomeViewModel(private val deps: UiDeps, private val app: AppViewModel) : ViewModel() {
    private val playlistCache = HomePlaylistCache()
    private val trackShelfCache = HomeTrackShelfCache()

    val state: StateFlow<HomeState?> = combine(
        deps.library.tracks(SortOrder.RECENTLY_ADDED),
        deps.library.channels(),
        deps.library.playlists(),
        app.hidden,
        deps.settings.settings.map { it.pinnedPlaylistIds }.distinctUntilChanged(),
    ) { tracks, channels, playlists, hidden, pinnedPlaylistIds ->
        homeState(tracks, channels, playlists, hidden, playlistCache, pinnedPlaylistIds, trackShelfCache)
    }.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.WhileSubscribed(5000), null)

    var refreshing by mutableStateOf(false)
        private set

    fun playRediscover(tracks: List<Track>, selectedId: String? = null) {
        val hidden = app.hidden.value
        val visible = if (hidden.isEmpty()) tracks else tracks.filterNot { it.id in hidden }
        if (visible.isEmpty() || (selectedId != null && visible.none { it.id == selectedId })) return
        val queue = rediscoverQueue(visible, selectedId, deps.hasNetwork())
        if (queue == null) app.message("Connect to the internet to stream these tracks.")
        else app.play(queue.tracks, queue.index, shuffle = selectedId == null)
    }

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
