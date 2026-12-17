package dev.ytlisten.extract

import dev.ytlisten.core.MusicLinkKind
import dev.ytlisten.core.MusicService
import dev.ytlisten.core.SoundCloudId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.OkHttpClient
import org.schabi.newpipe.extractor.ListExtractor
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.stream.StreamInfoItem

/** SoundCloud links: a track, a set (album or playlist), or an artist's page. */
object SoundCloudLinks {
    data class Ref(val kind: MusicLinkKind, val url: String)

    private val PAGE = Regex(
        """(?i)(?<![\w.-])(?:https?://)?(?:www\.|m\.)?soundcloud\.com/([a-z0-9_-]+)(?:/([a-z0-9_-]+)(?:/([a-z0-9_-]+))?)?/?(?:[?#][^\s<>"']*)?(?=$|[\s<>"'),.!?\]])""",
    )
    private val SHORT = Regex("""(?i)\b(?:https?://)?(?:on\.soundcloud\.com|soundcloud\.app\.goo\.gl)/[A-Za-z0-9]+""")

    /** First path segments that are SoundCloud's own pages, not an artist. */
    private val RESERVED = setOf(
        "discover", "search", "stream", "you", "upload", "charts", "settings", "messages", "notifications", "pages",
        "terms-of-use", "imprint", "jobs", "signin", "signup", "logout", "pro", "creators", "mobile", "tags", "people",
        "popular", "feed", "artist-pro", "go", "connect", "embed", "player",
    )

    /** An artist's own song lists, opened as that artist's tracks. */
    private val ARTIST_TABS = setOf("tracks", "popular-tracks")

    /** The SoundCloud page [text] links to, if it holds a full link. Never touches the network. */
    fun parse(text: String): Ref? {
        for (m in PAGE.findAll(text)) {
            val (user, second, third) = m.destructured
            if (user.lowercase() in RESERVED) continue
            val base = "https://soundcloud.com/$user"
            val ref = when {
                second.isEmpty() -> Ref(MusicLinkKind.ARTIST, base)
                second.lowercase() in ARTIST_TABS && third.isEmpty() -> Ref(MusicLinkKind.ARTIST, base)
                second.equals("sets", ignoreCase = true) && third.isNotEmpty() -> Ref(MusicLinkKind.PLAYLIST, "$base/sets/$third")
                // Secret links (a third segment) and an artist's reposts, likes or follows aren't song lists Listen reads.
                third.isEmpty() && second.lowercase() !in NOT_TRACKS -> Ref(MusicLinkKind.TRACK, "$base/$second")
                else -> null
            }
            if (ref != null) return ref
        }
        return null
    }

    /** Where each full track link in [text] starts, with the track's [SoundCloudId]. */
    fun tracks(text: String): List<Pair<Int, String>> =
        PAGE.findAll(text).mapNotNull { m -> trackId(m.value)?.let { m.range.first to it } }.toList()

    /** The [SoundCloudId] of the track page [url] leads to; null for anything else, private links included. */
    fun trackId(url: String?): String? {
        val ref = url?.let(::parse)?.takeIf { it.kind == MusicLinkKind.TRACK } ?: return null
        val (artist, track) = ref.url.removePrefix("https://soundcloud.com/").split('/', limit = 2)
        return SoundCloudId.of(artist, track)
    }

    private val NOT_TRACKS = setOf("sets", "albums", "reposts", "likes", "followers", "following", "comments", "spotlight")

    /** A short share link in [text], with a scheme. */
    fun shortLink(text: String): String? =
        SHORT.find(text)?.value?.let { if (it.startsWith("http", ignoreCase = true)) it else "https://$it" }

    fun find(text: String?): String? {
        if (text == null) return null
        val page = PAGE.findAll(text).firstOrNull { parse(it.value) != null }
        val short = SHORT.find(text)
        return listOfNotNull(page, short).minByOrNull { it.range.first }?.value?.let(MusicLinks::trimLink)
    }

    private val SEPARATOR = Regex("""\s+[-–—]\s+""")
    private val VERSION_WORDS = Regex("""(?i)\b(?:remix|mix|edit|version|bootleg|flip|rework|vip|remaster(?:ed)?|live|acoustic|instrumental|demo)\b""")

