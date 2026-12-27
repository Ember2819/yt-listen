package dev.ytlisten.update

import dev.ytlisten.core.UpdateState
import dev.ytlisten.ui.preview.PreviewUpdateManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateWorkTest {
    private val state = MutableStateFlow<UpdateState>(UpdateState.Idle)

    @Test fun optingOutRemovesTheAlertAndSuppressesLateResultsWithoutDismissingTheOffer() = runTest {
        val work = UpdateWork(backgroundScope, state)
        val offer = PreviewUpdateManager.SAMPLE
        val events = mutableListOf<String>()
        fun post() = work.notifyIfAvailable { events += it.versionName }
        state.value = UpdateState.Available(offer)
        post()
        work.setNotificationsEnabled(false) { events += "removed" }
        val next = offer.copy(versionName = "3.0.0")
        state.value = UpdateState.Available(next)
        post()
        assertEquals(listOf(offer.versionName, "removed"), events)
        assertEquals(UpdateState.Available(next), state.value)

        work.setNotificationsEnabled(true) { error("Unexpected removal") }
        post()
        work.dismiss()
        post()
        assertEquals(listOf(offer.versionName, "removed", next.versionName), events)
    }

    @Test fun anInstallTapDuringARefreshWaitsForItsResultAndRunsOnlyOnce() = runTest {
        val work = UpdateWork(backgroundScope, state)
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val refresh = launch {
            work.run { publish ->
                started.complete(Unit)
                finish.await()
                publish(UpdateState.UpToDate(123))
                events += "checked"
            }
        }
        started.await()
        val first = launch(start = CoroutineStart.UNDISPATCHED) {
            work.run(install = true) {
                assertEquals(UpdateState.UpToDate(123), state.value)
                events += "rechecked offer"
            }
        }
        val second = launch(start = CoroutineStart.UNDISPATCHED) {
            work.run(install = true) { events += "duplicate install" }
        }
        assertTrue(events.isEmpty())
        assertFalse(first.isCompleted)
        finish.complete(Unit)
        joinAll(refresh, first, second)
        assertEquals(listOf("checked", "rechecked offer"), events)
    }

    @Test fun dismissalCancelsAnInstallWaitingOnARefresh() = runTest {
        val work = UpdateWork(backgroundScope, state)
        val started = CompletableDeferred<Unit>()
        val refresh = launch {
            work.run { publish ->
                publish(UpdateState.Checking)
                started.complete(Unit)
                awaitCancellation()
            }
        }
        started.await()
        var installed = false
        val tap = launch(start = CoroutineStart.UNDISPATCHED) {
            work.run(install = true) { installed = true }
        }
        work.dismiss()
        work.run { publish -> publish(UpdateState.UpToDate(123)) }
        joinAll(refresh, tap)
        assertFalse(installed)
        assertEquals(UpdateState.UpToDate(123), state.value)
    }

    @Test fun startupCleanupCannotRemoveAnActiveDownload() = runTest {
        val work = UpdateWork(backgroundScope, state)
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val install = launch {
            work.run(install = true) {
                started.complete(Unit)
                finish.await()
                events += "renamed partial file"
            }
        }
        started.await()
        val cleanup = launch(start = CoroutineStart.UNDISPATCHED) {
            work.cleanUp { events += "removed old updates" }
        }
        assertTrue(events.isEmpty())
        finish.complete(Unit)
        joinAll(install, cleanup)
        assertEquals(listOf("renamed partial file", "removed old updates"), events)
    }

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
