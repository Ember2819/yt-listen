package dev.ytlisten.extract

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerSessionsTest {
    @Test fun newReadsWaitUntilOldBuffersAreRetiredAndTheAccountIsStored() = runTest {
        val sessions = ServerSessions()
        val discarding = CompletableDeferred<Unit>()
        val flushed = CompletableDeferred<Unit>()
        var account = "old"
        sessions.beforeChange {
            assertEquals(1L, sessions.ids.value)
            assertEquals("old", account)
            discarding.complete(Unit)
            flushed.await()
        }
        val save = launch { sessions.change { account = "new" } }
        discarding.await()
        val read = async(start = CoroutineStart.UNDISPATCHED) { sessions.read { account } }
        assertFalse(read.isCompleted)
        flushed.complete(Unit)
        save.join()
        assertEquals("new", read.await())
    }

    @Test fun cancellationDuringAWriteCannotSeparatePlaybackFromStoredCredentials() = runTest {
        val sessions = ServerSessions()
        val committed = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        var invalidated = false
        var finished = false
        sessions.beforeChange { invalidated = true }
        val save = launch {
            sessions.change {
                assertTrue(invalidated)
                committed.complete(Unit)
                resume.await()
                finished = true
            }
        }
        committed.await()
        save.cancel()
        resume.complete(Unit)
        save.join()
        assertTrue(finished)
        assertEquals(1L, sessions.ids.value)
    }

    @Test fun cancelledQueuedSwitchDoesNotChangeTheSessionOrRunAnotherCommit() = runTest {
        val sessions = ServerSessions()
        val wait = CompletableDeferred<Unit>()
        val first = launch(start = CoroutineStart.UNDISPATCHED) { sessions.change { wait.await() } }
        val second = launch(start = CoroutineStart.UNDISPATCHED) { sessions.change { error("cancelled switch") } }
        second.cancelAndJoin()
        wait.complete(Unit)
        first.join()
        assertEquals(1L, sessions.ids.value)
    }

    @Test fun releasingAnOldServiceKeepsItsReplacementRegistered() = runTest {
        val sessions = ServerSessions()
        val events = mutableListOf<String>()
        val old = sessions.beforeChange { events += "old" }
        val new = sessions.beforeChange { events += "new" }
        old()
        sessions.change { events += "written" }
        new()
        sessions.change { events += "signed out" }
        assertEquals(listOf("new", "written", "signed out"), events)
        assertEquals(2L, sessions.ids.value)
    }
}
