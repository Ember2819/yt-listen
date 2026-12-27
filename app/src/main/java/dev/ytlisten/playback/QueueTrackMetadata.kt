package dev.ytlisten.playback

import dev.ytlisten.core.Track
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map

/** Identity distinguishes a queue selection from an earlier visit to the same set of IDs. */
internal class QueueTrackSelection(val ids: Set<String>)

internal data class QueueLibrarySnapshot(
    val selection: QueueTrackSelection,
    val tracks: Map<String, Track>,
)

@OptIn(ExperimentalCoroutinesApi::class)
internal fun observeQueueLibrary(
    selections: Flow<QueueTrackSelection>,
    tracksByIds: (Set<String>) -> Flow<List<Track>>,
): Flow<QueueLibrarySnapshot> = selections.flatMapLatest { selection ->
    if (selection.ids.isEmpty()) {
        emptyFlow()
    } else {
        // Dispose of the previous map when the selection is cancelled, including when the queue empties.
        tracksByIds(selection.ids)
            .map { tracks -> QueueLibrarySnapshot(selection, tracks.associateBy { it.id }) }
            .distinctUntilChanged()
    }
}

/** Main-thread hints for the visible queue and a bounded tail of recently submitted tracks. */
internal class QueueTrackHints(private val recentLimit: Int = 128) {
    private val tracks = LinkedHashMap<String, Track>()

    operator fun get(id: String): Track? = tracks[id]

    fun remember(submitted: List<Track>) {
        for (track in submitted) {
            tracks.remove(track.id)
            tracks[track.id] = track
        }
    }

    fun retainQueue(queueIds: Set<String>) {
        if (tracks.size <= recentLimit) return
        var excess = tracks.size - queueIds.count(tracks::containsKey) - recentLimit
        val ids = tracks.keys.iterator()
        while (excess > 0 && ids.hasNext()) {
            if (ids.next() !in queueIds) {
                ids.remove()
                excess--
            }
        }
    }
}
