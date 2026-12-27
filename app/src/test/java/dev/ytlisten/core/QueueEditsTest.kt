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

        player.clearUpNext(before.queue, before.currentIndex)

        val expected = before.copy(queue = history + current)
        assertEquals(expected, player.state.value)
        assertSame(duplicate, player.state.value.queue.first())
        assertSame(current, player.state.value.queue.last())
        player.clearUpNext(before.queue, before.currentIndex)
        assertEquals(expected, player.state.value)
    }

    @Test fun clearIgnoresConfirmationForAnEarlierOccurrenceOfTheSameTrack() {
        val duplicate = track("duplicate")
        val player = FakePlayerController(listOf(duplicate, duplicate, track("next")), simulate = false)
        val presented = player.state.value
        player.next()
        val advanced = player.state.value

        player.clearUpNext(presented.queue, presented.currentIndex)

        assertEquals(advanced, player.state.value)
    }

    @Test fun clearIgnoresConfirmationForAnEditedQueue() {
        val player = FakePlayerController(listOf(track("current"), track("next")), simulate = false)
        val presented = player.state.value
        player.addToQueue(track("added"))
        val edited = player.state.value

        player.clearUpNext(presented.queue, presented.currentIndex)

        assertEquals(edited, player.state.value)
    }

    @Test fun progressDoesNotInvalidateConfirmationButReorderingDoes() {
        val queue = listOf(track("current"), track("a"), track("b"))
        val player = FakePlayerController(queue, simulate = false)
        player.clearUpNext(listOf(queue[0], queue[2], queue[1]), 0)
        assertEquals(queue, player.state.value.queue)
        player.clearUpNext(queue.map { it.copy(progress = 0.75f) }, 0)
        assertEquals(queue.take(1), player.state.value.queue)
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
