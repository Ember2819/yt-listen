package dev.ytlisten.extract

import dev.ytlisten.core.Chapter
import dev.ytlisten.core.Chapters
import dev.ytlisten.core.AudioQuality
import dev.ytlisten.core.ChannelDetails
import dev.ytlisten.core.ChannelItem
import dev.ytlisten.core.Page
import dev.ytlisten.core.SearchFilter
import dev.ytlisten.core.SearchItem
import dev.ytlisten.core.VideoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.ListExtractor.InfoItemsPage
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.GeographicRestrictionException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.playlist.PlaylistExtractor
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.services.youtube.extractors.YoutubeMixPlaylistExtractor
import org.schabi.newpipe.extractor.services.youtube.extractors.YoutubePlaylistExtractor
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import java.time.Instant
import java.util.Locale

/** NewPipe's [Downloader] implemented with OkHttp. */
class NewPipeOkHttpDownloader(private val client: OkHttpClient) : Downloader() {
    override fun execute(request: Request): Response {
        val method = request.httpMethod()
        val data = request.dataToSend()
        val body = when {
            data != null -> data.toRequestBody()
            method == "POST" || method == "PUT" -> ByteArray(0).toRequestBody()
            else -> null
        }
        val builder = okhttp3.Request.Builder().url(request.url()).method(method, body)
            .header("User-Agent", Http.BROWSER_UA)
        request.headers().forEach { (name, values) ->
            builder.removeHeader(name)
            values.forEach { builder.addHeader(name, it) }
        }
        client.newCall(builder.build()).execute().use { resp ->
            if (resp.code == 429) throw ReCaptchaException("reCaptcha challenge requested (HTTP 429)", request.url())
            val responseBody = resp.body?.string()
            return Response(resp.code, resp.message, resp.headers.toMultimap(), responseBody, resp.request.url.toString())
        }
    }
}

object NewPipeInit {
    @Volatile private var initialised = false

    @Synchronized
    fun ensure() {
        if (initialised) return
        val locale = Locale.getDefault()
        val loc = runCatching { Localization.fromLocale(locale) }.getOrDefault(Localization.DEFAULT)
        val country = locale.country.takeIf { it.length == 2 }?.let { ContentCountry(it) } ?: ContentCountry.DEFAULT
        NewPipe.init(NewPipeOkHttpDownloader(Http.client), loc, country)
        initialised = true
    }
}

/** In-process extraction via NewPipeExtractor (no server involved). */
class NewPipeBackend : SearchBackend, ChannelBackend, StreamBackend, PlaylistBackend {
    override val name = "NewPipe"
    private val yt get() = ServiceList.YouTube

    private suspend fun <T> blocking(block: () -> T): T {
        NewPipeInit.ensure()
        return runInterruptible(Dispatchers.IO) { block() }
    }

    // ---- search ----

    private data class SearchCursor(val query: String, val filter: String, val page: org.schabi.newpipe.extractor.Page)

    override suspend fun search(query: String, filter: SearchFilter, page: Any?): Page<SearchItem> = blocking {
        val f = when (filter) {
            SearchFilter.ALL -> YoutubeSearchQueryHandlerFactory.ALL
            SearchFilter.VIDEOS -> YoutubeSearchQueryHandlerFactory.VIDEOS
            SearchFilter.CHANNELS -> YoutubeSearchQueryHandlerFactory.CHANNELS
        }
        val handler = yt.searchQHFactory.fromQuery(query, listOf(f), "")
        val (items, next) = if (page is SearchCursor) {
            val more = SearchInfo.getMoreItems(yt, handler, page.page)
            more.items to more.nextPage
        } else {
            val info = SearchInfo.getInfo(yt, handler)
            info.relatedItems to info.nextPage
        }
        Page(
            items.mapNotNull { mapItem(it) },
            next?.takeIf { org.schabi.newpipe.extractor.Page.isValid(it) }?.let { SearchCursor(query, f, it) },
        )
    }

