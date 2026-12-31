package dev.ytlisten.playback

import com.sun.net.httpserver.HttpServer
import dev.ytlisten.core.AudioQuality
import dev.ytlisten.core.XId
import dev.ytlisten.download.HlsDownloader
import dev.ytlisten.extract.ResolvedStream
import dev.ytlisten.extract.XBackend
import dev.ytlisten.extract.XClient
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files

/** Livestream replays from X carry the picture. Listen plays and saves the sound. */
class DesktopLivestreamReplayTest {
    private val directory = Files.createTempDirectory("listen-replay").toFile()
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 4).apply {
        createContext("/") { exchange ->
            val bytes = DesktopLivestreamReplayTest::class.java.getResourceAsStream("/media" + exchange.requestURI.path)?.use { it.readBytes() }
            exchange.sendResponseHeaders(if (bytes == null) 404 else 200, bytes?.size?.toLong() ?: -1)
            bytes?.let { exchange.responseBody.write(it) }
            exchange.close()
        }
        start()
    }
    private val replay = ResolvedStream(
        "http://127.0.0.1:${server.address.port}/livestream.m3u8", "audio/mp4", "m4a", 0, -1, emptyMap(), "X", "X", isHls = true,
    )

    @After fun close() {
        server.stop(0)
        directory.deleteRecursively()
    }

    /** Milliseconds of sound FFmpeg decodes, stopping once there are [enough]. */
    private fun decoded(input: DesktopDecoderInput, from: Long = 0, enough: Long = Long.MAX_VALUE): Long {
        val process = ProcessBuilder(desktopFfmpegCommand(input, from, DesktopAudioOptions(1f, skipSilence = false, normalize = false))).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        try {
            val buffer = ByteArray(64 * 1024)
            var bytes = 0L
            while (bytes * 1000 / BYTES_PER_SECOND < enough) {
                val count = process.inputStream.read(buffer)
                if (count == -1) break
                bytes += count
            }
            return bytes * 1000 / BYTES_PER_SECOND
        } finally {
            process.destroyForcibly().waitFor()
        }
    }

    private fun streamed(stream: ResolvedStream, from: Long = 0, enough: Long = Long.MAX_VALUE) =
        DesktopStreamInput(stream).use { decoded(DesktopDecoderInput.Loopback(it.url, stream.isHls), from, enough) }

    @Test fun aReplayStreams() {
        val all = streamed(replay)
        assertTrue("$all ms", all in 1_900..2_200)
        val rest = streamed(replay, from = 1_000)
        assertTrue("$rest ms after seeking", rest in 800..1_200)
    }

    @Test fun aReplayIsSavedAsAnOrdinaryAudioFile() = runBlocking {
        val part = File(directory, "replay.part")
        HlsDownloader().download(replay, part, File(directory, "replay.part.json")) {}
        assertEquals("ftyp", part.readBytes().copyOfRange(4, 8).decodeToString())
        val saved = decoded(DesktopDecoderInput.Local(part))
        assertTrue("$saved ms", saved in 1_900..2_200)
    }

    @Test fun realVideosAndReplaysStream() = runBlocking {
        assumeTrue("set YTLISTEN_LIVE=1 to run live network tests", System.getenv("YTLISTEN_LIVE") == "1")
        val x = XClient()
        val items = x.channel("SpaceX").videos.items.filter { !it.isLive && it.durationSec > 20 }
        val picks = listOfNotNull(items.firstOrNull { !XId.isLivestream(it.id) }, items.firstOrNull { XId.isLivestream(it.id) })
        for (item in picks) {
            val stream = XBackend(x).resolve(item.id, AudioQuality.BEST)
            val played = streamed(stream, from = item.durationSec * 500, enough = 5_000)
            println("X DESKTOP: ${item.id} \"${item.title}\" played $played ms from the middle")
            assertTrue("${item.id}: $played ms", played >= 5_000)
        }
    }

    private companion object {
        const val BYTES_PER_SECOND = PCM_RATE * 2L * 2
    }
}
