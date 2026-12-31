package dev.ytlisten.ui.preview

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import dev.ytlisten.core.ChannelDetails
import dev.ytlisten.core.ChannelItem
import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.LibraryImportResult
import dev.ytlisten.core.LibraryRepository
import dev.ytlisten.core.OfflineDownloadStatus
import dev.ytlisten.core.LyricLine
import dev.ytlisten.core.NavidromeServer
import dev.ytlisten.core.Chapter
import dev.ytlisten.core.ChaptersRepository
import dev.ytlisten.core.Lyrics
import dev.ytlisten.core.LyricsRepository
import dev.ytlisten.core.ListenRecord
import dev.ytlisten.core.ListeningStats
import dev.ytlisten.core.Page
import dev.ytlisten.core.PlayerController
import dev.ytlisten.core.PlayerState
import dev.ytlisten.core.Playlist
import dev.ytlisten.core.RepeatMode
import dev.ytlisten.core.SavedChannel
import dev.ytlisten.core.SearchFilter
import dev.ytlisten.core.SearchItem
import dev.ytlisten.core.SearchRepository
import dev.ytlisten.core.Settings
import dev.ytlisten.core.SettingsRepository
import dev.ytlisten.core.SortOrder
import dev.ytlisten.core.MusicLinkKind
import dev.ytlisten.core.MusicLinkMatches
import dev.ytlisten.core.Track
import dev.ytlisten.core.VideoItem
import dev.ytlisten.core.XId
import dev.ytlisten.core.YouTubePlaylist
import dev.ytlisten.core.isLiveStream
import dev.ytlisten.core.offlineDownloadStatus
import dev.ytlisten.core.sameQueueAs
import dev.ytlisten.core.upNextIndices
import dev.ytlisten.extract.MusicLinks
import dev.ytlisten.ui.common.UiDeps
import dev.ytlisten.ui.common.asStreamTrack
import dev.ytlisten.ui.common.findYouTubeLink
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * An in-memory stand-in for the engine, for `@Preview`s and UI development:
 * `ListenApp(FakeContainer.create(context))`. With a context it paints its own sample artwork
 * to the cache directory; without one (previews) thumbnails are left empty.
 */
object FakeContainer {
    fun create(
        context: Context? = null,
        empty: Boolean = false,
        playing: Boolean = true,
        settings: Settings = Settings(),
        simulate: Boolean = context != null,
    ): UiDeps {
        val files = context?.let { SampleArt.paint(it, 12) }
        val art: (Int) -> String? = { index -> files?.get(index % files.size) }
        val avatars: (Int) -> String? = { index -> files?.get((index * 5 + 2) % files.size) }
        val library = FakeLibraryRepository(
            if (empty) emptyList() else SampleData.tracks(art),
            if (empty) emptyList() else SampleData.savedChannels(avatars),
            simulate,
        )
        val player = FakePlayerController(if (empty || !playing) emptyList() else library.snapshot.take(5), simulate)
        return UiDeps(
            FakeSettingsRepository(settings), FakeSearchRepository(art, avatars, if (simulate) 650L else 0L), library, player,
            lyrics = LyricsRepository {
                val words = listOf(
                    "There’s a light on the water", "Where the ferry used to turn", "Every window on the harbour",
                    "Holds a little of the sun", "Can we stay for another hour?", "Can we leave the engine off?",
                    "There’s a light on the water", "And it’s almost gone",
                )
                Lyrics(synced = words.mapIndexed { i, line -> LyricLine(1_610_000L + i * 5_000L, line) }, source = "Sample")
            },
            chapters = ChaptersRepository { track ->
                val names = listOf("Opening", "Harbour lights", "Slow ferry", "The long way round", "Low tide (reprise)", "Last window open", "Home")
                val part = track.durationSec * 1000 / names.size
                flowOf(if (track.durationSec < 600) emptyList() else names.mapIndexed { i, name -> Chapter(i * part, name) })
            },
        )
    }
}

