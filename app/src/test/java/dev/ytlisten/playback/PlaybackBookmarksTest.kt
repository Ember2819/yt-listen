package dev.ytlisten.playback

import androidx.media3.common.Player
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackBookmarksTest {
    private val a = PlaybackBookmarks.Item("A", 1)
    private val b = PlaybackBookmarks.Item("B", 2)
    private val duplicateA = PlaybackBookmarks.Item("A", 3)

    @Test fun finalSaveFromDestroyedPlayerCannotOverwriteReplacementQueue() = runTest {
        var queue = listOf("on disk")
        var position = 540_000L
        val releaseBookmark = CompletableDeferred<Unit>()
        val oldPlayer = CoroutineScope(coroutineContext + Job(coroutineContext[Job]))
        val saves = PlaybackSaveSequence(this)
        val oldBookmarks = PlaybackBookmarks(oldPlayer, saves, { position }, { _, value ->
            releaseBookmark.await()
            position = value
        })

        oldBookmarks.onQueueEnded(a.id, 600_000L, 600_000L)
        saves.enqueue { queue = listOf("paused queue at teardown") }
        oldPlayer.cancel()
        val replacementBookmarks = PlaybackBookmarks(this, saves, { position }, { _, _ -> })
        val replay = async { replacementBookmarks.resumePosition(a.id) }
        saves.enqueue { queue = listOf("new queue") }
        runCurrent()
        assertFalse(replay.isCompleted)
        assertEquals(listOf("on disk"), queue)

        releaseBookmark.complete(Unit)
        runCurrent()
        assertEquals(0L, replay.await())
        assertEquals(listOf("new queue"), queue)
    }

    @Test fun startupRestoreWaitsForTheFinalSaveWithoutWaitingForLaterWrites() = runTest {
        var queue = listOf("on disk")
        val releaseFinalSave = CompletableDeferred<Unit>()
        val releaseLaterSave = CompletableDeferred<Unit>()
        val saves = PlaybackSaveSequence(this)
        saves.enqueue {
            releaseFinalSave.await()
            queue = listOf("paused queue at teardown")
        }
        val previousSave = saves.lastSave
        val restore = async {
            previousSave?.join()
            queue
        }
        saves.enqueue {
            releaseLaterSave.await()
            queue = listOf("new queue")
        }
        runCurrent()
        assertFalse(restore.isCompleted)

        releaseFinalSave.complete(Unit)
        runCurrent()
        assertTrue(restore.isCompleted)
        assertEquals(listOf("paused queue at teardown"), restore.await())
        releaseLaterSave.complete(Unit)
    }

    @Test fun restartWhileLookingUpADuplicateRestoresItsBookmarkAfterAQueueEdit() = runTest {
        val queue = listOf(a.id, b.id, duplicateA.id)
        var savedStart = QueueStart(0, 0)
        var bookmark = 0L
        val releaseEarlierSave = CompletableDeferred<Unit>()
        val playerScope = CoroutineScope(coroutineContext + Job(coroutineContext[Job]))
        val saves = PlaybackSaveSequence(this)
        val bookmarks = PlaybackBookmarks(playerScope, saves, { bookmark }, { _, _ -> })
        saves.enqueue {
            releaseEarlierSave.await()
            bookmark = 420_000L
        }

        bookmarks.onDiscontinuity(Player.DISCONTINUITY_REASON_SEEK, a.id, windowChanged = true)
        bookmarks.onTransition(duplicateA, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK, hasPlaybackError = false) { _, _ ->
            error("The old player was destroyed before the bookmark was available")
        }
        bookmarks.onPlaylistChanged(duplicateA)
        assertTrue(bookmarks.isResuming)
        bookmarks.enqueueQueueSave(duplicateA, positionMs = 0) { position, settled ->
            savedStart = QueueStart(2, position)
            if (settled) bookmark = position
        }
        playerScope.cancel()
        releaseEarlierSave.complete(Unit)
        saves.lastSave?.join()

        val restoredStart = QueueStart.after(queue, savedStart.index, savedStart.positionMs, setOf(a.id))
        assertEquals(QueueStart(1, 420_000L), restoredStart)
        assertEquals(420_000L, bookmark)
    }

    @Test fun cancellingStartupRestoreLetsInteractivePlaybackSaveAfterThePreviousService() = runTest {
        var queue = listOf("on disk")
        var restored = false
        val releaseFinalSave = CompletableDeferred<Unit>()
        val saves = PlaybackSaveSequence(this)
        saves.enqueue {
            releaseFinalSave.await()
            queue = listOf("paused queue at teardown")
        }
        val previousSave = saves.lastSave
        val restore = async {
            previousSave?.join()
            restored = true
        }
        runCurrent()

        restore.cancel()
        saves.enqueue { queue = listOf("chosen queue") }
        releaseFinalSave.complete(Unit)
        runCurrent()
        assertTrue(restore.isCancelled)
        assertFalse(restored)
        assertEquals(listOf("chosen queue"), queue)
    }

    @Test fun automaticAdvanceClearsAfterAnOlderSaveAndBeforeReplayReads() = runTest {
        val positions = mutableMapOf(a.id to 540_000L, b.id to 120_000L)
        val releaseSave = CompletableDeferred<Unit>()
        val seeks = mutableListOf<Pair<PlaybackBookmarks.Item, Long>>()
        val saves = PlaybackSaveSequence(this)
        val bookmarks = PlaybackBookmarks(
            this, saves, { positions.getValue(it) }, { id, position -> positions[id] = position },
        )
        saves.enqueue {
            releaseSave.await()
            positions[a.id] = 560_000L
        }

        bookmarks.onDiscontinuity(Player.DISCONTINUITY_REASON_AUTO_TRANSITION, a.id, windowChanged = true)
        bookmarks.onTransition(b, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO, hasPlaybackError = false) { item, pos ->
            seeks += item to pos
        }
        val replay = async { bookmarks.resumePosition(a.id) }
        runCurrent()
        assertFalse(replay.isCompleted)
        assertTrue(seeks.isEmpty())

        releaseSave.complete(Unit)
        runCurrent()
        assertEquals(0L, replay.await())
        assertEquals(0L, positions.getValue(a.id))
        assertEquals(listOf(b to 120_000L), seeks)
    }

    @Test fun completionBeforeAnAdjacentDuplicateKeepsItAtTheStart() = runTest {
        var position = 540_000L
        val seeks = mutableListOf<Long>()
        val bookmarks = PlaybackBookmarks(this, PlaybackSaveSequence(this), { position }, { _, value -> position = value })
        bookmarks.onDiscontinuity(Player.DISCONTINUITY_REASON_AUTO_TRANSITION, a.id, windowChanged = true)
        bookmarks.onTransition(duplicateA, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO, hasPlaybackError = false) { _, pos ->
            seeks += pos
        }
        runCurrent()
        assertEquals(0L, position)
        assertTrue(seeks.isEmpty())
    }

    @Test fun sameItemSeekCancelsResumeAfterAutomaticAndSeekTransitions() = runTest {
        for ((discontinuity, transition) in listOf(
            Player.DISCONTINUITY_REASON_AUTO_TRANSITION to Player.MEDIA_ITEM_TRANSITION_REASON_AUTO,
            Player.DISCONTINUITY_REASON_SEEK to Player.MEDIA_ITEM_TRANSITION_REASON_SEEK,
        )) {
            val lookupStarted = CompletableDeferred<Unit>()
            val releaseLookup = CompletableDeferred<Unit>()
            val seeks = mutableListOf<Long>()
            val savedPositions = mutableListOf<Long>()
            val bookmarks = PlaybackBookmarks(this, PlaybackSaveSequence(this), {
                lookupStarted.complete(Unit)
                withContext(NonCancellable) { releaseLookup.await() }
                120_000L
            }, { _, _ -> })

            bookmarks.onDiscontinuity(discontinuity, a.id, windowChanged = true)
            bookmarks.onTransition(duplicateA, transition, hasPlaybackError = false) { _, pos -> seeks += pos }
            runCurrent()
            assertTrue(lookupStarted.isCompleted)
            assertTrue(bookmarks.isResuming)

            bookmarks.onDiscontinuity(Player.DISCONTINUITY_REASON_SEEK, duplicateA.id, windowChanged = false)
            assertFalse(bookmarks.isResuming)
            if (transition == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK) {
                // Next/previous can report a SEEK transition when it restarts the same window.
                bookmarks.onTransition(duplicateA, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK, hasPlaybackError = false) { _, pos ->
                    seeks += pos
                }
            }
            bookmarks.finishEventBatch()
            bookmarks.enqueueQueueSave(duplicateA, positionMs = 0) { position, _ -> savedPositions += position }
            releaseLookup.complete(Unit)
            runCurrent()
            assertFalse(bookmarks.isResuming)
            assertTrue(seeks.isEmpty())
            assertEquals(listOf(0L), savedPositions)
        }
    }

    @Test fun seekToDuplicateResumesItAndKeepsTheOutgoingBookmark() = runTest {
        val writes = mutableListOf<String>()
        val seeks = mutableListOf<Pair<PlaybackBookmarks.Item, Long>>()
        val releaseFirstLookup = CompletableDeferred<Long>()
        var firstLookup = true
        val bookmarks = PlaybackBookmarks(this, PlaybackSaveSequence(this), {
            if (firstLookup) {
                firstLookup = false
                withContext(NonCancellable) { releaseFirstLookup.await() }
            } else {
                120_000L
            }
        }, { id, _ -> writes += id })
        bookmarks.onDiscontinuity(Player.DISCONTINUITY_REASON_SEEK, b.id, windowChanged = true)
        bookmarks.onTransition(a, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK, hasPlaybackError = false) { item, pos ->
            seeks += item to pos
        }
        runCurrent()
        assertTrue(bookmarks.isResuming)

        bookmarks.onDiscontinuity(Player.DISCONTINUITY_REASON_SEEK, a.id, windowChanged = true)
        bookmarks.onTransition(duplicateA, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK, hasPlaybackError = false) { item, pos ->
            seeks += item to pos
        }
        // A seek adjustment and an edit elsewhere in the queue preserve the selected occurrence.
        bookmarks.onDiscontinuity(Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT, duplicateA.id, windowChanged = false)
        bookmarks.onPlaylistChanged(duplicateA)
        releaseFirstLookup.complete(90_000L)
        runCurrent()
        assertEquals(listOf(duplicateA to 120_000L), seeks)
        assertTrue(writes.isEmpty())
    }

    @Test fun playlistReplacementWithSameIdCancelsLookupWithoutStartingAnother() = runTest {
        val releaseLookup = CompletableDeferred<Unit>()
        val seeks = mutableListOf<Long>()
        var reads = 0
        val bookmarks = PlaybackBookmarks(this, PlaybackSaveSequence(this), {
            reads++
            releaseLookup.await()
            120_000L
        }, { _, _ -> })
        bookmarks.onDiscontinuity(Player.DISCONTINUITY_REASON_SEEK, b.id, windowChanged = true)
        bookmarks.onTransition(a, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK, hasPlaybackError = false) { _, pos -> seeks += pos }
        runCurrent()
        assertTrue(bookmarks.isResuming)

        bookmarks.onPlaylistChanged(duplicateA)
        assertFalse(bookmarks.isResuming)
        bookmarks.onTransition(duplicateA, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED, hasPlaybackError = false) { _, pos ->
            seeks += pos
        }
        releaseLookup.complete(Unit)
        runCurrent()
        assertEquals(1, reads)
        assertTrue(seeks.isEmpty())
    }

    @Test fun onlyNaturalItemCompletionsClear() = runTest {
        val clears = mutableListOf<String>()
        val bookmarks = PlaybackBookmarks(this, PlaybackSaveSequence(this), { 0L }, { id, _ -> clears += id })
        bookmarks.onDiscontinuity(Player.DISCONTINUITY_REASON_AUTO_TRANSITION, a.id, windowChanged = false)
        bookmarks.finishEventBatch() // Automatic period change within an item.
        bookmarks.onDiscontinuity(Player.DISCONTINUITY_REASON_REMOVE, a.id, windowChanged = true)
        bookmarks.onTransition(b, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED, hasPlaybackError = false) { _, _ -> }
        bookmarks.onDiscontinuity(Player.DISCONTINUITY_REASON_AUTO_TRANSITION, b.id, windowChanged = true)
        bookmarks.onTransition(a, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO, hasPlaybackError = true) { _, _ -> }
        bookmarks.onQueueEnded(a.id, 0L, 600_000L)
        runCurrent()
        assertTrue(clears.isEmpty())

        bookmarks.onDiscontinuity(Player.DISCONTINUITY_REASON_AUTO_TRANSITION, a.id, windowChanged = false)
        bookmarks.onTransition(a, Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT, hasPlaybackError = false) { _, _ -> }
        bookmarks.onQueueEnded(b.id, 600_000L, 600_000L)
        runCurrent()
        assertEquals(listOf(a.id, b.id), clears)
    }
}
