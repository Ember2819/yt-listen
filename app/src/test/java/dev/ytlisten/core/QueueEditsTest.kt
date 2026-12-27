package dev.ytlisten.core

import dev.ytlisten.ui.preview.FakePlayerController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueEditsTest {
    @Test fun onlyIndicesAfterTheCurrentOccurrenceAreUpcoming() {
        assertEquals(1..3, upNextIndices(4, 0))
        assertEquals(3..3, upNextIndices(4, 2))
        assertTrue(upNextIndices(4, 3).isEmpty())
        assertTrue(upNextIndices(0, 0).isEmpty())
        assertTrue(upNextIndices(4, -1).isEmpty())
        assertTrue(upNextIndices(4, 4).isEmpty())
    }

    @Test fun clearKeepsHistoryAndTheCurrentOccurrenceAtItsPlaybackPosition() {
        val duplicate = track("duplicate")
        val current = duplicate.copy()
        val history = listOf(duplicate, track("previous"))
        val queue = history + listOf(current, duplicate.copy(), track("next"))
        val player = FakePlayerController(queue, simulate = false)
        player.playQueue(queue, startIndex = history.size, shuffle = true)
        player.seekTo(12_345)
        player.playPause()
        val before = player.state.value

        player.clearUpNext(before)

        val expected = before.copy(
            queue = history + current,
            queueOccurrences = before.queueOccurrences.take(history.size + 1),
            queueRevision = before.queueRevision + 1,
        )
        assertEquals(expected, player.state.value)
        assertSame(duplicate, player.state.value.queue.first())
        assertSame(current, player.state.value.queue.last())
        player.clearUpNext(before)
        assertEquals(expected, player.state.value)
    }

    @Test fun clearIgnoresConfirmationForAnEarlierOccurrenceOfTheSameTrack() {
        val duplicate = track("duplicate")
        val player = FakePlayerController(listOf(duplicate, duplicate, track("next")), simulate = false)
        val presented = player.state.value
        player.next()
        val advanced = player.state.value

        player.clearUpNext(presented)

        assertEquals(advanced, player.state.value)
    }

    @Test fun clearIgnoresConfirmationForAnEditedQueue() {
        val player = FakePlayerController(listOf(track("current"), track("next")), simulate = false)
        val presented = player.state.value
        player.addToQueue(track("added"))
        val edited = player.state.value

        player.clearUpNext(presented)

        assertEquals(edited, player.state.value)
    }

    @Test fun progressDoesNotInvalidateConfirmationButReorderingDoes() {
        val queue = listOf(track("current"), track("a"), track("b"))
        val player = FakePlayerController(queue, simulate = false)
        player.clearUpNext(player.state.value.copy(queue = listOf(queue[0], queue[2], queue[1])))
        assertEquals(queue, player.state.value.queue)
        player.clearUpNext(player.state.value.copy(queue = queue.map { it.copy(progress = 0.75f) }))
        assertEquals(queue.take(1), player.state.value.queue)
    }

    @Test fun replacingAnIdenticalQueueInvalidatesAllPendingEdits() {
        val queue = listOf(track("A"), track("B"), track("A"))
        val player = FakePlayerController(queue, simulate = false)
        val old = player.state.value
        player.playQueue(queue)
        val current = player.state.value
        player.clearUpNext(old)
        player.moveInQueue(1, 0, old)
        player.removeFromQueue(2, old)
        assertSame(current, player.state.value)

        player.moveInQueue(1, 0, current)
        val moved = player.state.value
        assertEquals(listOf("B", "A", "A"), moved.queue.map { it.id })
        assertEquals(1, moved.currentIndex)
        player.removeFromQueue(1, moved)
        assertSame(moved, player.state.value)
        player.removeFromQueue(0, moved)
        assertEquals(listOf("A", "A"), player.state.value.queue.map { it.id })
        assertEquals(0, player.state.value.currentIndex)
    }

    @Test fun equalRevisionCannotMaskADifferentOccurrenceOrTimeline() {
        val displayed = PlayerState(queue = listOf(track("A"), track("A")), currentIndex = 0,
            queueRevision = 31, queueOccurrences = listOf(1L, 2L))
        assertTrue(displayed.sameQueueAs(displayed.copy(positionMs = 23_000)))
        assertTrue(!displayed.sameQueueAs(displayed.copy(queueOccurrences = listOf(2L, 1L))))
        assertTrue(!displayed.sameQueueAs(displayed.copy(queueRevision = -1)))
    }

    private fun track(id: String) = Track(
        id = id,
        title = id,
        channelName = "Artist",
        channelId = null,
        durationSec = 180,
        thumbnailUrl = null,
        addedAt = 0,
        downloadState = DownloadState.QUEUED,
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