private val fakeScope get() = CoroutineScope(SupervisorJob() + Dispatchers.Main)

class FakeSettingsRepository(initial: Settings = Settings()) : SettingsRepository {
    private val value = MutableStateFlow(initial)
    override val settings: Flow<Settings> = value
    override suspend fun update(transform: (Settings) -> Settings) = value.update(transform)
}

class FakeSearchRepository(
    private val art: (Int) -> String? = { null },
    private val avatars: (Int) -> String? = { null },
    private val latency: Long = 0,
) : SearchRepository {
    private val videos get() = SampleData.videos(art)
    private val channels get() = SampleData.channels.mapIndexed { i, c -> c.copy(avatarUrl = avatars(i)) }

    override suspend fun search(query: String, filter: SearchFilter, page: Any?): Page<SearchItem> {
        delay(latency)
        if (query.contains("offline", true)) throw java.net.UnknownHostException()
        if (query.contains("nothing", true)) return Page(emptyList(), null)
        val number = page as? Int ?: 0
        val matchingChannels = if (number == 0 && filter != SearchFilter.VIDEOS) {
            channels.take(if (filter == SearchFilter.CHANNELS) 5 else 1).map { SearchItem.Channel(it) }
        } else emptyList()
        val matchingVideos = if (filter != SearchFilter.CHANNELS) {
            videos.map { SearchItem.Video(it.copy(id = if (number == 0) it.id else "${it.id}-$number")) }
        } else emptyList()
        return Page(matchingChannels + matchingVideos, (number + 1).takeIf { it < 3 && filter != SearchFilter.CHANNELS })
    }

    override suspend fun suggestions(query: String): List<String> {
        delay(latency / 4)
        return listOf(" ambient mix", " live set", " piano", " documentary", " 1 hour").map { query + it }
    }

    override suspend fun channel(channelIdOrUrl: String): ChannelDetails {
        delay(latency)
        if (XId.isAccount(channelIdOrUrl)) return xAccount(channelIdOrUrl)
        val channel = channels.firstOrNull { it.id == channelIdOrUrl } ?: channels.first()
        val own = videos.filter { it.channelId == channel.id }
        val rest = videos.filterNot { it.channelId == channel.id }.map { it.copy(channelId = channel.id, channelName = channel.name, id = it.id + "-c") }
        return ChannelDetails(channel, art(5), Page(own + rest, 1))
    }

    private fun xAccount(id: String): ChannelDetails {
        val channel = channels.first().copy(id = id, videoCount = -1)
        val posts = videos.mapIndexed { i, video ->
            // Every third one is a past livestream.
            val own = checkNotNull(if (i % 3 == 1) XId.broadcast("sample$i") else XId.video("${i + 1}", 1))
            video.copy(id = own, channelId = id, channelName = channel.name)
        }
        return ChannelDetails(channel, art(5), Page(posts, null))
    }

    override suspend fun channelVideos(channelId: String, page: Any?): Page<VideoItem> {
        delay(latency)
        return Page(videos.map { it.copy(id = "${it.id}-p$page", channelId = channelId) }, null)
    }

    override suspend fun channelLivestreams(channelId: String, page: Any?): Page<VideoItem> {
        delay(latency)
        val past = videos.mapIndexed { i, video -> video.copy(id = "past${i}stream".padEnd(11, '-').take(11), channelId = channelId, uploadedText = "Streamed ${video.uploadedText}") }
        val onAir = SampleData.livestream.copy(channelId = channelId, thumbnailUrl = art(0))
        return Page(listOf(onAir) + past.drop(1), null)
    }

    override suspend fun resolveLink(text: String): SearchItem? {
        delay(latency)
        if (findYouTubeLink(text) == null) return null
        return if ("/channel/" in text || "/@" in text) SearchItem.Channel(channels.first()) else SearchItem.Video(videos[2])
    }

    override suspend fun resolveVideos(ids: List<String>): List<VideoItem> {
        delay(latency)
        return ids.mapIndexed { i, id -> videos[i % videos.size].copy(id = id) }
    }

    override suspend fun youtubePlaylist(id: String, onProgress: (Int) -> Unit): YouTubePlaylist {
        delay(latency)
        return YouTubePlaylist("Night drive", videos)
    }

    override suspend fun resolveMusicLink(text: String, onProgress: (done: Int, total: Int) -> Unit): MusicLinkMatches? {
        val (service, link) = MusicLinks.findWithService(text) ?: return null
        // Previews only need to tell one song from a list: a link with a song-like path is one song.
        val single = Regex("""(?i)/track/|spotify:track:|/TR[A-Za-z0-9]{6,}""").containsMatchIn(link) ||
            Regex("""(?i)soundcloud\.com/[^/\s]+/(?!sets/)[^/\s]+""").containsMatchIn(link)
        if (single) {
            delay(latency)
            return MusicLinkMatches(service, MusicLinkKind.TRACK, videos[1].title, listOf(videos[1]), 1)
        }
        val total = 12
        repeat(total) { onProgress(it, total); delay(latency / 6) }
        onProgress(total, total)
        val found = (0 until total - 1).map { videos[it % videos.size].copy(id = "spotify-$it") }
        return MusicLinkMatches(service, MusicLinkKind.PLAYLIST, "Late night drive", found, total)
    }
}

