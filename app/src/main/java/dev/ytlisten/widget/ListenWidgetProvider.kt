package dev.ytlisten.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import dev.ytlisten.data.Engine
import dev.ytlisten.playback.PlaybackService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** The Listen home screen widget. Drawing lives in [ListenWidgets]; this receives the system's and the buttons' broadcasts. */
class ListenWidgetProvider : AppWidgetProvider() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action.orEmpty()
        when (action) {
            ACTION_PLAY, ACTION_PAUSE, ACTION_NEXT, ACTION_PREVIOUS, ACTION_SHUFFLE, ACTION_FAVORITE -> {
                val pending = goAsync()
                val app = context.applicationContext
                ListenWidgets.scope.launch {
                    try {
                        WidgetCommands.run(app, intent)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        Log.w(TAG, "Widget command $action failed", e)
                    } finally {
                        pending.finish()
                    }
                }
            }
            else -> super.onReceive(context, intent)
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) = refresh(context)

    override fun onDeleted(context: Context, appWidgetIds: IntArray) = ListenWidgets.onPlacementsChanged(context)

    /** Before Android 12 the layout is chosen by size here; from 12 on the launcher switches by itself. */
    override fun onAppWidgetOptionsChanged(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle) =
        refresh(context)

    private fun refresh(context: Context) {
        val pending = goAsync()
        ListenWidgets.refresh(context) { pending.finish() }
    }

    companion object {
        private const val TAG = "ListenWidget"
        const val ACTION_PLAY = "dev.ytlisten.widget.PLAY"
        const val ACTION_PAUSE = "dev.ytlisten.widget.PAUSE"
        const val ACTION_NEXT = "dev.ytlisten.widget.NEXT"
        const val ACTION_PREVIOUS = "dev.ytlisten.widget.PREVIOUS"
        /** Sets shuffle to [EXTRA_ENABLED]. */
        const val ACTION_SHUFFLE = "dev.ytlisten.widget.SHUFFLE"
        /** Sets whether the library track [EXTRA_MEDIA_ID] is a favourite to [EXTRA_ENABLED]. */
        const val ACTION_FAVORITE = "dev.ytlisten.widget.FAVORITE"
        const val EXTRA_MEDIA_ID = "dev.ytlisten.widget.extra.MEDIA_ID"
        const val EXTRA_ENABLED = "dev.ytlisten.widget.extra.ENABLED"
    }
}

/**
 * Carries out one button press. Playback buttons go to the playback service through a short-lived
 * [MediaController]: connecting starts the service if it isn't running; it then restores the last queue, so play
 * and skip work after a stop or restart too. Favourite goes straight to the library. Either way the widget
 * redraws from what changed (the player's events, the library), not from here.
 *
 * Toggles carry the value to set rather than "flip", so a press on a widget that hadn't caught up yet can't
 * undo what it meant to do.
 */
internal object WidgetCommands {
    /** Long enough to connect, wait for a restored queue and keep the session bound while playback starts. */
    private const val TIMEOUT_MS = 8_000L
    private const val QUEUE_WAIT_MS = 2_000L
    private const val HOLD_MS = 1_500L

    suspend fun run(context: Context, intent: Intent) {
        val action = intent.action.orEmpty()
        if (action == ListenWidgetProvider.ACTION_FAVORITE) {
            val id = intent.getStringExtra(ListenWidgetProvider.EXTRA_MEDIA_ID) ?: return
            if (!intent.hasExtra(ListenWidgetProvider.EXTRA_ENABLED)) return
            // Only changes tracks in the library; for anything else it's a no-op.
            Engine.get(context).library.setFavorite(id, intent.getBooleanExtra(ListenWidgetProvider.EXTRA_ENABLED, false))
            return
        }
        if (action == ListenWidgetProvider.ACTION_SHUFFLE && !intent.hasExtra(ListenWidgetProvider.EXTRA_ENABLED)) return
        control(context, action, intent.getBooleanExtra(ListenWidgetProvider.EXTRA_ENABLED, false))
    }

    @OptIn(UnstableApi::class)
    private suspend fun control(context: Context, action: String, enabled: Boolean) = withContext(Dispatchers.Main) {
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        try {
            withTimeout(TIMEOUT_MS) {
                val controller = future.await()
                if (action != ListenWidgetProvider.ACTION_PAUSE) awaitQueue(controller)
                when (action) {
                    ListenWidgetProvider.ACTION_PLAY -> {
                        if (controller.mediaItemCount > 0) {
                            if (controller.playbackState == Player.STATE_IDLE) controller.prepare()
                            if (controller.playbackState == Player.STATE_ENDED) controller.seekToDefaultPosition(0)
                        }
                        // With an empty queue this still asks the session to resume the last one.
                        controller.play()
                    }
                    ListenWidgetProvider.ACTION_PAUSE -> controller.pause()
                    ListenWidgetProvider.ACTION_NEXT -> if (controller.mediaItemCount > 0) controller.seekToNext()
                    ListenWidgetProvider.ACTION_PREVIOUS -> if (controller.mediaItemCount > 0) controller.seekToPrevious()
                    // Setting the same value again would reshuffle the queue, so only set a change.
                    ListenWidgetProvider.ACTION_SHUFFLE ->
                        if (controller.mediaItemCount > 0 && controller.shuffleModeEnabled != enabled) controller.shuffleModeEnabled = enabled
                }
                // Stay bound for a moment: unbinding at once can let a freshly started service stop again
                // before it has moved playback into the foreground.
                delay(HOLD_MS)
            }
        } finally {
            MediaController.releaseFuture(future)
        }
    }

    /** A just-started service restores its last queue asynchronously: give it a moment. */
    private suspend fun awaitQueue(controller: MediaController) {
        withTimeoutOrNull(QUEUE_WAIT_MS) {
            while (controller.mediaItemCount == 0) delay(50)
        }
    }
}
