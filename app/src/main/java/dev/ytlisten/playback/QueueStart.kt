package dev.ytlisten.playback

import androidx.media3.common.C

/** Zero leaves the start to the player: that is the beginning of a recording, but the latest moment of a livestream. */
internal fun startPosition(savedMs: Long): Long = if (savedMs > 0) savedMs else C.TIME_UNSET

/** Where playback starts in a restored queue. */
internal data class QueueStart(val index: Int, val positionMs: Long) {
    companion object {
        /** A finished queue should replay from the beginning, just like the Play button. */
        fun forSave(index: Int, positionMs: Long, ended: Boolean): QueueStart =
            if (ended) QueueStart(0, 0) else QueueStart(index, positionMs.coerceAtLeast(0))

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