class FakeLibraryRepository(
    tracks: List<Track>,
    channels: List<SavedChannel>,
    private val simulate: Boolean,
) : LibraryRepository {
    private val scope by lazy { fakeScope }
    private val trackState = MutableStateFlow(tracks)
    private val channelState = MutableStateFlow(channels)
    private val playlistState = MutableStateFlow(if (tracks.size > 6) SampleData.playlists(tracks) else emptyList())
    private val recentState = MutableStateFlow(if (tracks.isEmpty()) emptyList() else listOf("ambient mix", "ordered dithering", "field recordings rain"))
    val snapshot: List<Track> get() = trackState.value

    init {
        if (simulate) tracks.filter { it.downloadState == DownloadState.DOWNLOADING }.forEach { download(it.id, it.progress) }
    }

    override fun tracks(sort: SortOrder): Flow<List<Track>> = trackState.map { list ->
        when (sort) {
            SortOrder.RECENTLY_ADDED -> list.sortedByDescending { it.addedAt }
            SortOrder.RECENTLY_PLAYED -> list.sortedByDescending { it.lastPlayedAt ?: 0 }
            SortOrder.TITLE -> list.sortedBy { it.title.lowercase() }
            SortOrder.CHANNEL -> list.sortedBy { it.channelName.lowercase() }
            SortOrder.DURATION -> list.sortedByDescending { it.durationSec }
            SortOrder.MOST_PLAYED -> list.sortedByDescending { it.playCount }
        }
    }

    override fun track(id: String): Flow<Track?> = trackState.map { list -> list.firstOrNull { it.id == id } }
    override fun channels(): Flow<List<SavedChannel>> = channelState
    override fun playlists(): Flow<List<Playlist>> = playlistState
    override fun isInLibrary(videoId: String): Flow<Boolean> = trackState.map { list -> list.any { it.id == videoId } }
    override fun trackIds(): Flow<Set<String>> = trackState.map { list -> list.mapTo(HashSet()) { it.id } }
    override fun recentSearches(): Flow<List<String>> = recentState
    override fun storageUsed(): Flow<Long> = trackState.map { list -> list.sumOf { it.fileSizeBytes } }
    override fun hasOfflineAudio(track: Track): Boolean = track.downloadState == DownloadState.DONE && track.localPath != null

    private fun edit(id: String, change: (Track) -> Track) =
        trackState.update { list -> list.map { if (it.id == id) change(it) else it } }

    private fun download(id: String, from: Float = 0f) {
        scope.launch {
            if (from == 0f) {
                delay(500)
                edit(id) { it.copy(downloadState = DownloadState.RESOLVING) }
                delay(1100)
            }
            var progress = from
            while (progress < 1f && trackState.value.any { it.id == id }) {
                edit(id) { it.copy(downloadState = DownloadState.DOWNLOADING, progress = progress) }
                delay(400)
                progress += 0.012f
            }
            edit(id) { it.copy(downloadState = DownloadState.DONE, progress = 1f, localPath = "/data/audio/$id.m4a", fileSizeBytes = it.durationSec * 16_000) }
        }
    }

    override suspend fun addVideo(video: VideoItem) {
        if (trackState.value.any { it.id == video.id }) return
        trackState.update { it + video.asStreamTrack().copy(addedAt = System.currentTimeMillis(), downloadState = DownloadState.QUEUED) }
        if (simulate) download(video.id)
    }

    override suspend fun addVideos(videos: List<VideoItem>) = videos.forEach { addVideo(it) }
    override suspend fun removeTrack(id: String) = trackState.update { list -> list.filterNot { it.id == id } }
    override suspend fun retryDownload(id: String) {
        enqueueDownloads(setOf(id))
    }

    private fun enqueueDownloads(ids: Set<String>): Int {
        fun canQueue(track: Track) = track.id in ids && track.offlineDownloadStatus(::hasOfflineAudio) == OfflineDownloadStatus.MISSING
        val previous = trackState.getAndUpdate { list ->
            list.map { if (canQueue(it)) it.copy(downloadState = DownloadState.QUEUED, progress = 0f, errorMessage = null) else it }
        }
        val queued = previous.filter(::canQueue)
        if (simulate) queued.forEach { download(it.id) }
        return queued.size
    }
    override suspend fun cancelDownload(id: String) = edit(id) { it.copy(downloadState = DownloadState.PAUSED) }
    override suspend fun clearDownload(id: String) = edit(id) { it.copy(downloadState = DownloadState.PAUSED, localPath = null, fileSizeBytes = 0, progress = 0f) }
    override suspend fun setFavorite(id: String, favorite: Boolean) = edit(id) { it.copy(favorite = favorite) }
    override suspend fun renameTrack(id: String, title: String) = edit(id) { it.copy(title = title.trim().ifEmpty { it.title }) }
    override suspend fun linkServerTrack(id: String, server: NavidromeServer): Boolean {
        if (snapshot.none { it.id == id && it.needsServerLink }) return false
        edit(id) { it.copy(needsServerLink = false) }
        return true
    }

    override suspend fun saveChannel(channel: ChannelItem, autoDownload: Boolean) = channelState.update { list ->
        if (list.any { it.id == channel.id }) list
        else list + SavedChannel(channel.id, channel.name, channel.avatarUrl, System.currentTimeMillis(), autoDownload)
    }
    override suspend fun removeChannel(id: String) = channelState.update { list -> list.filterNot { it.id == id } }
    override suspend fun setChannelAutoDownload(id: String, enabled: Boolean) =
        channelState.update { list -> list.map { if (it.id == id) it.copy(autoDownload = enabled) else it } }
    override suspend fun refreshChannels(): Int {
        delay(900)
        return 0
    }

    override suspend fun createPlaylist(name: String): Long {
        val id = (playlistState.value.maxOfOrNull { it.id } ?: 0) + 1
        playlistState.update { it + Playlist(id, name, emptyList(), System.currentTimeMillis()) }
        return id
    }
    override suspend fun savePlaylist(name: String, videos: List<VideoItem>, download: Boolean): Long {
        val ids = videos.map { it.id }.distinct()
        if (download) addVideos(videos) else trackState.update { existing ->
            val now = System.currentTimeMillis()
            (existing + videos.map { it.asStreamTrack().copy(addedAt = now) }).distinctBy { it.id }
        }
        playlistState.value.firstOrNull { it.name == name && it.trackIds == ids }?.let { return it.id }
        val id = createPlaylist(name)
        editPlaylist(id) { it.copy(trackIds = ids) }
        return id
    }

    override suspend fun downloadPlaylist(id: Long, confirmedTrackIds: Set<String>): Int {
        val members = playlistState.value.firstOrNull { it.id == id }?.trackIds.orEmpty()
        return enqueueDownloads(members.filterTo(mutableSetOf(), confirmedTrackIds::contains))
    }

    override suspend fun syncDevices(scanned: String?, hostAddress: String?, showCode: (String?) -> Unit) =
        "Device sync is unavailable in the sample library."
    override suspend fun exportLibrary(output: java.io.OutputStream): Unit = error("Preview library")
    override suspend fun importLibrary(input: java.io.InputStream, legacyServer: NavidromeServer?): LibraryImportResult = error("Preview library")
    override suspend fun deletePlaylist(id: Long) = playlistState.update { list -> list.filterNot { it.id == id } }
    private fun editPlaylist(id: Long, change: (Playlist) -> Playlist) =
        playlistState.update { list -> list.map { if (it.id == id) change(it) else it } }
    override suspend fun renamePlaylist(id: Long, name: String) = editPlaylist(id) { it.copy(name = name) }
    override suspend fun playlistTrackIds(id: Long): List<String>? = playlistState.value.firstOrNull { it.id == id }?.trackIds
    override suspend fun addToPlaylist(playlistId: Long, trackId: String, index: Int?) = editPlaylist(playlistId) {
        val others = it.trackIds - trackId
        val at = (index ?: others.size).coerceIn(0, others.size)
        it.copy(trackIds = others.take(at) + trackId + others.drop(at))
    }
    override suspend fun removeFromPlaylist(playlistId: Long, trackId: String) =
        editPlaylist(playlistId) { it.copy(trackIds = it.trackIds - trackId) }

    override suspend fun addRecentSearch(query: String) = recentState.update { (listOf(query) + (it - query)).take(12) }
    override suspend fun removeRecentSearch(query: String) = recentState.update { it - query }
    override suspend fun clearRecentSearches() = recentState.update { emptyList() }

    private val listenState = MutableStateFlow(
        if (tracks.isEmpty()) emptyList() else {
            val today = LocalDate.now().toEpochDay()
            val random = java.util.Random(7)
            (0L until 40L).filter { it < 9 || random.nextInt(3) > 0 }.flatMap { ago ->
                tracks.shuffled(random).take(1 + random.nextInt(4)).map { t ->
                    ListenRecord(today - ago, t.id, t.title, t.channelName, (2 + random.nextInt(40)) * 60_000L, 1 + random.nextInt(3))
                }
            }
        },
    )

    override fun listeningStats(today: LocalDate): Flow<ListeningStats> =
        listenState.map { ListeningStats.from(it, today.toEpochDay()) }

    override suspend fun clearListeningStats() = listenState.update { emptyList() }
}

