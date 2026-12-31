package dev.ytlisten.playback

import android.net.Uri
import android.os.SystemClock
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
import dev.ytlisten.core.behindLiveMs
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** A made-up livestream that moves on by a second every second and can be gone back in for two minutes. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class LivePlaybackTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val startedAt = SystemClock.elapsedRealtime()
    private val scope = MainScope()
    @Volatile private var ended = false
    private var error: PlaybackException? = null
    private lateinit var player: ExoPlayer
    private lateinit var live: LivePlayback

    @After fun release() {
        scope.cancel()
        onMain { player.release() }
    }

    @Test fun startsLiveAndReturnsToTheSameMomentAfterLoadingAgain() {
        start()
        waitUntil("playing live") { player.isPlaying && player.isCurrentMediaItemLive }
        onMain {
            assertTrue("${player.duration}", player.duration in 110_000..125_000)
            assertEquals(0L, behindLiveMs(player.currentPosition, player.duration))
            player.seekTo(player.duration - 60_000)
        }
        waitUntil("playing a minute behind") { player.isPlaying && behind() in 55_000..66_000 }

        onMain {
            live.leave()
            player.stop()
            player.prepare()
        }
        waitUntil("back where it was") { player.isPlaying && behind() in 58_000..75_000 }
        onMain { assertNull(error) }
    }

    @Test fun aLongPauseUnloadsItButKeepsThePlace() {
        start(pauseMs = 1_000)
        waitUntil("playing live") { player.isPlaying && player.isCurrentMediaItemLive }
        onMain { player.seekTo(player.duration - 60_000) }
        waitUntil("playing a minute behind") { player.isPlaying && behind() in 55_000..66_000 }
        onMain { player.pause() }
        waitUntil("unloaded") { player.playbackState == Player.STATE_IDLE }
        onMain {
            player.prepare()
            player.play()
        }
        waitUntil("back where it was") { player.isPlaying && behind() in 58_000..80_000 }
    }

    @Test fun aStreamThatEndedGoesOnInItsRecording() {
        start()
        waitUntil("playing live") { player.isPlaying && player.isCurrentMediaItemLive }
        onMain { player.seekTo(player.duration - 60_000) }
        waitUntil("playing a minute behind") { player.isPlaying && behind() in 55_000..66_000 }
        ended = true
        onMain {
            live.leave()
            player.stop()
            player.prepare()
        }
        waitUntil("in the recording") { player.isPlaying && !player.isCurrentMediaItemLive && behind() in 50_000..75_000 }
        onMain { assertTrue("${player.duration}", player.duration >= 600_000) }
    }

    @Test fun speedGoesBackToNormalOnceItHasCaughtUp() {
        start()
        onMain { player.setPlaybackSpeed(3f) }
        waitUntil("caught up") { player.isCurrentMediaItemLive && player.playbackParameters.speed == 1f }
        waitUntil("playing on") { player.isPlaying }
    }

    private fun behind() = player.duration - player.currentPosition

    private fun start(pauseMs: Long = 600_000) = onMain {
        player = ExoPlayer.Builder(instrumentation.targetContext).build()
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
        live = LivePlayback(player, scope, pauseMs)
        player.addListener(live)
        player.addListener(object : Player.Listener {
            override fun onPlayerError(e: PlaybackException) { error = e }
        })
        player.setMediaSource(HlsMediaSource.Factory(DataSource.Factory { Stream() }).createMediaSource(MediaItem.fromUri("https://live.test/live.m3u8")))
        player.prepare()
        player.play()
    }

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 40_000
        var met = false
        while (!met) {
            onMain { met = condition() }
            if (met) return
            var state = ""
            if (SystemClock.elapsedRealtime() > deadline) {
                onMain { state = "state=${player.playbackState} position=${player.currentPosition} duration=${player.duration} live=${player.isCurrentMediaItemLive} error=$error" }
                throw AssertionError("Never got to: $what ($state)")
            }
            Thread.sleep(100)
        }
    }

    /** It has been on for ten minutes when a test starts. */
    private fun playlist() = buildString {
        val now = 600 + ((SystemClock.elapsedRealtime() - startedAt) / 1000).toInt()
        val first = if (ended) 0 else now - 120
        append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:$first\n#EXT-X-DISCONTINUITY-SEQUENCE:$first\n")
        for (segment in first until now) append("#EXT-X-DISCONTINUITY\n#EXTINF:1.0,\nlivestream${segment % 2}.ts\n")
        if (ended) append("#EXT-X-ENDLIST\n")
    }

    private inner class Stream : DataSource {
        private lateinit var bytes: ByteArrayDataSource
        override fun addTransferListener(transferListener: TransferListener) = Unit
        override fun open(dataSpec: DataSpec): Long {
            val name = checkNotNull(dataSpec.uri.lastPathSegment)
            val data = if (name.endsWith(".m3u8")) playlist().toByteArray()
            else checkNotNull(LivePlaybackTest::class.java.getResourceAsStream("/media/$name")).use { it.readBytes() }
            bytes = ByteArrayDataSource(data)
            return bytes.open(dataSpec)
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int) = bytes.read(buffer, offset, length)
        override fun getUri(): Uri? = bytes.uri
        override fun close() = bytes.close()
    }
}
