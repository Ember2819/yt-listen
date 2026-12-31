package dev.ytlisten.playback

import com.sun.net.httpserver.HttpServer
import dev.ytlisten.core.AudioQuality
import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.PlayerState
import dev.ytlisten.core.Track
import dev.ytlisten.core.behindLiveMs
import dev.ytlisten.data.Engine
import dev.ytlisten.extract.NewPipeBackend
import dev.ytlisten.extract.ResolvedStream
import dev.ytlisten.platform.elapsedRealtime
import dev.ytlisten.platform.executable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A made-up livestream that moves on by a second every second and can be gone back in for two minutes. */
class DesktopLivePlaybackTest {
    @get:Rule val folder = TemporaryFolder()
    private val startedAt = elapsedRealtime()
    @Volatile private var ended = false
    private val workers = Executors.newFixedThreadPool(4)
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 4).apply {
        // FFmpeg asks for another part of a file before it lets go of the first.
        executor = workers
        createContext("/") { exchange ->
            val name = exchange.requestURI.path.removePrefix("/")
            val bytes = if (name.endsWith(".m3u8")) playlist().toByteArray()
            else if (name == "recording.wav") return@createContext exchange.sendRecording()
            else DesktopLivePlaybackTest::class.java.getResourceAsStream("/media/livestream${name.filter(Char::isDigit).toInt() % 2}.ts")!!.use { it.readBytes() }
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        start()
    }
    private val track = Track(
        "onairstream", "Live", "Channel", null, -1, null, 0, DownloadState.STREAMING, 0f, null, 0, null, null, 0, 0, false, null,
    )
    private lateinit var engine: Engine
    private lateinit var player: DesktopPlayer

    /** Takes sound as fast as it would be heard. */
    private class RealTime : DesktopPcmSink {
        private var written = 0L
        private var start = 0L
        private val heard get() = if (start == 0L) 0 else (elapsedRealtime() - start) * PCM_RATE / 1000
        override val playedFrames get() = minOf(written, heard)
        override val writableBytes get() = ((PCM_RATE / 5 - (written - playedFrames)) * PCM_FRAME_BYTES).toInt().coerceIn(0, 3840)
        override fun write(data: ByteArray, offset: Int, size: Int): Int {
            // An underrun is silence, not catching up.
            if (written <= heard) start = elapsedRealtime() - written * 1000 / PCM_RATE
            written += size / PCM_FRAME_BYTES
            return size
        }
        override fun close() = Unit
    }

    @Before fun open() {
        assumeTrue(runCatching { executable("ffmpeg") }.isSuccess)
        engine = Engine(folder.newFolder())
        player = DesktopPlayer(engine, resolve = { _, _, _ ->
            ResolvedStream(
                "http://127.0.0.1:${server.address.port}/${if (ended) "recording.wav" else "live.m3u8"}",
                "audio/mp4", if (ended) "wav" else "m4a", 0, -1, emptyMap(), "Test", "Test",
                isLive = !ended, isHls = !ended, durationSec = if (ended) seconds().toLong() else -1,
                // Asked for again each time, as it is after ten minutes.
                lifetimeMs = 0,
            )
        }) { RealTime() }
    }

    @After fun close() {
        runBlocking {
            if (::player.isInitialized) player.shutdown()
            if (::engine.isInitialized) engine.shutdown()
        }
        server.stop(0)
        workers.shutdownNow()
    }

    /** It has been on for ten minutes when a test starts. */
    private fun seconds() = 600 + ((elapsedRealtime() - startedAt) / 1000).toInt()

    private fun playlist() = buildString {
        val now = seconds()
        val first = now - 120
        append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:$first\n#EXT-X-DISCONTINUITY-SEQUENCE:$first\n")
        for (segment in first until now) append("#EXT-X-DISCONTINUITY\n#EXTINF:1.0,\ns$segment.ts\n")
    }

    /** YouTube keeps a recording as an ordinary file, which can be read from any point. */
    private val recording by lazy {
        val rate = 8_000
        val size = seconds() * rate * 2
        java.nio.ByteBuffer.allocate(44 + size).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
                .putInt(rate).putInt(rate * 2).putShort(2).putShort(16).put("data".toByteArray()).putInt(size)
            for (i in 0 until size / 2) putShort((i % 80 * 100).toShort())
        }.array()
    }

    private fun com.sun.net.httpserver.HttpExchange.sendRecording() {
        val from = requestHeaders.getFirst("Range")?.substringAfter('=')?.substringBefore('-')?.toInt() ?: 0
        responseHeaders.set("Accept-Ranges", "bytes")
        if (from > 0) responseHeaders.set("Content-Range", "bytes $from-${recording.size - 1}/${recording.size}")
        sendResponseHeaders(if (from > 0) 206 else 200, (recording.size - from).toLong())
        // FFmpeg hangs up once it has what it came for.
        runCatching { responseBody.use { it.write(recording, from, recording.size - from) } }
        close()
    }

    private suspend fun waitUntil(what: String, condition: (PlayerState) -> Boolean) =
        withTimeoutOrNull(15_000) { player.state.first(condition) } ?: throw AssertionError("Never got to: $what (${player.state.value})")

    private val PlayerState.behind get() = durationMs - positionMs

    @Test fun playsLiveGoesBackPausesAndCatchesUp() = runBlocking {
        player.playQueue(listOf(track))
        val live = waitUntil("playing live") { it.isPlaying && it.isLive }
        assertEquals(120_000L, live.durationMs)
        assertEquals(0L, behindLiveMs(live.positionMs, live.durationMs))

        player.seekTo(live.durationMs - 60_000)
        waitUntil("a minute behind") { it.isPlaying && it.behind in 59_000..64_000 }
        delay(1_500)
        assertTrue("${player.state.value.behind}", player.state.value.behind in 59_000..64_000)

        // It moves on during a pause, and what was playing is that much further back.
        player.playPause()
        waitUntil("paused") { !it.isPlaying && !it.isBuffering }
        delay(2_000)
        player.playPause()
        waitUntil("back where it was") { it.isPlaying && it.behind in 61_000..69_000 }

        player.seekToLive()
        waitUntil("live again") { it.isPlaying && it.behind < 20_000 }

        // Nothing is kept: a restored queue starts live.
        player.shutdown()
        assertEquals(0L, engine.playbackState.loadForRestore { it }!!.first.positionMs)
    }

    @Test fun aStreamThatEndedGoesOnInItsRecording() = runBlocking {
        player.playQueue(listOf(track))
        waitUntil("playing live") { it.isPlaying && it.isLive }
        player.seekTo(60_000)
        waitUntil("a minute behind") { it.isPlaying && it.behind in 59_000..64_000 }
        player.playPause()
        waitUntil("paused") { !it.isPlaying && !it.isBuffering }
        ended = true
        player.playPause()
        val recording = waitUntil("in the recording") { it.isPlaying && !it.isLive && it.durationMs >= 600_000 }
        assertTrue("${recording.behind}", recording.behind in 57_000..68_000)
    }

    @Test fun speedGoesBackToNormalOnceItHasCaughtUp() = runBlocking {
        player.setSpeed(3f)
        player.playQueue(listOf(track))
        waitUntil("caught up") { it.isLive && it.speed == 1f }
        waitUntil("playing on") { it.isPlaying }
        Unit
    }

    @Test fun aRealLivestreamPlaysAndGoesBack() = runBlocking {
        assumeTrue("set YTLISTEN_LIVE=1 to run live network tests", System.getenv("YTLISTEN_LIVE") == "1")
        val youtube = NewPipeBackend()
        val radio = youtube.channelLivestreams("UCSJ4gkVC6NrvII8umztf0Ow", null).items.first { it.isLive }
        val real = DesktopPlayer(engine, resolve = { _, _, _ -> youtube.resolve(radio.id, AudioQuality.BEST) }) { RealTime() }
        try {
            suspend fun wait(condition: (PlayerState) -> Boolean) =
                withTimeoutOrNull(25_000) { real.state.first(condition) } ?: throw AssertionError("${real.state.value}")
            real.playQueue(listOf(track.copy(id = radio.id)))
            val live = wait { it.isPlaying && it.isLive }
            println("LIVE DESKTOP: \"${radio.title}\" goes back ${live.durationMs / 1000} s, ${live.behind} ms behind")
            delay(12_000)
            assertTrue("${real.state.value}", real.state.value.isPlaying && real.state.value.behind < 30_000)
            real.seekTo(live.durationMs / 2)
            val back = wait { it.isPlaying && it.behind > 60_000 }
            println("LIVE DESKTOP: back ${back.behind / 1000} s")
        } finally {
            real.shutdown()
        }
    }
}
