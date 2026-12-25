package dev.ytlisten.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.format.DateUtils
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.IdRes
import androidx.annotation.RequiresApi
import dev.ytlisten.ListenActivity
import dev.ytlisten.R

/**
 * Builds the widget's RemoteViews for a [WidgetState].
 *
 * Every layout carries the same view ids for what it shows; a layout without one of them (the compact one has no
 * title, only the full one has times) simply ignores the calls for it.
 */
internal object WidgetRenderer {

    /** Android 12+: every layout at once; the launcher picks one as the widget is resized, without asking us. */
    @RequiresApi(Build.VERSION_CODES.S)
    fun responsive(context: Context, state: WidgetState, art: WidgetArtwork?): RemoteViews =
        RemoteViews(WidgetSize.entries.associate { SizeF(it.minWidthDp, it.minHeightDp) to views(context, state, art, it) })

    /** Android 8–11: the one layout that suits this widget's current size. */
    fun forOptions(context: Context, options: Bundle?, state: WidgetState, art: WidgetArtwork?): RemoteViews =
        views(context, state, art, sizeFromOptions(context, options))

    fun sizeFromOptions(context: Context, options: Bundle?): WidgetSize {
        if (options == null) return WidgetSize.WIDE
        val minW = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
        val maxW = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH)
        val minH = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT)
        val maxH = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)
        if (maxW <= 0 && minW <= 0) return WidgetSize.WIDE
        // Launchers report portrait as min width x max height and landscape as max width x min height.
        val landscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val w = if (landscape) maxW.takeIf { it > 0 } ?: minW else minW.takeIf { it > 0 } ?: maxW
        val h = if (landscape) minH.takeIf { it > 0 } ?: maxH else maxH.takeIf { it > 0 } ?: minH
        return WidgetSize.bestFit(w.toFloat(), h.toFloat())
    }

    private fun layoutFor(size: WidgetSize) = when (size) {
        WidgetSize.COMPACT -> R.layout.widget_compact
        WidgetSize.MEDIUM -> R.layout.widget_medium
        WidgetSize.WIDE -> R.layout.widget_wide
        WidgetSize.STACK -> R.layout.widget_stack
        WidgetSize.FULL -> R.layout.widget_full
    }

    /** Android 12+ shows the 2x2 size as a poster, its artwork filling the top (layout-v31/widget_stack). */
    private fun isPoster(size: WidgetSize) = size == WidgetSize.STACK && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    fun views(context: Context, state: WidgetState, art: WidgetArtwork?, size: WidgetSize): RemoteViews {
        val views = RemoteViews(context.packageName, layoutFor(size))
        val track = state.track
        val poster = isPoster(size)
        val now = SystemClock.elapsedRealtime()

        // Track.
        val title = track?.title?.takeIf { it.isNotBlank() }
            ?: if (track == null) context.getString(R.string.widget_nothing_playing) else context.getString(R.string.app_name)
        val subtitle = when {
            track == null -> context.getString(R.string.widget_tap_to_open)
            else -> track.artist
        }
        views.setTextViewText(R.id.widget_title, title)
        views.setTextViewText(R.id.widget_artist, subtitle)
        val upNext = state.upNext?.takeIf { track != null && it.isNotBlank() }
        views.setViewVisibility(R.id.widget_up_next, if (upNext != null) View.VISIBLE else View.GONE)
        if (upNext != null) views.setTextViewText(R.id.widget_up_next, context.getString(R.string.widget_up_next, upNext))

        // Artwork, and its colour for the dither glow, the play disc, the position line and the meter.
        val shownArt = art?.takeIf { track != null && it.key == track.artKey }
        if (shownArt != null) {
            views.setImageViewBitmap(R.id.widget_art, shownArt.bitmap)
        } else {
            views.setImageViewResource(R.id.widget_art, if (poster) R.drawable.widget_poster_placeholder else R.drawable.widget_art_placeholder)
        }
        val hue = shownArt?.hue
        val tone = Tone(
            light = hue?.let { WidgetModel.tone(it, dark = false) } ?: WidgetModel.ACCENT_LIGHT,
            dark = hue?.let { WidgetModel.tone(it, dark = true) } ?: WidgetModel.ACCENT_DARK,
        )
        tint(context, views, R.id.widget_halo, tone)
        tint(context, views, R.id.widget_play_disc, tone)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val light = ColorStateList.valueOf(tone.light)
            val dark = ColorStateList.valueOf(tone.dark)
            views.setColorStateList(R.id.widget_progress, "setProgressTintList", light, dark)
            views.setColorStateList(R.id.widget_eq, "setIndeterminateTintList", light, dark)
        }

        // The meter runs by itself in the launcher while it's shown: only while sound is coming out.
        views.setViewVisibility(R.id.widget_eq, if (track != null && state.sounding) View.VISIBLE else View.GONE)

        bindProgress(views, state.progress?.takeIf { track != null }, now)

        // Play/pause shows what pressing it will do, and sends exactly that, so a stale icon can't invert it.
        val playing = state.playing && track != null
        views.setImageViewResource(R.id.widget_play_icon, if (playing) R.drawable.widget_ic_pause else R.drawable.widget_ic_play)
        views.setContentDescription(
            R.id.widget_play,
            context.getString(if (playing) R.string.widget_pause else R.string.widget_play),
        )
        views.setOnClickPendingIntent(
            R.id.widget_play,
            when {
                playing -> command(context, ListenWidgetProvider.ACTION_PAUSE)
                // Nothing has ever played: there's nothing to resume, so open the app instead.
                track == null -> openApp(context, player = false)
                else -> command(context, ListenWidgetProvider.ACTION_PLAY)
            },
        )
        views.setOnClickPendingIntent(R.id.widget_prev, command(context, ListenWidgetProvider.ACTION_PREVIOUS))
        views.setOnClickPendingIntent(R.id.widget_next, command(context, ListenWidgetProvider.ACTION_NEXT))

        // Favourite: only for tracks in the library. Sends the value it shows the opposite of, like play/pause.
        val favorite = state.favorite?.takeIf { track != null }
        if (track == null || favorite == null) {
            views.setViewVisibility(R.id.widget_favorite, if (poster) View.GONE else View.INVISIBLE)
        } else {
            views.setViewVisibility(R.id.widget_favorite, View.VISIBLE)
            views.setImageViewResource(R.id.widget_favorite, if (favorite) R.drawable.widget_ic_heart_filled else R.drawable.widget_ic_heart)
            tint(context, views, R.id.widget_favorite, tone.takeIf { favorite })
            views.setContentDescription(
                R.id.widget_favorite,
                context.getString(if (favorite) R.string.widget_favourite_remove else R.string.widget_favourite_add),
            )
            views.setOnClickPendingIntent(
                R.id.widget_favorite,
                command(context, ListenWidgetProvider.ACTION_FAVORITE) {
                    putExtra(ListenWidgetProvider.EXTRA_MEDIA_ID, track.mediaId)
                    putExtra(ListenWidgetProvider.EXTRA_ENABLED, !favorite)
                },
            )
        }

        // Shuffle.
        if (track == null) {
            views.setViewVisibility(R.id.widget_shuffle, View.INVISIBLE)
        } else {
            views.setViewVisibility(R.id.widget_shuffle, View.VISIBLE)
            views.setImageViewResource(R.id.widget_shuffle, if (state.shuffle) R.drawable.widget_ic_shuffle_on else R.drawable.widget_ic_shuffle)
            tint(context, views, R.id.widget_shuffle, tone.takeIf { state.shuffle })
            views.setContentDescription(
                R.id.widget_shuffle,
                context.getString(if (state.shuffle) R.string.widget_shuffle_off else R.string.widget_shuffle_on),
            )
            views.setOnClickPendingIntent(
                R.id.widget_shuffle,
                command(context, ListenWidgetProvider.ACTION_SHUFFLE) {
                    putExtra(ListenWidgetProvider.EXTRA_ENABLED, !state.shuffle)
                },
            )
        }

        // Anywhere else opens Now playing (or just the app, with nothing to show there).
        views.setOnClickPendingIntent(android.R.id.background, openApp(context, player = track != null))
        return views
    }

    /** The position line and, where the layout has them, the elapsed and total times. */
    private fun bindProgress(views: RemoteViews, progress: WidgetProgress?, now: Long) {
        if (progress == null) {
            views.setViewVisibility(R.id.widget_progress, View.INVISIBLE)
            views.setViewVisibility(R.id.widget_times, View.INVISIBLE)
            views.setChronometer(R.id.widget_clock, now, null, false)
            return
        }
        views.setViewVisibility(R.id.widget_progress, View.VISIBLE)
        views.setProgressBar(R.id.widget_progress, 1000, progress.permille(now), false)
        views.setViewVisibility(R.id.widget_times, View.VISIBLE)
        views.setTextViewText(R.id.widget_duration, clock(progress.durationMs))
        if (progress.countsAlone) {
            // The launcher counts on from here; no updates needed until something changes.
            views.setChronometer(R.id.widget_clock, progress.clockBase, null, true)
            views.setViewVisibility(R.id.widget_clock, View.VISIBLE)
            views.setViewVisibility(R.id.widget_elapsed, View.GONE)
        } else {
            // A stopped Chronometer shows "now minus base" whenever it's redrawn, which drifts; use plain text.
            views.setChronometer(R.id.widget_clock, now, null, false)
            views.setViewVisibility(R.id.widget_clock, View.GONE)
            views.setViewVisibility(R.id.widget_elapsed, View.VISIBLE)
            views.setTextViewText(R.id.widget_elapsed, clock(progress.positionAt(now)))
        }
    }

    /** Formats like a [android.widget.Chronometer] does (MM:SS, H:MM:SS), so both read the same. */
    private fun clock(ms: Long): String = DateUtils.formatElapsedTime(ms.coerceAtLeast(0L) / 1000L)

    private class Tone(val light: Int, val dark: Int)

    /** Tints an ImageView's source with [tone], or clears the tint when [tone] is null. */
    private fun tint(context: Context, views: RemoteViews, @IdRes id: Int, tone: Tone?) {
        // A transparent SRC_ATOP filter leaves the image as it is.
        val light = tone?.light ?: 0
        val dark = tone?.dark ?: 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            views.setColorInt(id, "setColorFilter", light, dark)
        } else {
            views.setInt(id, "setColorFilter", if (isNight(context)) dark else light)
        }
    }

    private fun isNight(context: Context) =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private fun command(context: Context, action: String, extras: Intent.() -> Unit = {}): PendingIntent = PendingIntent.getBroadcast(
        context,
        action.hashCode(),
        Intent(context, ListenWidgetProvider::class.java).setAction(action).apply(extras),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /**
     * Brings Listen to the front as the launcher icon would, keeping whatever screen was open; with [player], also
     * opens Now playing. (ListenActivity is single-task, so a running Listen gets that request in onNewIntent.)
     */
    private fun openApp(context: Context, player: Boolean): PendingIntent {
        val intent = Intent(context, ListenActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (player) {
            intent.setAction(ListenActivity.ACTION_OPEN_PLAYER)
        } else {
            intent.setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }
        return PendingIntent.getActivity(
            context,
            if (player) REQUEST_OPEN_PLAYER else REQUEST_OPEN,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private const val REQUEST_OPEN = 0x5157
    private const val REQUEST_OPEN_PLAYER = 0x5158
}
