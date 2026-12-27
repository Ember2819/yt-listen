package dev.ytlisten.download

import dev.ytlisten.extract.ResolvedStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.io.InterruptedIOException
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
}
