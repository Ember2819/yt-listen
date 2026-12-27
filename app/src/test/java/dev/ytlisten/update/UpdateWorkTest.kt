package dev.ytlisten.update

import dev.ytlisten.core.UpdateState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateWorkTest {
    private val state = MutableStateFlow<UpdateState>(UpdateState.Idle)

    @Test fun departingScreenDoesNotStartAnotherCheckOrLoseTheFirstOne() = runTest {
        val work = UpdateWork(backgroundScope, state)
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val first = launch {
            work.run { publish ->
                publish(UpdateState.Checking)
                started.complete(Unit)
                finish.await()
                publish(UpdateState.UpToDate(123))
            }
        }
        started.await()
        first.cancelAndJoin()
        var duplicated = false
        val second = launch(start = CoroutineStart.UNDISPATCHED) {
            work.run { duplicated = true }
        }
        assertFalse(second.isCompleted)
        finish.complete(Unit)
        second.join()
        assertFalse(duplicated)
        assertEquals(UpdateState.UpToDate(123), state.value)
    }

    @Test fun dismissedCheckCannotRepublishItsResult() = runTest {
        val work = UpdateWork(backgroundScope, state)
        val started = CompletableDeferred<Unit>()
        val check = launch {
            work.run { publish ->
                publish(UpdateState.Checking)
                started.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    // A request can return an error as the socket is cancelled.
                    publish(UpdateState.Failed("Old repository"))
                }
            }
        }
        started.await()
        work.dismiss()
        check.join()
        assertEquals(UpdateState.Idle, state.value)
    }

    @Test fun replacementWaitsForDismissedDownloadToFinishCleaningUp() = runTest {
        val work = UpdateWork(backgroundScope, state)
        val started = CompletableDeferred<Unit>()
        val allowCleanup = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val first = launch {
            work.run {
                started.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) { allowCleanup.await() }
                    events += "deleted partial file"
                }
            }
        }
        started.await()
        work.dismiss()
        val retry = launch(start = CoroutineStart.UNDISPATCHED) {
            work.run { publish ->
                events += "retry"
                publish(UpdateState.UpToDate(456))
            }
        }
        assertTrue(events.isEmpty())
        allowCleanup.complete(Unit)
        first.join()
        retry.join()
        assertEquals(listOf("deleted partial file", "retry"), events)
        assertEquals(UpdateState.UpToDate(456), state.value)
    }
}
