package dev.ytlisten.download

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test

class TrackDownloadLockTest {
    @Test fun retryWaitsForTheCancelledAttemptToFinishBeforeReusingItsFile() = runTest {
        val lock = TrackDownloadLock()
        val finishing = CompletableDeferred<Unit>()
        val released = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val first = launch {
            lock.withTrack("a") {
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) {
                        finishing.complete(Unit)
                        released.await()
                        events += "old cleaned"
                    }
                }
            }
        }
        yield()
        first.cancel()
        finishing.await()
        val abandoned = launch { lock.withTrack("a") { events += "cancelled retry" } }
        val retry = launch { lock.withTrack("a") { events += "new started" } }
        yield()
        abandoned.cancelAndJoin()
        lock.withTrack("b") { events += "other track" }
        assertEquals(listOf("other track"), events)
        released.complete(Unit)
        retry.join()
        assertEquals(listOf("other track", "old cleaned", "new started"), events)
    }

    @Test fun failedAttemptsDoNotHoldTheLock() = runTest {
        val lock = TrackDownloadLock()
        val failure = runCatching { lock.withTrack("a") { error("failed") } }.exceptionOrNull()
        assertEquals("failed", failure?.message)
        assertEquals("ok", lock.withTrack("a") { "ok" })
    }
}
