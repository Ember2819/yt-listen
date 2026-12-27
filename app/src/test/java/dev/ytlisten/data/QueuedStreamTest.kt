package dev.ytlisten.data

import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.RepeatMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    @Test fun malformedOrUnknownStreamsCannotBecomeQueueItems() {
        assertTrue(decodeStreams(null).isEmpty())
        assertTrue(decodeStreams("{]bad").isEmpty())
        assertTrue(decodeStreams(encodeStreams(mapOf("../example" to stream))).isEmpty())
    }
}
