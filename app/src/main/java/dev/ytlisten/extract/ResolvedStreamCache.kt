package dev.ytlisten.extract

import dev.ytlisten.core.AudioQuality

/** Keeps recent streams available for playback without retaining every track from a bulk operation. */
internal class ResolvedStreamCache(
    maxEntries: Int = 128,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private class Entry(
        val stream: ResolvedStream,
        val quality: AudioQuality,
        val sessionId: Long?,
        val expiresAt: Long,
    )

    private val entries = object : LinkedHashMap<String, Entry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > maxEntries
    }

    fun get(videoId: String, quality: AudioQuality, sessionId: Long?, exclude: Set<String>): ResolvedStream? {
        val stream = synchronized(entries) {
            val entry = entries[videoId] ?: return null
            if (entry.expiresAt <= now()) {
                entries.remove(videoId)
                return null
            }
            if (entry.quality != quality || entry.sessionId != sessionId) return null
            entry.stream
        }
        return stream.takeUnless { it.backend in exclude }
    }

    fun put(videoId: String, stream: ResolvedStream, quality: AudioQuality, sessionId: Long?) {
        val entry = Entry(stream, quality, sessionId, stream.expiresAt)
        synchronized(entries) { entries[videoId] = entry }
    }

    fun remove(videoId: String) {
        synchronized(entries) { entries.remove(videoId) }
    }
}
