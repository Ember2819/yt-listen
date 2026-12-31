package dev.ytlisten.core

import dev.ytlisten.ui.common.asStreamTrack
import dev.ytlisten.ui.common.asVideo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LivestreamTest {
    @Test fun theBufferAPlayerKeepsIsNotBeingBehind() {
        assertEquals(0L, behindLiveMs(positionMs = 3_585_000, durationMs = 3_600_000))
        assertEquals(60_000L, behindLiveMs(positionMs = 3_540_000, durationMs = 3_600_000))
        // Not loaded yet.
        assertEquals(0L, behindLiveMs(positionMs = 0, durationMs = 0))
    }

    @Test fun aQueuedLivestreamIsStillKnownToBeOne() {
        val live = VideoItem("4xDzrJKXOOY", "Radio", "Channel", null, -1, null, isLive = true).asStreamTrack()
        assertTrue(live.isLiveStream)
        assertTrue(live.asVideo().isLive)
        // The player reports an unknown length as none.
        assertTrue(live.copy(durationSec = 0).isLiveStream)
        assertFalse(live.copy(durationSec = 300).asVideo().isLive)
        // Saved, so it must have ended.
        assertFalse(live.copy(addedAt = 1).isLiveStream)
        // A server's songs can lack a length too.
        assertFalse(live.copy(id = "nd.song").isLiveStream)
    }
}
