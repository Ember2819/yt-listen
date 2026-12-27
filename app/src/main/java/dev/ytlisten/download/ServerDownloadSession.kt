package dev.ytlisten.download

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Keeps a download on the sign-in that supplied its stream. */
internal class ServerDownloadSession(private val revisions: StateFlow<Long>) {
    private val revision = revisions.value

    fun checkCurrent() {
        check(revisions.value == revision) { "Server account changed. Reconnect and retry." }
    }

    suspend fun <T> whileCurrent(onChange: () -> Unit = {}, block: suspend () -> T): T = try {
        coroutineScope {
            checkCurrent()
            val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                revisions.first { it != revision }
                this@coroutineScope.cancel()
                onChange()
            }
            try {
                currentCoroutineContext().ensureActive()
                block().also { checkCurrent() }
            } finally {
                watcher.cancel()
            }
        }
    } catch (e: Exception) {
        // Preserve worker cancellation, but report a changed sign-in as a failed download.
        currentCoroutineContext().ensureActive()
        checkCurrent()
        throw e
    }
}
