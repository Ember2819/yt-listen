package dev.ytlisten.extract

import dev.ytlisten.core.Chapters
import dev.ytlisten.core.AudioQuality
import dev.ytlisten.core.ChannelDetails
import dev.ytlisten.core.ChannelItem
import dev.ytlisten.core.Page
import dev.ytlisten.core.SearchFilter
import dev.ytlisten.core.SearchItem
import dev.ytlisten.core.VideoItem
import dev.ytlisten.platform.PlatformContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.net.URLEncoder

/** Invidious API (https://docs.invidious.io/api/). Stream URLs are requested with `local=true` so they're proxied by the instance. */
class InvidiousBackend(context: PlatformContext) : SearchBackend, ChannelBackend, StreamBackend, PlaylistBackend {
    override val name = "Invidious"

    private val pool = InstancePool(
        context, "invidious",
        builtIns = listOf(
            "https://inv.nadeko.net",
            "https://invidious.nerdvpn.de",
            "https://yewtu.be",
            "https://invidious.f5.si",
            "https://inv.tux.pizza",
            "https://invidious.privacyredirect.com",
            "https://iv.melmac.space",
            "https://invidious.protokolla.fi",
            "https://yt.artemislena.eu",
            "https://invidious.materialio.us",
        ),
        liveListFetcher = {
            Http.apiClient.getJson("https://api.invidious.io/instances.json?sort_by=health").arr()
                ?.mapNotNull { entry ->
                    val info = (entry as? JsonArray)?.getOrNull(1)?.obj() ?: return@mapNotNull null
                    if (info.bool("api") != true || info.str("type") != "https") null else info.str("uri")
                } ?: emptyList()
        },
    )

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private suspend fun <T> api(path: String, map: (JsonObject?, JsonArray?, String) -> T): T =
        pool.withInstance(null) { base ->
            val el = Http.apiClient.getJson(base + path)
            el.obj()?.str("error")?.let { throw java.io.IOException(it.lineSequence().first().take(120)) }
            map(el.obj(), el.arr(), base)
        }.first

    // ---- search ----

    private data class Cursor(val page: Int)

    override suspend fun search(query: String, filter: SearchFilter, page: Any?): Page<SearchItem> {
        val type = when (filter) {
            SearchFilter.ALL -> "all"
            SearchFilter.VIDEOS -> "video"
            SearchFilter.CHANNELS -> "channel"
        }
        val p = (page as? Cursor)?.page ?: 1
        return api("/api/v1/search?q=${enc(query)}&type=$type&page=$p") { _, a, base ->
            a ?: throw java.io.IOException("Malformed search response")
            val items = a.mapNotNull { it.obj()?.let { o -> mapItem(o, base) } }
            Page(items, if (a.isNotEmpty()) Cursor(p + 1) else null)
        }
    }

    override suspend fun suggestions(query: String): List<String> =
        api("/api/v1/search/suggestions?q=${enc(query)}") { o, _, _ ->
            o?.arrAt("suggestions")?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                ?.map(::unescape) ?: emptyList()
        }

    private fun unescape(s: String) = s.replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

    private fun mapItem(o: JsonObject, base: String): SearchItem? = when (o.str("type")) {
        "video" -> mapVideo(o)?.let { SearchItem.Video(it) }
        "channel" -> mapChannel(o, base)?.let { SearchItem.Channel(it) }
        else -> null
    }

    private fun mapVideo(o: JsonObject, fallbackName: String? = null, fallbackId: String? = null): VideoItem? {
        val id = o.str("videoId")?.takeIf { YouTubeLinks.isVideoId(it) } ?: return null
        val live = o.bool("liveNow") == true
        return VideoItem(
            id = id,
            title = o.str("title") ?: "",
            channelName = o.str("author") ?: fallbackName ?: "",
            channelId = o.str("authorId") ?: fallbackId,
            durationSec = if (live) -1 else (o.long("lengthSeconds") ?: -1),
            thumbnailUrl = YouTubeLinks.videoThumbnail(id, "hqdefault"),
            viewCount = o.long("viewCount") ?: -1,
            uploadedText = o.str("publishedText"),
            isLive = live,
        )
    }

    private fun absolutize(url: String?, base: String): String? = when {
        url == null -> null
        url.startsWith("//") -> "https:$url"
        url.startsWith("/") -> base + url
        else -> url
    }

    private fun bestThumb(arr: JsonArray?, base: String): String? =
        arr?.mapNotNull { it.obj() }?.maxByOrNull { (it.long("width") ?: 0) }?.str("url")?.let { absolutize(it, base) }

    private fun mapChannel(o: JsonObject, base: String): ChannelItem? {
        val id = o.str("authorId") ?: return null
        return ChannelItem(
            id = id,
            name = o.str("author") ?: "",
            avatarUrl = bestThumb(o.arrAt("authorThumbnails"), base),
            subscriberCount = o.long("subCount") ?: -1,
            description = o.str("description"),
            videoCount = o.long("videoCount") ?: -1,
        )
    }

    // ---- channels ----

    private data class ChannelCursor(val channelId: String, val continuation: String, val name: String?)

    private suspend fun resolveChannelId(ref: ChannelRef): String = when (ref) {
        is ChannelRef.Id -> ref.id
        else -> api("/api/v1/resolveurl?url=${enc(ref.url)}") { o, _, _ ->
            o?.str("ucid") ?: throw java.io.IOException("Channel not found")
        }
    }

