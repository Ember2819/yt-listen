package dev.ytlisten.playback

import android.os.Bundle
import android.provider.MediaStore
import dev.ytlisten.data.PlaylistEntity
import dev.ytlisten.data.SearchableTrack
import java.text.Normalizer

/** A play-from-search request searches the listener's library, without forwarding speech to a network service. */
internal class PlaybackSearch(
    query: String,
    title: String? = null,
    artist: String? = null,
    playlist: String? = null,
) {
    private val text = query.words()
    private val song = title.orEmpty().words()
    private val performer = artist.orEmpty().words()
    private val list = playlist.orEmpty().words()
    val resume = query.isBlank() && title.isNullOrBlank() && artist.isNullOrBlank() && playlist.isNullOrBlank()
    val playlistOnly = !playlist.isNullOrBlank()

    fun playlistId(playlists: List<PlaylistEntity>): Long? {
        if (!playlistOnly && (song.isNotEmpty() || performer.isNotEmpty())) return null
        val name = if (playlistOnly) list else text
        if (name.isEmpty()) return null
        return playlists.firstOrNull { it.name.words() == name }?.id
    }

    /** Exact titles come first. Preserve the database's recency order within each match quality. */
    fun trackIds(tracks: List<SearchableTrack>): List<String> {
        if (playlistOnly || resume) return emptyList()
        val terms = text.split(' ').filter { it.isNotEmpty() && it != "by" }
        val structured = song.isNotEmpty() || performer.isNotEmpty()
        if (!structured && terms.isEmpty()) return emptyList()
        val requestedTitle = song.ifEmpty { text.substringBeforeLast(" by ") }
        val matches = ArrayList<String>()
        val exact = ArrayList<String>()
        for (track in tracks) {
            val title = track.title.words()
            val artist = track.channelName.words().removeSuffix("vevo").trimEnd()
            if (structured) {
                if (song.isNotEmpty() && !title.hasPhrase(song)) continue
                // YouTube often credits a label as the channel and puts the artist in the title.
                if (performer.isNotEmpty() && !artist.hasPhrase(performer) && !title.hasPhrase(performer)) continue
            } else {
                val combined = " $title $artist "
                if (!terms.all { combined.contains(" $it ") }) continue
            }
            if (title == requestedTitle || (!structured && title == text)) {
                exact += track.id
            } else if (matches.size < MAX_RESULTS) {
                matches += track.id
            }
            if (exact.size >= MAX_RESULTS) break
        }
        return (exact + matches).take(MAX_RESULTS)
    }

    companion object {
        // These are still part of the voice intent protocol, even after MediaStore deprecated playlist storage.
        private const val EXTRA_PLAYLIST = "android.intent.extra.playlist"
        private const val PLAYLIST_FOCUS = "vnd.android.cursor.item/playlist"
        val intentKeys = listOf(
            MediaStore.EXTRA_MEDIA_FOCUS, EXTRA_PLAYLIST, MediaStore.EXTRA_MEDIA_ARTIST, MediaStore.EXTRA_MEDIA_TITLE,
        )
        private const val MAX_RESULTS = 100
        private val separators = Regex("[^\\p{L}\\p{M}\\p{N}]+")
        private fun String.words() = Normalizer.normalize(this, Normalizer.Form.NFC)
            .lowercase().replace(separators, " ").trim()
        private fun String.hasPhrase(phrase: String) = " $this ".contains(" $phrase ")

        fun from(query: String, extras: Bundle?): PlaybackSearch {
            val focus = extras?.getString(MediaStore.EXTRA_MEDIA_FOCUS)
            return PlaybackSearch(
                query,
                title = extras?.getString(MediaStore.EXTRA_MEDIA_TITLE),
                artist = extras?.getString(MediaStore.EXTRA_MEDIA_ARTIST)
                    ?: query.takeIf { focus == MediaStore.Audio.Artists.ENTRY_CONTENT_TYPE },
                playlist = extras?.getString(EXTRA_PLAYLIST) ?: query.takeIf { focus == PLAYLIST_FOCUS },
            )
        }
    }
}
