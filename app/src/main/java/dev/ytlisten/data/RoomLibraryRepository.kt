package dev.ytlisten.data

import android.util.Log
import androidx.room.withTransaction
import dev.ytlisten.core.ChannelItem
import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.LibraryRepository
import dev.ytlisten.core.ListenRecord
import dev.ytlisten.core.ListeningStats
import dev.ytlisten.core.Playlist
import dev.ytlisten.core.SavedChannel
import dev.ytlisten.core.SortOrder
import dev.ytlisten.core.SoundCloudId
import dev.ytlisten.core.NavidromeId
import dev.ytlisten.core.Track
import dev.ytlisten.core.VideoItem
import dev.ytlisten.extract.YouTubeLinks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.time.LocalDate

class RoomLibraryRepository(private val engine: Engine) : LibraryRepository {
    private val db get() = engine.db
    private val tracks get() = db.tracks()
    private val channels get() = db.channels()
    private val playlists get() = db.playlists()

    override fun tracks(sort: SortOrder): Flow<List<Track>> {
        val src = when (sort) {
            SortOrder.RECENTLY_ADDED -> tracks.byAdded()
            SortOrder.RECENTLY_PLAYED -> tracks.byPlayed()
            SortOrder.TITLE -> tracks.byTitle()
            SortOrder.CHANNEL -> tracks.byChannel()
            SortOrder.DURATION -> tracks.byDuration()
            SortOrder.MOST_PLAYED -> tracks.byMostPlayed()
        }
        return src.map { list -> list.map { it.toTrack() } }.distinctUntilChanged().flowOn(Dispatchers.Default)
    }

    override fun track(id: String): Flow<Track?> =
        tracks.observe(id).map { it?.toTrack() }.distinctUntilChanged().flowOn(Dispatchers.Default)

    override fun channels(): Flow<List<SavedChannel>> = channels.observeAll().map { list ->
        list.map { SavedChannel(it.id, it.name, it.avatarUrl, it.addedAt, it.autoDownload) }
    }.distinctUntilChanged()

    override fun playlists(): Flow<List<Playlist>> =
        combine(playlists.observePlaylists(), playlists.observeRefs()) { ps, refs ->
            val byPlaylist = refs.groupBy { it.playlistId }
            ps.map { p -> Playlist(p.id, p.name, byPlaylist[p.id].orEmpty().sortedBy { it.position }.map { it.trackId }, p.createdAt) }
        }.distinctUntilChanged().flowOn(Dispatchers.Default)

    override fun isInLibrary(videoId: String): Flow<Boolean> = tracks.exists(videoId).distinctUntilChanged()

    override fun recentSearches(): Flow<List<String>> = db.recentSearches().observe()

    override fun storageUsed(): Flow<Long> = tracks.storageUsed().distinctUntilChanged()

    // ---- tracks ----

    override suspend fun addVideo(video: VideoItem) = addVideos(listOf(video))

    override suspend fun addVideos(videos: List<VideoItem>) {
        val now = System.currentTimeMillis()
        val toEnqueue = ArrayList<String>()
        db.withTransaction {
            videos.filter { !it.isLive && (YouTubeLinks.isVideoId(it.id) || SoundCloudId.isTrack(it.id) || NavidromeId.isSong(it.id)) }.distinctBy { it.id }.forEachIndexed { i, v ->
                val inserted = tracks.insertIgnore(
                    TrackEntity(
                        id = v.id,
                        title = v.title,
                        channelName = v.channelName,
                        channelId = v.channelId,
                        durationSec = v.durationSec,
                        thumbnailUrl = v.thumbnailUrl ?: if (YouTubeLinks.isVideoId(v.id)) YouTubeLinks.videoThumbnail(v.id) else null,
                        localThumbPath = null,
                        addedAt = now - i, // keep the given order stable for "recently added"
                        downloadState = DownloadState.QUEUED.name,
                        progress = 0f,
                        localPath = null,
                        fileSizeBytes = 0,
                        errorMessage = null,
                        lastPlayedAt = null,
                        playCount = 0,
                        lastPositionMs = 0,
                        favorite = false,
                        sourceUsed = null,
                        mimeType = null,
                    ),
                )
                if (inserted != -1L) {
                    toEnqueue += v.id
                } else {
                    // Already in the library: re-queue if it previously failed / was cancelled.
                    val n = tracks.transition(v.id, listOf(DownloadState.FAILED.name, DownloadState.PAUSED.name), DownloadState.QUEUED.name, null)
                    if (n > 0) toEnqueue += v.id
                }
            }
        }
        toEnqueue.forEach { engine.downloads.enqueue(it) }
    }