    /**
     * A SoundCloud upload as a song to look for. Labels and fans often upload as "Artist - Title", so when the
     * part before the dash isn't the uploader and the part after isn't a version note ("- Radio Edit"), the
     * former is taken as the artist.
     */
    fun track(title: String, uploader: String, durationSec: Long): MusicTrack {
        val ms = if (durationSec > 0) durationSec * 1000 else -1
        val parts = title.split(SEPARATOR, limit = 2)
        if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) {
            val (left, right) = parts.map { it.trim() }
            val leftIsUploader = TrackMatcher.tokens(left) == TrackMatcher.tokens(uploader.replace(UPLOADER_SUFFIX, ""))
            return when {
                leftIsUploader -> MusicTrack(right, listOf(uploader.replace(UPLOADER_SUFFIX, "").trim()), ms)
                VERSION_WORDS.containsMatchIn(right) -> MusicTrack(title.trim(), listOfNotNull(uploader.trim().takeIf { it.isNotEmpty() }), ms)
                else -> MusicTrack(right, listOf(left), ms)
            }
        }
        return MusicTrack(title.trim(), listOfNotNull(uploader.replace(UPLOADER_SUFFIX, "").trim().takeIf { it.isNotEmpty() }), ms)
    }

    private val UPLOADER_SUFFIX = Regex("""(?i)\s*\((?:official|music)\)\s*$|\s+official\s*$""")
}

/**
 * Reads SoundCloud song lists through NewPipeExtractor's SoundCloud service. The tracks' audio comes from
 * [SoundCloudBackend]. Listen never searches SoundCloud.
 */
class SoundCloudClient(private val client: OkHttpClient = Http.client) : MusicLinkSource {
    override val service = MusicService.SOUNDCLOUD

    override suspend fun fetch(link: String): MusicEntity {
        val ref = SoundCloudLinks.parse(link)
            ?: SoundCloudLinks.shortLink(link)?.let { SoundCloudLinks.parse(expandShortLink(client, it)) }
            ?: throw MusicLinkException("That SoundCloud link doesn't lead to a track, set or artist.")
        NewPipeInit.ensure()
        return try {
            runInterruptible(Dispatchers.IO) { read(ref) }
        } catch (e: ContentNotAvailableException) {
            throw MusicLinkException("SoundCloud didn't share that ${ref.kind.noun}. It may be private or removed.")
        }
    }

    private fun read(ref: SoundCloudLinks.Ref): MusicEntity {
        val sc = ServiceList.SoundCloud
        return when (ref.kind) {
            MusicLinkKind.TRACK -> {
                val e = sc.getStreamExtractor(ref.url)
                try {
                    e.fetchPage()
                } catch (unavailable: ContentNotAvailableException) {
                    // Go+ and region-blocked tracks still say what they are, which is enough to find them on YouTube.
                    if (runCatching { e.name }.getOrNull().isNullOrBlank()) throw unavailable
                }
                val song = SoundCloudLinks.track(e.name, e.uploaderName.orEmpty(), e.length)
                MusicEntity(ref.kind, e.name, listOf(song.copy(soundCloudId = SoundCloudLinks.trackId(ref.url))))
            }
            MusicLinkKind.ARTIST -> {
                val channel = sc.getChannelExtractor(ref.url).apply { fetchPage() }
                val tab = channel.tabs.firstOrNull { ChannelTabs.TRACKS in it.contentFilters }
                    ?: throw MusicLinkException("${channel.name} has no tracks on SoundCloud.")
                val tracks = sc.getChannelTabExtractor(tab).apply { fetchPage() }
                val items = collect(tracks, ARTIST_LIMIT) { it as? StreamInfoItem }
                MusicEntity(ref.kind, channel.name, items.map { toTrack(it) })
            }
            else -> {
                val list = sc.getPlaylistExtractor(ref.url).apply { fetchPage() }
                MusicEntity(ref.kind, list.name, collect(list, LIST_LIMIT) { it }.map { toTrack(it) })
            }
        }
    }

    private fun toTrack(s: StreamInfoItem) = SoundCloudLinks.track(s.name, s.uploaderName.orEmpty(), s.duration)
        .copy(soundCloudId = SoundCloudLinks.trackId(s.url))

    /** Items from [extractor]'s pages, up to [limit]. */
    private fun <I : org.schabi.newpipe.extractor.InfoItem, R> collect(
        extractor: ListExtractor<I>, limit: Int, map: (I) -> R?,
    ): List<R> {
        val out = ArrayList<R>()
        var page = extractor.initialPage
        while (true) {
            page.items.mapNotNullTo(out, map)
            val next = page.nextPage
            if (out.size >= limit || !Page.isValid(next)) break
            page = extractor.getPage(next)
        }
        return out.take(limit)
    }

    companion object {
        /** Like Spotify's embed page, read at most this many songs of a set. */
        const val LIST_LIMIT = 100
        /** An artist's newest uploads. */
        const val ARTIST_LIMIT = 20
    }
}

internal val MusicLinkKind.noun get() = when (this) {
    MusicLinkKind.TRACK -> "song"
    MusicLinkKind.ALBUM -> "album"
    MusicLinkKind.PLAYLIST -> "playlist"
    MusicLinkKind.ARTIST -> "artist"
}
