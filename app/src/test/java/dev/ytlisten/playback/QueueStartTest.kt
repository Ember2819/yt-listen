package dev.ytlisten.playback

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Test

class QueueStartTest {
    private val queue = listOf("a", "b", "c", "b")

    @Test fun finishedQueuesReplayFromTheBeginningAfterRestart() {
        assertEquals(QueueStart(0, 0), QueueStart.forSave(0, 150_000, ended = true))
        assertEquals(QueueStart(0, 0), QueueStart.forSave(3, 150_000, ended = true))
        assertEquals(QueueStart(3, 150_000), QueueStart.forSave(3, 150_000, ended = false))
        assertEquals(QueueStart(1, 0), QueueStart.forSave(1, -1, ended = false))
    }

    @Test fun theBeginningIsLeftToThePlayerSoALivestreamStartsLive() {
        assertEquals(C.TIME_UNSET, startPosition(0))
        assertEquals(5_000L, startPosition(5_000))
    }

    @Test fun keepsThePlaceWhenNothingIsGone() {
        assertEquals(QueueStart(2, 5_000), QueueStart.after(queue, 2, 5_000, queue.toSet()))
    }

    @Test fun findsTheRightCopyOfATrackQueuedTwice() {
        assertEquals(QueueStart(3, 5_000), QueueStart.after(queue, 3, 5_000, queue.toSet()))
    }

    @Test fun countsOnlySurvivingTracksBeforeIt() {
        assertEquals(QueueStart(1, 5_000), QueueStart.after(queue, 2, 5_000, setOf("b", "c")))
    }

    @Test fun aMissingTrackDoesNotLendItsPositionToAnother() {
        assertEquals(QueueStart(1, 0), QueueStart.after(listOf("a", "x", "c"), 1, 5_000, setOf("a", "c")))
        assertEquals(QueueStart(0, 0), QueueStart.after(listOf("a", "x"), 1, 5_000, setOf("a")))
        assertEquals(QueueStart(0, 0), QueueStart.after(queue, 9, 5_000, queue.toSet()))
    }
}
