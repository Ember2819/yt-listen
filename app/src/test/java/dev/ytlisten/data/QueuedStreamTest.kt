package dev.ytlisten.data

import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.RepeatMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class QueuedStreamTest {
    private val stream = QueuedStream("Live, \n \"The River\" 🎧", "A / B", 7200)
    private val id = "fixture0001"
    private val saved = "fixture0002"
    private val removed = "fixture0003"

    @Test fun streamMetadataAndDuplicatesSurviveWithoutResurrectingDeletedTracks() {
        val streams = mapOf(id to stream)
        val decoded = decodeStreams(encodeStreams(streams))
        assertEquals(streams, decoded)
        val snapshot = PlaybackSnapshot(listOf(id, saved, removed, id), 3, 4000L, false, RepeatMode.ALL, 1f, streams = decoded)
        val library = listOf(stream.asTrack(saved))
        val restored = snapshot.restoredTracks(library)
        assertEquals(listOf(id, saved, id), restored.map { it.id })
        assertEquals(stream.title, restored.first().title)
        assertNull(restored.first().thumbnailUrl)
        assertEquals(DownloadState.STREAMING.name, restored.first().downloadState)

        val added = stream.asTrack(id).copy(title = "Renamed", favorite = true)
        assertEquals(listOf(added, library.first(), added), snapshot.restoredTracks(library + added))
        assertEquals(library, snapshot.copy(streams = emptyMap()).restoredTracks(library))
    }

    @Test fun delayedSavesCannotBringBackADeletedStreamOrLoseItsReplacement() {
        val snapshot = PlaybackSnapshot(
            listOf(id, saved, removed, id, saved, id), 3, 8_000, true, RepeatMode.ALL, 1f,
            originalOrderIndices = listOf(5, 1, 3, 0, 4, 2),
            streams = mapOf(id to stream, removed to stream.copy(title = "Other")),
        )
        val tokens = longArrayOf(3, 4, 5, 31, 6, 2)
        val cutoffs = mapOf(id to 30L)
        val filtered = snapshot.withoutRemovedStreams(tokens, cutoffs)
        assertEquals(listOf(saved, removed, id, saved), filtered.queueIds)
        assertEquals(listOf(0, 2, 3, 1), filtered.originalOrderIndices)
        assertEquals(2, filtered.index)
        assertEquals(8_000L, filtered.positionMs)
        assertEquals(snapshot.streams, filtered.streams)
        assertSame(snapshot, snapshot.withoutRemovedStreams(tokens, mapOf("unrelated" to 50L)))

        val delayed = snapshot.withoutRemovedStreams(longArrayOf(3, 4, 5, 1, 6, 2), cutoffs)
        assertEquals(listOf(saved, removed, saved), delayed.queueIds)
        assertEquals(listOf(0, 2, 1), delayed.originalOrderIndices)
        assertEquals(2, delayed.index)
        assertEquals(0L, delayed.positionMs)
        assertEquals(setOf(removed), delayed.streams.keys)
        assertEquals(6, snapshot.queueIds.size)
    }

    @Test fun removingTheLastRestorableStreamLeavesNoStalePosition() {
        val snapshot = PlaybackSnapshot(
            listOf(id, id), 1, 8_000, false, RepeatMode.OFF, 1f, streams = mapOf(id to stream),
        )
        val filtered = snapshot.withoutRemovedStreams(longArrayOf(3, 4), mapOf(id to 4L))
        assertTrue(filtered.queueIds.isEmpty())
        assertTrue(filtered.streams.isEmpty())
        assertEquals(0, filtered.index)
        assertEquals(0L, filtered.positionMs)
    }

    @Test fun malformedOrUnknownStreamsCannotBecomeQueueItems() {
        assertTrue(decodeStreams(null).isEmpty())
        assertTrue(decodeStreams("{]bad").isEmpty())
        assertTrue(decodeStreams(encodeStreams(mapOf("../example" to stream))).isEmpty())
    }
}
