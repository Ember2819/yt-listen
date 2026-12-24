package dev.ytlisten.ui.playlist

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ytlisten.core.Playlist
import dev.ytlisten.core.SortOrder
import dev.ytlisten.core.Track
import dev.ytlisten.ui.common.AppViewModel
import dev.ytlisten.ui.common.UiDeps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn

data class PlaylistState(
    /** Null once the playlist no longer exists. */
    val playlist: Playlist?,
    val tracks: List<Track>,
    val library: List<Track>,
)

class PlaylistViewModel(
    private val id: Long,
    private val deps: UiDeps,
    private val app: AppViewModel,
) : ViewModel() {
    val state: StateFlow<PlaylistState?> = combine(
        deps.library.playlists(),
        deps.library.tracks(SortOrder.RECENTLY_ADDED),
        app.hidden,
    ) { playlists, all, hidden ->
        val playlist = playlists.firstOrNull { it.id == id }
        val library = all.filterNot { it.id in hidden }
        val byId = library.associateBy { it.id }
        PlaylistState(playlist, playlist?.trackIds.orEmpty().mapNotNull { byId[it] }.distinctBy { it.id }, library)
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    fun add(trackId: String) = app.perform("Couldn't add that track") { deps.library.addToPlaylist(id, trackId) }

    fun remove(trackId: String) = app.perform("Couldn't remove that track") { deps.library.removeFromPlaylist(id, trackId) }

    fun removeWithUndo(track: Track) = app.perform("Couldn't remove that track") {
        val index = state.value?.playlist?.trackIds?.indexOf(track.id)?.takeIf { it >= 0 }
        deps.library.removeFromPlaylist(id, track.id)
        app.message("Removed from playlist", "Undo", 4500) {
            app.perform("Couldn't add that track") { deps.library.addToPlaylist(id, track.id, index) }
        }
    }

    fun rename(name: String) = app.perform("Couldn't rename the playlist") { deps.library.renamePlaylist(id, name) }

    fun delete() = app.perform("Couldn't delete the playlist") {
        deps.library.deletePlaylist(id)
        app.message("Playlist deleted")
    }
}
