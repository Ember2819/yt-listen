package dev.ytlisten.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import dev.ytlisten.core.QueuePlaylistEntry
import dev.ytlisten.core.RepeatMode
import dev.ytlisten.core.VideoItem
import dev.ytlisten.playback.QueueOccurrences
import dev.ytlisten.playback.latestQueueOccurrence
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackStateStoreTest {
    private val removed = "fixture0001"
    private val kept = "fixture0002"
    private val queue = PlaybackSnapshot(
        listOf(removed, kept), 1, 3_000L, false, RepeatMode.OFF, 1f,
        streams = mapOf(removed to QueuedStream("First", "Artist", 90), kept to QueuedStream("Second", "Artist", 65)),
    )

    @Test fun deletionDuringColdRestoreCannotTurnAnOldStreamIntoANewOccurrence() = runTest {
        val state = PlaybackStateStore(MemoryStore())
        state.save(queue)
        val snapshotRead = CompletableDeferred<Unit>()
        val query = CompletableDeferred<Unit>()
        val restore = async {
            state.loadForRestore { snapshot ->
                snapshotRead.complete(Unit)
                query.await()
                snapshot.restoredTracks(emptyList()).map { it.id }
            }
        }
        snapshotRead.await()
        // No Media3 occurrences have been assigned in this process yet.
        state.forgetStream(removed, { 0L })
        query.complete(Unit)
        val (snapshot, items) = checkNotNull(restore.await())
        assertEquals(listOf(kept), items)
        assertEquals(setOf(kept), snapshot.streams.keys)
        state.save(snapshot.copy(queueIds = items, index = 0), longArrayOf(3))
        assertEquals(items, state.load()!!.restoredTracks(emptyList()).map { it.id })
    }

    @Test fun restoreDuringRemovalWaitsForTheRoomRowToDisappear() = runTest {
        val state = PlaybackStateStore(MemoryStore())
        state.save(queue)
        var rows = queue.queueIds
        val release = CompletableDeferred<Unit>()
        val deleting = async(start = CoroutineStart.UNDISPATCHED) {
            state.forgetStream(removed, { 2L }) {
                release.await()
                rows = listOf(kept)
            }
        }
        var reads = 0
        val restore = async(start = CoroutineStart.UNDISPATCHED) {
            state.loadForRestore { reads++; rows }
        }
        assertEquals(0, reads)
        release.complete(Unit)
        deleting.await()
        assertEquals(listOf(kept), restore.await()?.second)
        assertEquals(1, reads)
    }

    @Test fun deletionBetweenBatchesInvalidatesAQueueWithOnlySavedTracks() = runTest {
        val state = PlaybackStateStore(MemoryStore())
        val ids = listOf(removed) + List(500) { "track-$it" }
        state.save(queue.copy(queueIds = ids, streams = emptyMap()))
        var rows = ids
        var reads = 0
        val restore = state.loadForRestore {
            val firstBatch = rows.take(500)
            if (++reads == 1) state.forgetStream(removed, { 0L }) { rows = rows.drop(1) }
            firstBatch + rows.drop(500)
        }
        assertEquals(2, reads)
        assertEquals(ids.drop(1), restore?.second)
    }

    @Test fun aFailedRemovalWriteIsReportedAndLeavesBothTheSnapshotAndFutureSavesAlone() = runTest {
        val disk = MemoryStore()
        val state = PlaybackStateStore(disk)
        val tokens = longArrayOf(1, 2)
        state.save(queue, tokens)
        disk.failWrites = true
        var rowDeleted = false
        val failure = runCatching { state.forgetStream(removed, { 2L }) { rowDeleted = true } }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertFalse(rowDeleted)
        assertEquals(queue, state.load())
        disk.failWrites = false
        state.save(queue, tokens)
        assertEquals(queue, state.load())
    }

    @Test fun persistedDeletionRejectsDelayedSavesButAcceptsFreshAdditions() = runTest {
        val state = PlaybackStateStore(MemoryStore())
        val tokens = longArrayOf(1, 2)
        state.save(queue, tokens)
        state.forgetStream(removed, { 2L })
        state.save(queue, tokens)
        assertEquals(listOf(kept), state.load()!!.queueIds)
        state.save(queue, longArrayOf(3, 2))
        assertEquals(queue, state.load())
    }

    @Test fun aNewPlaylistCannotReviveARemovedOccurrenceButKeepsAFreshAddition() = runTest {
        val state = PlaybackStateStore(MemoryStore())
        val stale = QueuePlaylistEntry(1, VideoItem(removed, "Removed", "Artist", null, 90, null))
        val remaining = QueuePlaylistEntry(2, stale.video.copy(id = kept, title = "Kept"))
        val requeued = QueuePlaylistEntry(3, stale.video.copy(title = "New"))
        state.forgetStream(removed, { 2L })
        assertTrue(state.playlistVideos(listOf(stale)).isEmpty())
        assertEquals(
            listOf(remaining.video, requeued.video),
            state.playlistVideos(listOf(stale, remaining, requeued, remaining.copy(occurrence = 4))),
        )
    }

    @Test fun requestsResolvingDuringDeletionAreCoveredByTheCutoffAtCommit() = runTest {
        val state = PlaybackStateStore(MemoryStore())
        val initial = QueueOccurrences(2)
        val video = VideoItem(removed, "Removed", "Artist", null, 90, null)
        lateinit var resolving: QueueOccurrences
        state.forgetStream(removed, ::latestQueueOccurrence) {
            // The row still exists when an in-flight controller begins resolving its request.
            resolving = QueueOccurrences(2)
        }
        val later = QueueOccurrences(1)
        val oldEntries = listOf(initial[0], initial[1], resolving[0], resolving[1]).map {
            QueuePlaylistEntry(it, video)
        }
        assertEquals(4, oldEntries.map { it.occurrence }.distinct().size)
        assertTrue(state.playlistVideos(oldEntries).isEmpty())
        val fresh = video.copy(title = "Added again")
        assertEquals(listOf(fresh), state.playlistVideos(oldEntries + QueuePlaylistEntry(later[0], fresh)))
    }

    @Test fun aFailedRowDeletionKeepsTheLiveTrackEligibleForSaving() = runTest {
        val state = PlaybackStateStore(MemoryStore())
        val video = VideoItem(removed, "Still saved", "Artist", null, 90, null)
        val entry = QueuePlaylistEntry(QueueOccurrences(1)[0], video)
        state.save(queue)
        val failure = runCatching {
            state.forgetStream(removed, ::latestQueueOccurrence) { throw IOException("Cancellation failed") }
        }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertEquals(listOf(video), state.playlistVideos(listOf(entry)))
    }

    private class MemoryStore : DataStore<Preferences> {
        override val data = MutableStateFlow(emptyPreferences())
        var failWrites = false

        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
            val updated = transform(data.value)
            if (failWrites) throw IOException("Simulated write failure")
            data.value = updated
            return updated
        }
    }
}
