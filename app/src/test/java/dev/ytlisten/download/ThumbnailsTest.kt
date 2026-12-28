package dev.ytlisten.download

import dev.ytlisten.data.Storage
import dev.ytlisten.extract.ServerSessions
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch

class ThumbnailsTest {
    @get:Rule val files = TemporaryFolder()

    private val storage by lazy { Storage(files.root).also { it.thumbDir.mkdirs() } }
    private val wide get() = storage.thumbFile("nd.song")
    private val square get() = storage.squareThumbFile("nd.song")
    private val source get() = File(storage.thumbDir, "nd.song.jpg.source.tmp")

    @Test fun currentSessionReusesACachedCoverPair() = runTest {
        wide.writeText("cached wide")
        square.writeText("cached square")
        val session = ServerDownloadSession(ServerSessions())

        assertEquals(wide, cacheCover(url = null, session = session))
        assertEquals("cached wide", wide.readText())
        assertEquals("cached square", square.readText())
    }

    @Test fun accountChangeStopsReadingAStalledCoverBody() = runBlocking {
        LocalDownloadServer().use { server ->
            val sessions = ServerSessions()
            val session = ServerDownloadSession(sessions)
            val release = CountDownLatch(1)
            val url = server.stallCover(release)
            val result = async { runCatching { cacheCover(url, session) } }
            try {
                withTimeout(5_000) {
                    while (source.length() == 0L) delay(10)
                    sessions.change {}
                    assertAccountChanged(result.await())
                    assertFalse(source.exists())
                    assertFalse(wide.exists())
                    assertFalse(square.exists())
                }
            } finally {
                result.cancel()
                release.countDown()
            }
        }
    }

    @Test fun accountChangeStopsAQueuedCoverBeforeTheLockIsReleased() = runBlocking {
        LocalDownloadServer().use { server ->
            val sessions = ServerSessions()
            val session = ServerDownloadSession(sessions)
            val release = CountDownLatch(1)
            val url = server.stallCover(release)
            val holder = launch { cacheCover(url, session = ServerDownloadSession(ServerSessions())) }
            try {
                withTimeout(5_000) {
                    while (source.length() == 0L) delay(10)
                    // Enter cacheCover on its IO dispatcher and suspend on the held thumbnail lock.
                    val queued = async(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                        runCatching { cacheCover(url, session) }
                    }
                    assertTrue(queued.isActive)
                    sessions.change {}
                    assertAccountChanged(queued.await())
                    assertTrue(holder.isActive)
                }
            } finally {
                holder.cancel()
                release.countDown()
            }
        }
    }

    @Test fun samplingKeepsOrdinaryCoversAndBoundsLargerOnes() {
        assertEquals(1, thumbnailSampleSize(1_280, 720))
        assertEquals(1, thumbnailSampleSize(1_600, 1_600))
        assertEquals(2, thumbnailSampleSize(3_200, 2_400))
        assertEquals(4, thumbnailSampleSize(2_400, 3_201))
        assertEquals(8, thumbnailSampleSize(8_192, 4_096))
    }

    @Test fun samplingRejectsInvalidOrExcessiveSourceDimensions() {
        assertNull(thumbnailSampleSize(0, 720))
        assertNull(thumbnailSampleSize(720, -1))
        assertNull(thumbnailSampleSize(4_097, 8_192))
        assertNull(thumbnailSampleSize(1, Int.MAX_VALUE))
    }

    @Test fun copiesAnOrdinaryBodyAndRejectsAnIncompleteDeclaredBody() = runTest {
        val body = byteArrayOf(1, 2, 3)
        val output = ByteArrayOutputStream()

        assertTrue(copyThumbnailBody(body.inputStream(), output, body.size.toLong()))
        assertArrayEquals(body, output.toByteArray())
        assertFalse(copyThumbnailBody(body.inputStream(), ByteArrayOutputStream(), body.size + 1L))
        assertFalse(copyThumbnailBody(byteArrayOf().inputStream(), ByteArrayOutputStream(), -1L))
    }

