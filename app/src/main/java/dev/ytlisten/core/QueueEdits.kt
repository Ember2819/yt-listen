package dev.ytlisten.core

/** Queue indices strictly after a valid current occurrence. */
internal fun upNextIndices(size: Int, currentIndex: Int): IntRange =
    if (currentIndex in 0 until size) (currentIndex + 1) until size else IntRange.EMPTY

/** Download progress and title edits do not change queue identity. */
internal fun List<Track>.sameQueueIds(other: List<Track>): Boolean =
    this === other || (size == other.size && indices.all { this[it].id == other[it].id })

/** Hold onto the displayed queue, even if another controller replaces it with the same tracks. */
internal fun PlayerState.sameQueueAs(other: PlayerState): Boolean =
    queueRevision == other.queueRevision && queueOccurrences == other.queueOccurrences &&
        currentIndex == other.currentIndex && queue.sameQueueIds(other.queue)

/** Media3 can temporarily show a new track at the end while the service resolves Play next. */
internal fun PlayerState.canSaveQueue(): Boolean =
    queueRevision >= 0 && queue.isNotEmpty() && queueOccurrences.size == queue.size && queueOccurrences.all { it > 0 }

data class QueuePlaylistEntry(val occurrence: Long, val video: VideoItem)

/** Exclude retired occurrences before choosing the first copy of each track for the playlist. */
internal fun List<QueuePlaylistEntry>.playlistVideos(removedThrough: Map<String, Long> = emptyMap()): List<VideoItem> =
    asSequence().filter { it.occurrence > (removedThrough[it.video.id] ?: 0) }
        .map { it.video }.distinctBy { it.id }.toList()
