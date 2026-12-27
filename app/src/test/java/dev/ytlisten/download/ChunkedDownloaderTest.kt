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
import java.util.concurrent.CopyOnWriteArrayList

class ChunkedDownloaderTest {
    private val data = ByteArray(100_000) { (it * 31 / 7).toByte() }
    private val prefix = byteArrayOf(1, 2, 3, 4)
    private val dir = File.createTempFile("listen", "dl").apply { delete(); mkdirs() }
    private val part = File(dir, "a.part")
    private val ranges = CopyOnWriteArrayList<String>()
    private val server = LocalDownloadServer()

    @After fun close() {
        server.close()
        dir.deleteRecursively()
    }

    private fun serve(reply: (range: LongRange) -> Pair<String, ByteArray>) = server.serve { lines ->
        val range = lines.first { it.startsWith("Range:", true) }.substringAfter("bytes=")
        ranges += range
        val (from, to) = range.split('-').map { it.toLong() }
        reply(from..to)
    }

    private fun serveAfterPrefix(reply: () -> Pair<String, ByteArray>) = serve { r ->
        if (r.first == 0L) "206 Partial Content\r\nContent-Length: 4\r\nContent-Range: bytes 0-3/*" to prefix
        else reply()
    }

    private fun transfer(contentLength: Long): Long = runBlocking {
        val url = "${server.url}/a"
        val stream = ResolvedStream(url, "audio/mpeg", "mp3", 128, contentLength, emptyMap(), "test", "test")
        ChunkedDownloader(chunkSize = 25_000).download(stream, part, File(dir, "a.meta")) {}
    }

    private fun download(contentLength: Long): ByteArray {
        assertEquals(data.size.toLong(), transfer(contentLength))
        return part.readBytes()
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

    @Test fun wholeResponseWithExactLengthConfirmsTheSavedPrefixIsComplete() {
        serveAfterPrefix { "200 OK\r\nContent-Length: 4" to prefix }

        assertEquals(4L, transfer(-1))
        assertArrayEquals(prefix, part.readBytes())
        assertEquals(listOf("0-24999", "4-25003"), ranges)
    }

    @Test fun wholeResponseCanAppendAfterAMatchingPrefix() {
        val whole = prefix + byteArrayOf(5, 6)
        serveAfterPrefix { "200 OK\r\nContent-Length: 6" to whole }

        assertEquals(6L, transfer(-1))
        assertArrayEquals(whole, part.readBytes())
        assertEquals(2, ranges.size)
    }

    @Test fun wholeResponseCannotConfirmEofWithDifferentBytes() {
        serveAfterPrefix { "200 OK\r\nContent-Length: 4" to byteArrayOf(1, 2, 3, 9) }

        assertThrows(StreamRejectedException::class.java) { transfer(-1) }
        assertArrayEquals(prefix, part.readBytes())
    }

    @Test fun wholeResponseCannotUseAnExplicitRangeStartingAfterZero() {
        serveAfterPrefix { "200 OK\r\nContent-Length: 4\r\nContent-Range: bytes 4-7/8" to prefix }

        assertThrows(StreamRejectedException::class.java) { transfer(-1) }
        assertArrayEquals(prefix, part.readBytes())
    }

    @Test fun wholeResponseCannotDeclareALengthShorterThanThePrefix() {
        serveAfterPrefix { "200 OK\r\nContent-Length: 3" to prefix.copyOf(3) }

        assertThrows(StreamRejectedException::class.java) { transfer(-1) }
        assertArrayEquals(prefix, part.readBytes())
    }

    @Test fun exactDeclaredLengthRequiresReceivingTheEntirePrefix() {
        serveAfterPrefix {
            val body = if (ranges.size == 2) prefix.copyOf(3) else prefix
            "200 OK\r\nContent-Length: 4" to body
        }

        assertEquals(4L, transfer(-1))
        assertArrayEquals(prefix, part.readBytes())
        assertEquals(listOf("0-24999", "4-25003", "4-25003"), ranges)
    }

    @Test fun eofAfterThePrefixRequiresADeclaredLength() {
        serveAfterPrefix { if (ranges.size == 2) "200 OK" to prefix else "200 OK\r\nContent-Length: 4" to prefix }

        assertEquals(4L, transfer(-1))
        assertArrayEquals(prefix, part.readBytes())
        assertEquals(listOf("0-24999", "4-25003", "4-25003"), ranges)
    }

    @Test fun emptyWholeResponseCannotCompleteAnEmptyPart() {
        serve {
            if (ranges.size == 1) "200 OK\r\nContent-Length: 0" to byteArrayOf()
            else "200 OK\r\nContent-Length: 4" to prefix
        }

        assertEquals(4L, transfer(-1))
        assertArrayEquals(prefix, part.readBytes())
        assertEquals(listOf("0-24999", "0-24999"), ranges)
    }

    @Test fun repeatedFirstChunkCannotBeSavedAsTheWholeTrack() {
        serve { "206 Partial Content\r\nContent-Range: bytes 0-24999/${data.size}" to data.copyOf(25_000) }
        assertThrows(IOException::class.java) { transfer(data.size.toLong()) }
        assertEquals(25_000L, part.length())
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
        part.writeBytes(partial)
        File(dir, "a.meta").writeText("""{"source":"test","ext":"mp3","contentLength":${data.size}}""")
        serve { r -> "206 Partial Content\r\nContent-Range: bytes ${r.first}-${r.last}/${data.size}" to slice(r) }
        assertArrayEquals(data, download(data.size.toLong()))
        assertEquals("12345-37344", ranges.first())
    }

    @Test fun aDifferentSourceWithTheSameSizeDoesNotReuseOldBytes() {
        part.writeBytes(ByteArray(12_345))
        File(dir, "a.meta").writeText("""{"source":"old","ext":"mp3","contentLength":${data.size}}""")
        serve { "200 OK" to data }
        assertArrayEquals(data, download(data.size.toLong()))
        assertEquals("0-24999", ranges.first())
    }
}
