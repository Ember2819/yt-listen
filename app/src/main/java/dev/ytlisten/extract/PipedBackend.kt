package dev.ytlisten.extract

import dev.ytlisten.core.Chapter
import dev.ytlisten.core.Chapters
import dev.ytlisten.core.AudioQuality
import dev.ytlisten.core.ChannelDetails
import dev.ytlisten.core.ChannelItem
import dev.ytlisten.core.Page
import dev.ytlisten.core.SearchFilter
import dev.ytlisten.core.SearchItem
import dev.ytlisten.core.SettingsRepository
import dev.ytlisten.core.VideoItem
import dev.ytlisten.platform.PlatformContext
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.net.URLEncoder

/** Piped API (https://docs.piped.video/docs/api-documentation/). Streams are proxied, so URLs work from any IP. */
class PipedBackend(context: PlatformContext, private val settings: SettingsRepository) : SearchBackend, ChannelBackend, StreamBackend, PlaylistBackend {
    override val name = "Piped"

    private val pool = InstancePool(
        context, "piped",
        builtIns = listOf(
            "https://pipedapi.kavin.rocks",
            "https://pipedapi.adminforge.de",
            "https://api.piped.private.coffee",
            "https://pipedapi.leptons.xyz",
            "https://pipedapi.nosebs.ru",
            "https://piped-api.privacy.com.de",
            "https://pipedapi.drgns.space",
            "https://pipedapi.reallyaweso.me",
            "https://api.piped.yt",
            "https://pipedapi.ducks.party",
            "https://pipedapi.r4fo.com",
            "https://pipedapi.darkness.services",
        ),
        liveListFetcher = {
            Http.apiClient.getJson("https://piped-instances.kavin.rocks/").arr()
                ?.mapNotNull { it.obj() }
                ?.filter { it.bool("up_to_date") != false }
                ?.mapNotNull { it.str("api_url") }
                ?: emptyList()
        },
    )

    private suspend fun override() = runCatching { settings.settings.first().pipedInstance }.getOrNull()

