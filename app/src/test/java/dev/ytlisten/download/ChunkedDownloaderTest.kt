package dev.ytlisten.download

import dev.ytlisten.extract.ResolvedStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.io.IOException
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

    private fun transfer(contentLength: Long): Long = runBlocking {
        val url = "http://127.0.0.1:${server.localPort}/a"
        val stream = ResolvedStream(url, "audio/mpeg", "mp3", 128, contentLength, emptyMap(), "test", "test")
        val part = File(dir, "a.part")
        ChunkedDownloader(chunkSize = 25_000).download(stream, part, File(dir, "a.meta")) {}
    }

    private fun download(contentLength: Long): ByteArray {
        assertEquals(data.size.toLong(), transfer(contentLength))
        return File(dir, "a.part").readBytes()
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

    @Test fun shortPartialResponseWithUnknownTotalIsNotTheEnd() {
        serve { r ->
            if (r.first == data.size.toLong()) {
                "416 Range Not Satisfiable\r\nContent-Range: bytes */${data.size}" to byteArrayOf()
            } else {
                val body = slice(r.first..r.first + 9_999)
                "206 Partial Content\r\nContent-Range: bytes ${r.first}-${r.first + body.size - 1}/*" to body
            }
        }
        assertArrayEquals(data, download(-1))
        assertEquals(11, ranges.size)
    }

    @Test fun repeatedFirstChunkCannotBeSavedAsTheWholeTrack() {
        serve { "206 Partial Content\r\nContent-Range: bytes 0-24999/${data.size}" to data.copyOf(25_000) }
        assertThrows(IOException::class.java) { transfer(data.size.toLong()) }
        assertEquals(25_000L, File(dir, "a.part").length())
    }

    @Test fun inconsistentRangeTotalCannotSilentlyTruncateTheTrack() {
        serve { r -> "206 Partial Content\r\nContent-Range: bytes ${r.first}-${r.last}/${data.size}" to slice(r) }
        assertThrows(IOException::class.java) { transfer(50_000) }
    }

    @Test fun aPartialResponseCannotClaimMoreBytesThanItSent() {
        serve { r -> "206 Partial Content\r\nContent-Range: bytes ${r.first}-${r.last}/*" to data.copyOf(50) }
        assertThrows(IOException::class.java) { transfer(-1) }
    }

    @Test fun aMatchingPartialFileResumesAtItsExactLength() {
        val partial = data.copyOf(12_345)
        File(dir, "a.part").writeBytes(partial)
        File(dir, "a.meta").writeText("""{"source":"test","ext":"mp3","contentLength":${data.size}}""")
        serve { r -> "206 Partial Content\r\nContent-Range: bytes ${r.first}-${r.last}/${data.size}" to slice(r) }
        assertArrayEquals(data, download(data.size.toLong()))
        assertEquals("12345-37344", ranges.first())
    }

    @Test fun aDifferentSourceWithTheSameSizeDoesNotReuseOldBytes() {
        File(dir, "a.part").writeBytes(ByteArray(12_345))
        File(dir, "a.meta").writeText("""{"source":"old","ext":"mp3","contentLength":${data.size}}""")
        serve { "200 OK" to data }
        assertArrayEquals(data, download(data.size.toLong()))
        assertEquals("0-24999", ranges.first())
    }
}
