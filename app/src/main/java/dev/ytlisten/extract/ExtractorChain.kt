package dev.ytlisten.extract

import dev.ytlisten.core.AudioQuality
import dev.ytlisten.core.ChannelDetails
import dev.ytlisten.core.Chapter
import dev.ytlisten.core.Page
import dev.ytlisten.core.SearchFilter
import dev.ytlisten.core.SearchItem
import dev.ytlisten.core.SearchRepository
import dev.ytlisten.core.SettingsRepository
import dev.ytlisten.core.SoundCloudId
import dev.ytlisten.core.NavidromeId
import dev.ytlisten.core.MusicLinkKind
import dev.ytlisten.core.MusicLinkMatches
import dev.ytlisten.core.MusicService
import dev.ytlisten.core.VideoItem
import dev.ytlisten.core.XId
import dev.ytlisten.core.YouTubePlaylist
import dev.ytlisten.platform.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Runs an operation against an ordered list of backends, each bounded by a timeout, returning the first success.
 * When all fail, throws [AllSourcesFailedException] with a readable summary like
 * "All sources failed: NewPipe (HTTP 403), Piped (timeout), Invidious (no connection)".
 */
object Chain {
    private const val TAG = "ExtractorChain"

    suspend fun <B : Backend, T> firstSuccess(
        what: String,
        backends: List<B>,
        timeoutMs: (B) -> Long,
        block: suspend (B) -> T,
    ): Pair<T, B> {
        val failures = ArrayList<Pair<String, Throwable>>()
        for (b in backends) {
            try {
                val r = withTimeout(timeoutMs(b)) { block(b) }
                if (failures.isNotEmpty()) AppLog.i(TAG, "$what succeeded with ${b.name} after: ${summary(failures)}")
                return r to b
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive() // a caller's own timeout isn't this backend's failure
                failures += b.name to e
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                AppLog.w(TAG, "$what failed on ${b.name}: ${e.message}")
                failures += b.name to e
            }
        }
        throw failed(what, failures)
    }

    fun failed(what: String, failures: List<Pair<String, Throwable>>): AllSourcesFailedException {
        val msg = when {
            failures.isEmpty() -> "No sources available for $what"
            failures.all { ErrorText.isNetwork(it.second) && ErrorText.short(it.second) != "timeout" } -> "No internet connection"
            else -> "All sources failed: ${summary(failures)}"
        }
        return AllSourcesFailedException(msg, failures)
    }

    fun summary(failures: List<Pair<String, Throwable>>) =
        failures.joinToString(", ") { (n, e) -> "$n (${ErrorText.short(e)})" }
}

/**
 * Resolves a playable audio URL for a video through NewPipe → Piped → Invidious → yt-dlp, with a short-lived cache.
 * A SoundCloud track ([SoundCloudId]) only ever resolves through [soundCloud], a video on X ([XId]) through [x], and a
 * song on the listener's Navidrome server ([NavidromeId]) through [navidrome].
 */
class StreamResolver(
    private val settings: SettingsRepository,
    private val newPipe: NewPipeBackend,
    private val piped: PipedBackend,
    private val invidious: InvidiousBackend,
    val ytDlp: YtDlpBackend,
    private val soundCloud: SoundCloudBackend = SoundCloudBackend(),
    private val navidrome: NavidromeBackend? = null,
    private val x: XBackend = XBackend(),
    /** Told the chapters of every stream resolved, none included. */
    private val onChapters: (id: String, chapters: List<Chapter>) -> Unit = { _, _ -> },
) {
    private val cache = ResolvedStreamCache()

    suspend fun resolve(
        videoId: String,
        exclude: Set<String> = emptySet(),
        useCache: Boolean = true,
        quality: AudioQuality? = null,
        /** Whether to fall back on yt-dlp, which is slow and heavy, when nothing else works. */
        lastResort: Boolean = true,
    ): ResolvedStream {
        val s = settings.settings.first()
        val q = quality ?: s.audioQuality
        val sessionId = if (NavidromeId.isSong(videoId)) navidrome?.sessionId else null
        if (useCache) {
            cache.get(videoId, q, sessionId, exclude)?.let { return it }
        }
        // SoundCloud tracks, videos on X and server songs have one source, so a rejected URL is retried there with a fresh one
        // rather than excluded.
        val backends = if (SoundCloudId.isTrack(videoId)) listOf(soundCloud)
        else if (XId.isTrack(videoId)) listOf(x)
        else if (NavidromeId.isSong(videoId)) listOfNotNull(navidrome)
        else buildList<StreamBackend> {
            add(newPipe); add(piped); add(invidious)
            if (lastResort && s.enableYtDlpFallback) add(ytDlp)
        }.filter { it.name !in exclude }
        val (stream, _) = Chain.firstSuccess("resolve $videoId", backends, timeoutMs = {
            when (it) {
                is YtDlpBackend -> 120_000L // first run unpacks Python
                is NewPipeBackend, is SoundCloudBackend, is XBackend, is NavidromeBackend -> 25_000L
                else -> 40_000L // instance rotation tries several instances
            }
        }) { it.resolve(videoId, q) }
        if (sessionId != null && sessionId != navidrome?.sessionId) {
            throw IOException("The server account changed during playback")
        }
        cache.put(videoId, stream, q, sessionId)
        // A live stream has none yet, which says nothing about its recording.
        if (!stream.isLive) onChapters(videoId, stream.chapters)
        return stream
    }

    fun invalidate(videoId: String) {
        cache.remove(videoId)
    }
}

