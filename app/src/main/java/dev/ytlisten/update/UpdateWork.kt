package dev.ytlisten.update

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
    private var active: Job? = null
    private val files = Mutex()

    suspend fun run(block: suspend (publish: (UpdateState) -> Unit) -> Unit) {
        val task = synchronized(this) {
            active?.takeIf { it.isActive } ?: scope.launch(start = CoroutineStart.LAZY) {
                val owner = coroutineContext.job
                // A dismissed download must close and remove its partial file before a retry can reuse it.
                files.withLock {
                    block { next ->
                        synchronized(this@UpdateWork) {
                            owner.ensureActive()
                            state.value = next
                        }
                    }
                }
            }.also {
                active = it
                it.start()
            }
        }
        task.join()
    }

    @Synchronized
    fun dismiss() {
        active?.cancel()
        active = null
        state.value = UpdateState.Idle
    }
}
