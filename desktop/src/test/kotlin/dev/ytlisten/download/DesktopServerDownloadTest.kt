package dev.ytlisten.download

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.ytlisten.core.AudioQuality
import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.NavidromeId
import dev.ytlisten.core.VideoItem
import dev.ytlisten.data.Engine
import dev.ytlisten.extract.NavidromeAccount
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Exercise the full server resolver, signed HTTP requests, transfer, and Room claims on loopback. */
class DesktopServerDownloadTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun aServerErrorWithHttpSuccessNeverBecomesOfflineAudio() = runBlocking {
        withServer(failed = true) { engine, id, _ ->
            val tracks = engine.db.tracks()
            tracks.setState(id, DownloadState.QUEUED.name, 0f, null)
            assertEquals(DownloadResult.FAILURE, TrackDownload(engine).attempt(id, 0))
            val row = requireNotNull(tracks.get(id))
            assertEquals(DownloadState.FAILED.name, row.downloadState)
            assertNull(row.localPath)
            assertFalse(engine.storage.audioFile(id, "mp3").exists())
            assertFalse(row.errorMessage.orEmpty().contains("private-token"))
        }
    }

    @Test fun missingFileCanBeReplacedWhileTheOldJobIsStillFetchingItsCover() = runBlocking {
        assumeTrue("The scheduler requires an active interface", desktopDownloadsAllowed(false))
        withServer(failed = false) { engine, id, fixture ->
            suspend fun completedFile() = withTimeout(10_000) {
                val tracks = engine.db.tracks()
                while (tracks.get(id)?.downloadState != DownloadState.DONE.name) delay(20)
                File(requireNotNull(tracks.get(id)?.localPath))
            }
            engine.library.retryDownload(id)
            val first = completedFile()
            assertTrue(fixture.coverStarted.await(5, TimeUnit.SECONDS))
            assertArrayEquals(fixture.audio, first.readBytes())
            assertTrue(engine.downloads.isActive(id))
            assertTrue(first.delete())
            engine.library.retryDownload(id)
            assertArrayEquals(fixture.audio, completedFile().readBytes())
            assertEquals(2, fixture.streamRequests.get())
        }
    }

    private class Fixture {
        val audio = ByteArray(16384) { (it % 31).toByte() }
        val streamRequests = AtomicInteger()
        val coverStarted = CountDownLatch(1)
        val releaseCover = CountDownLatch(1)
    }

    private suspend fun withServer(failed: Boolean, run: suspend (Engine, String, Fixture) -> Unit) {
        val engine = Engine(files.newFolder())
        val fixture = Fixture()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val pool = Executors.newFixedThreadPool(3) { Thread(it, "test-server").apply { isDaemon = true } }
        try {
            server.executor = pool
            server.createContext("/rest/getSong") { request ->
                val cover = if (failed) "" else ""","coverArt":"art""""
                request.respond("application/json",
                    """{"subsonic-response":{"status":"ok","song":{"id":"sample","title":"Test","duration":20$cover}}}""".toByteArray())
            }
            server.createContext("/rest/stream") { request ->
                fixture.streamRequests.incrementAndGet()
                if (failed) {
                    request.respond("application/json", """{"subsonic-response":{"status":"failed","error":{"code":70}}}""".toByteArray())
                } else request.respond("audio/mpeg", fixture.audio)
            }
            server.createContext("/rest/getCoverArt") { request ->
                if (fixture.coverStarted.count > 0L) {
                    fixture.coverStarted.countDown()
                    fixture.releaseCover.await(25, TimeUnit.SECONDS)
                }
                request.close()
            }
            server.start()
            val owner = NavidromeAccount("http://127.0.0.1:${server.address.port}", "user", "salt", "private-token")
            engine.navidromeStore.save(owner)
            engine.settings.update { it.copy(audioQuality = AudioQuality.DATA_SAVER, downloadOnWifiOnly = false) }
            val id = requireNotNull(NavidromeId.of("sample", owner.origin))
            val track = VideoItem(id, "Test", "Artist", null, 20, null)
            engine.library.savePlaylist("Server", listOf(track), download = false)
            run(engine, id, fixture)
        } finally {
            fixture.releaseCover.countDown()
            server.stop(0)
            pool.shutdownNow()
            engine.shutdown()
        }
    }

    private fun HttpExchange.respond(type: String, data: ByteArray) {
        responseHeaders.set("Content-Type", type)
        sendResponseHeaders(200, data.size.toLong())
        responseBody.use { it.write(data) }
    }
}