/** [SearchRepository] over NewPipe → Piped → Invidious, and [x] for accounts on X. Pages are always continued by the backend that produced them. */
class ChainSearchRepository(
    private val newPipe: NewPipeBackend,
    private val piped: PipedBackend,
    private val invidious: InvidiousBackend,
    private val resolver: StreamResolver,
    /** Where music links' song lists are read from. Songs are only ever searched for on YouTube. */
    musicSources: List<MusicLinkSource>? = null,
    private val x: XClient = XClient(),
) : SearchRepository {
    // A local library launch shouldn't initialize TLS and read the platform certificate store.
    private val musicSources by lazy { musicSources ?: listOf(SpotifyClient(), SoundCloudClient(), PandoraClient()) }
    private val searchBackends: List<SearchBackend> = listOf(newPipe, piped, invidious)
    private val channelBackends: List<ChannelBackend> = listOf(newPipe, piped, invidious)
    private val playlistBackends: List<PlaylistBackend> = listOf(newPipe, piped, invidious)

    private fun timeout(b: Backend) = if (b is NewPipeBackend) 20_000L else 35_000L

    override suspend fun search(query: String, filter: SearchFilter, page: Any?): Page<SearchItem> {
        val q = query.trim()
        if (q.isEmpty()) return Page(emptyList(), null)
        if (page is PageToken) {
            val b = searchBackends.first { it.name == page.backend }
            val r = try {
                withTimeout(timeout(b)) { b.search(q, filter, page.cursor) }
            } catch (e: CancellationException) {
                if (e is TimeoutCancellationException) throw Chain.failed("search", listOf(b.name to e)) else throw e
            } catch (e: Throwable) {
                throw Chain.failed("search", listOf(b.name to e))
            }
            return r.wrap(b.name)
        }
        val (r, b) = Chain.firstSuccess("search", searchBackends, ::timeout) { it.search(q, filter, null) }
        return r.wrap(b.name)
    }

    override suspend fun suggestions(query: String): List<String> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        return try {
            Chain.firstSuccess("suggestions", searchBackends, { 6_000L }) { it.suggestions(q) }.first.distinct().take(12)
        } catch (e: AllSourcesFailedException) {
            emptyList() // suggestions are best-effort
        }
    }

    override suspend fun channel(channelIdOrUrl: String): ChannelDetails {
        XId.username(channelIdOrUrl)?.let { return x.channel(it) }
        val ref = toRef(channelIdOrUrl) ?: throw IllegalArgumentException("Not a YouTube channel: $channelIdOrUrl")
        val (r, b) = Chain.firstSuccess("channel", channelBackends, ::timeout) { it.channel(ref) }
        return r.copy(videos = r.videos.wrap(b.name))
    }

    override suspend fun channelVideos(channelId: String, page: Any?): Page<VideoItem> {
        XId.username(channelId)?.let { return x.videos(it, page as? XClient.Cursor) }
        return channelPage("channel videos", page) { b, cursor -> b.channelVideos(channelId, cursor) }
    }

    override suspend fun channelLivestreams(channelId: String, page: Any?): Page<VideoItem> =
        channelPage("livestreams", page) { b, cursor -> b.channelLivestreams(channelId, cursor) }

    private suspend fun channelPage(what: String, page: Any?, read: suspend (ChannelBackend, cursor: Any?) -> Page<VideoItem>): Page<VideoItem> {
        if (page is PageToken) {
            val b = channelBackends.first { it.name == page.backend }
            val r = try {
                withTimeout(timeout(b)) { read(b, page.cursor) }
            } catch (e: CancellationException) {
                if (e is TimeoutCancellationException) throw Chain.failed(what, listOf(b.name to e)) else throw e
            } catch (e: Throwable) {
                throw Chain.failed(what, listOf(b.name to e))
            }
            return r.wrap(b.name)
        }
        val (r, b) = Chain.firstSuccess(what, channelBackends, ::timeout) { read(it, null) }
        return r.wrap(b.name)
    }

    override suspend fun resolveLink(text: String): SearchItem? {
        val trimmed = text.trim()
        XLinks.parse(trimmed)?.let { return x.open(it) }
        val parsed = YouTubeLinks.parse(trimmed) ?: return null
        val isRawToken = !trimmed.contains('/') && !trimmed.contains('.')
        return try {
            when (parsed) {
                is YouTubeLinks.Parsed.Video -> SearchItem.Video(videoInfo(parsed.id))
                is YouTubeLinks.Parsed.Channel -> SearchItem.Channel(
                    Chain.firstSuccess("channel", channelBackends, ::timeout) { it.channel(parsed.ref) }.first.channel,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // A bare 11-char word might just be a search query, not an id.
            if (isRawToken) null else throw e
        }
    }

    /** Metadata for a single video (via stream resolution, which also warms the stream cache for instant playback). */
    suspend fun videoInfo(id: String): VideoItem {
        val s = resolver.resolve(id)
        return VideoItem(
            id = id,
            title = s.title ?: id,
            channelName = s.channelName ?: "",
            channelId = s.channelId,
            durationSec = s.durationSec,
            thumbnailUrl = if (SoundCloudId.isTrack(id) || XId.isTrack(id)) s.thumbnailUrl else YouTubeLinks.videoThumbnail(id),
            isLive = s.isLive,
        )
    }

    /** Resolves several videos concurrently (a few at a time) so a shared playlist opens fast. */
    override suspend fun resolveVideos(ids: List<String>): List<VideoItem> = coroutineScope {
        val gate = Semaphore(4)
        ids.map { id ->
            async {
                gate.withPermit {
                    try {
                        videoInfo(id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        AppLog.i("ExtractorChain", "Skipping unresolvable video $id: $e")
                        null
                    }
                }
            }
        }.awaitAll().filterNotNull()
    }

    /**
     * The first page comes from the first source that can read it (NewPipe → Piped → Invidious); every later page
     * from that same source, since their cursors don't mix. YouTube saying the playlist is private or gone ends the
     * search at once rather than waiting on instances that will say the same. A source that reads the playlist as
     * having nothing in it at all is only believed when no other source reads more.
     */
    override suspend fun youtubePlaylist(id: String, onProgress: (Int) -> Unit): YouTubePlaylist {
        val listId = YouTubePlaylists.normalizeId(id)
        val failures = ArrayList<Pair<String, Throwable>>()
        var found: Pair<PlaylistPage, PlaylistBackend>? = null
        var empty: Pair<PlaylistPage, PlaylistBackend>? = null
        for (b in playlistBackends) {
            try {
                val page = withTimeout(timeout(b)) { b.playlistPage(listId, null) }
                if (page.items.isEmpty() && page.unavailable == 0 && page.next == null) {
                    if (empty == null) empty = page to b
                    continue
                }
                found = page to b
                break
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                failures += b.name to e
            } catch (e: CancellationException) {
                throw e
            } catch (e: PlaylistUnavailableException) {
                throw e
            } catch (e: Throwable) {
                AppLog.w("ExtractorChain", "Playlist lookup failed on ${b.name}: ${e.javaClass.simpleName}")
                failures += b.name to e
            }
        }
        val (first, backend) = found ?: empty ?: throw Chain.failed("playlist", failures)
        val limits = YouTubePlaylists.Limits(pageTimeoutMs = timeout(backend))
        return YouTubePlaylists.collect(first, limits, onProgress = onProgress) { cursor -> backend.playlistPage(listId, cursor) }
    }

    /** Songs from music links already matched this session, so a retry or a second share of the same list is instant. */
    private val trackMatches = ConcurrentHashMap<MusicTrack, VideoItem>()

    override suspend fun resolveMusicLink(text: String, onProgress: (done: Int, total: Int) -> Unit): MusicLinkMatches? {
        val (service, link) = MusicLinks.findWithService(text) ?: return null
        val source = musicSources.first { it.service == service }
        val entity = source.fetch(link)
        val songs = entity.tracks
        if (songs.isEmpty()) throw MusicLinkException("That ${source.service.label} ${entity.kind.noun} has no songs Listen can look up.")
        onProgress(0, songs.size)
        val done = AtomicInteger()
        val failures = java.util.Collections.synchronizedList(ArrayList<Pair<String, Throwable>>())
        val matched = coroutineScope {
            val gate = Semaphore(4)
            songs.map { song ->
                async {
                    gate.withPermit {
                        (soundCloudTrack(song) ?: matchSong(song, failures)).also { onProgress(done.incrementAndGet(), songs.size) }
                    }
                }
            }.awaitAll()
        }
        val items = matched.filterNotNull().distinctBy { it.id }
        if (items.isEmpty()) {
            // Every lookup failed outright: that's a connection problem, not a song YouTube lacks.
            if (failures.size >= songs.size) throw Chain.failed("${source.service.label} match", failures.take(4))
            val what = if (entity.kind == MusicLinkKind.TRACK) "\u201c${songs[0].title}\u201d" else "any of these songs"
            throw MusicLinkException("Couldn't find $what on YouTube.")
        }
        val name = when {
            entity.kind != MusicLinkKind.ARTIST -> entity.name
            source.service == MusicService.SOUNDCLOUD -> "${entity.name} \u00b7 Latest tracks"
            else -> "${entity.name} \u00b7 Top tracks"
        }
        return MusicLinkMatches(source.service, entity.kind, name, items, songs.size, direct = items.count { SoundCloudId.isTrack(it.id) })
    }

    /** [song] as SoundCloud streams it. Null when it doesn't: Go+, DRM-protected, region-blocked or from another service. */
    private suspend fun soundCloudTrack(song: MusicTrack): VideoItem? {
        val id = song.soundCloudId ?: return null
        return try {
            videoInfo(id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            AppLog.i("ExtractorChain", "$id doesn't play from SoundCloud, looking on YouTube: ${e.message}")
            null
        }
    }

    /**
     * Looks [song] up on YouTube Music's song search first (album audio, exact lengths), then on the regular
     * video search through the backend chain. Null when nothing close enough turned up.
     */
    private suspend fun matchSong(song: MusicTrack, failures: MutableList<Pair<String, Throwable>>): VideoItem? {
        trackMatches[song]?.let { return it }
        val query = TrackMatcher.query(song)
        var lookedUp = false
        val songs = try {
            withTimeout(20_000L) { newPipe.musicSongs(query) }.also { lookedUp = true }
        } catch (e: CancellationException) {
            if (e !is TimeoutCancellationException) throw e
            emptyList()
        } catch (e: Throwable) {
            AppLog.i("ExtractorChain", "YouTube Music search failed for \"$query\": ${e.message}")
            emptyList()
        }
        val best = TrackMatcher.best(song, songs) ?: run {
            val videos = try {
                Chain.firstSuccess("search", searchBackends, ::timeout) { it.search(query, SearchFilter.VIDEOS, null) }
                    .first.items.mapNotNull { (it as? SearchItem.Video)?.video }.also { lookedUp = true }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!lookedUp) failures += "search" to e
                emptyList()
            }
            TrackMatcher.best(song, songs + videos)
        }
        if (best != null) trackMatches[song] = best
        return best
    }

    private fun toRef(s: String): ChannelRef? {
        val t = s.trim()
        if (YouTubeLinks.isChannelId(t)) return ChannelRef.Id(t)
        return (YouTubeLinks.parse(t) as? YouTubeLinks.Parsed.Channel)?.ref
    }

    private fun <T> Page<T>.wrap(backend: String) = Page(items, nextPage?.let { PageToken(backend, it) })
}
