package dev.ytlisten.playback

import java.util.concurrent.atomic.AtomicLong

private val nextOccurrence = AtomicLong()

/** The last token issued in this process. Later additions of the same track get a fresh token. */
internal fun latestQueueOccurrence(): Long = nextOccurrence.get()

/** Reserve identities before looking up the rows. A slow lookup must not outlive a deletion cutoff. */
internal class QueueOccurrences(private val count: Int) {
    private val start = nextOccurrence.getAndAdd(count.toLong())

    operator fun get(index: Int): Long {
        require(index in 0 until count)
        return start + index + 1
    }
}
