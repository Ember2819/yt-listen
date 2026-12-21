package dev.ytlisten.playback

/** Where playback starts in a restored queue. */
internal data class QueueStart(val index: Int, val positionMs: Long) {
    companion object {
        /**
         * The place in a saved queue once the tracks that are no longer in the library have been dropped, leaving only
         * those in [kept]. If the track that was playing is itself gone, the next one starts from its beginning.
         */
        fun after(queueIds: List<String>, index: Int, positionMs: Long, kept: Set<String>): QueueStart {
            val current = queueIds.getOrNull(index) ?: return QueueStart(0, 0)
            val before = queueIds.take(index).count { it in kept }
            if (current in kept) return QueueStart(before, positionMs)
            val last = queueIds.count { it in kept } - 1
            return QueueStart(before.coerceIn(0, last.coerceAtLeast(0)), 0)
        }
    }
}
