package dev.ytlisten.playback

import dev.ytlisten.core.Track
import dev.ytlisten.data.PlaybackSnapshot
import dev.ytlisten.data.QueuedStream
import dev.ytlisten.data.TrackEntity
import dev.ytlisten.data.restoredTracks

internal data class DesktopQueueEntry(val occurrence: Long, val track: Track, val stream: Boolean)

internal data class DesktopRestoredQueue(
    val entries: List<DesktopQueueEntry>,
    val start: QueueStart,
    val originalOrder: List<Long>?,
)

internal fun PlaybackSnapshot.restoreDesktopQueue(rows: List<TrackEntity>, reserved: QueueOccurrences): DesktopRestoredQueue {
    val saved = rows.mapTo(HashSet()) { it.id }
    val entries = restoredTracks(rows).mapIndexed { i, row ->
        DesktopQueueEntry(reserved[i], row.toTrack(), row.id !in saved)
    }
    val ids = entries.map { it.track.id }
    val order = if (shuffle) {
        val indices = originalOrderIndices?.let { remapOriginalIndices(queueIds, ids, it) }
            ?: originalOrder?.let { indicesInOriginalOrder(it, ids) }
        indices?.map { entries[it].occurrence }
    } else {
        null
    }
    return DesktopRestoredQueue(entries, QueueStart.after(queueIds, index, positionMs, ids.toSet()), order)
}

internal fun List<DesktopQueueEntry>.queuedStreams(): Map<String, QueuedStream> = buildMap {
    for ((_, track, stream) in this@queuedStreams) {
        if (stream) put(track.id, QueuedStream(track.title.take(512), track.channelName.take(256), track.durationSec))
    }
}
