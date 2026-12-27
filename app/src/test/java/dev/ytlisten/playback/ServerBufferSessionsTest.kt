package dev.ytlisten.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerBufferSessionsTest {
    private val buffers = ServerBufferSessions()

    @Test fun prebufferedSongsStayDetectableAcrossLocalTransitionsAndReordering() {
        buffers.createPeriod("first server song")
        buffers.createPeriod("second server song")
        assertTrue(buffers["first server song"]!!.canLoad(1) { 1 })
        assertTrue(buffers["second server song"]!!.canLoad(1) { 1 })

        for (source in listOf("first local song", "second local song")) {
            assertNull(buffers[source])
        }
        val shuffled = listOf("second server song", "first server song")
        assertTrue(shuffled.all { buffers[it]?.isStale(2) == true })
    }

    @Test fun occurrencesOfTheSameSongTrackRemoteBytesIndependently() {
        buffers.createPeriod("song A occurrence 1")
        buffers.createPeriod("song A occurrence 2")
        assertTrue(buffers["song A occurrence 1"]!!.canLoad(1) { 1 })
        // The second occurrence opens the downloaded file, which never records a server session.
        assertFalse(buffers["song A occurrence 2"]!!.isStale(2))
        assertTrue(buffers["song A occurrence 1"]!!.isStale(2))

        buffers.createPeriod("song A replacement source")
        assertTrue(buffers["song A replacement source"]!!.canLoad(2) { 2 })
        assertFalse(buffers["song A replacement source"]!!.isStale(2))
        assertTrue(buffers["song A occurrence 1"]!!.isStale(2))
    }

    @Test fun newerResolutionCannotClearAnOlderBuffer() {
        buffers.createPeriod("song")
        val buffer = buffers["song"]!!
        assertTrue(buffer.canLoad(1) { 1 })
        assertFalse(buffer.canLoad(2) { 2 })
        assertTrue(buffer.isStale(2))
    }

    @Test fun theLastPeriodReleaseLetsAnOccurrencePlayItsDownloadAfterSignOut() {
        buffers.createPeriod("song")
        buffers.createPeriod("song")
        val oldBuffer = buffers["song"]!!
        assertTrue(oldBuffer.canLoad(1) { 1 })

        buffers.releasePeriod("song")
        assertTrue(buffers["song"]!!.isStale(2))
        buffers.releasePeriod("song")
        assertNull(buffers["song"])

        buffers.createPeriod("song")
        assertFalse(buffers["song"]!!.isStale(2))
    }

    @Test fun switchDuringRemoteOpenRejectsTheLoad() {
        buffers.createPeriod("song")
        val buffer = buffers["song"]!!
        var session = 0L
        assertFalse(buffer.canLoad(1) { ++session })
        assertTrue(buffer.isStale(session))
    }
}
