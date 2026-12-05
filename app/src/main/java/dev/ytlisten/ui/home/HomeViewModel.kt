package dev.ytlisten.ui.home

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.SavedChannel
import dev.ytlisten.core.SortOrder
import dev.ytlisten.core.Track
import dev.ytlisten.ui.common.AppViewModel
import dev.ytlisten.ui.common.UiDeps
import dev.ytlisten.ui.common.attempt
import dev.ytlisten.ui.common.plural
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class HomeState(
    val trackCount: Int,
    val storageBytes: Long,
    val continueListening: List<Track>,
    val downloads: List<Track>,
    val recent: List<Track>,
    val favourites: List<Track>,
    val channels: List<SavedChannel>,
) {
    val isEmpty: Boolean get() = trackCount == 0 && channels.isEmpty()
}

private const val RESUME_MARGIN_MS = 15_000L

private fun Track.isResumable(): Boolean =
    lastPositionMs > RESUME_MARGIN_MS &&
        (durationSec <= 0 || lastPositionMs < durationSec * 1000 - RESUME_MARGIN_MS)

class HomeViewModel(private val deps: UiDeps, private val app: AppViewModel) : ViewModel() {
    val state: StateFlow<HomeState?> = combine(
        deps.library.tracks(SortOrder.RECENTLY_ADDED),
        deps.library.channels(),
        deps.library.storageUsed(),
        app.hidden,
    ) { all, channels, bytes, hidden ->
        val tracks = all.filterNot { it.id in hidden }
        HomeState(
            trackCount = tracks.size,
            storageBytes = bytes,
            continueListening = tracks.filter { it.isResumable() }.sortedByDescending { it.lastPlayedAt ?: 0 }.take(10),
            downloads = tracks.filter { it.downloadState != DownloadState.DONE },
            recent = tracks.take(8),
            favourites = tracks.filter { it.favorite }.take(12),
            channels = channels,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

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