private const val LIVE_WINDOW_MS = 3_600_000L

class FakePlayerController(initial: List<Track>, simulate: Boolean) : PlayerController {
    private var lastOccurrence = 0L
    private fun occurrences(count: Int) = List(count) { ++lastOccurrence }

    private val value = MutableStateFlow(
        if (initial.isEmpty()) PlayerState() else PlayerState(
            current = initial.first(),
            queue = initial,
            queueOccurrences = occurrences(initial.size),
            currentIndex = 0,
            isPlaying = true,
            positionMs = 1_620_000,
            durationMs = initial.first().durationSec * 1000,
            bufferedMs = 2_600_000,
        ),
    )
    override val state: StateFlow<PlayerState> = value

    init {
        if (simulate) fakeScope.launch {
            while (true) {
                delay(500)
                val s = value.value
                val timedOut = s.sleepTimerEndsAt != null && System.currentTimeMillis() >= s.sleepTimerEndsAt!!
                if (timedOut) value.value = s.copy(isPlaying = false, sleepTimerEndsAt = null)
                else if (s.isPlaying) {
                    val next = s.positionMs + (500 * s.speed).toLong()
                    if (s.isLive) value.value = s.copy(positionMs = next.coerceAtMost(s.durationMs - 15_000))
                    else if (next >= s.durationMs) next() else value.value = s.copy(positionMs = next)
                }
            }
        }
    }