    /** YouTube Music's "Songs" results: official album audio with exact lengths, for matching songs from elsewhere. */
    suspend fun musicSongs(query: String): List<VideoItem> = blocking {
        val handler = yt.searchQHFactory.fromQuery(query, listOf(YoutubeSearchQueryHandlerFactory.MUSIC_SONGS), "")
        SearchInfo.getInfo(yt, handler).relatedItems.mapNotNull { (it as? StreamInfoItem)?.let { s -> mapStream(s) } }
            // YouTube Music lists songs with small square art; use the video's own artwork like every other result.
            .map { it.copy(thumbnailUrl = YouTubeLinks.videoThumbnail(it.id)) }
    }

    override suspend fun suggestions(query: String): List<String> = blocking {
        yt.suggestionExtractor.suggestionList(query) ?: emptyList()
    }

    private fun mapItem(item: InfoItem): SearchItem? = when (item) {
        is StreamInfoItem -> mapStream(item)?.let { SearchItem.Video(it) }
        is ChannelInfoItem -> mapChannel(item)?.let { SearchItem.Channel(it) }
        else -> null
    }

    private fun mapStream(item: StreamInfoItem, fallbackChannelName: String? = null, fallbackChannelId: String? = null): VideoItem? {
        val id = runCatching { yt.streamLHFactory.getId(item.url) }.getOrNull() ?: return null
        val live = item.streamType == StreamType.LIVE_STREAM || item.streamType == StreamType.AUDIO_LIVE_STREAM
        return VideoItem(
            id = id,
            title = item.name ?: "",
            channelName = item.uploaderName?.takeIf { it.isNotBlank() } ?: fallbackChannelName ?: "",
            channelId = item.uploaderUrl?.let { channelIdFromUrl(it) } ?: fallbackChannelId,
            durationSec = if (live) -1 else item.duration,
            thumbnailUrl = bestImage(item.thumbnails) ?: YouTubeLinks.videoThumbnail(id),
            viewCount = item.viewCount,
            uploadedText = item.textualUploadDate,
            isLive = live,
        )
    }

    private fun mapChannel(item: ChannelInfoItem): ChannelItem? {
        val id = channelIdFromUrl(item.url) ?: return null
        return ChannelItem(
            id = id,
            name = item.name ?: "",
            avatarUrl = bestImage(item.thumbnails),
            subscriberCount = item.subscriberCount,
            description = item.description,
            videoCount = item.streamCount,
        )
    }

    private fun channelIdFromUrl(url: String): String? =
        runCatching { yt.channelLHFactory.getId(url) }.getOrNull()?.removePrefix("channel/")?.takeIf { YouTubeLinks.isChannelId(it) }
            ?: Regex("/channel/(UC[A-Za-z0-9_-]{22})").find(url)?.groupValues?.get(1)

    // ---- channels ----

    private data class ChannelCursor(val handler: ListLinkHandler, val page: org.schabi.newpipe.extractor.Page, val channelName: String?, val channelId: String)

    override suspend fun channel(ref: ChannelRef): ChannelDetails = blocking {
        val info = ChannelInfo.getInfo(yt, ref.url)
        val id = info.id?.removePrefix("channel/")?.takeIf { YouTubeLinks.isChannelId(it) }
            ?: channelIdFromUrl(info.url) ?: (ref as? ChannelRef.Id)?.id
            ?: throw IllegalStateException("Could not determine channel id")
        val channel = ChannelItem(
            id = id,
            name = info.name ?: "",
            avatarUrl = bestImage(info.avatars),
            subscriberCount = info.subscriberCount,
            description = info.description,
        )
        val tab = info.tabs.firstOrNull { ChannelTabs.VIDEOS in it.contentFilters }
            ?: yt.channelTabLHFactory.fromQuery("channel/$id", listOf(ChannelTabs.VIDEOS), "")
        val videos = runCatching { loadTab(tab, null, channel.name, id) }.getOrElse { Page(emptyList(), null) }
        ChannelDetails(channel, bestImage(info.banners), videos)
    }

    override suspend fun channelVideos(channelId: String, page: Any?): Page<VideoItem> = blocking {
        if (page is ChannelCursor) {
            loadTab(page.handler, page.page, page.channelName, page.channelId)
        } else {
            val handler = yt.channelTabLHFactory.fromQuery("channel/$channelId", listOf(ChannelTabs.VIDEOS), "")
            loadTab(handler, null, null, channelId)
        }
    }

