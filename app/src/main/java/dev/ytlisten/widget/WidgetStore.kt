package dev.ytlisten.widget

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Log
import androidx.core.content.edit
import java.io.File

/**
 * Remembers what the widget last showed, and its artwork, so it can be redrawn (after a reboot, an app update
 * or the app being stopped) without the playback service or the network.
 */
internal class WidgetStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val artFile by lazy { File(File(context.noBackupFilesDir, "widget"), "art.png") }

    /** The last persisted state, also available to the player without reading preferences on its thread. */
    @Volatile var saved: WidgetState = load()
        private set

    /**
     * The saved state, always stopped (nothing plays after a restart until asked to). Its position is -1 when
     * none was saved: the process ended while the track played.
     */
    private fun load(): WidgetState {
        val id = prefs.getString(K_ID, null) ?: return WidgetState.EMPTY
        val duration = prefs.getLong(K_DURATION, 0L)
        return WidgetState(
            track = WidgetTrack(
                mediaId = id,
                title = prefs.getString(K_TITLE, null).orEmpty(),
                artist = prefs.getString(K_ARTIST, null).orEmpty(),
                artworkUri = prefs.getString(K_ART_URI, null),
            ),
            playing = false,
            progress = if (duration > 0L) {
                val position = if (prefs.contains(K_POSITION)) prefs.getLong(K_POSITION, 0L).coerceIn(0L, duration) else -1L
                WidgetProgress(position, duration, sampledAt = 0L, advancing = false)
            } else {
                null
            },
            upNext = prefs.getString(K_UP_NEXT, null),
            shuffle = prefs.getBoolean(K_SHUFFLE, false),
            favorite = when (prefs.getInt(K_FAVORITE, FAVORITE_UNKNOWN)) {
                1 -> true
                0 -> false
                else -> null
            },
        )
    }

    /** The saved track's duration, if the saved state is [mediaId]'s and has one. */
    fun durationOf(mediaId: String): Long? = saved.takeIf { it.track?.mediaId == mediaId }?.progress?.durationMs

    fun save(state: WidgetState) {
        val stored = storedForm(state)
        if (stored == saved) return
        val t = stored.track
        prefs.edit {
            if (t == null) {
                remove(K_ID); remove(K_TITLE); remove(K_ARTIST); remove(K_ART_URI)
            } else {
                putString(K_ID, t.mediaId)
                putString(K_TITLE, t.title)
                putString(K_ARTIST, t.artist)
                putString(K_ART_URI, t.storedArtworkUri)
            }
            val p = stored.progress
            if (p == null) {
                remove(K_DURATION); remove(K_POSITION)
            } else {
                putLong(K_DURATION, p.durationMs)
                if (p.positionMs >= 0L) putLong(K_POSITION, p.positionMs) else remove(K_POSITION)
            }
            if (stored.upNext != null) putString(K_UP_NEXT, stored.upNext) else remove(K_UP_NEXT)
            putBoolean(K_SHUFFLE, stored.shuffle)
            putInt(K_FAVORITE, when (stored.favorite) { true -> 1; false -> 0; null -> FAVORITE_UNKNOWN })
            remove(K_PLAYING_OLD)
        }
        saved = stored
    }

    /** The saved artwork, if it was saved for [key] in the current format. */
    @Synchronized fun loadArt(key: String): WidgetArtwork? {
        if (prefs.getString(K_ART_KEY, null) != artKey(key) || !artFile.exists()) return null
        val bitmap = runCatching { BitmapFactory.decodeFile(artFile.path) }.getOrNull() ?: return null
        val hue = if (prefs.contains(K_ART_HUE)) prefs.getInt(K_ART_HUE, 0) else null
        return WidgetArtwork(key, bitmap, hue)
    }

    @Synchronized fun saveArt(art: WidgetArtwork) {
        try {
            // Forget the old key first, so a half-written file is never taken for the old track's art.
            prefs.edit { remove(K_ART_KEY) }
            artFile.parentFile?.mkdirs()
            val tmp = File(artFile.parentFile, "art.tmp")
            tmp.outputStream().use { art.bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            if (!tmp.renameTo(artFile)) {
                tmp.copyTo(artFile, overwrite = true)
                tmp.delete()
            }
            prefs.edit {
                putString(K_ART_KEY, artKey(art.key))
                if (art.hue != null) putInt(K_ART_HUE, art.hue) else remove(K_ART_HUE)
            }
        } catch (e: Exception) {
            Log.w("ListenWidget", "Couldn't save widget artwork: ${e.message}")
        }
    }

    internal companion object {
        const val PREFS = "listen_widget"
        const val K_ID = "id"
        const val K_TITLE = "title"
        const val K_ARTIST = "artist"
        const val K_ART_URI = "art_uri"
        /** Written by earlier versions; the state is now always loaded stopped. */
        const val K_PLAYING_OLD = "playing"
        const val K_DURATION = "duration"
        const val K_POSITION = "position"
        const val K_UP_NEXT = "up_next"
        const val K_SHUFFLE = "shuffle"
        const val K_FAVORITE = "favorite"
        const val FAVORITE_UNKNOWN = -1
        const val K_ART_KEY = "art_key"
        const val K_ART_HUE = "art_hue"

        /**
         * Saved artwork is cut for the Android version it was made on (rounded below Android 12, square and
         * larger from 12). The format is part of the key, so artwork saved by an older version is made again.
         */
        private const val ART_FORMAT = 2
        fun artKey(key: String) = "$ART_FORMAT|$key"

        /**
         * The part of [state] worth keeping. A moving position changes every tick, so while playing it's left
         * out ([WidgetProgress.positionMs] -1: forget the old one, as it may belong to another track); it's
         * written whenever playback stops or pauses.
         */
        fun storedForm(state: WidgetState): WidgetState {
            val p = state.progress
            return state.copy(
                track = state.track?.let { it.copy(artworkUri = it.storedArtworkUri, localArtwork = null) },
                playing = false,
                sounding = false,
                progress = p?.copy(positionMs = if (p.advancing) -1L else p.positionMs, sampledAt = 0L, advancing = false, speed = 1f),
                upNextId = null,
            )
        }
    }
}
