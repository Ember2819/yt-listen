package dev.ytlisten.extract

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.CopyOnWriteArraySet

/** Keep a sign-in and the stream URLs, buffers and downloads it authorizes in the same session. */
internal class ServerSessions {
    private val changes = Mutex()
    private val revision = MutableStateFlow(0L)
    val ids = revision.asStateFlow()
    private val players = CopyOnWriteArraySet<suspend () -> Unit>()

    fun beforeChange(discardBuffers: suspend () -> Unit): () -> Unit {
        players.add(discardBuffers)
        return { players.remove(discardBuffers) }
    }

    /** A new resolution must not read the old credentials with the new session number. */
    suspend fun <T> read(load: suspend () -> T): T = changes.withLock { load() }

    suspend fun change(save: suspend () -> Unit) = changes.withLock {
        currentCoroutineContext().ensureActive()
        // Dismissing the connect sheet during a DataStore write must not split this operation.
        withContext(NonCancellable) {
            revision.value++
            for (discard in players) discard()
            save()
        }
    }
}
