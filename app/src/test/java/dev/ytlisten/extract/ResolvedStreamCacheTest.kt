package dev.ytlisten.extract

import dev.ytlisten.core.AudioQuality
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class ResolvedStreamCacheTest {
    private val quality = AudioQuality.BALANCED

    @Test fun evictsLeastRecentlyUsedStreamAtCapacity() {
        val cache = ResolvedStreamCache(maxEntries = 2, now = { 0L })
        val first = stream("first")
        val third = stream("third")
        cache.put("first", first, quality, null)
        cache.put("second", stream("second"), quality, null)

        assertSame(first, cache.get("first", quality, null, emptySet()))
        cache.put("third", third, quality, null)

        assertNull(cache.get("second", quality, null, emptySet()))
        assertSame(first, cache.get("first", quality, null, emptySet()))
        assertSame(third, cache.get("third", quality, null, emptySet()))
    }

    @Test fun urlExpiryIsAbsoluteAndAnExpiredLookupFreesItsSlot() {
        var now = 0L
        val cache = ResolvedStreamCache(maxEntries = 2, now = { now })
        val signed = stream("signed?expire=301").copy(lifetimeMs = null)
        val live = stream("live").copy(lifetimeMs = 10_000L)
        cache.put("signed", signed, quality, null)
        cache.put("live", live, quality, null)

        now = 999L // The stream expiry includes the five-minute safety margin.
        assertSame(signed, cache.get("signed", quality, null, emptySet()))
        now = 1_000L
        assertNull(cache.get("signed", quality, null, emptySet()))
        cache.put("new", live, quality, null)
        assertSame(live, cache.get("live", quality, null, emptySet()))

        now = 10_000L
        assertNull(cache.get("live", quality, null, emptySet()))
    }

    @Test fun cacheHitsRequireMatchingQualityAndSessionAndAnAllowedBackend() {
        val cache = ResolvedStreamCache(now = { 0L })
        val signed = stream("song").copy(backend = "Navidrome")
        cache.put("song", signed, quality, 7L)

        assertNull(cache.get("song", AudioQuality.DATA_SAVER, 7L, emptySet()))
        assertNull(cache.get("song", quality, 8L, emptySet()))
        assertNull(cache.get("song", quality, null, emptySet()))
        assertNull(cache.get("song", quality, 7L, setOf("Navidrome")))
        assertSame(signed, cache.get("song", quality, 7L, setOf("NewPipe")))
    }

    @Test fun refreshReplacesTheEntryAndInvalidationRemovesIt() {
        val cache = ResolvedStreamCache(now = { 0L })
        cache.put("song", stream("old"), quality, 7L)
        val refreshed = stream("new")
        cache.put("song", refreshed, AudioQuality.BEST, 8L)

        assertNull(cache.get("song", quality, 7L, emptySet()))
        assertSame(refreshed, cache.get("song", AudioQuality.BEST, 8L, emptySet()))
        cache.remove("song")
        assertNull(cache.get("song", AudioQuality.BEST, 8L, emptySet()))
    }

    @Test fun concurrentReadsAndInsertsRespectTheDefaultCapacity() {
        val cache = ResolvedStreamCache(now = { 0L })
        val streams = (0 until 2_000).associate { index -> "$index" to stream("$index") }
        val executor = Executors.newFixedThreadPool(4)
        val start = CountDownLatch(1)
        try {
            val workers = streams.entries.chunked(500).map { entries ->
                executor.submit {
                    start.await()
                    for ((id, stream) in entries) {
                        cache.put(id, stream, quality, null)
                        cache.get(id, quality, null, emptySet())?.let { assertSame(stream, it) }
                    }
                }
            }
            start.countDown()
            workers.forEach { it.get(10, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }

        val retained = streams.count { (id, stream) ->
            val cached = cache.get(id, quality, null, emptySet())
            if (cached != null) assertSame(stream, cached)
            cached != null
        }
        assertEquals(128, retained)
    }

    private fun stream(path: String) = ResolvedStream(
        url = "https://example.invalid/$path",
        mimeType = "audio/mp4",
        ext = "m4a",
        bitrate = 128_000,
        contentLength = -1,
        headers = emptyMap(),
        source = "NewPipe",
        backend = "NewPipe",
        resolvedAt = 0L,
        lifetimeMs = 1_000L,
    )
}
