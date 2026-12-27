package dev.ytlisten.update

import dev.ytlisten.core.AppUpdate
import dev.ytlisten.core.UpdateState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One check or install at a time, owned by the app even when the settings screen goes away. */
internal class UpdateWork(
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<UpdateState>,
) {
    private var checking: Job? = null
    private var installing: Job? = null
    private var notificationsEnabled = true
    private val files = Mutex()

    /** Duplicate taps share one install. A check in progress must finish before the install rechecks its offer. */
    suspend fun run(install: Boolean = false, block: suspend (publish: (UpdateState) -> Unit) -> Unit) {
        val task = synchronized(this) {
            val check = checking?.takeIf { it.isActive }
            val existing = installing?.takeIf { it.isActive } ?: check?.takeUnless { install }
            existing ?: scope.launch(start = CoroutineStart.LAZY) {
                check?.join()
                val owner = coroutineContext.job
                // A dismissed download must close and remove its partial file before a retry can reuse it.
                files.withLock {
                    owner.ensureActive()
                    block { next ->
                        synchronized(this@UpdateWork) {
                            owner.ensureActive()
                            state.value = next
                        }
                    }
                }
            }.also {
                if (install) installing = it else checking = it
                it.start()
            }
        }
        task.join()
    }

    /** Startup cleanup must not unlink the partial file from a new download. */
    suspend fun cleanUp(block: () -> Unit) = files.withLock { block() }

    /** An opt-out retires the alert without cancelling a manual check or an install. */
    @Synchronized
    fun setNotificationsEnabled(enabled: Boolean, cancel: () -> Unit) {
        notificationsEnabled = enabled
        if (!enabled) cancel()
    }

    /** A finishing worker cannot post after an opt-out or dismissal. */
    @Synchronized
    fun notifyIfAvailable(post: (AppUpdate) -> Unit) {
        if (!notificationsEnabled) return
        val available = state.value as? UpdateState.Available ?: return
        post(available.update)
    }

    @Synchronized
    fun dismiss() {
        installing?.cancel()
        checking?.cancel()
        installing = null
        checking = null
        state.value = UpdateState.Idle
    }
}
