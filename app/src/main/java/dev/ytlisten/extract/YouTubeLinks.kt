package dev.ytlisten.extract

import java.net.URI
import java.net.URLDecoder

/** Parses pasted YouTube links (and raw ids) without any network access. */
object YouTubeLinks {
    sealed interface Parsed {
        data class Video(val id: String) : Parsed
        data class Channel(val ref: ChannelRef) : Parsed
    }

    private val ID = Regex("^[A-Za-z0-9_-]{11}$")
    private val CHANNEL_ID = Regex("^UC[A-Za-z0-9_-]{22}$")
    private val URL_IN_TEXT = Regex("""(?i)\b((?:https?://)?(?:[a-z0-9-]+\.)*(?:youtube\.com|youtu\.be|youtube-nocookie\.com)/[^\s<>"']*)""")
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
            "watch" -> return null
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
