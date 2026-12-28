package dev.ytlisten.download

import dev.ytlisten.extract.ResolvedStream
import dev.ytlisten.extract.ServerSessions
import dev.ytlisten.platform.executable
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import kotlin.concurrent.thread

class DesktopDownloadFixturesTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun serverCoverRequiresCurrentAccountAndIsUsableOffline() = runBlocking {
        val image = BufferedImage(160, 120, BufferedImage.TYPE_INT_RGB)
        image.createGraphics().let { graphics ->
            try {
                graphics.color = Color.ORANGE
                graphics.fillRect(0, 15, 160, 90)
            } finally {
                graphics.dispose()
            }
        }
        val cover = ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
        val wide = File(files.root, "cover.jpg")
        val square = File(files.root, "cover.sq.jpg")
        val requests = AtomicInteger()
        val session = ServerDownloadSession(ServerSessions())

        withServer({ requests.incrementAndGet(); cover }) { url ->
            assertNull(Thumbnails.cache(wide, square, "nd.song", "$url/cover", null))
            assertFalse(wide.exists())
            assertEquals(0, requests.get())
            assertEquals(wide, Thumbnails.cache(wide, square, "nd.song", "$url/cover", session))
        }

        assertEquals(wide, Thumbnails.cache(wide, square, "nd.song", null, null))
        assertEquals(1, requests.get())
        assertEquals(160, ImageIO.read(wide).width)
        assertEquals(90, ImageIO.read(wide).height)
        assertEquals(90, ImageIO.read(square).width)
        assertEquals(90, ImageIO.read(square).height)
    }

    @Test fun fragmentedHlsAudioIsRemuxedIntoAPlayableOfflineFile() = runBlocking {
        val ffmpeg = runCatching { executable("ffmpeg") }.getOrNull()
        assumeTrue("FFmpeg is needed for the remux fixture", ffmpeg != null)
        val fixture = files.newFolder()
        val playlist = File(fixture, "index.m3u8")
        runFfmpeg(
            checkNotNull(ffmpeg), "-f", "lavfi", "-i", "anullsrc=r=44100:cl=mono", "-t", "1",
            "-c:a", "aac", "-f", "hls", "-hls_segment_type", "fmp4", "-hls_time", "0.25", playlist.path,
        )
        val part = File(files.root, "song.part")
        val meta = files.newFile("song.part.json")
        withServer({ path -> File(fixture, path.removePrefix("/")).readBytes() }) { url ->
            val stream = ResolvedStream(
                "$url/index.m3u8", "audio/mp4", "m4a", 64_000,
                -1, emptyMap(), "fixture", "fixture", isHls = true,
            )
            val size = HlsDownloader(parallel = 1).download(stream, part, meta) {}
            assertEquals(part.length(), size)
            assertTrue(size > 0)
        }
        assertFalse(meta.exists())
        assertFalse(File(part.path + ".m4a").exists())
        assertTrue(part.readBytes().decodeToString().contains("moov"))
        runFfmpeg(ffmpeg, "-i", part.path, "-map", "0:a:0", "-f", "null", "-")
    }

    private fun runFfmpeg(ffmpeg: String, vararg args: String) {
        val process = ProcessBuilder(ffmpeg, "-nostdin", "-loglevel", "error", *args)
            .redirectError(ProcessBuilder.Redirect.INHERIT)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .start()
        try {
            assertTrue(process.waitFor(15, TimeUnit.SECONDS))
            assertEquals(0, process.exitValue())
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    private suspend fun withServer(
        response: (String) -> ByteArray,
        block: suspend (String) -> Unit,
    ) {
        ServerSocket(0, 10, InetAddress.getByName("127.0.0.1")).use { server ->
            val serverThread = thread(isDaemon = true) {
                while (!server.isClosed) {
                    try {
                        server.accept().use connection@{ socket ->
                            val reader = socket.getInputStream().bufferedReader()
                            val request = reader.readLine() ?: return@connection
                            while (!reader.readLine().isNullOrEmpty()) Unit
                            val bytes = response(request.split(' ')[1])
                            val output = socket.getOutputStream()
                            output.write("HTTP/1.1 200 OK\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            output.write(bytes)
                            output.flush()
                        }
                    } catch (e: java.net.SocketException) {
                        if (!server.isClosed) throw e
                    }
                }
            }
            try {
                block("http://127.0.0.1:${server.localPort}")
            } finally {
                server.close()
                serverThread.join(5_000)
            }
        }
    }
}
