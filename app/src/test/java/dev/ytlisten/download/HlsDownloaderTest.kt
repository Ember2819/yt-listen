package dev.ytlisten.download

import dev.ytlisten.extract.Http
import dev.ytlisten.extract.ResolvedStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class HlsDownloaderTest {
    private val server = LocalDownloadServer()
    private val directory = Files.createTempDirectory("listen-hls").toFile()
    private val target = File(directory, "track.part").apply { createNewFile() }
    private val stream = ResolvedStream(
        "${server.url}/start", "audio/mpeg", "mp3", 128,
        -1, emptyMap(), "fixture", "fixture", isHls = true,
    )

    @After fun close() {
        server.close()
        directory.deleteRecursively()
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

    private fun media(name: String) = checkNotNull(javaClass.getResourceAsStream("/media/$name")).use { it.readBytes() }

    @Test fun timestampsBetweenSegmentsOfPlainAudioAreDropped() = runBlocking {
        // An ID3 tag with a 130-byte body, as YouTube puts at the start of each segment.
        val tag = "ID3".toByteArray() + byteArrayOf(3, 0, 0, 0, 0, 1, 2) + ByteArray(130) { 'x'.code.toByte() }
        server.serve { lines ->
            when (lines.first().split(' ')[1]) {
                "/start" -> "200 OK" to "#EXTM3U\n#EXTINF:5.0,\n/a\n#EXTINF:5.0,\n/b\n#EXT-X-ENDLIST".toByteArray()
                "/a" -> "200 OK" to tag + "first".toByteArray()
                "/b" -> "200 OK" to tag + "second".toByteArray()
                else -> "404 Not Found" to byteArrayOf()
            }
        }
        HlsDownloader().join(stream.copy(ext = "m4a"), target) {}
        assertEquals("firstsecond", target.readText())
        // MP3 players expect such tags.
        HlsDownloader().join(stream, target) {}
        assertEquals(2 * tag.size + 11, target.readBytes().size)
    }

    @Test fun aRecordingYouTubeHasOnlyTheEndOfIsNotSaved() = runBlocking {
        val list = "#EXTM3U\n#EXTINF:3000.0,\n/a\n#EXTINF:600,\n/a\n#EXT-X-ENDLIST"
        server.serve { lines -> "200 OK" to (if (" /start " in lines.first()) list else "audio").toByteArray() }
        val ended = stream.copy(durationSec = 9_000, mayBePartial = true)
        val error = runCatching { HlsDownloader().join(ended, target) {} }.exceptionOrNull()
        assertTrue("$error", error is IOException && "still processing" in error.message.orEmpty())
        HlsDownloader().join(ended.copy(durationSec = 3_605), target) {}
        assertEquals("audioaudio", target.readText())
    }

    @Test fun onlyTheAudioOfALivestreamReplayIsSaved() = runBlocking {
        val tries = AtomicInteger()
        server.serve { lines ->
            when (val path = lines.first().split(' ')[1]) {
                "/start" -> "200 OK" to media("livestream.m3u8")
                // A connection cut mid-segment must not leave half of its audio behind.
                "/livestream0.ts" -> media("livestream0.ts").let {
                    if (tries.incrementAndGet() == 1) "200 OK" to it.copyOf(188 * 20 + 7) else "200 OK" to it
                }
                else -> "200 OK" to media(path.drop(1))
            }
        }
        HlsDownloader().join(stream.copy(ext = "m4a"), target) {}
        assertEquals(2, tries.get())
        assertArrayEquals(media("livestream.aac"), target.readBytes())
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

    @Test fun aProcessingResponseIsRetriedInsteadOfSavedAsAudio() = runBlocking {
        val tries = AtomicInteger()
        server.serve { lines ->
            when (lines.first().split(' ')[1]) {
                "/start" -> "200 OK" to "#EXTM3U\n#EXTINF:1,\nsegment\n#EXT-X-ENDLIST".toByteArray()
                "/segment" -> if (tries.incrementAndGet() == 1) {
                    "202 Accepted" to "processing".toByteArray()
                } else "200 OK" to "AB".toByteArray()
                else -> "404 Not Found" to byteArrayOf()
            }
        }
        HlsDownloader().join(stream, target) {}
        assertEquals("AB", target.readText())
        assertEquals(2, tries.get())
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

    @Test fun largeSegmentsJoinInOrderWithTheUsualBatchProgress() = runBlocking {
        val first = ByteArray(1024 * 1024 + 37) { (it % 17).toByte() }
        val second = ByteArray(1024 * 1024 + 53) { (it % 29).toByte() }
        server.serve { lines ->
            when (lines.first().split(' ')[1]) {
                "/start" -> "200 OK" to
                    ("#EXTM3U\n#EXT-X-MAP:URI=\"init\"\n#EXTINF:1,\nfirst\n#EXTINF:1,\nsecond\n" +
                        "#EXTINF:1,\nlast\n#EXT-X-ENDLIST").toByteArray()
                "/init" -> "200 OK" to "init".toByteArray()
                "/first" -> "200 OK\r\nContent-Length: ${first.size}" to first
                "/second" -> "200 OK" to second
                "/last" -> "200 OK" to "last".toByteArray()
                else -> "404 Not Found" to byteArrayOf()
            }
        }
        val progress = mutableListOf<Float>()
        HlsDownloader(parallel = 3).join(stream, target) {
            assertEquals(listOf(target), directory.listFiles()?.toList())
            progress += it
        }
        assertEquals(listOf(3f / 4, 1f), progress)
        assertArrayEquals("init".toByteArray() + first + second + "last".toByteArray(), target.readBytes())
        assertEquals(listOf(target), directory.listFiles()?.toList())
    }

    @Test fun aTruncatedSegmentRollsBackBeforeRetry() = runBlocking {
        val tries = AtomicInteger()
        val truncated = ByteArray(1024 * 1024 + 63) { 1 }
        server.serve { lines ->
            when (lines.first().split(' ')[1]) {
                "/start" -> "200 OK" to
                    "#EXTM3U\n#EXTINF:1,\nfirst\n#EXTINF:1,\nsecond\n#EXTINF:1,\nlast\n#EXT-X-ENDLIST".toByteArray()
                "/first" -> "200 OK" to "A".toByteArray()
                "/second" -> if (tries.incrementAndGet() == 1) {
                    "200 OK\r\nContent-Length: ${truncated.size + 1}" to truncated
                } else "200 OK" to "B".toByteArray()
                "/last" -> "200 OK" to "C".toByteArray()
                else -> "404 Not Found" to byteArrayOf()
            }
        }
        // Deliver the short response to the active writer, never to a speculative request.
        HlsDownloader(parallel = 1).join(stream, target) {}
        assertEquals(2, tries.get())
        assertArrayEquals("ABC".toByteArray(), target.readBytes())
    }

    @Test fun aLargeLaterResponseCannotBlockAnEarlierRequestOnASerialServer() = runBlocking {
        val servingSecond = CountDownLatch(1)
        val client = Http.downloadClient.newBuilder().addInterceptor { chain ->
            if (chain.request().url.encodedPath == "/first") {
                if (!servingSecond.await(5, TimeUnit.SECONDS)) throw IOException("Expected a parallel request")
            }
            chain.proceed(chain.request())
        }.build()
        val chunk = ByteArray(64 * 1024) { 2 }
        val chunks = 256
        server.serveRaw { lines, output ->
            output.write("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n".toByteArray())
            when (lines.first().split(' ')[1]) {
                "/start" -> output.write("#EXTM3U\n#EXTINF:1,\nfirst\n#EXTINF:1,\nsecond\n#EXT-X-ENDLIST".toByteArray())
                "/first" -> output.write(1)
                "/second" -> {
                    servingSecond.countDown()
                    repeat(chunks) { output.write(chunk) }
                }
            }
        }
        withTimeout(10_000) { HlsDownloader(client = client).join(stream, target) {} }
        assertEquals(1L + chunks * chunk.size, target.length())
        target.inputStream().use { input ->
            assertEquals(1, input.read())
            val buffer = ByteArray(chunk.size)
            repeat(chunks) {
                assertEquals(chunk.size, input.readNBytes(buffer, 0, chunk.size))
                assertArrayEquals(chunk, buffer)
            }
        }
    }

    @Test fun aSlowWriterDoesNotCauseTheNextResponseToBeDownloadedTwice() {
        assertSlowWriterCompletes(serialServer = false)
    }

    @Test fun aSpeculativeTimeoutWaitsForTheEarlierSegmentBeforeRetrying() {
        assertSlowWriterCompletes(serialServer = true)
    }

    private fun assertSlowWriterCompletes(serialServer: Boolean) = runBlocking {
        val release = CountDownLatch(1)
        val requests = AtomicInteger()
        val second = ByteArray(1024 * 1024 + 1) { 2 }
        val secondRequested = CompletableDeferred<Unit>()
        val client = Http.downloadClient.newBuilder().addInterceptor { chain ->
            if (chain.request().url.encodedPath != "/second") return@addInterceptor chain.proceed(chain.request())
            requests.incrementAndGet()
            secondRequested.complete(Unit)
            if (serialServer && release.count > 0) throw SocketTimeoutException("Still serving the first segment")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(second.toResponseBody()).build()
        }.build()
        server.serveRaw { lines, output ->
            output.write("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n".toByteArray())
            if (lines.first().contains("/start ")) {
                output.write("#EXTM3U\n#EXTINF:1,\nfirst\n#EXTINF:1,\nsecond\n#EXT-X-ENDLIST".toByteArray())
            } else {
                output.write(1)
                output.flush()
                release.await(10, TimeUnit.SECONDS)
                output.write(1)
            }
        }
        val job = async(Dispatchers.IO) { HlsDownloader(client = client).join(stream, target) {} }
        try {
            withTimeout(5_000) {
                secondRequested.await()
                while (target.length() == 0L) delay(10)
            }
            delay(1_500)
        } finally {
            release.countDown()
        }
        job.await()
        assertEquals(if (serialServer) 2 else 1, requests.get())
        assertArrayEquals(byteArrayOf(1, 1) + second, target.readBytes())
    }

    @Test fun rejectsAnOversizedManifestWithADeclaredLength() = runTest {
        assertOversizedManifestRejected(declaredLength = true)
    }

    @Test fun rejectsAnOversizedManifestWithoutADeclaredLength() = runTest {
        assertOversizedManifestRejected(declaredLength = false)
    }

    private suspend fun assertOversizedManifestRejected(declaredLength: Boolean) {
        val manifest = "#EXTM3U\n#${"x".repeat(16 * 1024 * 1024)}\n#EXTINF:1,\nsegment\n#EXT-X-ENDLIST".toByteArray()
        val playlistRequests = AtomicInteger()
        val segmentRequests = AtomicInteger()
        server.serve { lines ->
            if (lines.first().split(' ')[1] == "/start") {
                playlistRequests.incrementAndGet()
                val status = if (declaredLength) "200 OK\r\nContent-Length: ${manifest.size}" else "200 OK"
                status to manifest
            } else {
                segmentRequests.incrementAndGet()
                "200 OK" to "segment".toByteArray()
            }
        }
        target.writeText("saved")
        val error = runCatching { HlsDownloader().join(stream, target) {} }.exceptionOrNull()
        assertTrue(error is IOException)
        assertEquals("HLS playlist is too large", error?.message)
        assertEquals(1, playlistRequests.get())
        assertEquals(0, segmentRequests.get())
        assertEquals("saved", target.readText())
    }

    @Test fun pausingAStalledManifestReleasesTheTrackAndSlotForRetry() {
        assertPauseReleasesTrackAndSlot("/start", "#EXTM3U\n", "")
    }

    @Test fun pausingAStalledSegmentReleasesTheTrackAndSlotForRetry() {
        assertPauseReleasesTrackAndSlot("/second", "partial", "A")
    }

    @Test fun pausingALargeSegmentDiscardsOnlyTheUnfinishedBytes() {
        assertPauseReleasesTrackAndSlot("/second", "x".repeat(1024 * 1024 + 1), "A", expectWriting = true)
    }

    private fun assertPauseReleasesTrackAndSlot(
        path: String,
        prefix: String,
        saved: String,
        expectWriting: Boolean = false,
    ) = runBlocking {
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
                if (expectWriting) {
                    while (target.length() <= saved.length) delay(10)
                    assertEquals(listOf(target), directory.listFiles()?.toList())
                }
                attempt.cancelAndJoin()
                assertTrue(attempt.isCancelled)
                assertEquals(1, slots.availablePermits)
                lock.withTrack("a") {
                    assertEquals(saved, target.readText())
                    assertEquals(listOf(target), directory.listFiles()?.toList())
                }
            }
        } finally {
            release.countDown()
        }
        assertEquals(2L, withTimeout(5_000) { download() })
        assertEquals("AB", target.readText())
    }
}
