package dev.ytlisten.data

import dev.ytlisten.core.DownloadState
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Text for a stream which wasn't saved to the library when it joined the queue. Never store signed URLs. */
@Serializable
data class QueuedStream(val title: String, val artist: String, val durationSec: Long) {
    internal fun asTrack(id: String) = TrackEntity(
        id = id, title = title.ifBlank { id }, channelName = artist, channelId = null,
        durationSec = durationSec, thumbnailUrl = null, localThumbPath = null, addedAt = 0L,
        downloadState = DownloadState.STREAMING.name, progress = 0f, localPath = null, fileSizeBytes = 0,
        errorMessage = null, lastPlayedAt = null, playCount = 0, lastPositionMs = 0,
        favorite = false, sourceUsed = null, mimeType = null,
    )
}

internal fun encodeStreams(streams: Map<String, QueuedStream>): String = Json.encodeToString(streams)

internal fun decodeStreams(text: String?): Map<String, QueuedStream> {
    if (text.isNullOrBlank()) return emptyMap()
    return try {
        Json.decodeFromString<Map<String, QueuedStream>>(text).filterKeys(LibraryBackup::isSupportedTrackId)
    } catch (_: SerializationException) {
        emptyMap()
    }
}

/** Prefer current library metadata. A removed library track is never recreated from a plain saved ID. */
internal fun PlaybackSnapshot.restoredTracks(rows: List<TrackEntity>): List<TrackEntity> {
    if (streams.isEmpty()) return rows
    val saved = rows.associateBy { it.id }
    return queueIds.mapNotNull { id -> saved[id] ?: streams[id]?.asTrack(id) }
}

/**
 * A queued stream can subsequently be saved and deleted. Keep it in the live player, but exclude
 * those occurrences from recovery, even if a later queue addition uses the very same media ID.
 */
internal fun PlaybackSnapshot.withoutRemovedStreams(
    occurrences: LongArray,
    removedThrough: Map<String, Long>,
): PlaybackSnapshot {
    if (removedThrough.isEmpty() || streams.keys.none(removedThrough::containsKey)) return this
    val kept = ArrayList<String>(queueIds.size)
    val remap = IntArray(queueIds.size) { -1 }
    var before = 0
    for ((i, id) in queueIds.withIndex()) {
        val cutoff = removedThrough[id]
        if (cutoff != null && id in streams && (occurrences.getOrNull(i) ?: 0L) <= cutoff) continue
        if (i < index) before++
        remap[i] = kept.size
        kept.add(id)
    }
    if (kept.size == queueIds.size) return this
    val keptIds = kept.toHashSet()
    return copy(
        queueIds = kept,
        streams = streams.filterKeys(keptIds::contains),
        index = before.coerceAtMost(kept.lastIndex.coerceAtLeast(0)),
        positionMs = if (index in remap.indices && remap[index] >= 0) positionMs else 0,
        originalOrder = originalOrder?.filter(keptIds::contains),
        originalOrderIndices = originalOrderIndices?.mapNotNull { i -> remap.getOrNull(i)?.takeIf { it >= 0 } },
    )
}
