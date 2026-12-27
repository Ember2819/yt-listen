package dev.ytlisten.playback

import dev.ytlisten.core.Track
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/** Identity distinguishes a queue selection from an earlier visit to the same set of IDs. */
internal class QueueTrackSelection(val ids: Set<String>)

internal data class QueueLibrarySnapshot(
    val selection: QueueTrackSelection,
    val tracks: Map<String, Track>,
)

internal fun observeQueueLibrary(
    selections: Flow<QueueTrackSelection>,
    library: Flow<List<Track>>,
): Flow<QueueLibrarySnapshot> = combine(selections, library) { selection, tracks ->
    val queued = buildMap {
        for (track in tracks) {
            if (track.id in selection.ids) put(track.id, track)
        }
    }
    QueueLibrarySnapshot(selection, queued)
}.distinctUntilChanged()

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
