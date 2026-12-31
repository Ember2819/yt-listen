package dev.ytlisten.playback

import dev.ytlisten.core.RepeatMode
import dev.ytlisten.data.PlaybackSnapshot
import dev.ytlisten.data.QueuedStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopQueueTest {
    @Test fun restoreDropsMissingSavedTrackAndUnshufflesByOccurrence() {
        val savedId = "aaaaaaaaaaa"
        val streamId = "bbbbbbbbbbb"
        val removedId = "ccccccccccc"
        val saved = QueuedStream("Saved", "Artist", 810).asTrack(savedId)
        val snapshot = PlaybackSnapshot(
            queueIds = listOf(savedId, removedId, streamId, savedId),
            index = 1, positionMs = 40_000, shuffle = true, repeat = RepeatMode.ALL, speed = 1.25f,
            originalOrderIndices = listOf(3, 1, 0, 2),
            streams = mapOf(streamId to QueuedStream("Temporary", "Artist", 100)),
        )
        val reserved = QueueOccurrences(snapshot.queueIds.size)
        val queue = snapshot.restoreDesktopQueue(listOf(saved, saved), reserved)
        assertEquals(listOf(savedId, streamId, savedId), queue.entries.map { it.track.id })
        assertEquals(QueueStart(1, 0), queue.start)
        assertEquals(listOf(reserved[2], reserved[0], reserved[1]), queue.originalOrder)
        assertFalse(queue.entries.first().stream)
        assertTrue(queue.entries[1].stream)
        assertEquals(snapshot.streams, queue.entries.queuedStreams())
    }

    @Test fun additionsReserveFreshTokensBeforeTheLibraryLookup() {
        val first = QueueOccurrences(2)
        val cutoff = latestQueueOccurrence()
        val later = QueueOccurrences(2)
        assertTrue(first[0] < first[1])
        assertTrue(first[1] <= cutoff)
        assertTrue(later[0] > cutoff)
        assertTrue(later[0] < later[1])
    }
}
