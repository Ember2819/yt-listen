package dev.ytlisten.extract

import dev.ytlisten.core.MusicLinkKind
import dev.ytlisten.core.MusicService
import dev.ytlisten.core.SoundCloudId
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/**
 * One song as another music service lists it: what Listen looks for on YouTube, unless it has a [soundCloudId]
 * (see [SoundCloudId]) that SoundCloud streams.
 */
data class MusicTrack(val title: String, val artists: List<String>, val durationMs: Long, val soundCloudId: String? = null)

/** What a music link points to: one song, or the songs of an album, playlist or artist. */
data class MusicEntity(val kind: MusicLinkKind, val name: String, val tracks: List<MusicTrack>)

/** Thrown when a service answered but the link can't be used (private, removed, or nothing on YouTube matched). */
class MusicLinkException(message: String) : IOException(message)

/**
 * A music service whose links Listen opens. It only reads the link's song list. SoundCloud's tracks then play from
 * SoundCloud ([SoundCloudBackend]); the rest are found, streamed and downloaded from YouTube ([TrackMatcher]).
 * Nothing is ever searched on these services.
 */
interface MusicLinkSource {
    val service: MusicService

    /** The songs [link] (as [MusicLinks.find] returns it) points to. */
    suspend fun fetch(link: String): MusicEntity
}

/** Spotify, SoundCloud and Pandora links: whichever comes first in a piece of text. */
object MusicLinks {
    /** Offline link finders: these never touch the network. */
    private val finders: List<Pair<MusicService, (String?) -> String?>> = listOf(
        MusicService.SPOTIFY to SpotifyLinks::find,
        MusicService.SOUNDCLOUD to SoundCloudLinks::find,
        MusicService.PANDORA to PandoraLinks::find,
    )

    /** The first supported music link inside [text], with its service. */
    fun findWithService(text: String?): Pair<MusicService, String>? {
        if (text.isNullOrBlank()) return null
        return finders.mapNotNull { (service, find) -> find(text)?.let { service to it } }
            .minByOrNull { (_, link) -> text.indexOf(link).let { if (it < 0) Int.MAX_VALUE else it } }
    }

    fun find(text: String?): String? = findWithService(text)?.second

    /** Trailing punctuation that ends a sentence rather than a link. */
    internal fun trimLink(s: String) = s.trimEnd('.', ',', ')', ']', '!', '?')
}

/** Follows a short link's redirects and returns the address it lands on. */
internal suspend fun expandShortLink(client: OkHttpClient, url: String): String {
    val req = Request.Builder().url(url).header("User-Agent", Http.BROWSER_UA).build()
    return client.newCall(req).await().use { it.request.url.toString() }
}
