package dev.ytlisten.extract

import dev.ytlisten.core.MusicLinkKind
import dev.ytlisten.core.MusicService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/** Pandora links: a song, an album, an artist (their top songs) or a playlist. Stations are radio, so they aren't read. */
object PandoraLinks {
    data class Ref(val kind: MusicLinkKind, val url: String)

    private val CATALOG = Regex(
        """(?i)(?<![\w.-])(?:https?://)?(?:www\.)?pandora\.com/artist/(?:[a-z0-9%_.~-]+/){1,3}((?-i:TR|AL|AR))([A-Za-z0-9]{6,})(?![A-Za-z0-9/])[^\s<>"']*""",
    )
    private val PLAYLIST = Regex("""(?i)(?<![\w.-])(?:https?://)?(?:www\.)?pandora\.com/playlist/(PL:\d+:\d+)(?![\d:])[^\s<>"']*""")
    private val SHORT = Regex("""(?i)\b(?:https?://)?pandora\.app\.link/[A-Za-z0-9]+""")

    fun parse(text: String): Ref? {
        val catalog = CATALOG.find(text)
        val playlist = PLAYLIST.find(text)
        val m = listOfNotNull(catalog, playlist).minByOrNull { it.range.first } ?: return null
        val url = "https://www.pandora.com" + m.value.substringAfter("pandora.com").substringBefore('?').substringBefore('#')
        if (m === playlist) return Ref(MusicLinkKind.PLAYLIST, MusicLinks.trimLink(url))
        val kind = when (m.groupValues[1].uppercase()) {
            "TR" -> MusicLinkKind.TRACK
            "AL" -> MusicLinkKind.ALBUM
            else -> MusicLinkKind.ARTIST
        }
        return Ref(kind, MusicLinks.trimLink(url))
    }

    fun shortLink(text: String): String? =
        SHORT.find(text)?.value?.let { if (it.startsWith("http", ignoreCase = true)) it else "https://$it" }

    fun find(text: String?): String? {
        if (text == null) return null
        return listOf(CATALOG, PLAYLIST, SHORT)
            .mapNotNull { it.find(text) }
            .minByOrNull { it.range.first }
            ?.value?.let(MusicLinks::trimLink)
    }
}

/**
 * Reads song lists from Pandora's public web pages, which carry the catalog data (title, artist, length) the page
 * was rendered from. No login or key. Pandora only serves listeners in the US.
 */
class PandoraClient(private val client: OkHttpClient = Http.client) : MusicLinkSource {
    override val service = MusicService.PANDORA

    override suspend fun fetch(link: String): MusicEntity {
        val ref = PandoraLinks.parse(link) ?: PandoraLinks.shortLink(link)?.let { expand(it) }
            ?: throw MusicLinkException("That Pandora link doesn't lead to a song, album, artist or playlist.")
        val html = getText(ref.url)
        return parsePage(html, ref.kind)
            ?: throw MusicLinkException("Pandora didn't share that ${ref.kind.noun}. It may be private or removed, or Pandora isn't available where you are.")
    }

    /** Follows a `pandora.app.link` short link; it either redirects or names its target in the page. */
    private suspend fun expand(shortUrl: String): PandoraLinks.Ref? {
        val req = Request.Builder().url(shortUrl).header("User-Agent", Http.BROWSER_UA).build()
        return client.newCall(req).await().use { resp ->
            PandoraLinks.parse(resp.request.url.toString())
                ?: withContext(Dispatchers.IO) { resp.body?.string() }?.let { PandoraLinks.parse(it) }
        }
    }

    private suspend fun getText(url: String): String {
        val req = Request.Builder().url(url).header("User-Agent", Http.BROWSER_UA).header("Accept", "text/html").build()
        return client.newCall(req).await().use { resp ->
            if (resp.code == 404) throw MusicLinkException("Pandora couldn't find that link. It may be private or removed.")
            if (!resp.isSuccessful) throw HttpStatusException(resp.code, url)
            withContext(Dispatchers.IO) { resp.body?.string() } ?: throw IOException("Empty response")
        }
    }

    companion object {
        private val STORE = Regex("""window\._store\s*=\s*""")

        /** The song list in a Pandora page's `window._store` data, or null when the page has none. */
        fun parsePage(html: String, kind: MusicLinkKind): MusicEntity? {
            val start = STORE.find(html)?.range?.last?.plus(1) ?: return null
            val json = jsonObjectAt(html, start) ?: return null
            val store = runCatching { Http.json.parseToJsonElement(json) }.getOrNull().obj() ?: return null

            if (kind == MusicLinkKind.PLAYLIST) {
                val list = store.arrAt("v7/playlists/getTracks")?.firstOrNull().obj() ?: return null
                val notes = annotations(store) + list.objAt("annotations").orEmpty()
                val ids = list.arrAt("tracks").orEmpty().mapNotNull { it.obj()?.let { t -> t.str("trackPandoraId") ?: t.str("pandoraId") } }
                return MusicEntity(kind, list.str("name") ?: return null, ids.mapNotNull { track(notes[it].obj()) })
            }

            val details = store.arrAt("v4/catalog/getDetails")?.firstOrNull().obj() ?: return null
            val notes = annotations(store) + details.objAt("annotations").orEmpty()
            return when (kind) {
                MusicLinkKind.TRACK -> {
                    val song = details.objAt("trackDetails")?.str("pandoraId")?.let(notes::get).obj() ?: return null
                    MusicEntity(kind, song.str("name") ?: return null, listOfNotNull(track(song)))
                }
                MusicLinkKind.ALBUM -> {
                    val album = details.objAt("albumDetails")?.str("pandoraId")?.let(notes::get).obj() ?: return null
                    val ids = album.arrAt("tracks").orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }
                    MusicEntity(kind, album.str("name") ?: return null, ids.mapNotNull { track(notes[it].obj()) })
                }
                MusicLinkKind.ARTIST -> {
                    val artist = details.objAt("artistDetails") ?: return null
                    val name = artist.str("pandoraId")?.let(notes::get).obj()?.str("name") ?: return null
                    val ids = artist.arrAt("topTracks").orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }
                    MusicEntity(kind, name, ids.mapNotNull { track(notes[it].obj()) })
                }
                MusicLinkKind.PLAYLIST -> null
            }
        }

        private fun annotations(store: JsonObject): Map<String, JsonElement> =
            store.arrAt("v4/catalog/annotateObjects")?.firstOrNull().obj().orEmpty()

        private fun track(o: JsonObject?): MusicTrack? {
            if (o == null || (o.str("type") ?: "TR") != "TR") return null
            val title = o.str("name") ?: return null
            val ms = o.long("durationMillis") ?: o.long("duration")?.times(1000) ?: -1
            return MusicTrack(title, listOfNotNull(o.str("artistName")), ms)
        }

        /** The JSON object starting at [from] (its braces balanced, strings skipped), or null. */
        internal fun jsonObjectAt(s: String, from: Int): String? {
            if (from >= s.length || s[from] != '{') return null
            var depth = 0
            var inString = false
            var i = from
            while (i < s.length) {
                val c = s[i]
                if (inString) {
                    if (c == '\\') i++ else if (c == '"') inString = false
                } else when (c) {
                    '"' -> inString = true
                    '{', '[' -> depth++
                    '}', ']' -> if (--depth == 0) return s.substring(from, i + 1)
                }
                i++
            }
            return null
        }
    }
}
