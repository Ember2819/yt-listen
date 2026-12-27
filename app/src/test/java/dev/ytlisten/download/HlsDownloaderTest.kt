package dev.ytlisten.download

import dev.ytlisten.extract.Http
import dev.ytlisten.extract.ResolvedStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.EventListener
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

class HlsDownloaderTest {
    private val server = LocalDownloadServer()
    private val target = File.createTempFile("listen-hls", ".part")
    private val stream = ResolvedStream(
        "${server.url}/start", "audio/mpeg", "mp3", 128,
        -1, emptyMap(), "fixture", "fixture", isHls = true,
    )

    @After fun close() {
        server.close()
        target.delete()
    }

    @Test fun relativeSegmentsAndInitUseTheRedirectedPlaylistLocation() = runBlocking {
        server.serve { lines ->
            val data = when (lines.first().split(' ')[1]) {
                "/start" -> return@serve "302 Found\r\nLocation: /album/stream.m3u8?token=fixture" to byteArrayOf()
                "/album/stream.m3u8?token=fixture" -> "#EXTM3U\n#EXT-X-MAP:URI=\"init\"\n#EXTINF:1,\nfirst\n#EXTINF:1,\nsecond\n#EXT-X-ENDLIST"
                "/album/init" -> "init"
                "/album/first" -> "A"
                "/album/second" -> "B"
                else -> return@serve "404 Not Found" to byteArrayOf()
            }
            "200 OK" to data.toByteArray()
        }
        HlsDownloader().join(stream, target) {}
        assertArrayEquals("initAB".toByteArray(), target.readBytes())
    }

    @Test fun interruptedHlsCannotBeResumedAsAProgressiveDownload() = runBlocking {
        val meta = File(target.path + ".json")
        val progressive = stream.copy(url = "${server.url}/full", contentLength = 4L, isHls = false)
        server.serve { lines ->
            val data = when (lines.first().split(' ')[1]) {
                "/full" -> "ABCD"
                "/start" -> "#EXTM3U\n#EXTINF:1,\nfirst\n#EXTINF:1,\nsecond\n#EXT-X-ENDLIST"
                "/first" -> "XY"
                else -> return@serve "404 Not Found" to byteArrayOf()
            }
            "200 OK" to data.toByteArray()
        }
        try {
            // Both downloaders use the same partial file. A retry can switch back to the first stream.
            meta.writeText("""{"source":"fixture","ext":"mp3","contentLength":4}""")
            target.writeText("A")
            val interrupted = InterruptedIOException()
            val error = runCatching {
                HlsDownloader(parallel = 1).download(stream, target, meta) { throw interrupted }
            }.exceptionOrNull()
            assertEquals(interrupted, error)
            assertEquals("XY", target.readText())
            ChunkedDownloader().download(progressive, target, meta) {}
            assertEquals("ABCD", target.readText())
        } finally {
            meta.delete()
        }
    }

    @Test fun emptySegmentsAreRetriedInsteadOfLeavingGaps() = runBlocking {
        val tries = AtomicInteger()
        server.serve { lines ->
            val data = when (lines.first().split(' ')[1]) {
                "/start" -> "#EXTM3U\n#EXTINF:1,\nfirst\n#EXTINF:1,\nsecond\n#EXT-X-ENDLIST"
                "/first" -> if (tries.incrementAndGet() == 1) "" else "A"
                "/second" -> "B"
                else -> return@serve "404 Not Found" to byteArrayOf()
            }
            "200 OK" to data.toByteArray()
        }
        HlsDownloader().join(stream, target) {}
        assertEquals(2, tries.get())
        assertArrayEquals("AB".toByteArray(), target.readBytes())
    }

    @Test fun aPartialResponseCannotBeJoinedAsAWholeSegment() = runBlocking {
        val first = AtomicInteger()
        val second = AtomicInteger()
        server.serve { lines ->
            when (lines.first().split(' ')[1]) {
                "/start" -> "200 OK" to "#EXTM3U\n#EXTINF:1,\nfirst\n#EXTINF:1,\nsecond\n#EXT-X-ENDLIST".toByteArray()
                "/first" -> if (first.incrementAndGet() == 1) {
                    "206 Partial Content\r\nContent-Range: bytes 0-0/2" to "A".toByteArray()
                } else "200 OK" to "AB".toByteArray()
                "/second" -> if (second.incrementAndGet() == 1) {
                    "200 OK\r\nContent-Range: bytes 1-1/2" to "D".toByteArray()
                } else "200 OK" to "CD".toByteArray()
                else -> "404 Not Found" to byteArrayOf()
            }
        }
        HlsDownloader().join(stream, target) {}
        assertEquals(2, first.get())
        assertEquals(2, second.get())
        assertEquals("ABCD", target.readText())
    }

    @Test fun pausingAStalledManifestReleasesTheTrackAndSlotForRetry() {
        assertPauseReleasesTrackAndSlot("/start", "#EXTM3U\n", "")
    }

    @Test fun pausingAStalledSegmentReleasesTheTrackAndSlotForRetry() {
        assertPauseReleasesTrackAndSlot("/second", "partial", "A")
    }

    private fun assertPauseReleasesTrackAndSlot(path: String, prefix: String, saved: String) = runBlocking {
        val release = CountDownLatch(1)
        server.serveWithStalledBody(path, prefix.toByteArray(), release) { lines ->
            val data = when (lines.first().split(' ')[1]) {
                "/start" -> "#EXTM3U\n#EXTINF:1,\nfirst\n#EXTINF:1,\nsecond\n#EXT-X-ENDLIST"
                "/first" -> "A"
                "/second" -> "B"
                else -> return@serveWithStalledBody "404 Not Found" to byteArrayOf()
            }
            "200 OK" to data.toByteArray()
        }
        // Wait until the client consumes body bytes so this exercises cancellation after await().
        val readingBody = CompletableDeferred<Unit>()
        val client = Http.downloadClient.newBuilder().eventListener(object : EventListener() {
            override fun responseBodyStart(call: Call) {
                if (call.request().url.encodedPath == path) readingBody.complete(Unit)
            }
        }).build()
        val lock = TrackDownloadLock()
        val slots = Semaphore(1)
        val downloader = HlsDownloader(parallel = 1, client = client)
        val meta = File(target.path + ".json")
        suspend fun download() = lock.withTrack("a") {
            slots.withPermit { downloader.download(stream, target, meta) {} }
        }

        val attempt = launch { download() }
        try {
            withTimeout(5_000) {
                readingBody.await()
                attempt.cancelAndJoin()
                assertTrue(attempt.isCancelled)
                assertEquals(1, slots.availablePermits)
                lock.withTrack("a") { assertEquals(saved, target.readText()) }
            }
        } finally {
            release.countDown()
        }
        assertEquals(2L, withTimeout(5_000) { download() })
        assertEquals("AB", target.readText())
    }
}
