package dev.ytlisten.data

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

/** Orders stats writes with resets in the process that owns playback and the library. */
internal class ListeningStatsRecording(private val elapsedRealtime: () -> Long) {
    private val writes = Mutex()
    private val playSequence = AtomicLong()
    private var clearedThroughPlay = 0L
    private var clearedAt = 0L

    // Capture before dispatching the write. A play can share a clock tick with a reset.
    fun capturePlay(): Long = playSequence.incrementAndGet()

    suspend fun recordPlay(sequence: Long, write: suspend () -> Unit) = writes.withLock {
        if (sequence <= clearedThroughPlay) return@withLock
        write()
    }

    suspend fun recordListening(start: Long, end: Long, write: suspend (ms: Long) -> Unit) = writes.withLock {
        val ms = end - maxOf(start, clearedAt)
        if (ms <= 0) return@withLock
        write(ms)
    }

    suspend fun clear(delete: suspend () -> Unit) = writes.withLock {
        val throughPlay = playSequence.get()
        val at = elapsedRealtime()
        // Once deletion starts, publish its cutoff even if the caller leaves the screen.
        withContext(NonCancellable) {
            delete()
            clearedThroughPlay = throughPlay
            clearedAt = at
        }
    }
}
