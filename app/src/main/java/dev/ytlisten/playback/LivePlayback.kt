package dev.ytlisten.playback

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import dev.ytlisten.core.LIVE_EDGE_MS
import dev.ytlisten.core.behindLiveMs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Zero leaves the start to the player: that is the beginning of a recording, but the latest moment of a livestream. */
internal fun startPosition(savedMs: Long): Long = if (savedMs > 0) savedMs else C.TIME_UNSET

/** What a livestream needs from the player that a recording doesn't. Add it as a listener to [player]. */
@OptIn(UnstableApi::class)
internal class LivePlayback(
    private val player: Player,
    private val scope: CoroutineScope,
    /** Its playlist is fetched again every few seconds for as long as a livestream is loaded, playing or not. */
    private val pauseMs: Long = 10 * 60_000L,
) : Player.Listener {
    /** The moment in a livestream to go on from once it has been loaded again. It is further back by then. */
    private class Place(val occurrence: Long, val playlist: Any?, behindMs: Long) {
        private val moment = SystemClock.elapsedRealtime() - behindMs
        val behindMs get() = SystemClock.elapsedRealtime() - moment
    }

    private var place: Place? = null
    private var pause: Job? = null

    /**
     * Call before loading a livestream again. Positions in one count from however far back it went when it was loaded,
     * so keeping the current one would end up somewhere else, or nowhere.
     */
    fun leave() {
        val item = player.currentMediaItem ?: return
        if (!player.isCurrentMediaItemLive) return
        // After an attempt that never got as far as loading, the place is still the one from before it.
        if (place?.occurrence != item.queueOccurrence && player.duration != C.TIME_UNSET) {
            place = Place(item.queueOccurrence, player.currentManifest, player.duration - player.currentPosition)
        }
        player.seekToDefaultPosition()
    }

    override fun onTimelineChanged(timeline: Timeline, reason: Int) {
        val left = place ?: return
        if (player.currentMediaItem?.queueOccurrence != left.occurrence) {
            place = null
            return
        }
        // Loading again starts by going over what was there before, which looks just like the stream itself.
        val loaded = player.playbackState != Player.STATE_IDLE && player.duration != C.TIME_UNSET &&
            player.currentManifest !== left.playlist &&
            !player.currentTimeline.getWindow(player.currentMediaItemIndex, Timeline.Window()).isPlaceholder
        if (!loaded) return
        place = null
        val behind = left.behindMs
        when {
            // The stream has ended in the meantime. Its recording runs up to where the stream did.
            !player.isCurrentMediaItemLive -> player.seekTo((player.duration - behind).coerceAtLeast(0))
            // It only goes back so far.
            behind > LIVE_EDGE_MS && behind < player.duration -> player.seekTo(player.duration - behind)
        }
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        pause?.cancel()
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        pause?.cancel()
        if (playWhenReady || !player.isCurrentMediaItemLive) return
        pause = scope.launch {
            delay(pauseMs)
            leave()
            player.stop()
        }
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        // Sped up, a livestream runs out as soon as it has caught up, over and over.
        if (playbackState == Player.STATE_BUFFERING && player.isCurrentMediaItemLive && player.playbackParameters.speed > 1f &&
            player.duration != C.TIME_UNSET && behindLiveMs(player.currentPosition, player.duration) == 0L
        ) {
            player.setPlaybackSpeed(1f)
        }
    }
}
