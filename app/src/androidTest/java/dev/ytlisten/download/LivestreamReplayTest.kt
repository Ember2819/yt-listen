package dev.ytlisten.download

import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.ytlisten.extract.ResolvedStream
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Replays that carry the picture, through Android's own media framework and the player. Two seconds of a made-up one. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class LivestreamReplayTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun media(name: String) = checkNotNull(javaClass.getResourceAsStream("/media/$name")).use { it.readBytes() }

    @Test fun aDownloadBecomesAnOrdinaryAudioFile() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(media(chain.request().url.pathSegments.last()).toResponseBody()).build()
        }.build()
        val part = File(context.cacheDir, "replay.part")
        val stream = ResolvedStream("https://x.test/livestream.m3u8", "audio/mp4", "m4a", 0, -1, emptyMap(), "X", "X", isHls = true)
        val extractor = MediaExtractor()
        try {
            HlsDownloader(client = client).download(stream, part, File(part.path + ".json")) {}
            assertEquals("ftyp", part.readBytes().copyOfRange(4, 8).decodeToString())
            extractor.setDataSource(part.path)
            assertEquals(1, extractor.trackCount)
            val format = extractor.getTrackFormat(0)
            assertEquals("audio/mp4a-latm", format.getString(MediaFormat.KEY_MIME))
            assertEquals(48_000, format.getInteger(MediaFormat.KEY_SAMPLE_RATE))
            assertTrue("${format.getLong(MediaFormat.KEY_DURATION)}", format.getLong(MediaFormat.KEY_DURATION) in 1_900_000L..2_150_000L)
            extractor.selectTrack(0)
            extractor.seekTo(1_000_000, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            assertTrue("${extractor.sampleTime}", extractor.sampleTime in 950_000L..1_050_000L)
        } finally {
            extractor.release()
            part.delete()
        }
    }

    @Test fun thePlayerPlaysTheSoundWithoutThePicture() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ready = CountDownLatch(1)
        var error: PlaybackException? = null
        lateinit var player: ExoPlayer
        instrumentation.runOnMainSync {
            player = ExoPlayer.Builder(context).build()
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
            player.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_READY) ready.countDown() }
                override fun onPlayerError(e: PlaybackException) { error = e; ready.countDown() }
            })
            player.setMediaSource(HlsMediaSource.Factory(DataSource.Factory { Fixture() }).createMediaSource(MediaItem.fromUri("https://x.test/livestream.m3u8")))
            player.prepare()
        }
        try {
            assertTrue("not ready in time", ready.await(30, TimeUnit.SECONDS))
            instrumentation.runOnMainSync {
                assertNull(error)
                assertTrue(player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO))
                assertTrue(!player.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO))
                assertTrue("${player.duration}", player.duration in 1_900..2_150)
            }
        } finally {
            instrumentation.runOnMainSync { player.release() }
        }
    }

    private inner class Fixture : DataSource {
        private lateinit var bytes: ByteArrayDataSource
        override fun addTransferListener(transferListener: TransferListener) = Unit
        override fun open(dataSpec: DataSpec): Long {
            bytes = ByteArrayDataSource(media(checkNotNull(dataSpec.uri.lastPathSegment)))
            return bytes.open(dataSpec)
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int) = bytes.read(buffer, offset, length)
        override fun getUri(): Uri? = bytes.uri
        override fun close() = bytes.close()
    }
}
