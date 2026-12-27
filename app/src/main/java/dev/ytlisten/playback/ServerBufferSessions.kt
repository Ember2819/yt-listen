package dev.ytlisten.playback

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/** Records which sign-in supplied remote bytes to each Media3 source, including prebuffered sources. */
internal class ServerBufferSessions {
    private val buffers = ConcurrentHashMap<String, Buffer>()

    class Buffer {
        // Modified only in the registry's compute calls.
        var periods = 0
        private val session = AtomicReference<Long>()

        fun canLoad(resolvedSession: Long, currentSession: () -> Long): Boolean {
            if (resolvedSession != currentSession()) return false
            // A new resolution can't make bytes already buffered by this source current.
            val bufferedSession = session.updateAndGet { it ?: resolvedSession }
            // Publish before rechecking so a concurrent switch sees this buffer or prevents this load.
            return bufferedSession == resolvedSession && resolvedSession == currentSession()
        }

        fun isStale(currentSession: Long): Boolean = session.get()?.let { it != currentSession } == true
    }

    operator fun get(sourceKey: String?) = sourceKey?.let(buffers::get)

    fun createPeriod(sourceKey: String) {
        buffers.compute(sourceKey) { _, buffer -> (buffer ?: Buffer()).also { it.periods++ } }
    }

    fun releasePeriod(sourceKey: String) {
        // Repeat can hold more than one period for the same occurrence.
        buffers.computeIfPresent(sourceKey) { _, buffer -> buffer.takeIf { --it.periods > 0 } }
    }
}
