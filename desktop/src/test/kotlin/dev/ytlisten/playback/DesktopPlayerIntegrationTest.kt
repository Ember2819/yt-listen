package dev.ytlisten.playback

import com.sun.net.httpserver.HttpServer
import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.RepeatMode
import dev.ytlisten.core.VideoItem
import dev.ytlisten.data.Engine
import dev.ytlisten.data.SyncStorage
import dev.ytlisten.download.DownloadResult
import dev.ytlisten.download.TrackDownload
import dev.ytlisten.platform.executable
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopPlayerIntegrationTest {
    @get:Rule val folder = TemporaryFolder()

    /** Accept exactly half a second of PCM, then apply output backpressure until pause. */
    private class Output : DesktopPcmSink {
        override var playedFrames = 0L
        override val writableBytes get() = if (playedFrames < PCM_RATE / 2) 3840 else 0
        val closed = AtomicBoolean()
        override fun write(data: ByteArray, offset: Int, size: Int): Int {
            playedFrames += size / PCM_FRAME_BYTES
            return size
        }
        override fun close() { closed.set(true) }
    }

    @Test fun serverSearchStreamsStopsAtSignOutAndPlaysTheSavedCopyOffline() = runBlocking {
        assumeTrue(runCatching { executable("ffmpeg") }.isSuccess)
        val engine = Engine(folder.newFolder())
        val outputs = java.util.concurrent.CopyOnWriteArrayList<Output>()
        val player = DesktopPlayer(engine) { Output().also { outputs.add(it) } }
        val audio = folder.newFile("local.wav").writeNoise(4_000).readBytes()
        val song = """{"id":"field","title":"Field sample","artist":"Fixture","duration":4,"suffix":"wav","contentType":"audio/wav","size":${audio.size}}"""
        val streams = AtomicInteger()
        val service = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        service.createContext("/rest/") { request ->
            request.requestBody.use { it.readBytes() }
            val method = request.requestURI.path.substringAfterLast('/')
            val body = if (method == "stream") {
                streams.incrementAndGet()
                request.responseHeaders.set("Content-Type", "audio/wav")
                audio
            } else {
                val value = when (method) {
                    "search3" -> ""","searchResult3":{"song":[$song]}"""
                    "getSong" -> ""","song":$song"""
                    else -> ""
                }
                request.responseHeaders.set("Content-Type", "application/json")
                """{"subsonic-response":{"status":"ok"$value}}""".toByteArray()
            }
            request.sendResponseHeaders(200, body.size.toLong())
            request.responseBody.use { it.write(body) }
        }
        service.start()
        try {
            withTimeout(20_000) {
                val url = "http://127.0.0.1:${service.address.port}"
                engine.navidrome.connect(url, "fixture", "test")
                val result = engine.navidrome.search("Field").songs.single()
                engine.library.savePlaylist("Remote", listOf(result), download = false)
                val track = checkNotNull(engine.library.getEntity(result.id)).toTrack()
                player.playQueue(listOf(track))
                assertEquals("Field sample", player.state.first { it.isPlaying && it.positionMs >= 500 }.current?.title)
                assertTrue(streams.get() > 0)
                engine.navidrome.disconnect()
                player.state.first { !it.isPlaying && !it.isBuffering }
                while (!outputs.first().closed.get()) delay(10)

                engine.navidrome.connect(url, "fixture", "test")
                engine.db.tracks().setState(result.id, DownloadState.QUEUED.name, 0f, null)
                assertEquals(DownloadResult.SUCCESS, TrackDownload(engine).attempt(result.id, 0))
                val saved = checkNotNull(engine.library.getEntity(result.id)).toTrack()
                assertArrayEquals(audio, File(checkNotNull(saved.localPath)).readBytes())
                val requests = streams.get()
                engine.navidrome.disconnect()
                player.playQueue(listOf(saved))
                player.state.first { it.isPlaying && it.positionMs >= 500 }
                assertEquals(requests, streams.get())
            }
        } finally {
            player.shutdown()
            engine.shutdown()
            service.stop(0)
        }
    }

    @Test fun naturalEndAdvancesOnceAndConcurrentShutdownWaitsForTheFinalSave() = runBlocking {
        assumeTrue(runCatching { executable("ffmpeg") }.isSuccess)
        val directory = folder.newFolder()
        val engine = Engine(directory)
        val sounds = listOf(
            VideoItem("testAudio01", "One", "Test", null, 1, null),
            VideoItem("testAudio02", "Two", "Test", null, 1, null),
        )
        val player = DesktopPlayer(engine) {
            object : DesktopPcmSink {
                override var playedFrames = 0L
                override val writableBytes get() = 3840
                override fun write(data: ByteArray, offset: Int, size: Int): Int {
                    playedFrames += size / PCM_FRAME_BYTES
                    return size
                }
                override fun close() = Unit
            }
        }
        try {
            withTimeout(20_000) {
                engine.library.savePlaylist("Queue", sounds, download = false)
                engine.storage.audioDir.mkdirs()
                val tracks = sounds.map { video ->
                    val file = engine.storage.audioFile(video.id, "wav").writeNoise(1_000)
                    engine.db.tracks().setState(video.id, "DOWNLOADING", 0f, null)
                    assertEquals(1, engine.db.tracks().markDone(video.id, file.absolutePath, file.length(), "fixture", "audio/wav"))
                    checkNotNull(engine.library.getEntity(video.id)).toTrack()
                }
                player.playQueue(tracks, 0, shuffle = false)
                val finished = player.state.first {
                    it.currentIndex == 1 && !it.isBuffering && !it.isPlaying && it.positionMs > 900
                }
                player.setPlaying(false)
                player.setPlaying(false)
                player.seekToOccurrence(finished.queueOccurrences[1], 300)
                player.seekByOccurrence(finished.queueOccurrences[1], 100_000)
                player.seekByOccurrence(finished.queueOccurrences[1], 200_000)
                player.seekToOccurrence(finished.queueOccurrences[0], 400)
                // Starting shutdown immediately must drain all accepted commands, including a stale seek.
                coroutineScope { List(3) { async { player.shutdown() } }.awaitAll() }
                assertEquals(600, player.state.value.positionMs)
                assertEquals(listOf(1, 1), sounds.map { engine.library.getEntity(it.id)?.playCount })
            }
        } finally {
            player.shutdown()
            engine.shutdown()
        }
        val restored = Engine(directory)
        try {
            val state = withTimeout(10_000) { restored.player.state.first { it.current != null } }
            assertEquals(sounds.last().id, state.current?.id)
            assertEquals(600, state.positionMs)
            assertFalse(state.isPlaying || state.isBuffering)
        } finally {
            restored.shutdown()
        }
    }

    @Test fun offlineAudioCountsOnceAndRestoresPausedWithDuplicateQueueEntries() = runBlocking {
        assumeTrue(runCatching { executable("ffmpeg") }.isSuccess)
        val directory = folder.newFolder()
        val id = "localFile01"
        val one = VideoItem(id, "Offline", "Artist", null, 2, null)
        val two = one.copy(id = "localFile02", title = "Second")
        val engine = Engine(directory)
        val output = Output()
        val player = DesktopPlayer(engine) { output }
        try {
            withTimeout(20_000) {
                engine.library.savePlaylist("Queue", listOf(one, two), download = false)
                engine.storage.audioDir.mkdirs()
                val file = engine.storage.audioFile(id, "wav").writeNoise(2_000)
                engine.db.tracks().setState(id, "DOWNLOADING", 0f, null)
                assertEquals(1, engine.db.tracks().markDone(id, file.absolutePath, file.length(), "fixture", "audio/wav"))
                val a = checkNotNull(engine.library.getEntity(id)).toTrack()
                val b = checkNotNull(engine.library.getEntity(two.id)).toTrack()
                player.playQueue(listOf(a, b, a), 2, shuffle = false)
                val audible = player.state.first { it.isPlaying && it.positionMs >= 500 }
                assertEquals(3, audible.queueOccurrences.distinct().size)
                player.playPause()
                player.state.first { !it.isPlaying && !it.isBuffering && it.current != null }
                assertTrue(output.closed.get())
                engine.library.renameTrack(id, "Renamed")
                player.state.first { it.current?.title == "Renamed" }
                player.seekTo(800L)
                player.setSpeed(1.25f)
                player.setRepeat(RepeatMode.ALL)
                player.setShuffle(true)
                val shuffled = player.state.first { it.shuffle }
                assertEquals(audible.queueOccurrences[2], shuffled.queueOccurrences.first())
                assertEquals(800L, shuffled.positionMs)
            }
        } finally {
            player.shutdown()
            engine.shutdown()
        }
        val reopened = Engine(directory)
        try {
            withTimeout(15_000) {
                val restored = reopened.player.state.first { it.queue.isNotEmpty() }
                assertTrue(restored.shuffle)
                assertEquals(RepeatMode.ALL, restored.repeat)
                assertFalse(restored.isPlaying || restored.isBuffering)
                assertEquals(1.25f, restored.speed, 0f)
                assertEquals(800L, restored.positionMs)
                assertEquals("Renamed", restored.current?.title)
                reopened.player.setShuffle(false)
                val ordered = reopened.player.state.first { !it.shuffle }
                assertEquals(listOf(id, two.id, id), ordered.queue.map { it.id })
                assertEquals(2, ordered.currentIndex)
                assertEquals(1, reopened.library.getEntity(id)?.playCount)
                val saved = SyncStorage(reopened).snapshot()
                val daily = saved.counters.single { it.day >= 0 }
                assertEquals(1, daily.plays)
                assertTrue(daily.ms > 0)
            }
        } finally {
            reopened.shutdown()
        }
    }
}
