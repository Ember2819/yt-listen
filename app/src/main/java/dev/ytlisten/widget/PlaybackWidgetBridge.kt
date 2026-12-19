package dev.ytlisten.widget

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Player

/**
 * Lives in the playback service and forwards what the widget shows (current track, play state, position, what's
 * next, shuffle) to [ListenWidgets] on every relevant player event.
 *
 * While a track plays it also redraws the widget each time the position line has moved on a step (see
 * [WidgetModel.tickIntervalMs]); the elapsed time beside it counts by itself in the launcher. Those redraws pause
 * while the screen is off and when no widget is placed. Everything here runs on the player's (main) thread.
 */
class PlaybackWidgetBridge(context: Context, private val player: Player) : Player.Listener {
    private val app = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val power: PowerManager? = app.getSystemService(PowerManager::class.java)
    private val tick = Runnable { onTick() }
    /** Whether a track has been shown since the service started (an empty queue only counts after that). */
    private var shownTrack = false
    private var released = false

    init {
        player.addListener(this)
        publish()
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (events.containsAny(
                Player.EVENT_MEDIA_ITEM_TRANSITION,
                Player.EVENT_MEDIA_METADATA_CHANGED,
                Player.EVENT_TIMELINE_CHANGED,
                Player.EVENT_PLAY_WHEN_READY_CHANGED,
                Player.EVENT_PLAYBACK_STATE_CHANGED,
                Player.EVENT_IS_PLAYING_CHANGED,
                Player.EVENT_POSITION_DISCONTINUITY,
                Player.EVENT_PLAYBACK_PARAMETERS_CHANGED,
                Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                Player.EVENT_REPEAT_MODE_CHANGED,
            )
        ) publish()
    }

    /** Call from the service's onDestroy, before the player is released: leaves the widget paused on the last track. */
    fun release() {
        released = true
        handler.removeCallbacks(tick)
        player.removeListener(this)
        val state = snapshot()
        if (state.track != null || shownTrack) ListenWidgets.publish(app, state.stopped())
    }

    private fun publish() {
        if (released) return
        val state = snapshot()
        schedule(state)
        // A just-started service has an empty queue until it restores the last one; don't flash
        // "Nothing playing" over the saved track meanwhile.
        if (state.track == null && !shownTrack) return
        if (state.track != null) shownTrack = true
        ListenWidgets.publish(app, state)
    }

    /** Plans the next position redraw, if the track is playing; any earlier plan is dropped. */
    private fun schedule(state: WidgetState) {
        handler.removeCallbacks(tick)
        val interval = WidgetModel.tickIntervalMs(state.progress) ?: return
        handler.postDelayed(tick, interval)
    }

    private fun onTick() {
        if (released) return
        when {
            // Nobody can see the widget: look again shortly, so it's current soon after the screen comes on.
            power?.isInteractive == false -> handler.postDelayed(tick, SCREEN_OFF_CHECK_MS)
            !ListenWidgets.hasWidgets(app) -> handler.postDelayed(tick, NO_WIDGET_CHECK_MS)
            else -> publish()
        }
    }

    private fun snapshot(): WidgetState {
        val item = player.currentMediaItem ?: return WidgetState.EMPTY
        val md = item.mediaMetadata
        val track = WidgetTrack(
            mediaId = item.mediaId,
            title = (md.title ?: md.displayTitle ?: player.mediaMetadata.title)?.toString().orEmpty(),
            artist = (md.artist ?: md.subtitle ?: player.mediaMetadata.artist)?.toString().orEmpty(),
            artworkUri = (md.artworkUri ?: player.mediaMetadata.artworkUri)?.toString(),
        )
        // A restored queue's track has no duration until the player prepares it (on play), and none while it
        // buffers again; the widget showed it before, so keep its position line up meanwhile.
        val duration = when {
            player.isCurrentMediaItemLive -> null
            player.duration != C.TIME_UNSET && player.duration > 0L -> player.duration
            else -> ListenWidgets.rememberedDurationMs(app, item.mediaId)
        }
        val progress = if (duration != null) {
            WidgetProgress(
                positionMs = player.currentPosition.coerceIn(0L, duration),
                durationMs = duration,
                sampledAt = SystemClock.elapsedRealtime(),
                advancing = player.isPlaying,
                speed = player.playbackParameters.speed,
            )
        } else {
            null
        }
        val nextIndex = player.nextMediaItemIndex
        val upNext = if (nextIndex != C.INDEX_UNSET && nextIndex < player.mediaItemCount) {
            player.getMediaItemAt(nextIndex).mediaMetadata.title?.toString()?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        return WidgetState(
            track = track,
            playing = WidgetModel.showsPause(player.playWhenReady, player.playbackState),
            sounding = player.isPlaying,
            progress = progress,
            upNext = upNext,
            shuffle = player.shuffleModeEnabled,
        )
    }

    private companion object {
        const val SCREEN_OFF_CHECK_MS = 2_000L
        const val NO_WIDGET_CHECK_MS = 15_000L
    }
}
