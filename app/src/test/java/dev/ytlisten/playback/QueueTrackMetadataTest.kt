package dev.ytlisten.playback

import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.Track
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class QueueTrackMetadataTest {
    @Test fun unrelatedProgressDoesNotRequestAnyRefreshForALargeQueue() = runTest {
        val queued = List(2_000) { track("queued-$it") }
        val selection = QueueTrackSelection(queued.mapTo(HashSet()) { it.id })
        val unrelated = track("outside")
        val library = MutableStateFlow(queued + unrelated)
        val snapshots = mutableListOf<QueueLibrarySnapshot>()
        backgroundScope.launch {
            observeQueueLibrary(MutableStateFlow(selection)) { ids ->
                library.map { rows -> rows.filter { it.id in ids } }
            }.toList(snapshots)
        }
        runCurrent()
        assertEquals(2_000, snapshots.single().tracks.size)

        repeat(10) { step ->
            library.value = queued + unrelated.copy(progress = (step + 1) / 10f)
            runCurrent()
        }
        assertEquals(1, snapshots.size)

        val updated = queued.last().copy(favorite = true, downloadState = DownloadState.DONE)
        library.value = queued.dropLast(1) + updated + unrelated
        runCurrent()
        assertEquals(2, snapshots.size)
        assertEquals(updated, snapshots.last().tracks[updated.id])

        library.value = queued.dropLast(1) + unrelated
        runCurrent()
        assertEquals(3, snapshots.size)
        assertFalse(snapshots.last().tracks.containsKey(updated.id))
    }

    @Test fun switchingSelectionsCancelsTheOldStreamEvenWhileTheNewQueryIsPending() = runTest {
        val a = track("a")
        val b = track("b")
        val oldRows = MutableStateFlow(listOf(a))
        val newRows = MutableSharedFlow<List<Track>>()
        val original = QueueTrackSelection(setOf(a.id))
        val current = QueueTrackSelection(setOf(a.id, b.id))
        val selection = MutableStateFlow(QueueTrackSelection(emptySet()))
        val started = mutableListOf<Set<String>>()
        val stopped = mutableListOf<Set<String>>()
        val snapshots = mutableListOf<QueueLibrarySnapshot>()

        backgroundScope.launch {
            observeQueueLibrary(selection) { ids ->
                flow {
                    started += ids
                    try {
                        emitAll(if (ids == original.ids) oldRows else newRows)
                    } finally {
                        stopped += ids
                    }
                }
            }.toList(snapshots)
        }
        runCurrent()
        assertEquals(emptyList<Set<String>>(), started)

        selection.value = original
        runCurrent()
        assertEquals(listOf(QueueLibrarySnapshot(original, mapOf(a.id to a))), snapshots)

        selection.value = current
        runCurrent()
        assertEquals(listOf(original.ids, current.ids), started)
        assertEquals(listOf(original.ids), stopped)
        oldRows.value = listOf(a.copy(favorite = true))
        runCurrent()
        assertEquals(1, snapshots.size)

        // The overlapping ID was deleted by the time the new query ran.
        newRows.emit(listOf(b))
        runCurrent()
        assertEquals(QueueLibrarySnapshot(current, mapOf(b.id to b)), snapshots.last())

        selection.value = QueueTrackSelection(emptySet())
        runCurrent()
        assertEquals(listOf(original.ids, current.ids), stopped)
        assertEquals(started, stopped)
        newRows.emit(listOf(b.copy(favorite = true)))
        runCurrent()
        assertEquals(2, snapshots.size)
    }

    @Test fun returningToTheSameIdsProducesASnapshotForTheCurrentSelection() = runTest {
        val entry = track("a")
        val original = QueueTrackSelection(setOf(entry.id))
        val selection = MutableStateFlow(original)
        val snapshots = mutableListOf<QueueLibrarySnapshot>()
        backgroundScope.launch {
            observeQueueLibrary(selection) { ids -> flowOf(listOf(entry).filter { it.id in ids }) }.toList(snapshots)
        }
        runCurrent()
        assertSame(original, snapshots.single().selection)

        selection.value = QueueTrackSelection(setOf("b"))
        val current = QueueTrackSelection(original.ids)
        selection.value = current
        runCurrent()
        assertEquals(2, snapshots.size)
        assertSame(current, snapshots.last().selection)
        assertSame(entry, snapshots.last().tracks[entry.id])
    }

    @Test fun activeBatchHintsSurviveWhileForgottenHintsAreBounded() {
        val hints = QueueTrackHints(recentLimit = 2)
        val batch = List(2_000) { track("queued-$it") }
        val recent = List(5) { track("recent-$it") }
        val ids = batch.mapTo(HashSet()) { it.id }
        hints.remember(batch)
        hints.remember(recent)
        hints.retainQueue(ids)

        batch.forEach { assertSame(it, hints[it.id]) }
        recent.take(3).forEach { assertNull(hints[it.id]) }
        recent.takeLast(2).forEach { assertSame(it, hints[it.id]) }

        val updated = batch.first().copy(title = "Updated")
        hints.remember(listOf(updated))
        hints.retainQueue(emptySet())
        assertSame(updated, hints[updated.id])
        assertSame(recent.last(), hints[recent.last().id])
        assertNull(hints[batch.last().id])
        assertNull(hints[recent[3].id])
    }

    private fun track(id: String) = Track(
        id = id,
        title = id,
        channelName = "Channel",
        channelId = null,
        durationSec = 100,
        thumbnailUrl = null,
        addedAt = 0,
        downloadState = DownloadState.DOWNLOADING,
        progress = 0f,
        localPath = null,
        fileSizeBytes = 0,
        errorMessage = null,
        lastPlayedAt = null,
        playCount = 0,
        lastPositionMs = 0,
        favorite = false,
        sourceUsed = null,
    )
}
