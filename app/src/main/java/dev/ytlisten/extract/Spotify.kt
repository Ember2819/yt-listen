package dev.ytlisten.extract

import dev.ytlisten.core.SpotifyKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/**
 * Spotify links. Spotify's audio is DRM-protected, so Listen never fetches it: it reads a link's song list
 * (title, artists, length) and finds each song on YouTube instead (see [SpotifyMatcher]).
 */
object SpotifyLinks {
    /** A Spotify page: [id] is the 22-character base62 id. */
    data class Ref(val kind: SpotifyKind, val id: String) {
        /** The public embed page, which carries the song list without any login or key. */
        val embedUrl: String get() = "https://open.spotify.com/embed/${kind.path}/$id"
    }

    private val KINDS = "track|album|playlist|artist"
    private val OPEN_URL = Regex(
        """(?i)\b(?:https?://)?(?:open|play)\.spotify\.com/(?:intl-[a-z]{2}(?:-[a-z]{2,4})?/)?(?:embed/)?(?:user/[^/\s]+/)?($KINDS)/([A-Za-z0-9]{22})(?![A-Za-z0-9])[^\s<>"']*""",
    )
    private val URI = Regex("""(?i)\bspotify:($KINDS):([A-Za-z0-9]{22})(?![A-Za-z0-9])""")

    /** Shortened share links; these only reveal their target over the network ([SpotifyClient.expand]). */
    private val SHORT_URL = Regex("""(?i)\b(?:https?://)?spotify\.link/[A-Za-z0-9]+""")

    private val SpotifyKind.path get() = name.lowercase()

    /** The Spotify page [text] links to, if it holds a full link or a `spotify:` URI. Never touches the network. */
    fun parse(text: String): Ref? {
        val m = OPEN_URL.find(text) ?: URI.find(text) ?: return null
        val kind = SpotifyKind.entries.first { it.path == m.groupValues[1].lowercase() }
        return Ref(kind, m.groupValues[2])
    }

    /** A `spotify.link` short link in [text], with a scheme. */
    fun shortLink(text: String): String? =
        SHORT_URL.find(text)?.value?.let { if (it.startsWith("http", ignoreCase = true)) it else "https://$it" }

    /** The first Spotify link (of any supported form) inside arbitrary text, as written. */
    fun find(text: String?): String? {
        if (text == null) return null
        return listOf(OPEN_URL, URI, SHORT_URL)
            .mapNotNull { it.find(text) }
            .minByOrNull { it.range.first }
            ?.value?.trimEnd('.', ',', ')', ']', '!', '?')
    }
}

/** One song as Spotify lists it. */
data class SpotifyTrack(val title: String, val artists: List<String>, val durationMs: Long)

/** What a Spotify link points to: one song, or the songs of an album, playlist or artist's top tracks. */
data class SpotifyEntity(val kind: SpotifyKind, val name: String, val tracks: List<SpotifyTrack>)

/** Thrown when Spotify answered but the link can't be used (private, removed, or nothing on YouTube matched). */
class SpotifyException(message: String) : IOException(message)

/** Reads song lists from Spotify's public embed pages. */
class SpotifyClient(private val client: OkHttpClient = Http.client) {

    suspend fun fetch(ref: SpotifyLinks.Ref): SpotifyEntity {
        val html = getText(ref.embedUrl)
        return parseEmbed(html) ?: throw SpotifyException("Spotify didn't share that ${ref.kind.name.lowercase()}. It may be private or removed.")
    }

    /** Follows a `spotify.link` short link to the page it opens. */
    suspend fun expand(shortUrl: String): SpotifyLinks.Ref {
        val req = Request.Builder().url(shortUrl).header("User-Agent", Http.BROWSER_UA).build()
        return client.newCall(req).await().use { resp ->
            SpotifyLinks.parse(resp.request.url.toString())
                ?: withContext(Dispatchers.IO) { resp.body?.string() }?.let { SpotifyLinks.parse(it) }
                ?: throw SpotifyException("That Spotify link doesn't lead to a song, album, playlist or artist.")
        }
    }

    private suspend fun getText(url: String): String {
        val req = Request.Builder().url(url).header("User-Agent", Http.BROWSER_UA).header("Accept", "text/html").build()
        return client.newCall(req).await().use { resp ->
            if (resp.code == 404) throw SpotifyException("Spotify couldn't find that link. It may be private or removed.")
            if (!resp.isSuccessful) throw HttpStatusException(resp.code, url)
            withContext(Dispatchers.IO) { resp.body?.string() } ?: throw IOException("Empty response")
        }
    }

    companion object {
        private val NEXT_DATA = Regex("""<script[^>]*id="__NEXT_DATA__"[^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)

        /** Artists in a list row are joined by a comma and a no-break space. */
        private val ARTIST_SEPARATOR = Regex("""\s*,[\s ]*""")

        /** The song list in an embed page's Next.js data, or null when the page has none. */
        fun parseEmbed(html: String): SpotifyEntity? {
            val json = NEXT_DATA.find(html)?.groupValues?.get(1) ?: return null
            val root = runCatching { Http.json.parseToJsonElement(json) }.getOrNull().obj() ?: return null
            val entity = root.objAt("props")?.objAt("pageProps")?.objAt("state")?.objAt("data")?.objAt("entity") ?: return null
            val kind = SpotifyKind.entries.firstOrNull { it.name.equals(entity.str("type"), ignoreCase = true) } ?: return null
            val name = entity.str("name") ?: entity.str("title") ?: return null
            val tracks = if (kind == SpotifyKind.TRACK) {
                val artists = entity.arrAt("artists").orEmpty().mapNotNull { it.obj()?.str("name") }
                listOf(SpotifyTrack(name, artists, entity.long("duration") ?: -1))
            } else {
                entity.arrAt("trackList").orEmpty().mapNotNull { it.obj()?.let(::listTrack) }
            }
            return SpotifyEntity(kind, name, tracks)
        }

        private fun listTrack(o: JsonObject): SpotifyTrack? {
            val type = o.str("entityType")
            if (type != null && type != "track") return null // podcast episodes have no YouTube twin
            val title = o.str("title") ?: return null
            val artists = o.str("subtitle").orEmpty().split(ARTIST_SEPARATOR).map { it.trim() }.filter { it.isNotEmpty() }
            return SpotifyTrack(title, artists, o.long("duration") ?: -1)
        }
    }
}
