package dev.ytlisten.download

import dev.ytlisten.data.Engine
import dev.ytlisten.platform.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** Runs pending download claims in-process. The library recovers them from Room on startup. */
class DownloadScheduler(engine: Engine) {
    private val worker = TrackDownload(engine)
    private val queue = DesktopDownloadQueue(
        CoroutineScope(engine.scope.coroutineContext + Dispatchers.IO),
        engine.settings.settings.map { it.downloadOnWifiOnly },
        ::desktopDownloadsAllowed,
        { id, attempt -> worker.attempt(id, attempt) },
    )
    private val refresh: suspend () -> Unit = { engine.library.refreshChannels() }

    suspend fun enqueue(videoId: String, replace: Boolean = false) = queue.enqueue(videoId, replace)
    suspend fun cancel(videoId: String) = queue.cancel(videoId)
    suspend fun isActive(videoId: String): Boolean = queue.isActive(videoId)

    // Both waiting and running jobs observe the setting directly.
    @Suppress("UNUSED_PARAMETER")
    suspend fun refreshConstraints(videoIds: List<String>) = Unit

    fun schedulePeriodicChannelRefresh() = queue.schedulePeriodicChannelRefresh(refresh)

    val hasPending: Boolean get() = queue.hasPending
    suspend fun shutdown() = queue.shutdown()

    companion object {
        const val TAG_DOWNLOAD = "download"
        fun uniqueName(videoId: String) = "download-$videoId"
    }
}

internal class DesktopDownloadQueue(
    parent: CoroutineScope,
    wifiOnly: Flow<Boolean>,
    private val networkAllows: suspend (Boolean) -> Boolean,
    private val attempt: suspend (String, Int) -> DownloadResult,
) {
    private val lifetime = SupervisorJob(parent.coroutineContext[Job])
    private val scope = CoroutineScope(parent.coroutineContext + lifetime)
    private val jobs = mutableMapOf<String, Job>()
    private val scheduling = TrackDownloadLock()
    private val slots = Semaphore(3)
    private var periodic: Job? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    private val allowed = wifiOnly.distinctUntilChanged().transformLatest { onlyUnmetered ->
        while (true) {
            emit(networkAllows(onlyUnmetered))
            delay(NETWORK_POLL_MS)
        }
    }.distinctUntilChanged().shareIn(scope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), replay = 1)

    suspend fun enqueue(id: String, replace: Boolean = false) = scheduling.withTrack(id) {
        val previous = synchronized(jobs) { jobs[id] }
        if (previous != null && !previous.isCompleted) {
            if (!replace) return@withTrack
            // A replacement cannot open the partial until the stopped job finishes closing it.
            previous.cancelAndJoin()
        }
        val next = synchronized(jobs) {
            check(lifetime.isActive) { "Download scheduler has shut down" }
            val job = scope.launch(start = CoroutineStart.LAZY) { run(id) }
            jobs[id] = job
            job.invokeOnCompletion { synchronized(jobs) { jobs.remove(id, job) } }
            job
        }
        next.start()
        Unit
    }

    suspend fun cancel(id: String) = scheduling.withTrack(id) {
        val job = synchronized(jobs) { jobs[id] } ?: return@withTrack
        withContext(NonCancellable) { job.cancelAndJoin() }
    }

    val hasPending: Boolean get() = synchronized(jobs) { jobs.values.any { !it.isCompleted } }

    fun isActive(id: String): Boolean = synchronized(jobs) { jobs[id]?.isCompleted == false }

    fun schedulePeriodicChannelRefresh(refresh: suspend () -> Unit) {
        synchronized(jobs) {
            if (!lifetime.isActive || periodic?.isCompleted == false) return
            periodic = scope.launch {
                while (isActive) {
                    while (!networkAllows(false)) delay(NETWORK_POLL_MS)
                    try {
                        refresh()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        AppLog.w(TAG, "Couldn't refresh followed channels", e)
                    }
                    delay(CHANNEL_REFRESH_MS)
                }
            }
        }
    }

    suspend fun shutdown() = withContext(NonCancellable) { lifetime.cancelAndJoin() }

    private suspend fun run(id: String) {
        var attemptNumber = 0
        var backoff = INITIAL_RETRY_MS
        while (true) {
            if (attemptWhenAllowed(id, attemptNumber) != DownloadResult.RETRY) return
            delay(backoff)
            attemptNumber++
            backoff *= 2
        }
    }

    private suspend fun attemptWhenAllowed(id: String, attemptNumber: Int): DownloadResult = coroutineScope {
        val outcome = CompletableDeferred<DownloadResult>()
        val observer = launch {
            // Eligibility loss cancels and joins the previous block before it can run again.
            allowed.collectLatest { eligible ->
                if (!eligible || outcome.isCompleted) return@collectLatest
                slots.withPermit<Unit> {
                    // The permit may become available before this collector sees eligibility change.
                    if (allowed.replayCache.lastOrNull() != true) return@withPermit
                    try {
                        outcome.complete(attempt(id, attemptNumber))
                    } catch (e: CancellationException) {
                        // A worker can throw cancellation while its eligibility block is still active.
                        currentCoroutineContext().ensureActive()
                        outcome.cancel(e)
                    }
                }
            }
        }
        try {
            outcome.await()
        } finally {
            observer.cancel()
        }
    }

    private companion object {
        const val TAG = "DownloadScheduler"
        const val NETWORK_POLL_MS = 15_000L
        const val INITIAL_RETRY_MS = 20_000L
        const val CHANNEL_REFRESH_MS = 6 * 60 * 60 * 1_000L
    }
}
