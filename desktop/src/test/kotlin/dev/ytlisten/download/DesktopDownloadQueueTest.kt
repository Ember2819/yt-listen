package dev.ytlisten.download

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DesktopDownloadQueueTest {
    @Test fun waitingWorkObservesSettingChangesAndRetriesWithBackoff() = runTest {
        val wifiOnly = MutableStateFlow(true)
        val attempts = mutableListOf<Int>()
        val queue = DesktopDownloadQueue(backgroundScope, wifiOnly, networkAllows = { !it }) { _, attempt ->
            attempts += attempt
            if (attempt == 0) DownloadResult.RETRY else DownloadResult.SUCCESS
        }

        queue.enqueue("song")
        queue.enqueue("song")
        runCurrent()
        assertTrue(queue.isActive("song"))
        assertTrue(attempts.isEmpty())

        wifiOnly.value = false
        runCurrent()
        assertEquals(listOf(0), attempts)
        assertTrue(queue.isActive("song"))
        advanceTimeBy(20_000)
        runCurrent()
        assertEquals(listOf(0, 1), attempts)
        assertFalse(queue.isActive("song"))
        queue.shutdown()
    }

    @Test fun activeDownloadWaitsForCleanupAndResumesTheSameAttemptAfterRouteChange() = runTest {
        var unmetered = true
        var probes = 0
        val cleanup = CompletableDeferred<Unit>()
        val attempts = mutableListOf<Int>()
        var stopping = false
        val queue = DesktopDownloadQueue(backgroundScope, flowOf(true), networkAllows = { onlyUnmetered ->
            probes++
            !onlyUnmetered || unmetered
        }) { _, attempt ->
            attempts += attempt
            if (attempts.size == 1) {
                try {
                    awaitCancellation()
                } finally {
                    stopping = true
                    withContext(NonCancellable) { cleanup.await() }
                }
            }
            DownloadResult.SUCCESS
        }

        try {
            queue.enqueue("song")
            runCurrent()
            assertEquals(listOf(0), attempts)

            unmetered = false
            advanceTimeBy(15_000)
            runCurrent()
            assertTrue(stopping)
            assertTrue(queue.isActive("song"))

            unmetered = true
            advanceTimeBy(15_000)
            runCurrent()
            assertEquals(listOf(0), attempts)

            cleanup.complete(Unit)
            runCurrent()
            assertEquals(listOf(0, 0), attempts)
            assertFalse(queue.hasPending)

            val probesAtCompletion = probes
            unmetered = false
            advanceTimeBy(15_000)
            runCurrent()
            assertEquals(probesAtCompletion, probes)
            assertEquals(listOf(0, 0), attempts)
        } finally {
            cleanup.complete(Unit)
            queue.shutdown()
        }
    }

    @Test fun enablingUnmeteredOnlyStopsAnActiveDownloadOnAMeteredRoute() = runTest {
        val wifiOnly = MutableStateFlow(false)
        val attempts = mutableListOf<Int>()
        var stopped = false
        val queue = DesktopDownloadQueue(backgroundScope, wifiOnly, networkAllows = { !it }) { _, attempt ->
            attempts += attempt
            if (attempts.size == 1) {
                try {
                    awaitCancellation()
                } finally {
                    stopped = true
                }
            }
            DownloadResult.SUCCESS
        }

        queue.enqueue("song")
        runCurrent()
        assertEquals(listOf(0), attempts)

        wifiOnly.value = true
        runCurrent()
        assertTrue(stopped)
        assertTrue(queue.isActive("song"))
        assertEquals(listOf(0), attempts)

        wifiOnly.value = false
        runCurrent()
        assertEquals(listOf(0, 0), attempts)
        assertFalse(queue.isActive("song"))
        queue.shutdown()
    }

    @Test fun cancellingWhileWaitingStopsTheClaimAndItsNetworkProbes() = runTest {
        val wifiOnly = MutableStateFlow(true)
        var probes = 0
        var attempts = 0
        val queue = DesktopDownloadQueue(backgroundScope, wifiOnly, networkAllows = {
            probes++
            !it
        }) { _, _ ->
            attempts++
            DownloadResult.SUCCESS
        }

        queue.enqueue("song")
        runCurrent()
        assertTrue(queue.hasPending)
        assertEquals(1, probes)

        queue.cancel("song")
        runCurrent()
        assertFalse(queue.hasPending)
        wifiOnly.value = false
        advanceTimeBy(15_000)
        runCurrent()
        assertEquals(0, attempts)
        assertEquals(1, probes)
        queue.shutdown()
    }

    @Test fun waitingClaimGetsTheNextSlotBeforeANewClaim() = runTest {
        val finishFirst = CompletableDeferred<Unit>()
        val started = mutableListOf<String>()
        val queue = DesktopDownloadQueue(backgroundScope, flowOf(false), { true }) { id, _ ->
            started += id
            if (id == "first") finishFirst.await() else awaitCancellation()
            DownloadResult.SUCCESS
        }

        for (id in listOf("first", "second", "third", "fourth")) {
            queue.enqueue(id)
            runCurrent()
        }
        assertEquals(listOf("first", "second", "third"), started)

        finishFirst.complete(Unit)
        queue.enqueue("fifth")
        runCurrent()
        assertEquals(listOf("first", "second", "third", "fourth"), started)

        queue.cancel("second")
        runCurrent()
        assertEquals(listOf("first", "second", "third", "fourth", "fifth"), started)
        queue.shutdown()
        assertFalse(queue.hasPending)
    }

    @Test fun replacementWaitsForTransferCleanup() = runTest {
        val cleanup = CompletableDeferred<Unit>()
        val lifecycle = mutableListOf<String>()
        val queue = DesktopDownloadQueue(backgroundScope, flowOf(false), { true }) { _, _ ->
            if (lifecycle.isEmpty()) {
                lifecycle += "start original"
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) {
                        cleanup.await()
                        lifecycle += "finish cleanup"
                    }
                }
            }
            lifecycle += "start replacement"
            DownloadResult.SUCCESS
        }

        queue.enqueue("song")
        runCurrent()
        val replacement = async { queue.enqueue("song", replace = true) }
        runCurrent()
        assertEquals(listOf("start original"), lifecycle)
        assertFalse(replacement.isCompleted)
        assertTrue(queue.isActive("song"))

        cleanup.complete(Unit)
        replacement.await()
        runCurrent()
        assertEquals(listOf("start original", "finish cleanup", "start replacement"), lifecycle)
        assertFalse(queue.isActive("song"))
        queue.shutdown()
    }

    @Test fun cancelledRetryStaysStoppedAndCanBeRecoveredByANewScheduler() = runTest {
        val attempts = mutableListOf<Int>()
        val download: suspend (String, Int) -> DownloadResult = { _, attempt ->
            attempts += attempt
            DownloadResult.RETRY
        }
        val queue = DesktopDownloadQueue(backgroundScope, flowOf(false), { true }, download)
        queue.enqueue("song")
        runCurrent()
        queue.cancel("song")
        advanceTimeBy(20_000)
        runCurrent()
        assertEquals(listOf(0), attempts)
        assertFalse(queue.isActive("song"))

        queue.shutdown()
        val recovered = DesktopDownloadQueue(backgroundScope, flowOf(false), { true }, download)
        recovered.enqueue("song")
        runCurrent()
        assertEquals(listOf(0, 0), attempts)
        recovered.shutdown()
        assertFalse(recovered.isActive("song"))
    }

    @Test fun periodicRefreshWaitsForConnectivityAndRunsOncePerInterval() = runTest {
        var connected = false
        var refreshes = 0
        val queue = DesktopDownloadQueue(backgroundScope, flowOf(false), { connected }) { _, _ ->
            DownloadResult.SUCCESS
        }
        repeat(2) { queue.schedulePeriodicChannelRefresh { refreshes++ } }
        runCurrent()
        assertEquals(0, refreshes)

        connected = true
        advanceTimeBy(15_000)
        runCurrent()
        assertEquals(1, refreshes)
        advanceTimeBy(6 * 60 * 60 * 1_000L)
        runCurrent()
        assertEquals(2, refreshes)

        queue.shutdown()
        advanceTimeBy(6 * 60 * 60 * 1_000L)
        runCurrent()
        assertEquals(2, refreshes)
    }

    @Test fun networkManagerRequiresEveryCandidateGatewayToBeUnmetered() {
        val unmetered = "GENERAL.METERED:no (guessed)\nIP4.GATEWAY:192.0.2.1\nIP6.GATEWAY:"
        val metered = "GENERAL.METERED:yes\nIP4.GATEWAY:\nIP6.GATEWAY:2001:db8::1"
        val disconnected = "GENERAL.METERED:unknown\nIP4.GATEWAY:--\nIP6.GATEWAY:"
        assertTrue(networkManagerUnmetered("$unmetered\n\n$disconnected"))
        assertFalse(networkManagerUnmetered("$unmetered\n\n$metered"))
        assertFalse(networkManagerUnmetered(disconnected))
    }
}
