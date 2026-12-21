package dev.ytlisten.download

import dev.ytlisten.extract.ResolvedStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

class ChunkedDownloaderTest {
    private val data = ByteArray(100_000) { (it * 31 / 7).toByte() }
    private val dir = File.createTempFile("listen", "dl").apply { delete(); mkdirs() }
    private val ranges = CopyOnWriteArrayList<String?>()
    private val server = ServerSocket(0, 8, InetAddress.getLoopbackAddress())

    @After fun close() {
        server.close()
        dir.deleteRecursively()
    }

    /** A one-request-per-connection server: [reply] turns the Range asked for into headers and a body. */
    private fun serve(reply: (range: LongRange) -> Pair<String, ByteArray>) = thread(isDaemon = true) {
        while (!server.isClosed) runCatching {
            server.accept().use { socket ->
                val lines = generateSequence(socket.getInputStream().bufferedReader()::readLine).takeWhile { it.isNotEmpty() }.toList()
                val range = lines.firstOrNull { it.startsWith("Range:", true) }?.substringAfter("bytes=")
                ranges += range
                val (from, to) = range!!.split('-').map { it.toLong() }
                val (head, body) = reply(from..to)
                socket.getOutputStream().run {
                    write("HTTP/1.1 $head\r\nConnection: close\r\n\r\n".toByteArray())
                    write(body)
                    flush()
                }
            }
        }
    }

    private fun download(contentLength: Long): ByteArray = runBlocking {
        val url = "http://127.0.0.1:${server.localPort}/a"
        val stream = ResolvedStream(url, "audio/mpeg", "mp3", 128, contentLength, emptyMap(), "test", "test")
        val part = File(dir, "a.part")
        assertEquals(data.size.toLong(), ChunkedDownloader(chunkSize = 25_000).download(stream, part, File(dir, "a.meta")) {})
        part.readBytes()
    }

    private fun slice(range: LongRange) = data.copyOfRange(range.first.toInt(), minOf(range.last + 1, data.size.toLong()).toInt())

    @Test fun fetchesInRanges() {
        serve { r -> slice(r).let { "206 Partial Content\r\nContent-Length: ${it.size}\r\nContent-Range: bytes ${r.first}-${r.first + it.size - 1}/${data.size}" to it } }
        assertArrayEquals(data, download(data.size.toLong()))
        assertEquals(4, ranges.size)
    }

    @Test fun aServerWithoutRangesIsReadOnce() {
        serve { "200 OK" to data } // no length either, as for a live transcode
        assertArrayEquals(data, download(-1))
        assertEquals(1, ranges.size)
    }

    @Test fun shortChunksAreCarriedOn() {
        serve { r -> slice(r.first..minOf(r.last, r.first + 9_999)).let { "206 Partial Content\r\nContent-Length: ${it.size}\r\nContent-Range: bytes ${r.first}-${r.first + it.size - 1}/${data.size}" to it } }
        assertArrayEquals(data, download(data.size.toLong()))
        assertEquals(10, ranges.size)
    }
}