    private fun show(queue: List<Track>, index: Int, newQueueShuffle: Boolean? = null) {
        val track = queue.getOrNull(index)
        val newOccurrences = newQueueShuffle?.let { occurrences(queue.size) }
        value.update {
            it.copy(
                current = track,
                queue = queue,
                queueOccurrences = newOccurrences ?: it.queueOccurrences,
                queueRevision = if (newOccurrences != null) it.queueRevision + 1 else it.queueRevision,
                shuffle = newQueueShuffle ?: it.shuffle,
                currentIndex = if (track == null) -1 else index,
                isPlaying = track != null,
                positionMs = if (track?.isLiveStream == true) LIVE_WINDOW_MS - 15_000 else 0,
                durationMs = if (track?.isLiveStream == true) LIVE_WINDOW_MS else (track?.durationSec ?: 0) * 1000,
                bufferedMs = (track?.durationSec ?: 0) * 600,
                isLive = track?.isLiveStream == true,
            )
        }
    }

    override fun playQueue(tracks: List<Track>, startIndex: Int, shuffle: Boolean) {
        show(tracks, startIndex, newQueueShuffle = shuffle)
    }
    override fun playPause() = value.update { it.copy(isPlaying = !it.isPlaying) }
    override fun next() {
        val s = value.value
        if (s.queue.isNotEmpty()) show(s.queue, (s.currentIndex + 1) % s.queue.size)
    }
    override fun previous() {
        val s = value.value
        if (s.queue.isNotEmpty()) show(s.queue, (s.currentIndex - 1 + s.queue.size) % s.queue.size)
    }
    override fun seekTo(positionMs: Long) = value.update { it.copy(positionMs = positionMs) }
    override fun seekToLive() = value.update { it.copy(positionMs = it.durationMs - 15_000) }
    override fun skipToQueueIndex(index: Int) = show(value.value.queue, index)
    override fun playNext(track: Track) = addTracks(listOf(track), playNext = true)
    override fun addToQueue(tracks: List<Track>) = addTracks(tracks, playNext = false)