    override suspend fun channelLivestreams(channelId: String, page: Any?): Page<VideoItem> = blocking {
        if (page is ChannelCursor) {
            loadTab(page.handler, page.page, page.channelName, page.channelId)
        } else {
            val handler = yt.channelTabLHFactory.fromQuery("channel/$channelId", listOf(ChannelTabs.LIVESTREAMS), "")
            loadTab(handler, null, null, channelId)
        }
    }

    private fun loadTab(handler: ListLinkHandler, page: org.schabi.newpipe.extractor.Page?, channelName: String?, channelId: String): Page<VideoItem> {
        val (items, next) = if (page == null) {
            val info = ChannelTabInfo.getInfo(yt, handler)
            info.relatedItems to info.nextPage
        } else {
            val more = ChannelTabInfo.getMoreItems(yt, handler, page)
            more.items to more.nextPage
        }
        val videos = items.filterIsInstance<StreamInfoItem>()
            .filterNot { ChannelTabs.LIVESTREAMS in handler.contentFilters && it.isScheduled() }
            .mapNotNull { mapStream(it, channelName, channelId) }
        return Page(videos, next?.takeIf { org.schabi.newpipe.extractor.Page.isValid(it) }?.let { ChannelCursor(handler, it, channelName, channelId) })
    }

    // ---- playlists ----

    /** Continues a playlist on the extractor that read its first page. Equal when it points at the same page. */
    private class PlaylistCursor(val extractor: PlaylistExtractor, val page: org.schabi.newpipe.extractor.Page) {
        private val key = listOf(page.url, page.id, page.ids?.joinToString(","), page.body?.contentHashCode()).joinToString("|")
        override fun equals(other: Any?) = other is PlaylistCursor && other.key == key
        override fun hashCode() = key.hashCode()
    }

    override suspend fun playlistPage(id: String, cursor: Any?): PlaylistPage = blocking {
        if (cursor is PlaylistCursor) {
            playlistPageOf(cursor.extractor, cursor.extractor.getPage(cursor.page), name = null)
        } else {
            val extractor = openPlaylist(id)
            playlistPageOf(extractor, extractor.initialPage, runCatching { extractor.name }.getOrNull())
        }
    }

    private fun openPlaylist(id: String): PlaylistExtractor {
        val url = "https://www.youtube.com/playlist?list=$id"
        // NewPipe reads every RD… id as an endless mix, but RDCLAK… ids are YouTube Music's fixed playlists,
        // which youtube.com serves like any other playlist.
        val extractor = if (id.startsWith("RDCLAK")) {
            YoutubePlaylistExtractor(yt, ListLinkHandler(url, url, id, emptyList(), ""))
        } else {
            yt.getPlaylistExtractor(url)
        }
        try {
            extractor.fetchPage()
        } catch (e: ContentNotAvailableException) {
            // YouTube's own "This playlist is private / does not exist" alert. A region block might still be
            // readable through an instance elsewhere, so that one is left for the next source.
            if (e is GeographicRestrictionException) throw e
            throw PlaylistUnavailableException("This playlist is private, deleted or unavailable", e)
        }
        return extractor
    }

    private fun playlistPageOf(extractor: PlaylistExtractor, page: InfoItemsPage<StreamInfoItem>, name: String?): PlaylistPage {
        val items = page.items.mapNotNull { mapStream(it) }
        return PlaylistPage(
            name = name,
            items = items,
            // Entries NewPipe couldn't parse (private and deleted videos have no length or channel) plus any
            // whose link held no video id.
            unavailable = page.errors.size + (page.items.size - items.size),
            next = page.nextPage?.takeIf { org.schabi.newpipe.extractor.Page.isValid(it) }?.let { PlaylistCursor(extractor, it) },
            endless = extractor is YoutubeMixPlaylistExtractor,
        )
    }

    // ---- streams ----

