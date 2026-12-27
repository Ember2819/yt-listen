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
