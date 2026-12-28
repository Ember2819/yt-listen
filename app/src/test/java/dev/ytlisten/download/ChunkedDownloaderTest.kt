package dev.ytlisten.download

import dev.ytlisten.extract.Http
import dev.ytlisten.extract.getJson
import dev.ytlisten.extract.ResolvedStream
import dev.ytlisten.extract.ServerSessions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ChunkedDownloaderTest {
    private val data = ByteArray(100_000) { (it * 31 / 7).toByte() }
    private val prefix = byteArrayOf(1, 2, 3, 4)
    private val dir = File.createTempFile("listen", "dl").apply { delete(); mkdirs() }
    private val part = File(dir, "a.part")
    private val meta = File(dir, "a.meta")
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

    private fun stream(contentLength: Long) =
        ResolvedStream("${server.url}/a?u=test-user&t=test-token", "audio/mpeg", "mp3", 128, contentLength, emptyMap(), "test", "test")

    private fun transfer(
        contentLength: Long,
        legacyOrigin: String? = null,
        onProgress: suspend (Float) -> Unit = {},
    ): Long = runBlocking {
        ChunkedDownloader(chunkSize = 25_000).download(stream(contentLength), part, meta, legacyOrigin, onProgress = onProgress)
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

    @Test fun aProcessingResponseRetriesTheSameOffsetWhenSizeIsUnknown() {
        serve { range ->
            if (ranges.size == 1) return@serve "202 Accepted" to "processing".toByteArray()
            val body = slice(range)
            "206 Partial Content\r\nContent-Range: bytes ${range.first}-${range.first + body.size - 1}/${data.size}" to body
        }
        assertArrayEquals(data, download(-1))
        assertEquals(listOf("0-24999", "0-24999"), ranges.take(2))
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

    @Test fun unsatisfiedRangeMatchingTheOffsetConfirmsThePrefixIsComplete() {
        serveAfterPrefix { rangeNotSatisfiable("Bytes */4") }

        assertEquals(4L, transfer(-1))
        assertArrayEquals(prefix, part.readBytes())
        assertEquals(listOf("0-24999", "4-25003"), ranges)
    }

    @Test fun aBare416CannotConfirmEof() {
        assertRangeEndRejected()
    }

    @Test fun aMalformedRangeEndingInTheOffsetCannotConfirmEof() {
        assertRangeEndRejected("invalid/4")
    }

    @Test fun aSatisfiedRangeCannotConfirmEof() {
        assertRangeEndRejected("bytes 0-3/4")
    }

    @Test fun anUnsatisfiedRangeWithAnUnknownSizeCannotConfirmEof() {
        assertRangeEndRejected("bytes */*")
    }

    @Test fun duplicateContentRangesCannotConfirmEof() {
        assertRangeEndRejected("bytes */6", "bytes */4")
    }

    @Test fun anOverflowingSizeCannotConfirmEof() {
        assertRangeEndRejected("bytes */9223372036854775808")
    }

    @Test fun anUnsatisfiedRangeMustMatchTheOffset() {
        assertRangeEndRejected("bytes */6")
    }

    @Test fun anUnsatisfiedRangeMustAgreeWithTheKnownSize() {
        assertRangeEndRejected("bytes */4", contentLength = 6)
    }

    @Test fun anUnsatisfiedRangeCannotOverrideAKnownEmptySize() {
        assertRangeEndRejected("bytes */4", contentLength = 0)
    }

    @Test fun anUnsatisfiedRangeCannotCompleteAnEmptyFile() {
        serve { rangeNotSatisfiable("bytes */0") }

        assertEquals(416, assertThrows(StreamRejectedException::class.java) { transfer(-1) }.code)
        assertEquals(0L, part.length())
        assertEquals(listOf("0-24999"), ranges)
    }

    private fun assertRangeEndRejected(vararg contentRanges: String, contentLength: Long = -1L) {
        serveAfterPrefix { rangeNotSatisfiable(*contentRanges) }

        assertEquals(416, assertThrows(StreamRejectedException::class.java) { transfer(contentLength) }.code)
        assertArrayEquals(prefix, part.readBytes())
        assertEquals(listOf("0", "4"), ranges.map { it.substringBefore('-') })
    }

    private fun rangeNotSatisfiable(vararg contentRanges: String): Pair<String, ByteArray> {
        val headers = contentRanges.joinToString("") { "\r\nContent-Range: $it" }
        return "416 Range Not Satisfiable$headers" to byteArrayOf()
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

    @Test fun duplicateResponseRangesCannotHideAConflictingOffset() {
        serveAfterPrefix {
            "206 Partial Content\r\nContent-Range: bytes 0-3/8\r\nContent-Range: bytes 4-7/8" to prefix
        }
        assertEquals(206, assertThrows(StreamRejectedException::class.java) { transfer(-1) }.code)
        assertArrayEquals(prefix, part.readBytes())
    }

    @Test fun partialResponseWithAContradictoryLengthCannotHideTrailingBytes() {
        serveAfterPrefix {
            "206 Partial Content\r\nContent-Range: bytes 4-7/8\r\nContent-Length: 8" to data.copyOf(8)
        }
        assertEquals(206, assertThrows(StreamRejectedException::class.java) { transfer(-1) }.code)
        assertArrayEquals(prefix, part.readBytes())
    }

    @Test fun partialResponseWithoutLengthCannotContainMoreThanItsRange() {
        serveAfterPrefix { "206 Partial Content\r\nContent-Range: bytes 4-7/8" to data.copyOf(8) }
        assertEquals(206, assertThrows(StreamRejectedException::class.java) { transfer(-1) }.code)
        assertArrayEquals(prefix, part.readBytes())
    }

    @Test fun aMatchingPartialFileResumesAtItsExactLength() {
        val partial = data.copyOf(12_345)
        part.writeBytes(partial)
        meta.writeText("""{"source":"test","ext":"mp3","contentLength":${data.size},"etag":"\"version-a\""}""")
        serve { r -> "206 Partial Content\r\nETag: \"version-a\"\r\nContent-Range: bytes ${r.first}-${r.last}/${data.size}" to slice(r) }
        assertArrayEquals(data, download(data.size.toLong()))
        assertEquals("12345-37344", ranges.first())
    }

    @Test fun sameSizeReplacementCannotKeepBytesFromThePreviousVersion() {
        part.writeBytes(ByteArray(12_345))
        meta.writeText("""{"source":"test","ext":"mp3","contentLength":${data.size},"etag":"\"old\""}""")
        val requests = CopyOnWriteArrayList<List<String>>()
        server.serve { headers ->
            requests += headers
            val (start, end) = headers.first { it.startsWith("Range:", true) }
                .substringAfter("bytes=").split('-').map { it.toLong() }
            "206 Partial Content\r\nETag: \"new\"\r\nContent-Range: bytes $start-$end/${data.size}" to slice(start..end)
        }
        assertArrayEquals(data, download(data.size.toLong()))
        assertTrue(requests.first().any { it.equals("If-Range: \"old\"", true) })
        assertTrue(requests[1].any { it.equals("Range: bytes=0-24999", true) })
    }

    @Test fun anOldOrUnverifiedCompletePartIsNeverPublishedWithoutARequest() {
        serve { "200 OK" to data }
        for (size in listOf(12_345, data.size)) {
            part.writeBytes(ByteArray(size))
            meta.writeText("""{"source":"test","ext":"mp3","contentLength":${data.size}}""")
            assertArrayEquals(data, download(data.size.toLong()))
            assertEquals("0-24999", ranges.last())
        }
        assertEquals(2, ranges.size)
    }

    @Test fun aSuccessfulHttpStatusCannotSaveAServerErrorAsAudio() {
        val responses = listOf(
            "application/json" to """{"error": "private information"}""",
            "application/octet-stream" to """ {"subsonic-response":{"status":"failed"}}""",
            "audio/mpeg" to """<subsonic-response status="failed"></subsonic-response>""",
        ).iterator()
        serve {
            val (type, doc) = responses.next()
            "200 OK\r\nContent-Type: $type" to doc.toByteArray()
        }
        repeat(3) {
            val error = assertThrows(StreamRejectedException::class.java) { transfer(-1) }
            assertEquals("The server didn't return audio", error.message)
            assertEquals(0L, part.length())
        }
    }

    @Test fun cancellingMetadataClosesAResponseStalledAfterHeaders() = runBlocking {
        val release = CountDownLatch(1)
        val sent = CompletableDeferred<Unit>()
        server.serveRaw { _, output ->
            output.write("HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\n{".toByteArray())
            output.flush()
            sent.complete(Unit)
            release.await(12, TimeUnit.SECONDS)
        }
        val request = launch { Http.client.getJson(server.url) }
        try {
            withTimeout(5_000) {
                sent.await()
                delay(100)
                request.cancelAndJoin()
            }
            assertTrue(request.isCancelled)
        } finally {
            release.countDown()
        }
    }

    @Test fun aDifferentSourceWithTheSameSizeDoesNotReuseOldBytes() {
        part.writeBytes(ByteArray(12_345))
        File(dir, "a.meta").writeText("""{"source":"old","ext":"mp3","contentLength":${data.size}}""")
        serve { "200 OK" to data }
        assertArrayEquals(data, download(data.size.toLong()))
        assertEquals("0-24999", ranges.first())
    }

    @Test fun interruptedLegacyDownloadResumesForTheSameOrigin() {
        val origin = "a".repeat(32)
        serve { r -> "206 Partial Content\r\nETag: \"a\"\r\nContent-Range: bytes ${r.first}-${r.last}/${data.size}" to slice(r) }
        assertThrows(CancellationException::class.java) {
            transfer(data.size.toLong(), origin) { throw CancellationException("Stopped") }
        }
        assertEquals(25_000L, part.length())
        assertTrue(origin in meta.readText())
        assertFalse("test-user" in meta.readText())
        assertFalse("test-token" in meta.readText())

        assertEquals(data.size.toLong(), transfer(data.size.toLong(), origin))
        assertEquals("25000-49999", ranges[1])
        assertArrayEquals(data, part.readBytes())
    }

    @Test fun legacyDownloadDiscardsAnUnboundPartial() {
        assertLegacyPartialDiscarded("")
    }

    @Test fun legacyDownloadDiscardsAPartialFromAnotherOrigin() {
        val previousOrigin = "b".repeat(32)
        assertLegacyPartialDiscarded(",\"legacyOrigin\":\"$previousOrigin\"")
    }

    private fun assertLegacyPartialDiscarded(originField: String) {
        part.writeBytes(ByteArray(12_345))
        meta.writeText("""{"source":"test","ext":"mp3","contentLength":${data.size}$originField}""")
        serve { r -> "206 Partial Content\r\nContent-Range: bytes ${r.first}-${r.last}/${data.size}" to slice(r) }

        assertEquals(data.size.toLong(), transfer(data.size.toLong(), "a".repeat(32)))
        assertEquals("0-24999", ranges.first())
        assertArrayEquals(data, part.readBytes())
    }

    @Test fun pausingAStalledBodyReleasesTheTrackAndSlotForRetry() = runBlocking {
        val complete = prefix + byteArrayOf(5)
        val stream = stream(complete.size.toLong())
        val sessions = ServerSessions()
        val session = ServerDownloadSession(sessions)
        val release = CountDownLatch(1)
        server.serveWithStalledBody("/a?u=test-user&t=test-token", prefix, release, "\r\nETag: \"a\"") { lines ->
            ranges += lines.first { it.startsWith("Range:", true) }.substringAfter("bytes=")
            "206 Partial Content\r\nETag: \"a\"\r\nContent-Length: 1\r\nContent-Range: bytes 4-4/5" to byteArrayOf(5)
        }

        val lock = TrackDownloadLock()
        val slots = Semaphore(1)
        suspend fun download() = lock.withTrack("a") {
            slots.withPermit { ChunkedDownloader().download(stream, part, meta, serverSession = session) {} }
        }

        val attempt = launch { download() }
        try {
            withTimeout(5_000) {
                while (part.length() < prefix.size) delay(10)
                attempt.cancelAndJoin()
                assertTrue(attempt.isCancelled)
                assertEquals(1, slots.availablePermits)
                lock.withTrack("a") { assertArrayEquals(prefix, part.readBytes()) }
            }
        } finally {
            release.countDown()
        }
        assertEquals(0L, sessions.ids.value)
        assertEquals(complete.size.toLong(), withTimeout(5_000) { download() })
        assertEquals(listOf("4-4"), ranges)
        assertArrayEquals(complete, part.readBytes())
    }

    @Test fun signOutCancelsARequestStalledBeforeHeaders() {
        assertSignOutCancelsStalledRequest(sendBody = false)
    }

    @Test fun signOutCancelsAStalledUnknownLengthBodyWithoutProgress() {
        assertSignOutCancelsStalledRequest(sendBody = true)
    }

    private fun assertSignOutCancelsStalledRequest(sendBody: Boolean) = runBlocking {
        val sessions = ServerSessions()
        val requested = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        server.serveRaw { _, output ->
            requested.complete(Unit)
            if (sendBody) {
                output.write("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n".toByteArray())
                output.write(prefix)
                output.flush()
            }
            release.await(15, TimeUnit.SECONDS)
        }
        val result = async {
            runCatching {
                ChunkedDownloader().download(stream(-1), part, meta, serverSession = ServerDownloadSession(sessions)) {
                    error("Unexpected progress before EOF")
                }
            }
        }
        try {
            withTimeout(5_000) {
                requested.await()
                if (sendBody) {
                    while (part.length() < prefix.size) delay(10)
                }
                sessions.change {}
                val failure = result.await().exceptionOrNull()
                assertTrue(failure is IllegalStateException)
                assertEquals("Server account changed. Reconnect and retry.", failure?.message)
            }
        } finally {
            release.countDown()
        }
    }
}