    override suspend fun resolve(videoId: String, quality: AudioQuality): ResolvedStream {
        val info = blocking { StreamInfo.getInfo(yt, "https://www.youtube.com/watch?v=$videoId") }
        val live = info.streamType == StreamType.LIVE_STREAM || info.streamType == StreamType.AUDIO_LIVE_STREAM
        // A stream that has just ended is still in pieces like a live one, until YouTube makes ordinary files of it.
        val best = (if (live) null else pickFile(info, quality))
            ?: HlsMaster.candidate(info.hlsUrl, quality)
            ?: throw IllegalStateException("No audio streams found")
        return ResolvedStream(
            url = best.url,
            mimeType = best.mimeType,
            ext = best.ext,
            bitrate = best.bitrate,
            contentLength = best.contentLength,
            headers = headersFor(best.url),
            source = name,
            backend = name,
            title = info.name,
            channelName = info.uploaderName,
            channelId = info.uploaderUrl?.let { channelIdFromUrl(it) },
            durationSec = if (live) -1 else info.duration,
            thumbnailUrl = bestImage(info.thumbnails),
            isLive = live,
            isHls = best.isHls,
            mayBePartial = best.isHls && !live,
            lifetimeMs = LIVE_LIFETIME_MS.takeIf { live },
            chapters = Chapters.of(
                info.streamSegments.orEmpty().map { Chapter(it.startTimeSeconds * 1000L, it.title.orEmpty()) },
                info.description?.content,
                if (live) -1 else info.duration,
            ),
        )
    }

    private fun pickFile(info: StreamInfo, quality: AudioQuality): AudioCandidate? {
        val streams = info.audioStreams.filter {
            it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP &&
                (it.format == MediaFormat.M4A || it.format == MediaFormat.WEBMA_OPUS || it.format == MediaFormat.WEBMA || it.format == MediaFormat.OPUS || it.format == MediaFormat.MP3)
        }
        // Prefer the original audio track over dubbed / descriptive tracks.
        val original = streams.filter { it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL }.ifEmpty { streams }
        return AudioPicker.pick(original.map { s -> s.toCandidate() }, quality)
    }

    private fun AudioStream.toCandidate(): AudioCandidate {
        val fmt = format
        val mime = fmt?.mimeType ?: "audio/mp4"
        val ext = when (fmt) {
            MediaFormat.M4A -> "m4a"
            MediaFormat.WEBMA_OPUS, MediaFormat.WEBMA -> "webm"
            MediaFormat.OPUS -> "opus"
            MediaFormat.MP3 -> "mp3"
            else -> AudioPicker.extForMime(mime)
        }
        val br = (if (averageBitrate > 0) averageBitrate * 1000 else if (bitrate > 0) bitrate else 0)
        val len = runCatching { itagItem?.contentLength ?: -1L }.getOrDefault(-1L).takeIf { it > 0 } ?: AudioPicker.clenFromUrl(content)
        return AudioCandidate(content, if (ext == "webm") "audio/webm" else mime, ext, br, len, fmt == MediaFormat.WEBMA_OPUS || fmt == MediaFormat.OPUS)
    }

    companion object {
        /** googlevideo URLs minted for a given innertube client must be fetched with that client's User-Agent. */
        fun headersFor(url: String): Map<String, String> {
            val ua = runCatching {
                when {
                    YoutubeParsingHelper.isVisionOsStreamingUrl(url) -> YoutubeParsingHelper.getVisionOsUserAgent(Localization.DEFAULT)
                    else -> null
                }
            }.getOrNull()
            return if (ua != null) {
                mapOf("User-Agent" to ua)
            } else {
                mapOf("User-Agent" to Http.BROWSER_UA, "Origin" to "https://www.youtube.com", "Referer" to "https://www.youtube.com/")
            }
        }

        fun bestImage(images: List<Image>?): String? =
            images?.filter { !it.url.isNullOrBlank() }?.maxByOrNull { it.height.coerceAtLeast(0) * 10_000 + it.width.coerceAtLeast(0) }?.url
    }
}

/** A stream that hasn't started. NewPipe lists it as a video without a length, dated when it is due. */
internal fun StreamInfoItem.isScheduled(now: Instant = Instant.now()): Boolean =
    streamType == StreamType.VIDEO_STREAM && duration < 0 && uploadDate?.offsetDateTime()?.toInstant()?.isAfter(now) == true
