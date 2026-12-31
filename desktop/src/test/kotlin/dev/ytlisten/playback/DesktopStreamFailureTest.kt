package dev.ytlisten.playback

import com.sun.net.httpserver.HttpServer
import dev.ytlisten.extract.ResolvedStream
import dev.ytlisten.platform.executable
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopStreamFailureTest {
    @get:Rule val temp = TemporaryFolder()
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val options = DesktopAudioOptions(1f, false, false)

    private class Sink(override val writableBytes: Int = Int.MAX_VALUE) : DesktopPcmSink {
        override var playedFrames = 0L
        override fun write(data: ByteArray, offset: Int, size: Int): Int {
            playedFrames += size / PCM_FRAME_BYTES
            return size
        }
        override fun close() = Unit
    }

    private fun source(url: String, hls: Boolean = false) = ResolvedStream(
        url, "audio/wav", "wav", 48_000, -1, emptyMap(), "local", "fixture", isHls = hls,
    )

    @Test fun brokenChunkedBodyIsNeverACompletedTrack() = runBlocking {
        assumeTrue(runCatching { executable("ffmpeg") }.isSuccess)
        val file = temp.newFile("noise.wav").writeNoise(1600)
        val bytes = file.readBytes().copyOf(80_000)
        ServerSocket(0, 1, loopback).use { listener ->
            listener.soTimeout = 10_000
            val served = AtomicInteger()
            val writer = thread(isDaemon = true) {
                listener.accept().use { client ->
                    val reader = client.getInputStream().bufferedReader()
                    while (!reader.readLine().isNullOrEmpty()) Unit
                    val out = client.getOutputStream()
                    out.write(("HTTP/1.1 200 OK\r\nContent-Type: audio/wav\r\nTransfer-Encoding: chunked\r\n" +
                        "Connection: close\r\n\r\n${bytes.size.toString(16)}\r\n").toByteArray())
                    out.write(bytes)
                    out.write("\r\n".toByteArray())
                    // Drop the connection before the next chunk, with no terminating zero chunk.
                    served.incrementAndGet()
                }
            }
            val run = DesktopPcmRun(0, options, { 1f }, { true }) { Sink() }
            val completed = withTimeout(15_000) {
                withContext(Dispatchers.IO) {
                    run.play(null, source("http://127.0.0.1:${listener.localPort}/track.wav"))
                }
            }
            writer.join(2_000)
            assertEquals(1, served.get())
            assertFalse(completed)
            assertTrue(run.networkFailure)
        }
    }

    @Test fun inaccessibleHlsSegmentStopsTheTransferInsteadOfSkippingToTheNextPart() {
        for (status in listOf(403, 503)) {
            val origin = HttpServer.create(InetSocketAddress(loopback, 0), 1)
            origin.createContext("/index.m3u8") { exchange ->
                val text = "#EXTM3U\n#EXTINF:1,\nfirst.wav\n#EXTINF:1,\nmissing.wav\n#EXTINF:1,\nlast.wav\n#EXT-X-ENDLIST\n"
                exchange.sendResponseHeaders(200, text.length.toLong())
                exchange.responseBody.use { it.write(text.toByteArray()) }
            }
            origin.createContext("/missing.wav") { exchange ->
                exchange.sendResponseHeaders(status, -1)
                exchange.close()
            }
            origin.start()
            try {
                DesktopStreamInput(source("http://127.0.0.1:${origin.address.port}/index.m3u8", true)).use { bridge ->
                    val playlist = URL(bridge.url).readText()
                    val missing = playlist.lines().filter { it.startsWith("/") }[1]
                    try {
                        URL(URL(bridge.url), missing).readBytes()
                        fail("Missing segment returned a body")
                    } catch (_: IOException) {
                        // The upstream rejection terminated the local transport.
                    }
                    assertTrue(bridge.incomplete)
                    assertEquals(status == 403, bridge.rejected)
                    assertEquals(status == 503, bridge.networkFailure)
                }
            } finally {
                origin.stop(0)
            }
        }
    }

    @Test fun stalledOutputReportsTheAudioDeviceIndependentlyOfNetworkHealth() = runBlocking {
        assumeTrue(runCatching { executable("ffmpeg") }.isSuccess)
        val run = DesktopPcmRun(0, options, { 1f }, { true }, outputTimeoutMs = 100) { Sink(0) }
        val error = runCatching {
            withTimeout(10_000) {
                withContext(Dispatchers.IO) { run.play(temp.newFile("noise.wav").writeNoise(500), null) }
            }
        }.exceptionOrNull()
        assertTrue(error is DesktopAudioUnavailable)
        assertFalse(run.networkFailure)
        assertFalse(run.rejected)
    }
}
