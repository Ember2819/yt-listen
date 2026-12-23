package dev.ytlisten.data

import android.util.Log
import androidx.room.withTransaction
import dev.ytlisten.core.ChannelItem
import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.LibraryImportResult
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
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDate

class RoomLibraryRepository(private val engine: Engine) : LibraryRepository {
    private val db get() = engine.db
    private val tracks get() = db.tracks()
    private val channels get() = db.channels()
    private val playlists get() = db.playlists()

    private val sync get() = db.sync()

    // Android can restore the same database onto another phone. Keep its new writes independent.
    private val writer by lazy {
        val file = java.io.File(engine.app.noBackupFilesDir, "sync-writer")
        file.takeIf { it.isFile }?.readText()?.takeIf(SYNC_UUID::matches)
            ?: java.util.UUID.randomUUID().toString().also { file.writeText(it) }
    }

    private suspend fun markAdded(playlistId: Long, ids: List<String>) {
        val key = playlists.syncId(playlistId) ?: return
        val at = sync.tick()
        sync.markAll(ids.flatMap { listOf(SyncMark(Field.ADD, key, it, at), SyncMark(Field.ORDER, key, it, at)) })
    }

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
        storeVideos(videos, download = true)
    }

    override suspend fun savePlaylist(name: String, videos: List<VideoItem>, download: Boolean): Long =
        checkNotNull(storeVideos(videos, download, name))

    /** One transaction keeps a large playlist out of observers until every member is in place. */
    private suspend fun storeVideos(videos: List<VideoItem>, download: Boolean, playlistName: String? = null): Long? {
        val now = System.currentTimeMillis()
        val toEnqueue = ArrayList<String>()
        val playlistId = db.withTransaction {
            val items = videos.filter {
                !it.isLive && (YouTubeLinks.isVideoId(it.id) || SoundCloudId.isTrack(it.id) || NavidromeId.isSong(it.id))
            }.distinctBy { it.id }
            if (playlistName != null) require(items.isNotEmpty()) { "No playable tracks" }
            val rows = items.mapIndexed { i, v ->
                TrackEntity(
                    id = v.id,
                    title = v.title,
                    channelName = v.channelName,
                    channelId = v.channelId,
                    durationSec = v.durationSec,
                    thumbnailUrl = v.thumbnailUrl ?: if (YouTubeLinks.isVideoId(v.id)) YouTubeLinks.videoThumbnail(v.id) else null,
                    localThumbPath = null,
                    addedAt = now - i, // keep the given order stable for "recently added"
                    downloadState = if (download) DownloadState.QUEUED.name else DownloadState.STREAMING.name,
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
                )
            }
            val inserted = tracks.insertAllIgnore(rows)
            val stamp = sync.tick()
            sync.markAll(rows.mapIndexedNotNull { i, row ->
                if (inserted[i] == -1L) null else SyncMark(Field.SAVE, row.id, stamp = stamp)
            })
            val id = playlistName?.let { name ->
                val ids = items.map { it.id }
                // Only an exact repeat is the same import. Preserve local edits and distinct lists with the same name.
                val existing = playlists.playlists().firstOrNull { it.name == name && playlists.trackIds(it.id) == ids }
                existing?.id ?: createPlaylist(name).also { newId ->
                    playlists.insertRefs(ids.mapIndexed { i, trackId -> PlaylistTrackRef(newId, trackId, i) })
                    markAdded(newId, ids)
                }
            }
            if (download) {
                val retryable = listOf(DownloadState.FAILED.name, DownloadState.PAUSED.name, DownloadState.STREAMING.name)
                items.forEachIndexed { i, v ->
                    // Existing files and active downloads are left alone.
                    if (inserted[i] != -1L || tracks.transition(v.id, retryable, DownloadState.QUEUED.name, null) > 0) {
                        toEnqueue += v.id
                    }
                }
            }
            id
        }
        if (toEnqueue.isNotEmpty()) withContext(Dispatchers.IO) {
            toEnqueue.forEach { engine.downloads.enqueue(it) }
        }
        return playlistId
    }

    override suspend fun removeTrack(id: String) {
        engine.downloads.cancel(id)
        db.withTransaction {
            tracks.delete(id) // playlist refs cascade
            sync.forgetTrack(id)
            sync.changed(Field.DELETE, id)
        }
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

    override suspend fun setFavorite(id: String, favorite: Boolean) = db.withTransaction {
        tracks.setFavorite(id, favorite)
        sync.changed(Field.FAVORITE, id)
    }

    override suspend fun renameTrack(id: String, title: String) {
        title.trim().takeIf { it.isNotEmpty() }?.let {
            db.withTransaction {
                tracks.setTitle(id, it)
                sync.changed(Field.TITLE, id)
            }
        }
    }

    // ---- channels ----

    override suspend fun saveChannel(channel: ChannelItem, autoDownload: Boolean) {
        val lastSeen = db.withTransaction {
            val existing = channels.get(channel.id)
            // Uploads from before auto-add was turned on (or back on) aren't wanted, so start from a fresh baseline.
            val lastSeen = existing?.lastSeenVideoId?.takeIf { existing.autoDownload || !autoDownload }
            channels.upsert(
                ChannelEntity(
                    id = channel.id,
                    name = channel.name.ifBlank { existing?.name ?: "" },
                    avatarUrl = channel.avatarUrl ?: existing?.avatarUrl,
                    addedAt = existing?.addedAt ?: System.currentTimeMillis(),
                    autoDownload = autoDownload,
                    lastSeenVideoId = lastSeen,
                    lastRefreshedAt = existing?.lastRefreshedAt ?: 0,
                ),
            )
            if (existing == null) sync.changed(Field.CHANNEL, channel.id)
            lastSeen
        }
        if (autoDownload && lastSeen == null) markBaseline(channel.id)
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

    override suspend fun removeChannel(id: String) = db.withTransaction {
        channels.delete(id)
        sync.changed(Field.UNSAVE_CHANNEL, id)
    }

    override suspend fun setChannelAutoDownload(id: String, enabled: Boolean) {
        val before = channels.get(id) ?: return
        val fresh = enabled && (!before.autoDownload || before.lastSeenVideoId == null)
        // Forget the old baseline first: if the new one can't be fetched now, the next check sets it instead of
        // adding everything uploaded while this was off.
        if (fresh) channels.setLastSeen(id, null, before.lastRefreshedAt)
        channels.setAutoDownload(id, enabled)
        if (fresh) markBaseline(id)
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

    override suspend fun createPlaylist(name: String): Long = db.withTransaction {
        val row = PlaylistEntity(name = name.trim().ifEmpty { "Playlist" }, createdAt = System.currentTimeMillis())
        sync.changed(Field.LIST, row.syncId)
        playlists.insert(row)
    }

    override suspend fun deletePlaylist(id: Long) = db.withTransaction {
        playlists.syncId(id)?.let { sync.changed(Field.DELETE_LIST, it) }
        playlists.delete(id)
    }

    override suspend fun renamePlaylist(id: Long, name: String) {
        if (name.isBlank()) return
        db.withTransaction {
            playlists.syncId(id)?.let { sync.changed(Field.NAME, it) }
            playlists.rename(id, name.trim())
        }
    }

    override suspend fun addToPlaylist(playlistId: Long, trackId: String, index: Int?) = db.withTransaction {
        val key = playlists.syncId(playlistId) ?: return@withTransaction
        if (tracks.get(trackId) == null || trackId in playlists.trackIds(playlistId)) return@withTransaction
        if (index == null) playlists.append(playlistId, trackId) else {
            playlists.insertAt(playlistId, trackId, index)
            val stamp = sync.tick()
            sync.markAll(playlists.trackIds(playlistId).map { SyncMark(Field.ORDER, key, it, stamp) })
        }
        markAdded(playlistId, listOf(trackId))
    }

    override suspend fun removeFromPlaylist(playlistId: Long, trackId: String) = db.withTransaction {
        playlists.syncId(playlistId)?.let { sync.changed(Field.REMOVE, it, trackId) }
        playlists.deleteRef(playlistId, trackId)
    }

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
    suspend fun savePosition(id: String, positionMs: Long) = db.withTransaction {
        if (tracks.get(id) != null) {
            tracks.setPosition(id, positionMs)
            sync.changed(Field.POSITION, id)
        }
    }
    suspend fun markPlayed(id: String) = db.withTransaction {
        if (tracks.get(id) != null) {
            tracks.markPlayed(id, System.currentTimeMillis())
            sync.increment(id, -1, writer, 1)
        }
    }

    /** Adds listening time and/or a play to today's record for a track. */
    suspend fun recordListening(id: String, title: String, channelName: String, ms: Long, plays: Int) {
        if (ms <= 0 && plays <= 0) return
        val day = LocalDate.now().toEpochDay()
        db.withTransaction {
            db.listening().record(day, id, title, channelName, ms.coerceAtLeast(0), plays)
            sync.increment(id, day, writer, plays, ms.coerceAtLeast(0))
        }
    }

    // ---- listening stats ----

    override fun listeningStats(): Flow<ListeningStats> = db.listening().observeAll().map { rows ->
        ListeningStats.from(
            rows.map { ListenRecord(it.day, it.trackId, it.title, it.channelName, it.listenedMs, it.plays) },
            LocalDate.now().toEpochDay(),
        )
    }.distinctUntilChanged().flowOn(Dispatchers.Default)

    override suspend fun clearListeningStats() = db.withTransaction {
        db.listening().clear()
        sync.forgetStats()
        sync.changed(Field.CLEAR, "")
    }

    override suspend fun syncDevices(scanned: String?, showCode: (String?) -> Unit): String? =
        pairDevices(engine, scanned, showCode)

    // ---- backup ----

    /**
     * Writes the library backup (see [LibraryBackup]) to [output], which stays open. Reads one consistent snapshot,
     * then writes outside the transaction so a slow document provider never holds up the database. Throws
     * [LibraryBackupException] (TOO_LARGE) or the stream's own IOException; part of a file may then be written.
     */
    override suspend fun exportLibrary(output: OutputStream) {
        val (snapshot, plays) = db.withTransaction { snapshot() to sync.trackPlays() }
        val backup = withContext(Dispatchers.Default) { LibraryBackup.fromLibrary(snapshot, System.currentTimeMillis(), plays) }
        withContext(Dispatchers.IO) { LibraryBackup.write(backup, output) }
    }

    /**
     * Reads and validates a whole backup from [input] (left open) before changing anything, then merges it in one
     * transaction (see [LibraryImportPlanner]): nothing is removed or overwritten and nothing is downloaded. Throws
     * [LibraryBackupException] for a file that can't be imported; the library is then unchanged.
     */
    override suspend fun importLibrary(input: InputStream): LibraryImportResult {
        val backup = withContext(Dispatchers.IO) { LibraryBackup.read(input) }
        return db.withTransaction {
            val before = snapshot()
            val (plan, summary) = LibraryImportPlanner.plan(before, backup)
            val old = before.tracks.associateBy { it.id }
            val stamp = sync.tick()
            sync.markAll(plan.newTracks.map { SyncMark(Field.SAVE, it.id, stamp = stamp) })
            sync.markAll(plan.newChannels.map { SyncMark(Field.CHANNEL, it.id, stamp = stamp) })
            // Preserve the provenance of a copied play count without changing the additive backup plan.
            val copied = backup.tracks.filter { it.playCount > (old[it.id]?.playCount ?: 0) && it.playSources.isNotEmpty() }
            for (track in copied) sync.forgetTrack(track.id)
            sync.putAll(copied.flatMap { t -> t.playSources.map { Contribution(t.id, -1, it.key, it.value) } })
            for (m in plan.trackMerges) {
                val previous = old.getValue(m.id)
                if (m.favorite != previous.favorite) sync.changed(Field.FAVORITE, m.id)
                if (m.lastPositionMs != previous.lastPositionMs) sync.changed(Field.POSITION, m.id)
            }
            if (plan.newTracks.isNotEmpty()) tracks.insertAllIgnore(plan.newTracks)
            for (m in plan.trackMerges) tracks.mergeImported(m.id, m.favorite, m.playCount, m.lastPlayedAt, m.lastPositionMs)
            for (p in plan.newPlaylists) {
                val id = playlists.insert(PlaylistEntity(name = p.name, createdAt = p.createdAt, syncId = p.syncId))
                sync.changed(Field.LIST, p.syncId)
                markAdded(id, p.trackIds)
                if (p.trackIds.isNotEmpty()) playlists.insertRefs(p.trackIds.mapIndexed { i, t -> PlaylistTrackRef(id, t, i) })
            }
            for (a in plan.appends) {
                markAdded(a.playlistId, a.trackIds)
                playlists.insertRefs(a.trackIds.mapIndexed { i, t -> PlaylistTrackRef(a.playlistId, t, a.startPosition + i) })
            }
            if (plan.newChannels.isNotEmpty()) channels.insertAllIgnore(plan.newChannels)
            summary
        }
    }

    private suspend fun snapshot() = LibrarySnapshot(tracks.all(), playlists.playlists(), playlists.refs(), channels.all())

    companion object {
        private const val TAG = "Library"
        private const val MAX_NEW_PER_CHANNEL = 10
    }
}