    override suspend fun removeTrack(id: String) {
        engine.downloads.cancel(id)
        tracks.delete(id) // playlist refs cascade
        withContext(Dispatchers.IO) { engine.storage.deleteAll(id) }
        engine.resolver.invalidate(id)
    }

    override suspend fun retryDownload(id: String) {
        val t = tracks.get(id) ?: return
        if (t.downloadState == DownloadState.DONE.name && t.localPath != null &&
            withContext(Dispatchers.IO) { java.io.File(t.localPath).exists() }
        ) return
        tracks.setState(id, DownloadState.QUEUED.name, 0f, null)
        engine.resolver.invalidate(id)
        engine.downloads.enqueue(id, replace = true)
    }

    override suspend fun cancelDownload(id: String) {
        // Mark first so a stopping worker can't flip the state back (its updates are conditional).
        tracks.transition(
            id,
            listOf(DownloadState.QUEUED.name, DownloadState.RESOLVING.name, DownloadState.DOWNLOADING.name, DownloadState.FAILED.name),
            DownloadState.PAUSED.name,
            null,
        )
        tracks.resetProgress(id)
        engine.downloads.cancel(id)
        withContext(Dispatchers.IO) { engine.storage.deletePartial(id) }
    }

    override suspend fun clearDownload(id: String) {
        tracks.clearLocal(id)
        engine.downloads.cancel(id)
        withContext(Dispatchers.IO) { engine.storage.deleteAudio(id) }
        engine.resolver.invalidate(id)
    }

    override suspend fun setFavorite(id: String, favorite: Boolean) = tracks.setFavorite(id, favorite)

    override suspend fun renameTrack(id: String, title: String) {
        title.trim().takeIf { it.isNotEmpty() }?.let { tracks.setTitle(id, it) }
    }

    // ---- channels ----

    override suspend fun saveChannel(channel: ChannelItem, autoDownload: Boolean) {
        val existing = channels.get(channel.id)
        channels.upsert(
            ChannelEntity(
                id = channel.id,
                name = channel.name.ifBlank { existing?.name ?: "" },
                avatarUrl = channel.avatarUrl ?: existing?.avatarUrl,
                addedAt = existing?.addedAt ?: System.currentTimeMillis(),
                autoDownload = autoDownload,
                lastSeenVideoId = existing?.lastSeenVideoId,
                lastRefreshedAt = existing?.lastRefreshedAt ?: 0,
            ),
        )
        if (autoDownload && existing?.lastSeenVideoId == null) markBaseline(channel.id)
    }

