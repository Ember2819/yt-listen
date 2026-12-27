package dev.ytlisten.download

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * WorkManager can start a replacement while the cancelled worker is still finalizing its files.
 * Keep the replacement out of the previous attempt's .part file, including during cancellation.
 * Only running and waiting tracks have entries. Unrelated tracks still download in parallel.
 */
internal class TrackDownloadLock {
    private class Entry(val mutex: Mutex = Mutex(), var users: Int = 0)
    private val entries = mutableMapOf<String, Entry>()

    suspend fun <T> withTrack(id: String, block: suspend () -> T): T {
        val entry = synchronized(entries) { entries.getOrPut(id) { Entry() }.also { it.users++ } }
        try {
            return entry.mutex.withLock { block() }
        } finally {
            synchronized(entries) {
                if (--entry.users == 0) entries.remove(id)
            }
        }
    }
}