    private fun addTracks(tracks: List<Track>, playNext: Boolean) {
        if (tracks.isEmpty()) return
        val added = occurrences(tracks.size)
        value.update { s ->
            val index = if (playNext) (s.currentIndex + 1).coerceIn(0, s.queue.size) else s.queue.size
            val queue = s.queue.toMutableList().apply { addAll(index, tracks) }
            val updated = s.copy(
                queue = queue,
                queueOccurrences = s.queueOccurrences.toMutableList().apply { addAll(index, added) },
                queueRevision = s.queueRevision + 1,
            )
            if (s.queue.isNotEmpty()) updated else {
                val first = queue.first()
                updated.copy(
                    current = first,
                    currentIndex = 0,
                    isPlaying = true,
                    positionMs = 0,
                    durationMs = first.durationSec * 1000,
                    bufferedMs = first.durationSec * 600,
                )
            }
        }
    }
    override fun removeFromQueue(index: Int, expected: PlayerState) = value.update { s ->
        if (!s.sameQueueAs(expected) || index !in s.queue.indices || index == s.currentIndex) s
        else s.copy(
            queue = s.queue.filterIndexed { i, _ -> i != index },
            queueOccurrences = s.queueOccurrences.filterIndexed { i, _ -> i != index },
            queueRevision = s.queueRevision + 1,
            currentIndex = if (index < s.currentIndex) s.currentIndex - 1 else s.currentIndex,
        )
    }
    override fun clearUpNext(expected: PlayerState) = value.update { s ->
        val upcoming = upNextIndices(s.queue.size, s.currentIndex)
        if (!s.sameQueueAs(expected) || upcoming.isEmpty()) s
        else s.copy(
            queue = s.queue.take(upcoming.first),
            queueOccurrences = s.queueOccurrences.take(upcoming.first),
            queueRevision = s.queueRevision + 1,
        )
    }
    override fun moveInQueue(from: Int, to: Int, expected: PlayerState) = value.update { s ->
        if (!s.sameQueueAs(expected) || from !in s.queue.indices || to !in s.queue.indices || from == to) s else {
            val order = s.queue.indices.toMutableList().apply { add(to, removeAt(from)) }
            s.copy(
                queue = order.map { s.queue[it] },
                queueOccurrences = order.map { s.queueOccurrences[it] },
                currentIndex = order.indexOf(s.currentIndex),
                queueRevision = s.queueRevision + 1,
            )
        }
    }
    override fun setShuffle(enabled: Boolean) = value.update { it.copy(shuffle = enabled) }
    override fun setRepeat(mode: RepeatMode) = value.update { it.copy(repeat = mode) }
    override fun setSpeed(speed: Float) = value.update { it.copy(speed = speed) }
    override fun setSleepTimer(minutes: Int) = value.update {
        it.copy(sleepTimerEndsAt = if (minutes > 0) System.currentTimeMillis() + minutes * 60_000L else null)
    }
    override fun setSleepAtEndOfTrack(enabled: Boolean) = value.update { it.copy(sleepAtEndOfTrack = enabled) }
}

