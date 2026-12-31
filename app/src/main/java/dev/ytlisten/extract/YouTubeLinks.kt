package dev.ytlisten.extract

import dev.ytlisten.core.SoundCloudId
import dev.ytlisten.core.XId
import java.net.URI
import java.net.URLDecoder

/** Parses pasted YouTube links (and raw ids) without any network access. */
object YouTubeLinks {
    sealed interface Parsed {
        data class Video(val id: String) : Parsed
        data class Channel(val ref: ChannelRef) : Parsed
    }

    /** Several videos (or SoundCloud tracks, or videos on X) shared together, in order. [name] is only known for a shared playlist. */
    data class Collection(val name: String?, val ids: List<String>)

    /** YouTube plays a `watch_videos` link as an unnamed playlist, but stops reading ids after this many. */
    const val WATCH_VIDEOS_MAX = 50

    private val ID = Regex("^[A-Za-z0-9_-]{11}$")
    private val CHANNEL_ID = Regex("^UC[A-Za-z0-9_-]{22}$")
    /** Plausible `list` id: the charset YouTube uses, bounded length (special ids like `WL` are short, `PL…` ones 34). */
    private val LIST_ID = Regex("^[A-Za-z0-9_-]{10,200}$")
    fun isPersonalPlaylist(id: String) = id == "WL" || id == "LL" || id == "LM"
    fun isPlaylistId(id: String) = LIST_ID.matches(id) || isPersonalPlaylist(id)
    private val URL_IN_TEXT = Regex("""(?i)\b((?:https?://)?(?:[a-z0-9-]+\.)*(?:youtube\.com|youtu\.be|youtube-nocookie\.com)/[^\s<>"']*)""")
    private val TRACK_COUNT = Regex("""^\d+ tracks?(?: ·|$)""")
    private val YT_HOSTS = setOf("youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "youtube-nocookie.com", "www.youtube-nocookie.com", "gaming.youtube.com")

    fun isVideoId(s: String) = ID.matches(s)
    fun isChannelId(s: String) = CHANNEL_ID.matches(s)

    /** Returns null when [text] is not a recognisable YouTube link / id. */
    fun parse(text: String): Parsed? {
        val t = text.trim()
        if (t.isEmpty()) return null
        if (CHANNEL_ID.matches(t)) return Parsed.Channel(ChannelRef.Id(t))
        if (ID.matches(t)) return Parsed.Video(t)
        if (t.startsWith("@") && !t.contains(' ') && t.length in 4..101) return Parsed.Channel(ChannelRef.Handle(t.removePrefix("@")))
        val raw = URL_IN_TEXT.find(t)?.value?.trimEnd('.', ',', ')', ']', '!', '?') ?: return null
        val url = if (raw.startsWith("http", ignoreCase = true)) raw else "https://$raw"
        return parseUrl(url)
    }

    private fun parseUrl(url: String): Parsed? {
        val uri = try { URI(url.replace(" ", "%20")) } catch (_: Exception) { return null }
        val host = uri.host?.lowercase() ?: return null
        val segs = (uri.rawPath ?: "").split('/').filter { it.isNotEmpty() }.map { decode(it) }
        val query = parseQuery(uri.rawQuery)

        if (host == "youtu.be" || host == "www.youtu.be") {
            val id = segs.firstOrNull()?.take(11)
            return id?.takeIf { ID.matches(it) }?.let { Parsed.Video(it) }
        }
        if (host !in YT_HOSTS && !host.endsWith(".youtube.com")) return null

        query["v"]?.takeIf { ID.matches(it) }?.let { return Parsed.Video(it) }
        if (segs.isEmpty()) return null
        val first = segs[0]
        val second = segs.getOrNull(1)
        when (first.lowercase()) {
            "watch", "watch_videos" -> return null
            "shorts", "live", "embed", "v", "e" -> return second?.take(11)?.takeIf { ID.matches(it) }?.let { Parsed.Video(it) }
            "channel" -> return second?.takeIf { CHANNEL_ID.matches(it) }?.let { Parsed.Channel(ChannelRef.Id(it)) }
            "c" -> return second?.let { Parsed.Channel(ChannelRef.Custom(it)) }
            "user" -> return second?.let { Parsed.Channel(ChannelRef.User(it)) }
            "browse" -> return second?.takeIf { CHANNEL_ID.matches(it) }?.let { Parsed.Channel(ChannelRef.Id(it)) } // music.youtube.com/browse/UC…
        }
        if (first.startsWith("@") && first.length > 1) return Parsed.Channel(ChannelRef.Handle(first.substring(1)))
        // youtube.com/<legacy custom name> (e.g. youtube.com/LinusTechTips)
        val reserved = setOf("results", "feed", "playlist", "account", "premium", "about", "redirect", "t", "hashtag", "gaming", "music", "kids", "signin", "logout", "upload", "post", "attribution_link")
        if (segs.size <= 2 && first.lowercase() !in reserved && Regex("^[A-Za-z0-9._-]{3,100}$").matches(first)) {
            return Parsed.Channel(ChannelRef.Custom(first))
        }
        return null
    }

    /** A link YouTube opens as a playlist of these videos (at most [WATCH_VIDEOS_MAX] are read). */
    fun watchVideosUrl(ids: List<String>) = "https://www.youtube.com/watch_videos?video_ids=" + ids.joinToString(",")

    /** Links that hold [ids] in order: runs of YouTube videos as `watch_videos` links, SoundCloud tracks and videos on X as their own. */
    fun playlistUrls(ids: List<String>): List<String> {
        val out = ArrayList<String>()
        val run = ArrayList<String>()
        fun flush() {
            run.chunked(WATCH_VIDEOS_MAX).mapTo(out) { watchVideosUrl(it) }
            run.clear()
        }
        for (id in ids.distinct()) {
            val own = SoundCloudId.url(id) ?: XId.url(id)
            if (own == null) run += id else { flush(); out += own }
        }
        flush()
        return out
    }

    fun shortVideoUrl(id: String) = "https://youtu.be/$id"

    /**
     * Several videos in [text]: one or more `watch_videos` links (how Listen shares a playlist), or two or more video
     * or SoundCloud track links, or posts and livestreams on X (several tracks shared at once). Null when [text] holds fewer than that.
     * The playlist name is the first line of a shared playlist's text, when that line is not a link itself.
     */
    fun collection(text: String): Collection? {
        val ids = LinkedHashSet<String>()
        var watchVideos = false
        val others = SoundCloudLinks.tracks(text) + XLinks.tracks(text)
        val links = URL_IN_TEXT.findAll(text).map { it.range.first to it.value } + others
        for ((_, link) in links.sortedBy { it.first }) {
            if (SoundCloudId.isTrack(link) || XId.isTrack(link)) { ids += link; continue }
            val raw = link.trimEnd('.', ',', ')', ']', '!', '?')
            val url = if (raw.startsWith("http", ignoreCase = true)) raw else "https://$raw"
            val listed = watchVideosIds(url)
            if (listed != null) {
                watchVideos = true
                ids += listed
            } else {
                (parseUrl(url) as? Parsed.Video)?.let { ids += it.id }
            }
        }
        if (ids.isEmpty()) return null
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.take(2).toList()
        // A playlist with nothing from YouTube has a track count even when only one track was shareable.
        val playlist = watchVideos || lines.getOrNull(1)?.let { TRACK_COUNT.containsMatchIn(it) } == true
        if (!playlist && ids.size < 2) return null
        val name = if (!playlist) null else lines.firstOrNull()
            ?.takeUnless { URL_IN_TEXT.containsMatchIn(it) || SoundCloudLinks.find(it) != null || XLinks.find(it) != null }
            ?.take(120)
        return Collection(name, ids.toList())
    }

    /**
     * The shared YouTube playlist's id: the `list` argument of a `playlist`, `watch` or short `youtu.be` link, or the
     * playlist behind a music `browse/VL…` link (with the `VL` wrapper stripped). Argument order and other arguments
     * don't matter; the first YouTube link that carries a list id wins. Null when [text] holds none, or its id fails
     * the plausibility check.
     */
    fun playlistId(text: String): String? {
        for (match in URL_IN_TEXT.findAll(text)) {
            val raw = match.value.trimEnd('.', ',', ')', ']', '!', '?')
            val url = if (raw.startsWith("http", ignoreCase = true)) raw else "https://$raw"
            val uri = try { URI(url.replace(" ", "%20")) } catch (_: Exception) { continue }
            val host = uri.host?.lowercase() ?: continue
            if (host != "youtu.be" && host != "www.youtu.be" && host !in YT_HOSTS && !host.endsWith(".youtube.com")) continue
            val segs = (uri.rawPath ?: "").split('/').filter { it.isNotEmpty() }.map { decode(it) }
            if (segs.size >= 2 && segs[0].equals("browse", ignoreCase = true)) {
                // music.youtube.com/browse/VL<listId> shares a playlist; other /browse targets are channels or albums.
                if (segs[1].startsWith("VL")) return segs[1].removePrefix("VL").takeIf(::isPlaylistId)
                continue
            }
            val short = host == "youtu.be" || host == "www.youtu.be"
            if (short && segs.firstOrNull()?.let(::isVideoId) != true) continue
            if (!short && segs.firstOrNull()?.lowercase() !in setOf("playlist", "watch", "shorts", "live", "embed")) continue
            parseQuery(uri.rawQuery)["list"]?.let { return it.takeIf(::isPlaylistId) }
        }
        return null
    }

    private fun watchVideosIds(url: String): List<String>? {
        val uri = try { URI(url.replace(" ", "%20")) } catch (_: Exception) { return null }
        val host = uri.host?.lowercase() ?: return null
        if (host !in YT_HOSTS && !host.endsWith(".youtube.com")) return null
        if (uri.rawPath?.trim('/')?.lowercase() != "watch_videos") return null
        return parseQuery(uri.rawQuery)["video_ids"].orEmpty().split(',').map { it.trim() }.filter { ID.matches(it) }
    }

    private fun parseQuery(raw: String?): Map<String, String> {
        if (raw.isNullOrEmpty()) return emptyMap()
        return raw.split('&').mapNotNull {
            val i = it.indexOf('=')
            if (i <= 0) null else decode(it.substring(0, i)) to decode(it.substring(i + 1))
        }.toMap()
    }

    private fun decode(s: String) = try { URLDecoder.decode(s, "UTF-8") } catch (_: Exception) { s }

    fun videoThumbnail(id: String, quality: String = "hqdefault") = "https://i.ytimg.com/vi/$id/$quality.jpg"
}