    /** Remember the newest current upload so only uploads *after* subscribing get auto-added. */
    private suspend fun markBaseline(channelId: String) {
        try {
            val page = engine.search.channelVideos(channelId, null)
            channels.setLastSeen(channelId, page.items.firstOrNull { !it.isLive }?.id, System.currentTimeMillis())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "Couldn't fetch baseline for $channelId: ${e.message}")
        }
    }

    override suspend fun removeChannel(id: String) = channels.delete(id)

    override suspend fun setChannelAutoDownload(id: String, enabled: Boolean) {
        channels.setAutoDownload(id, enabled)
        if (enabled && channels.get(id)?.lastSeenVideoId == null) markBaseline(id)
    }

    override suspend fun refreshChannels(): Int {
        var added = 0
        for (ch in channels.autoDownload()) {
            try {
                val page = engine.search.channelVideos(ch.id, null)
                val videos = page.items.filter { !it.isLive }
                val newest = videos.firstOrNull()?.id
                if (ch.lastSeenVideoId == null) {
                    channels.setLastSeen(ch.id, newest, System.currentTimeMillis())
                    continue
                }
                val idx = videos.indexOfFirst { it.id == ch.lastSeenVideoId }
                // If the last-seen video vanished (deleted/unlisted), cap to a few newest to avoid back-filling a catalogue.
                val fresh = (if (idx >= 0) videos.take(idx) else videos.take(3))
                    .filter { it.durationSec !in 0..60 } // skip Shorts
                    .take(MAX_NEW_PER_CHANNEL)
                val existing = tracks.getAll(fresh.map { it.id }).map { it.id }.toSet()
                val toAdd = fresh.filter { it.id !in existing }
                    .map { it.copy(channelName = it.channelName.ifBlank { ch.name }, channelId = it.channelId ?: ch.id) }
                if (toAdd.isNotEmpty()) addVideos(toAdd)
                added += toAdd.size
                channels.setLastSeen(ch.id, newest ?: ch.lastSeenVideoId, System.currentTimeMillis())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "Refresh failed for ${ch.name}: ${e.message}")
            }
        }
        return added
    }

    // ---- playlists ----

    override suspend fun createPlaylist(name: String): Long =
        playlists.insert(PlaylistEntity(name = name.trim().ifEmpty { "Playlist" }, createdAt = System.currentTimeMillis()))

    override suspend fun deletePlaylist(id: Long) = playlists.delete(id)

    override suspend fun renamePlaylist(id: Long, name: String) {
        name.trim().takeIf { it.isNotEmpty() }?.let { playlists.rename(id, it) }
    }

    override suspend fun addToPlaylist(playlistId: Long, trackId: String) {
        if (tracks.get(trackId) == null) return
        playlists.append(playlistId, trackId)
    }

    override suspend fun removeFromPlaylist(playlistId: Long, trackId: String) = playlists.deleteRef(playlistId, trackId)

    // ---- recent searches ----

    override suspend fun addRecentSearch(query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        db.recentSearches().upsert(RecentSearchEntity(q, System.currentTimeMillis()))
        db.recentSearches().trim()
    }

    override suspend fun clearRecentSearches() = db.recentSearches().clear()

    // ---- engine-internal helpers (used by playback / downloads) ----

    suspend fun getEntity(id: String): TrackEntity? = tracks.get(id)
    suspend fun getEntities(ids: List<String>): List<TrackEntity> {
        if (ids.isEmpty()) return emptyList()
        val map = ids.chunked(500).flatMap { tracks.getAll(it) }.associateBy { it.id }
        return ids.mapNotNull { map[it] }
    }
    suspend fun savePosition(id: String, positionMs: Long) = tracks.setPosition(id, positionMs)
    suspend fun markPlayed(id: String) = tracks.markPlayed(id, System.currentTimeMillis())

    /** Adds listening time and/or a play to today's record for a track. */
    suspend fun recordListening(id: String, title: String, channelName: String, ms: Long, plays: Int) {
        if (ms <= 0 && plays <= 0) return
        db.listening().record(LocalDate.now().toEpochDay(), id, title, channelName, ms.coerceAtLeast(0), plays)
    }

    // ---- listening stats ----

    override fun listeningStats(): Flow<ListeningStats> = db.listening().observeAll().map { rows ->
        ListeningStats.from(
            rows.map { ListenRecord(it.day, it.trackId, it.title, it.channelName, it.listenedMs, it.plays) },
            LocalDate.now().toEpochDay(),
        )
    }.distinctUntilChanged().flowOn(Dispatchers.Default)

    override suspend fun clearListeningStats() = db.listening().clear()

    companion object {
        private const val TAG = "Library"
        private const val MAX_NEW_PER_CHANNEL = 10
    }
}