    override suspend fun channel(ref: ChannelRef): ChannelDetails {
        val id = resolveChannelId(ref)
        val details = api("/api/v1/channels/$id") { o, _, base ->
            o ?: throw java.io.IOException("Malformed channel response")
            val ch = ChannelItem(
                id = o.str("authorId") ?: id,
                name = o.str("author") ?: "",
                avatarUrl = bestThumb(o.arrAt("authorThumbnails"), base),
                subscriberCount = o.long("subCount") ?: -1,
                description = o.str("description"),
            )
            val latest = o.arrAt("latestVideos")?.mapNotNull { it.obj()?.let { v -> mapVideo(v, ch.name, ch.id) } } ?: emptyList()
            ChannelDetails(ch, bestThumb(o.arrAt("authorBanners"), base), Page(latest, null))
        }
        val videos = runCatching { channelVideosPage(details.channel.id, null, details.channel.name) }.getOrNull()
        return if (videos != null && videos.items.isNotEmpty()) details.copy(videos = videos) else details
    }

    override suspend fun channelVideos(channelId: String, page: Any?): Page<VideoItem> {
        val c = page as? ChannelCursor
        return channelVideosPage(channelId, c?.continuation, c?.name)
    }

    override suspend fun channelLivestreams(channelId: String, page: Any?): Page<VideoItem> {
        val c = page as? ChannelCursor
        return channelVideosPage(channelId, c?.continuation, c?.name, tab = "streams")
    }

    private suspend fun channelVideosPage(channelId: String, continuation: String?, name: String?, tab: String = "videos"): Page<VideoItem> {
        val q = continuation?.let { "?continuation=${enc(it)}" } ?: ""
        return api("/api/v1/channels/$channelId/$tab$q") { o, a, _ ->
            val arr = o?.arrAt("videos") ?: a ?: throw java.io.IOException("Malformed response")
            val videos = arr.mapNotNull { it.obj() }.filterNot { tab == "streams" && it.bool("isUpcoming") == true }.mapNotNull { mapVideo(it, name, channelId) }
            Page(videos, o?.str("continuation")?.let { ChannelCursor(channelId, it, name) })
        }
    }

    // ---- playlists ----

    private data class PlaylistCursor(val page: Int)

    override suspend fun playlistPage(id: String, cursor: Any?): PlaylistPage {
        val p = (cursor as? PlaylistCursor)?.page ?: 1
        return api("/api/v1/playlists/${enc(id)}?page=$p") { o, _, _ ->
            o ?: throw java.io.IOException("Malformed playlist response")
            val raw = o.arrAt("videos") ?: throw java.io.IOException("Malformed playlist response")
            val items = raw.mapNotNull { it.obj()?.let { v -> mapVideo(v) } }
            // Pages are numbered and an empty one marks the end; the last entry's index can say so a request sooner.
            val count = o.long("videoCount")
            val lastIndex = raw.lastOrNull()?.obj()?.long("index")
            val done = raw.isEmpty() || (count != null && lastIndex != null && lastIndex + 1 >= count)
            PlaylistPage(
                name = if (p == 1) o.str("title") else null,
                items = items,
                unavailable = raw.size - items.size,
                next = if (done) null else PlaylistCursor(p + 1),
            )
        }
    }

    // ---- streams ----

    override suspend fun resolve(videoId: String, quality: AudioQuality): ResolvedStream {
        val (r, base) = pool.withInstance(null, perInstanceTimeoutMs = 12_000) { base ->
            val o = Http.apiClient.getJson("$base/api/v1/videos/$videoId?local=true").obj() ?: throw java.io.IOException("Malformed response")
            o.str("error")?.let { throw java.io.IOException(it.lineSequence().first().take(120)) }
            val candidates = o.arrAt("adaptiveFormats")?.mapNotNull { it.obj() }
                ?.filter { (it.str("type") ?: "").startsWith("audio/") && it.str("url") != null }
                ?.filter { f -> f.objAt("audioTrack")?.bool("audioIsDefault") != false }
                ?.map { f ->
                    val type = f.str("type")!!
                    val mime = type.substringBefore(';').trim()
                    val url = absolutize(f.str("url"), base)!!
                    AudioCandidate(
                        url = url,
                        mimeType = mime,
                        ext = when (f.str("container")) { "webm" -> "webm"; "m4a", "mp4" -> "m4a"; else -> AudioPicker.extForMime(mime) },
                        bitrate = (f.long("bitrate") ?: 0).toInt(),
                        contentLength = f.long("clen")?.takeIf { it > 0 } ?: AudioPicker.clenFromUrl(url),
                        isOpus = "opus" in type,
                    )
                } ?: emptyList()
            val live = o.bool("liveNow") == true
            val best = (if (live) null else AudioPicker.pick(candidates, quality))
                ?: HlsMaster.candidate(absolutize(o.str("hlsUrl"), base), quality)
                ?: throw IllegalStateException("No audio streams found")
            best to o
        }
        val (best, o) = r
        val live = o.bool("liveNow") == true
        val duration = if (live) -1 else o.long("lengthSeconds") ?: -1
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
            channelName = o.str("author"),
            channelId = o.str("authorId"),
            durationSec = duration,
            thumbnailUrl = YouTubeLinks.videoThumbnail(videoId, "hqdefault"),
            isLive = live,
            isHls = best.isHls,
            mayBePartial = best.isHls && !live,
            lifetimeMs = LIVE_LIFETIME_MS.takeIf { live },
            chapters = Chapters.of(emptyList(), o.str("description"), duration),
        )
    }
}