    @Test fun rejectsOversizedDeclaredLengthWithoutReading() = runTest {
        val input = ZeroStream(MAX_THUMBNAIL_BYTES + 1)
        val output = CountingSink()

        assertFalse(copyThumbnailBody(input, output, MAX_THUMBNAIL_BYTES + 1))
        assertEquals(0L, input.bytesRead)
        assertEquals(0L, output.bytesWritten)
    }

    @Test fun boundsStreamingBodiesWithoutADeclaredLength() = runTest {
        val exact = CountingSink()
        assertTrue(copyThumbnailBody(ZeroStream(MAX_THUMBNAIL_BYTES), exact, -1L))
        assertEquals(MAX_THUMBNAIL_BYTES, exact.bytesWritten)

        val oversized = ZeroStream(MAX_THUMBNAIL_BYTES + 100)
        val partial = CountingSink()
        assertFalse(copyThumbnailBody(oversized, partial, -1L))
        assertEquals(MAX_THUMBNAIL_BYTES + 1, oversized.bytesRead)
        assertTrue(partial.bytesWritten <= MAX_THUMBNAIL_BYTES)
    }

    @Test fun missingStagedOutputLeavesExistingCacheAlone() {
        val wide = files.newFile("cover.jpg").apply { writeText("old wide") }
        val square = files.newFile("cover_sq.jpg").apply { writeText("old square") }
        val stagedWide = files.newFile("cover.jpg.tmp").apply { writeText("new wide") }
        val stagedSquare = files.newFile("cover_sq.jpg.tmp")

        assertThrows(IOException::class.java) { publishThumbnailPair(stagedWide, wide, stagedSquare, square) }
        assertEquals("old wide", wide.readText())
        assertEquals("old square", square.readText())
    }

    @Test fun failedSecondMoveLeavesACompleteFirstFileAndAllowsRetry() {
        val wide = files.newFile("cover.jpg").apply { writeText("old wide") }
        val square = files.newFolder("cover_sq.jpg")
        val stagedWide = files.newFile("cover.jpg.tmp").apply { writeText("first wide") }
        val stagedSquare = files.newFile("cover_sq.jpg.tmp").apply { writeText("first square") }

        assertThrows(IOException::class.java) { publishThumbnailPair(stagedWide, wide, stagedSquare, square) }
        assertEquals("first wide", wide.readText())
        assertFalse(square.isFile)

        assertTrue(square.delete())
        square.writeBytes(byteArrayOf()) // An empty legacy file also needs repair.
        stagedWide.writeText("retry wide")
        stagedSquare.writeText("retry square")
        publishThumbnailPair(stagedWide, wide, stagedSquare, square)

        assertEquals("retry wide", wide.readText())
        assertEquals("retry square", square.readText())
        assertFalse(stagedWide.exists())
        assertFalse(stagedSquare.exists())
    }

    private suspend fun cacheCover(url: String?, session: ServerDownloadSession?) =
        Thumbnails.cache(storage, "nd.song", url, session)

    private fun LocalDownloadServer.stallCover(release: CountDownLatch): String {
        val path = "/cover?u=test-user&t=test-token"
        serveWithStalledBody(path, byteArrayOf(1), release) { "404 Not Found" to byteArrayOf() }
        return "$url$path"
    }

    private fun assertAccountChanged(result: Result<File?>) {
        val failure = result.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertEquals("Server account changed. Reconnect and retry.", failure?.message)
    }

    private class ZeroStream(private val size: Long) : InputStream() {
        var bytesRead = 0L
            private set

        override fun read(): Int {
            if (bytesRead == size) return -1
            bytesRead++
            return 0
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (bytesRead == size) return -1
            val count = minOf(length.toLong(), size - bytesRead).toInt()
            buffer.fill(0, offset, offset + count)
            bytesRead += count
            return count
        }
    }

    private class CountingSink : OutputStream() {
        var bytesWritten = 0L
            private set

        override fun write(value: Int) {
            bytesWritten++
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            bytesWritten += length
        }
    }
}