    private suspend fun <T> api(path: String, map: (JsonObject?, JsonArray?) -> T): T {
        val (r, _) = pool.withInstance(override()) { base ->
            val el = Http.apiClient.getJson(base + path)
            val o = el.obj()
            o?.str("error")?.let { err -> throw java.io.IOException(o.str("message")?.lineSequence()?.firstOrNull() ?: err) }
            map(o, el.arr())
        }
        return r
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    // ---- search ----

    private data class Cursor(val query: String, val filter: String, val nextpage: String)

    override suspend fun search(query: String, filter: SearchFilter, page: Any?): Page<SearchItem> {
        val f = when (filter) {
            SearchFilter.ALL -> "all"
            SearchFilter.VIDEOS -> "videos"
            SearchFilter.CHANNELS -> "channels"
        }
        val path = if (page is Cursor) {
            "/nextpage/search?nextpage=${enc(page.nextpage)}&q=${enc(query)}&filter=$f"
        } else {
            "/search?q=${enc(query)}&filter=$f"
        }
        return api(path) { o, _ ->
            val items = o?.arrAt("items")?.mapNotNull { it.obj()?.let(::mapItem) } ?: throw java.io.IOException("Malformed search response")
            Page(items, o.str("nextpage")?.let { Cursor(query, f, it) })
        }
    }

    override suspend fun suggestions(query: String): List<String> =
        api("/suggestions?query=${enc(query)}") { _, a ->
            a?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
        }

    private fun mapItem(o: JsonObject): SearchItem? = when (o.str("type")) {
        "stream" -> mapVideo(o)?.let { SearchItem.Video(it) }
        "channel" -> mapChannelItem(o)?.let { SearchItem.Channel(it) }
        else -> null
    }

    private fun mapVideo(o: JsonObject, fallbackChannel: String? = null, fallbackChannelId: String? = null): VideoItem? {
        val id = o.str("url")?.let { YouTubeLinks.parse("https://www.youtube.com$it") as? YouTubeLinks.Parsed.Video }?.id ?: return null
        val duration = o.long("duration") ?: -1
        val live = duration < 0 || o.bool("isLive") == true || o.bool("livestream") == true
        return VideoItem(
            id = id,
            title = o.str("title") ?: "",
            channelName = o.str("uploaderName") ?: fallbackChannel ?: "",
            channelId = o.str("uploaderUrl")?.substringAfterLast('/')?.takeIf { YouTubeLinks.isChannelId(it) } ?: fallbackChannelId,
            durationSec = if (live) -1 else duration,
            thumbnailUrl = YouTubeLinks.videoThumbnail(id, "hqdefault"),
            viewCount = o.long("views") ?: -1,
            uploadedText = o.str("uploadedDate"),
            isLive = live,
        )
    }

    private fun mapChannelItem(o: JsonObject): ChannelItem? {
        val id = o.str("url")?.substringAfterLast('/')?.takeIf { YouTubeLinks.isChannelId(it) } ?: return null
        return ChannelItem(
            id = id,
            name = o.str("name") ?: "",
            avatarUrl = o.str("thumbnail"),
            subscriberCount = o.long("subscribers") ?: -1,
            description = o.str("description"),
            videoCount = o.long("videos") ?: -1,
        )
    }

    // ---- channels ----

    private data class ChannelCursor(val channelId: String, val nextpage: String, val name: String?)

    override suspend fun channel(ref: ChannelRef): ChannelDetails {
        val path = when (ref) {
            is ChannelRef.Id -> "/channel/${ref.id}"
            is ChannelRef.Handle -> "/c/@${enc(ref.handle)}"
            is ChannelRef.Custom -> "/c/${enc(ref.name)}"
            is ChannelRef.User -> "/user/${enc(ref.name)}"
        }
        return api(path) { o, _ ->
            o ?: throw java.io.IOException("Malformed channel response")
            val id = o.str("id") ?: (ref as? ChannelRef.Id)?.id ?: throw java.io.IOException("Channel not found")
            val ch = ChannelItem(
                id = id,
                name = o.str("name") ?: "",
                avatarUrl = o.str("avatarUrl"),
                subscriberCount = o.long("subscriberCount") ?: -1,
                description = o.str("description"),
            )
            val videos = o.arrAt("relatedStreams")?.mapNotNull { it.obj()?.let { v -> mapVideo(v, ch.name, id) } } ?: emptyList()
            ChannelDetails(ch, o.str("bannerUrl"), Page(videos, o.str("nextpage")?.let { ChannelCursor(id, it, ch.name) }))
        }
    }

    override suspend fun channelVideos(channelId: String, page: Any?): Page<VideoItem> {
        if (page !is ChannelCursor) return channel(ChannelRef.Id(channelId)).videos
        return api("/nextpage/channel/$channelId?nextpage=${enc(page.nextpage)}") { o, _ ->
            val videos = o?.arrAt("relatedStreams")?.mapNotNull { it.obj()?.let { v -> mapVideo(v, page.name, channelId) } } ?: emptyList()
            Page(videos, o?.str("nextpage")?.let { ChannelCursor(channelId, it, page.name) })
        }
    }

    private data class LivestreamCursor(val tab: String, val nextpage: String)

    override suspend fun channelLivestreams(channelId: String, page: Any?): Page<VideoItem> {
        val cursor = page as? LivestreamCursor
        // A channel's other tabs are opened with what its first page says about them.
        val tab = cursor?.tab ?: api("/channel/${enc(channelId)}") { o, _ ->
            o ?: throw java.io.IOException("Malformed channel response")
            o.arrAt("tabs").orEmpty().mapNotNull { it.obj() }.firstOrNull { it.str("name") == "livestreams" }?.str("data").orEmpty()
        }
        if (tab.isEmpty()) return Page(emptyList(), null)
        val path = if (cursor == null) "/channels/tabs?data=${enc(tab)}" else "/channels/tabs/nextpage?data=${enc(tab)}&nextpage=${enc(cursor.nextpage)}"
        return api(path) { o, _ ->
            val content = o?.arrAt("content") ?: throw java.io.IOException("Malformed channel response")
            val videos = content.mapNotNull { it.obj() }.filterNot { isScheduled(it) }.mapNotNull { mapVideo(it, null, channelId) }
            Page(videos, o.str("nextpage")?.let { LivestreamCursor(tab, it) })
        }
    }

    // ---- playlists ----

    private data class PlaylistCursor(val nextpage: String)

    override suspend fun playlistPage(id: String, cursor: Any?): PlaylistPage {
        val c = cursor as? PlaylistCursor
        val path = if (c != null) "/nextpage/playlists/${enc(id)}?nextpage=${enc(c.nextpage)}" else "/playlists/${enc(id)}"
        return api(path) { o, _ ->
            o ?: throw java.io.IOException("Malformed playlist response")
            val raw = o.arrAt("relatedStreams") ?: throw java.io.IOException("Malformed playlist response")
            val items = raw.mapNotNull { it.obj()?.let { v -> mapVideo(v) } }
            PlaylistPage(
                name = if (c == null) o.str("name") else null,
                items = items,
                unavailable = raw.size - items.size,
                next = o.str("nextpage")?.let { PlaylistCursor(it) },
            )
        }
    }

    // ---- streams ----

    override suspend fun resolve(videoId: String, quality: AudioQuality): ResolvedStream {
        val (r, base) = pool.withInstance(override(), perInstanceTimeoutMs = 12_000) { base ->
            val o = Http.apiClient.getJson("$base/streams/$videoId").obj() ?: throw java.io.IOException("Malformed response")
            o.str("error")?.let { throw java.io.IOException(o.str("message")?.lineSequence()?.firstOrNull() ?: it) }
            val candidates = o.arrAt("audioStreams")?.mapNotNull { it.obj() }
                ?.filter { s -> s.str("url") != null && s.bool("videoOnly") != true }
                ?.filter { s -> s.str("audioTrackType").let { it == null || it.equals("ORIGINAL", true) } }
                ?.map { s ->
                    val mime = s.str("mimeType") ?: "audio/mp4"
                    val fmt = s.str("format") ?: ""
                    val ext = when {
                        fmt.startsWith("WEBMA", true) || "webm" in mime -> "webm"
                        fmt.equals("M4A", true) || "mp4" in mime -> "m4a"
                        else -> AudioPicker.extForMime(mime)
                    }
                    val url = s.str("url")!!
                    AudioCandidate(
                        url = url,
                        mimeType = if (ext == "webm") "audio/webm" else mime,
                        ext = ext,
                        bitrate = (s.long("bitrate") ?: (s.str("quality")?.filter { it.isDigit() }?.toLongOrNull()?.times(1000)) ?: 0).toInt(),
                        contentLength = s.long("contentLength")?.takeIf { it > 0 } ?: AudioPicker.clenFromUrl(url),
                        isOpus = "opus" in (s.str("codec") ?: "") || fmt.contains("OPUS", true),
                    )
                } ?: emptyList()
            val live = o.bool("livestream") == true
            val best = (if (live) null else AudioPicker.pick(candidates, quality)) ?: HlsMaster.candidate(o.str("hls"), quality) ?: throw IllegalStateException("No audio streams found")
            best to o
        }
        val (best, o) = r
        val live = o.bool("livestream") == true
        val duration = if (live) -1 else o.long("duration") ?: -1
        return ResolvedStream(
            url = best.url,
            mimeType = best.mimeType,
            ext = best.ext,
            bitrate = best.bitrate,
            contentLength = best.contentLength,
            headers = mapOf("User-Agent" to Http.BROWSER_UA),
            source = "$name · ${InstancePool.host(base)}",
            backend = name,
            title = o.str("title"),
            channelName = o.str("uploader"),
            channelId = o.str("uploaderUrl")?.substringAfterLast('/')?.takeIf { YouTubeLinks.isChannelId(it) },
            durationSec = duration,
            thumbnailUrl = o.str("thumbnailUrl"),
            isLive = live,
            isHls = best.isHls,
            mayBePartial = best.isHls && !live,
            lifetimeMs = LIVE_LIFETIME_MS.takeIf { live },
            chapters = Chapters.of(
                o.arrAt("chapters").orEmpty().mapNotNull { it.obj() }.mapNotNull { c -> c.long("start")?.let { Chapter(it * 1000, c.str("title").orEmpty()) } },
                o.str("description"),
                duration,
            ),
        )
    }

    companion object {
        /** A stream that hasn't started has no length, like a live one, but is dated when it is due. */
        internal fun isScheduled(o: JsonObject, now: Long = System.currentTimeMillis()): Boolean =
            (o.long("duration") ?: -1) < 0 && (o.long("uploaded") ?: -1) > now
    }
}
