package dev.ytlisten.download

import dev.ytlisten.extract.ServerSessions
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Keeps a download on the sign-in that supplied its stream. */
internal class ServerDownloadSession(private val sessions: ServerSessions) {
    private val revisions = sessions.ids
    private val revision = revisions.value

    fun checkCurrent() {
        check(revisions.value == revision) { "Server account changed. Reconnect and retry." }
    }

    /** Hold the session through the whole local transaction, including its commit. */
    suspend fun <T> commitIfCurrent(commit: suspend () -> T): T = sessions.read {
        checkCurrent()
        commit()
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