/** Small procedural covers, so fake data exercises file-path thumbnails and artwork tinting. */
private object SampleArt {
    private val palettes = listOf(
        intArrayOf(0xFF1E2B3A.toInt(), 0xFF4F6D86.toInt(), 0xFFD8C7A8.toInt()),
        intArrayOf(0xFF23302B.toInt(), 0xFF5E7D6C.toInt(), 0xFFCBD8C4.toInt()),
        intArrayOf(0xFF2E2422.toInt(), 0xFF8A5E4F.toInt(), 0xFFE3C0A0.toInt()),
        intArrayOf(0xFF20222C.toInt(), 0xFF6C6A82.toInt(), 0xFFC9C6D6.toInt()),
        intArrayOf(0xFF1A2C30.toInt(), 0xFF3F7C85.toInt(), 0xFFB9DCD9.toInt()),
        intArrayOf(0xFF2B2A20.toInt(), 0xFF8C8453.toInt(), 0xFFE6DFB4.toInt()),
    )

    fun paint(context: Context, count: Int): List<String> {
        val dir = File(context.cacheDir, "sample-art").apply { mkdirs() }
        return List(count) { index ->
            val file = File(dir, "cover$index.png")
            if (!file.exists()) {
                val bitmap = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                val (ground, mid, light) = palettes[index % palettes.size].let { Triple(it[0], it[1], it[2]) }
                val paint = Paint(Paint.ANTI_ALIAS_FLAG)
                canvas.drawColor(ground)
                paint.color = mid
                when (index % 3) {
                    0 -> {
                        canvas.drawCircle(220f + index * 17, 170f, 150f, paint)
                        paint.color = light
                        canvas.drawCircle(420f - index * 9, 120f, 66f, paint)
                        paint.color = ground
                        canvas.drawRect(0f, 250f, 640f, 262f, paint)
                        canvas.drawRect(0f, 280f, 640f, 300f, paint)
                    }
                    1 -> {
                        for (i in 0..6) canvas.drawRect(90f + i * 70f, 300f - (i * 37 % 190) - 40, 130f + i * 70f, 360f, paint)
                        paint.color = light
                        canvas.drawCircle(190f + index * 12, 96f, 54f, paint)
                    }
                    else -> {
                        paint.style = Paint.Style.STROKE
                        paint.strokeWidth = 26f
                        for (i in 1..4) canvas.drawCircle(320f, 360f, i * 78f, paint)
                        paint.style = Paint.Style.FILL
                        paint.color = light
                        canvas.drawCircle(320f, 190f, 74f, paint)
                    }
                }
                file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            file.absolutePath
        }
    }
}
