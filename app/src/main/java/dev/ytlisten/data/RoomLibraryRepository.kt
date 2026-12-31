package dev.ytlisten.data

import dev.ytlisten.data.Field.*
import dev.ytlisten.data.withTransaction
import dev.ytlisten.core.ChannelItem
import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.LibraryImportResult
import dev.ytlisten.core.LibraryRepository
import dev.ytlisten.core.ListenRecord
import dev.ytlisten.core.ListeningStats
import dev.ytlisten.core.NavidromeId
import dev.ytlisten.core.NavidromeServer
import dev.ytlisten.core.OfflineDownloadStatus
import dev.ytlisten.core.Playlist
import dev.ytlisten.core.QueuePlaylistEntry
import dev.ytlisten.core.SavedChannel
import dev.ytlisten.core.SortOrder
import dev.ytlisten.core.SoundCloudId
import dev.ytlisten.core.Track
import dev.ytlisten.core.VideoItem
import dev.ytlisten.core.XId
import dev.ytlisten.core.hasLocalAudioFile
import dev.ytlisten.core.offlineDownloadStatus
import dev.ytlisten.extract.YouTubeLinks
import dev.ytlisten.platform.AppLog
import dev.ytlisten.platform.elapsedRealtime
import dev.ytlisten.playback.latestQueueOccurrence
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDate

// Older Android SQLite versions allow 999 bind parameters. This query binds one per ID.
private const val TRACK_ID_BIND_LIMIT = 999

// Call inside one Room transaction. QUEUED is the durable record of the listener's confirmation,
// including the songs that haven't reached WorkManager when the process stops.
internal suspend fun TrackDao.claimPlaylistDownloads(
    playlistId: Long,
    confirmedTrackIds: Set<String>,
): List<RetryableDownload> {
    if (confirmedTrackIds.isEmpty()) return emptyList()
    val claims = playlistDownloadCandidates(playlistId).mapNotNull { row ->
        if (row.id !in confirmedTrackIds) return@mapNotNull null
        if (row.downloadState == DownloadState.DONE.name) {
            if (hasLocalAudioFile(row.localPath, row.fileSizeBytes)) return@mapNotNull null
            invalidateCompletedDownload(row.id, row.localPath, row.fileSizeBytes)
        }
        RetryableDownload(row.id, row.downloadState)
    }
    claims.chunked(500).forEach { batch -> queueDownloads(batch.map { it.id }) }
    return claims
}

internal fun TrackDao.observeTrackSelection(
    ids: Set<String>,
    observeInvalidations: () -> Flow<Set<String>>,
    readInTransaction: suspend (suspend () -> List<TrackEntity>) -> List<TrackEntity>,
): Flow<List<TrackEntity>> = when {
    ids.isEmpty() -> flowOf(emptyList())
    ids.size <= TRACK_ID_BIND_LIMIT -> observeByIds(ids.toList())
    else -> {
        val batches = ids.chunked(TRACK_ID_BIND_LIMIT)
        val readSelection: suspend () -> List<TrackEntity> = {
            val context = currentCoroutineContext()
            buildList {
                for (batch in batches) {
                    context.ensureActive()
                    addAll(getAll(batch))
                }
            }
        }
        // Publish all batches together from the same database snapshot.
        observeInvalidations().map { readInTransaction(readSelection) }
    }
}

class RoomLibraryRepository(private val engine: Engine) : LibraryRepository {
    private val db get() = engine.db
    private val tracks get() = db.tracks()
    private val channels get() = db.channels()
    private val playlists get() = db.playlists()
    private val sync get() = db.sync()
    private val writer by lazy { syncWriterId(engine) }
    private val listeningSync = Mutex()
    private val downloadEdits = Mutex()
    private val downloadReconciliation = Mutex()
    // Owned by downloadEdits. Keep the claim's identity across pauses and reclaims of the same row.
    private class StoredDownload(val id: String, val replace: Boolean)
    private val storedDownloadClaims = mutableMapOf<String, StoredDownload>()
    private val listeningRecording = ListeningStatsRecording(::elapsedRealtime)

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

    override fun tracksByIds(ids: Set<String>): Flow<List<Track>> = tracks.observeTrackSelection(
        ids,
        observeInvalidations = { db.invalidationTracker.createFlow("tracks", emitInitialState = true) },
        readInTransaction = { db.withTransaction(it) },
    )
        .distinctUntilChanged()
        .map { rows -> rows.map { it.toTrack() } }
        .flowOn(Dispatchers.Default)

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

    override fun trackIds(): Flow<Set<String>> =
        tracks.observeIds().map<List<String>, Set<String>> { it.toHashSet() }.distinctUntilChanged().flowOn(Dispatchers.Default)

    override fun recentSearches(): Flow<List<String>> = db.recentSearches().observe()

    override fun storageUsed(): Flow<Long> = tracks.storageUsed().distinctUntilChanged()

    override suspend fun reconcileCompletedDownloads() {
        // Startup and the Downloads tab can request the same scan.
        if (!downloadReconciliation.tryLock()) return
        try {
            withContext(Dispatchers.IO) {
                val context = currentCoroutineContext()
                val invalid = tracks.completedDownloads().filterNot { download ->
                    context.ensureActive()
                    hasLocalAudioFile(download.localPath, download.fileSizeBytes)
                }
                if (invalid.isEmpty()) return@withContext

                downloadEdits.withLock {
                    // The worker publishes DONE and moves the file in one Room transaction.
                    // Recheck inside a transaction so a worker can't replace the file during repair.
                    db.withTransaction {
                        for ((id, path, bytes) in invalid) {
                            context.ensureActive()
                            if (!hasLocalAudioFile(path, bytes)) tracks.invalidateCompletedDownload(id, path, bytes)
                        }
                    }
                }
            }
        } finally {
            downloadReconciliation.unlock()
        }
    }

    // ---- tracks ----

    override suspend fun addVideo(video: VideoItem) = addVideos(listOf(video))

    override suspend fun addVideos(videos: List<VideoItem>) {
        storeVideos(videos, download = true)
    }

    override suspend fun savePlaylist(name: String, videos: List<VideoItem>, download: Boolean): Long =
        checkNotNull(storeVideos(videos, download, name))

    override suspend fun saveQueuePlaylist(name: String, entries: List<QueuePlaylistEntry>): Long? =
        withContext(Dispatchers.IO) {
            // A removal must not slip between filtering the live occurrences and inserting missing rows.
            downloadEdits.withLock {
                val videos = engine.playbackState.playlistVideos(entries)
                if (videos.isEmpty()) null else savePlaylist(name, videos, download = false)
            }
        }

    private suspend fun storeVideos(videos: List<VideoItem>, download: Boolean, playlistName: String? = null): Long? {
        if (!download) return insertVideos(videos, false, playlistName).first
        return submitBatch { insertVideos(videos, true, playlistName) }.first
    }

    override suspend fun downloadPlaylist(id: Long, confirmedTrackIds: Set<String>): Int =
        submitBatch(refreshStreams = true) {
            db.withTransaction {
                id to tracks.claimPlaylistDownloads(id, confirmedTrackIds).map {
                    StoredDownload(it.id, shouldReplaceDownload(it.downloadState))
                }
            }
        }.second

    /** Reserve the batch at once, then let individual cancellations through between submissions. */
    private suspend fun submitBatch(
        refreshStreams: Boolean = false,
        prepare: suspend () -> Pair<Long?, List<StoredDownload>>,
    ): Pair<Long?, Int> {
        val (playlistId, claims) = downloadEdits.withLock {
            // Once the transaction commits, every claim needs to be submitted or superseded.
            withContext(NonCancellable) {
                prepare().also { (_, claims) ->
                    claims.forEach { storedDownloadClaims[it.id] = it }
                }
            }
        }
        var submitted = 0
        if (claims.isNotEmpty()) withContext(Dispatchers.IO + NonCancellable) {
            for (claim in claims) {
                downloadEdits.withLock {
                    if (!storedDownloadClaims.remove(claim.id, claim)) return@withLock
                    try {
                        if (!tracks.awaitingSubmission(claim.id)) return@withLock
                        if (refreshStreams) engine.resolver.invalidate(claim.id)
                        engine.downloads.enqueue(claim.id, replace = claim.replace)
                        submitted++
                    } catch (e: Exception) {
                        AppLog.w(TAG, "Couldn't schedule download for ${claim.id}", e)
                        runCatching { tracks.failQueuedSubmission(claim.id, "Couldn't start download. Tap to retry.") }
                            .onFailure { AppLog.w(TAG, "Couldn't release download for ${claim.id}", it) }
                    }
                }
            }
        }
        return playlistId to submitted
    }

    /** One transaction keeps a large playlist out of observers until every member is in place. */
    private suspend fun insertVideos(
        videos: List<VideoItem>, download: Boolean, playlistName: String?,
    ): Pair<Long?, List<StoredDownload>> {
        val now = System.currentTimeMillis()
        return db.withTransaction {
            val items = videos.filter {
                !it.isLive && (YouTubeLinks.isVideoId(it.id) || SoundCloudId.isTrack(it.id) || XId.isTrack(it.id) || NavidromeId.isSong(it.id))
            }.distinctBy { it.id }
            if (playlistName != null) require(items.isNotEmpty()) { "No playable tracks" }
            val rows = items.mapIndexed { i, v ->
                TrackEntity(
                    id = v.id,
                    title = v.title,
                    legacyMatchKey = if (NavidromeId.isLegacy(v.id)) LibraryBackup.legacyMatchKey(v.id, v.title, now - i) else null,
                    channelName = v.channelName,
                    channelId = v.channelId,
                    durationSec = v.durationSec,
                    // A server cover URL carries the sign-in. The worker obtains fresh artwork during resolution.
                    thumbnailUrl = when {
                        NavidromeId.isSong(v.id) -> null
                        YouTubeLinks.isVideoId(v.id) -> v.thumbnailUrl ?: YouTubeLinks.videoThumbnail(v.id)
                        else -> v.thumbnailUrl
                    },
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
            val aliases = rows.map { row ->
                NavidromeId.origin(row.id)?.let { tracks.syncAliases(row.id).firstOrNull() }
            }
            val savedRows = rows.mapIndexed { i, row ->
                val alias = aliases[i] ?: return@mapIndexed row
                row.copy(title = alias.title, favorite = alias.favorite, playCount = alias.playCount,
                    lastPlayedAt = alias.lastPlayedAt, lastPositionMs = alias.lastPositionMs)
            }
            val inserted = tracks.insertAllIgnore(savedRows)
            val newIdentities = rows.indices.filter { inserted[it] != -1L && aliases[it] == null }
            if (newIdentities.isNotEmpty()) {
                val stamp = sync.tick()
                sync.markAll(newIdentities.map { SyncMark(SAVE, rows[it].id, stamp = stamp) })
            }
            val id = playlistName?.let { name ->
                val ids = items.map { it.id }
                // Only an exact repeat is the same import. Preserve local edits and distinct lists with the same name.
                val existing = playlists.playlists().firstOrNull { it.name == name && playlists.trackIds(it.id) == ids }
                existing?.id ?: insertPlaylist(name, now).also { newId ->
                    playlists.insertRefs(ids.mapIndexed { i, trackId -> PlaylistTrackRef(newId, trackId, i) })
                    markAdded(newId, ids)
                }
            }
            if (!download) return@withTransaction id to emptyList<StoredDownload>()
            // Re-saving a playlist can touch thousands of existing rows. Read and reclaim only
            // eligible states in bounded batches, then submit jobs in the listener's original order.
            val existing = items.mapIndexedNotNull { i, video -> video.id.takeIf { inserted[i] == -1L } }
            val retryable = existing.chunked(500).flatMap { tracks.retryableDownloads(it) }.associateBy { it.id }
            retryable.keys.chunked(500).forEach { tracks.queueDownloads(it) }
            val claims = items.mapIndexedNotNull { i, video ->
                if (inserted[i] != -1L) StoredDownload(video.id, replace = false)
                else retryable[video.id]?.let { StoredDownload(video.id, shouldReplaceDownload(it.downloadState)) }
            }
            id to claims
        }
    }

    // A failed or paused worker can still be winding down under the same unique work name.
    private fun shouldReplaceDownload(state: String): Boolean =
        state == DownloadState.PAUSED.name || state == DownloadState.FAILED.name

    override suspend fun removeTrack(id: String) = downloadEdits.withLock {
        withContext(Dispatchers.IO + NonCancellable) {
            var deleted = setOf(id)
            engine.playbackState.withStreamRemovals(::latestQueueOccurrence) { forget ->
                db.withTransaction {
                    val row = tracks.get(id)
                    if (row != null) {
                        val canonicalId = row.syncTrackId()
                        val aliases = tracks.syncAliases(canonicalId)
                        deleted = aliases.mapTo(linkedSetOf()) { it.id }
                        for (alias in aliases.filter { NavidromeId.isLegacy(it.id) }) {
                            sync.changed(if (alias.id == canonicalId) LEGACY else LINK, canonicalId, alias.oldSongKey())
                        }
                        deleted.filter { it != canonicalId }.forEach { rekeyListening(it, canonicalId) }
                        sync.forgetTrack(canonicalId)
                        sync.changed(DELETE, canonicalId)
                    }
                    // Clear the fallback while the saved row still owns playback resolution.
                    forget(deleted)
                    deleted.forEach { tracks.delete(it) } // playlist refs cascade
                }
            }
            cleanDeletedTracks(deleted)
        }
    }

    private suspend fun cleanDeletedTracks(ids: Set<String>) {
        for (id in ids) {
            storedDownloadClaims.remove(id)
            runCatching { engine.downloads.cancel(id) }
                .onFailure { AppLog.w(TAG, "Couldn't cancel removed download for $id", it) }
            runCatching { engine.storage.deleteAll(id) }
                .onFailure { AppLog.w(TAG, "Couldn't remove downloaded files for $id", it) }
            engine.resolver.invalidate(id)
        }
    }

    override suspend fun retryDownload(id: String) = downloadEdits.withLock {
        withContext(Dispatchers.IO + NonCancellable) {
            val previous = db.withTransaction {
                val track = tracks.get(id)?.toTrack() ?: return@withTransaction null
                if (track.offlineDownloadStatus() != OfflineDownloadStatus.MISSING) return@withTransaction null
                tracks.setState(id, DownloadState.QUEUED.name, 0f, null)
                track
            } ?: return@withContext
            storedDownloadClaims.remove(id)
            try {
                engine.resolver.invalidate(id)
                // A DONE or reconciled row can still have an earlier job fetching artwork.
                // This missing-file claim must run even if that worker hasn't exited yet.
                engine.downloads.enqueue(id, replace = true)
            } catch (e: Exception) {
                db.withTransaction {
                    if (tracks.get(id)?.downloadState == DownloadState.QUEUED.name) {
                        tracks.setState(id, previous.downloadState.name, previous.progress, previous.errorMessage)
                    }
                }
                throw e
            }
        }
    }

    /** WorkManager can lose a request between the Room commit and enqueue, e.g. on process death. */
    internal suspend fun recoverPendingDownloads() {
        val pending = listOf(DownloadState.QUEUED.name, DownloadState.RESOLVING.name, DownloadState.DOWNLOADING.name)
        for (id in tracks.pendingIds()) {
            try {
                downloadEdits.withLock {
                    if (id in storedDownloadClaims || engine.downloads.isActive(id)) return@withLock
                    // The listener may have paused or removed it during the startup scan.
                    if (tracks.transition(id, pending, DownloadState.QUEUED.name, null) == 0) return@withLock
                    try {
                        engine.downloads.enqueue(id)
                    } catch (e: Exception) {
                        currentCoroutineContext().ensureActive()
                        tracks.failQueuedSubmission(id, "Couldn't restart download. Tap to retry.")
                        throw e
                    }
                }
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                AppLog.w(TAG, "Couldn't recover download for $id", e)
            }
        }
    }

    override suspend fun cancelDownload(id: String) = downloadEdits.withLock {
        // Mark first so a stopping worker can't flip the state back (its updates are conditional).
        tracks.transition(
            id,
            listOf(DownloadState.QUEUED.name, DownloadState.RESOLVING.name, DownloadState.DOWNLOADING.name, DownloadState.FAILED.name),
            DownloadState.PAUSED.name,
            null,
        )
        storedDownloadClaims.remove(id)
        tracks.resetProgress(id)
        engine.downloads.cancel(id)
        withContext(Dispatchers.IO) { engine.storage.deletePartial(id) }
    }

    override suspend fun clearDownload(id: String) = downloadEdits.withLock {
        tracks.clearLocal(id)
        storedDownloadClaims.remove(id)
        engine.downloads.cancel(id)
        withContext(Dispatchers.IO) { engine.storage.deleteAudio(id) }
        engine.resolver.invalidate(id)
    }

    override suspend fun setFavorite(id: String, favorite: Boolean) = db.withTransaction {
        editTrack(id, FAVORITE) { tracks.setFavorite(it, favorite) }
    }

    private suspend fun editTrack(id: String, field: Field, edit: suspend (String) -> Int) {
        val track = tracks.get(id) ?: return
        val canonicalId = track.syncTrackId()
        val aliases = if (NavidromeId.origin(canonicalId) == null) listOf(track) else tracks.syncAliases(canonicalId)
        var changes = 0
        for (row in aliases) changes += edit(row.id)
        if (changes > 0) sync.changed(field, canonicalId)
    }

    override suspend fun linkServerTrack(id: String, server: NavidromeServer): Boolean {
        if (!NavidromeId.isLegacy(id)) return false
        val store = engine.navidromeStore
        return store.sessions.read {
            val current = store.account.first()?.takeIf { it.server == server } ?: return@read false
            db.withTransaction {
                val row = tracks.get(id) ?: return@withTransaction false
                if (tracks.linkServerTrack(id, current.origin) != 1) return@withTransaction false
                val key = row.copy(legacyServerOrigin = current.origin).syncTrackId()
                adoptLegacySong(row, key)
                true
            }
        }
    }

    /** Re-key local provenance after the listener explicitly links the old ID. */
    private suspend fun adoptLegacySong(row: TrackEntity, key: String) {
        val scoped = tracks.get(key)
        val rawParts = sync.forTrack(row.id)
        val scopedParts = sync.forTrack(key)
        val parts = (rawParts + scopedParts).rekeyCounters(mapOf(row.id to key))
        fun baseline(total: Int, counts: List<Contribution>) = total - counts.filter { it.day == -1L }.sumOf { it.plays }
        val plays = parts.filter { it.day == -1L }.sumOf { it.plays } +
            maxOf(baseline(row.playCount, rawParts), baseline(scoped?.playCount ?: 0, scopedParts))
        val ids = mapOf(row.id to key)
        val marks = sync.songMarks(row.id, key)
        val copies = LibrarySnapshot(listOfNotNull(row, scoped), emptyList(), emptyList(), emptyList())
        val merged = LibraryBackup.fromLibrary(copies, 0).tracks.rekeyTracks(ids, marks).single()
        for (alias in tracks.syncAliases(key)) {
            tracks.upsert(alias.copy(favorite = merged.favorite, title = merged.title, playCount = plays,
                lastPlayedAt = merged.lastPlayedAt, lastPositionMs = merged.lastPositionMs))
        }
        sync.forgetAllFor(row.id)
        sync.putAll(parts)
        rekeyListening(row.id, key)
        // Linking changes identity. It must not overwrite a peer's intervening edits with
        // fresh field clocks. Only re-add where a known tombstone would hide a live copy.
        val scopedLists = playlists.containing(key).mapTo(HashSet()) { it to key }
        val updated = marks.rekeyMarks(ids, if (scoped == null) emptySet() else setOf(key), scopedLists)
        val stamp = sync.tick()
        sync.removeMarks(marks.filter { it.id == row.id || it.member == row.id })
        sync.markAll(updated)
        sync.mark(SyncMark(LINK, key, row.oldSongKey(), stamp))
        val deletion = updated.firstOrNull { it.field == DELETE }?.stamp.orEmpty()
        if (deletion.isNotEmpty() && updated.firstOrNull { it.field == SAVE }?.stamp.orEmpty() <= deletion) {
            sync.mark(SyncMark(SAVE, key, stamp = stamp))
        }
        val adds = updated.filter { it.field == ADD }.associateBy { it.id }
        val removals = updated.filter { it.field == REMOVE }.associateBy { it.id }
        for (list in playlists.containing(row.id)) {
            val removed = maxOf(removals[list]?.stamp.orEmpty(), deletion)
            if (removed.isNotEmpty() && adds[list]?.stamp.orEmpty() <= removed) {
                sync.mark(SyncMark(ADD, list, key, stamp))
            }
        }
    }

    private suspend fun rekeyListening(from: String, to: String) {
        val listening = db.listening()
        val legacy = listening.forTrack(from)
        if (legacy.isEmpty()) return
        val days = (legacy + listening.forTrack(to)).groupBy { it.day }
        listening.deleteTrack(from)
        listening.putAll(days.values.map { parts ->
            parts.first().copy(trackId = to, plays = parts.sumOf { it.plays }, listenedMs = parts.sumOf { it.listenedMs })
        })
    }

    override suspend fun renameTrack(id: String, title: String) {
        title.trim().takeIf { it.isNotEmpty() }?.let { name ->
            db.withTransaction { editTrack(id, TITLE) { tracks.setTitle(it, name) } }
        }
    }

    // ---- channels ----

    override suspend fun saveChannel(channel: ChannelItem, autoDownload: Boolean) {
        val row = ChannelEntity(
            id = channel.id,
            name = channel.name,
            avatarUrl = channel.avatarUrl,
            addedAt = System.currentTimeMillis(),
            autoDownload = autoDownload,
            lastSeenVideoId = null,
            lastRefreshedAt = 0,
        )
        // A retry or a stale Save action must preserve the existing subscription and refresh baseline.
        val inserted = db.withTransaction {
            (channels.insertAllIgnore(listOf(row)).single() != -1L).also {
                if (it) sync.changed(CHANNEL, row.id)
            }
        }
        if (inserted && autoDownload) markBaseline(channel.id)
    }

    /** Remember the newest current upload so only uploads *after* subscribing get auto-added. */
    private suspend fun markBaseline(channelId: String) {
        try {
            val page = engine.search.channelVideos(channelId, null)
            channels.setLastSeen(channelId, page.items.firstOrNull { !it.isLive }?.id, System.currentTimeMillis())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            AppLog.w(TAG, "Couldn't fetch baseline for $channelId: ${e.message}")
        }
    }

    override suspend fun removeChannel(id: String) = db.withTransaction {
        if (channels.get(id) != null) {
            channels.delete(id)
            sync.changed(UNSAVE_CHANNEL, id)
        }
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
                AppLog.w(TAG, "Refresh failed for ${ch.name}: ${e.message}")
            }
        }
        return added
    }

    // ---- playlists ----

    override suspend fun createPlaylist(name: String): Long =
        db.withTransaction { insertPlaylist(name, System.currentTimeMillis()) }

    private suspend fun insertPlaylist(name: String, createdAt: Long, syncId: String? = null): Long {
        val row = PlaylistEntity(name = name.trim().ifEmpty { "Playlist" }, createdAt = createdAt)
        val identified = if (syncId == null) row else row.copy(syncId = syncId)
        val id = playlists.insert(identified)
        sync.changed(LIST, identified.syncId)
        return id
    }

    override suspend fun deletePlaylist(id: Long) = db.withTransaction {
        playlists.syncId(id)?.let { key ->
            playlists.delete(id)
            sync.changed(DELETE_LIST, key)
        }
        Unit
    }

    override suspend fun renamePlaylist(id: Long, name: String) {
        val title = name.trim().takeIf { it.isNotEmpty() } ?: return
        db.withTransaction {
            val key = playlists.syncId(id) ?: return@withTransaction
            playlists.rename(id, title)
            sync.changed(NAME, key)
        }
    }

    override suspend fun playlistTrackIds(id: Long): List<String>? = db.withTransaction {
        if (playlists.syncId(id) == null) null else playlists.trackIds(id)
    }

    private suspend fun markAdded(playlistId: Long, ids: List<String>) {
        if (ids.isEmpty()) return
        val key = playlists.syncId(playlistId) ?: return
        val stamp = sync.tick()
        val members = canonicalMembers(ids)
        sync.markAll(members.map { SyncMark(ADD, key, it, stamp) })
    }

    private suspend fun canonicalMembers(ids: List<String>): List<String> {
        val legacyIds = ids.filter(NavidromeId::isLegacy)
        if (legacyIds.isEmpty()) return ids.distinct()
        val aliases = getEntities(legacyIds).associate { it.id to it.syncTrackId() }
        return ids.map { aliases[it] ?: it }.distinct()
    }

    override suspend fun addToPlaylist(playlistId: Long, trackId: String, index: Int?) = db.withTransaction {
        val row = tracks.get(trackId) ?: return@withTransaction
        val key = playlists.syncId(playlistId) ?: return@withTransaction
        val member = row.syncTrackId()
        if (tracks.syncAliases(member).any { playlists.contains(playlistId, it.id) }) return@withTransaction
        if (index == null) {
            playlists.append(playlistId, trackId)
            markAdded(playlistId, listOf(trackId))
        } else {
            playlists.insertAt(playlistId, trackId, index)
            val stamp = sync.tick()
            sync.mark(SyncMark(ADD, key, member, stamp))
            sync.markAll(canonicalMembers(playlists.trackIds(playlistId)).filter { it != member }.map { SyncMark(ORDER, key, it, stamp) })
        }
    }

    override suspend fun removeFromPlaylist(playlistId: Long, trackId: String) = db.withTransaction {
        val key = playlists.syncId(playlistId) ?: return@withTransaction
        val member = tracks.get(trackId)?.syncTrackId() ?: return@withTransaction
        val present = tracks.syncAliases(member).filter { playlists.contains(playlistId, it.id) }
        if (present.isNotEmpty()) {
            present.forEach { playlists.deleteRef(playlistId, it.id) }
            sync.changed(REMOVE, key, member)
        }
    }

    // ---- recent searches ----

    override suspend fun addRecentSearch(query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        db.recentSearches().upsert(RecentSearchEntity(q, System.currentTimeMillis()))
        db.recentSearches().trim()
    }

    override suspend fun removeRecentSearch(query: String) = db.recentSearches().delete(query)

    override suspend fun clearRecentSearches() = db.recentSearches().clear()

    // ---- engine-internal helpers (used by playback / downloads) ----

    suspend fun getEntity(id: String): TrackEntity? = tracks.get(id)
    suspend fun getEntities(ids: List<String>): List<TrackEntity> {
        if (ids.isEmpty()) return emptyList()
        val map = ids.chunked(500).flatMap { tracks.getAll(it) }.associateBy { it.id }
        return ids.mapNotNull { map[it] }
    }
    suspend fun savePosition(id: String, positionMs: Long) = db.withTransaction {
        editTrack(id, POSITION) { tracks.setPosition(it, positionMs) }
    }

    suspend fun markPlayed(id: String) = db.withTransaction {
        val track = tracks.get(id) ?: return@withTransaction
        val canonicalId = track.syncTrackId()
        val rows = if (NavidromeId.origin(canonicalId) == null) listOf(track) else tracks.syncAliases(canonicalId)
        val count = rows.maxOf { it.playCount }
        val next = if (count == Int.MAX_VALUE) count else count + 1
        val now = System.currentTimeMillis()
        rows.forEach { tracks.setPlays(it.id, next, now) }
        if (next > count) sync.increment(canonicalId, -1, writer, 1)
    }

    /** A play is counted once when it starts. Time is flushed separately, sometimes across midnight. */
    internal fun captureListeningPlay(): Long = listeningRecording.capturePlay()

    suspend fun recordPlay(id: String, title: String, channelName: String, day: Long, sequence: Long) =
        listeningRecording.recordPlay(sequence) {
            recordDaily(id, title, channelName, mapOf(day to 0L), plays = 1)
        }

    internal suspend fun recordListening(
        id: String, title: String, channelName: String, interval: ListeningInterval,
    ) = listeningRecording.recordListening(interval) { days ->
        recordDaily(id, title, channelName, days, plays = 0)
    }

    private suspend fun recordDaily(id: String, title: String, channel: String, days: Map<Long, Long>, plays: Int) =
        db.withTransaction {
            val canonicalId = tracks.get(id)?.syncTrackId() ?: id
            for ((day, elapsed) in days) {
                db.listening().record(day, canonicalId, title, channel, elapsed, plays)
                sync.increment(canonicalId, day, writer, plays, elapsed)
            }
        }

    // ---- listening stats ----

    override fun listeningStats(today: LocalDate): Flow<ListeningStats> = db.listening().observeAll().map { rows ->
        ListeningStats.from(
            rows.map { ListenRecord(it.day, it.trackId, it.title, it.channelName, it.listenedMs, it.plays) },
            today.toEpochDay(),
        )
    }.distinctUntilChanged().flowOn(Dispatchers.Default)

    override suspend fun clearListeningStats() = listeningSync.withLock {
        listeningRecording.clear {
            db.withTransaction {
                db.listening().clear()
                sync.forgetStats()
                sync.changed(CLEAR, "")
            }
        }
    }

    override suspend fun syncDevices(scanned: String?, hostAddress: String?, showCode: (String?) -> Unit): String? =
        pairDevices(engine, scanned, hostAddress, showCode)

    internal suspend fun receiveSync(remote: SyncState) = listeningSync.withLock {
        val remoteReset = remote.marks.firstOrNull { it.field == CLEAR }?.stamp.orEmpty()
        val localReset = sync.stamp(CLEAR, "").orEmpty()
        val corrected = if (localReset.isNotEmpty() && localReset.take(13).toLong() > System.currentTimeMillis() + MAX_CLOCK_SKEW_MS) {
            sync.marks().withCorrectedClock().first { it.field == CLEAR }.stamp
        } else localReset
        val reset = remoteReset > corrected
        if (reset) listeningRecording.clear { applySync(remote) } else applySync(remote)
    }

    private suspend fun applySync(remote: SyncState) = downloadEdits.withLock {
        withContext(Dispatchers.IO + NonCancellable) {
            var deleted = emptySet<String>()
            engine.playbackState.withStreamRemovals(::latestQueueOccurrence) { forget ->
                deleted = db.withTransaction { SyncStorage(engine).merge(remote, forget) }
            }
            cleanDeletedTracks(deleted)
        }
    }

    // ---- backup ----

    /**
     * Writes the library backup (see [LibraryBackup]) to [output], which stays open. Reads one consistent snapshot,
     * then writes outside the transaction so a slow document provider never holds up the database. Throws
     * [LibraryBackupException] (TOO_LARGE) or the stream's own IOException; part of a file may then be written.
     */
    override suspend fun exportLibrary(output: OutputStream) {
        val (snapshot, plays) = db.withTransaction { snapshot() to sync.trackPlays() }
        val backup = withContext(Dispatchers.Default) {
            LibraryBackup.fromLibrary(snapshot, System.currentTimeMillis(), plays)
        }
        withContext(Dispatchers.IO) { LibraryBackup.write(backup, output) }
    }

    /**
     * Reads and validates a whole backup from [input] (left open) before changing anything, then merges it in one
     * transaction (see [LibraryImportPlanner]): nothing is removed or overwritten and nothing is downloaded. Throws
     * [LibraryBackupException] for a file that can't be imported; the library is then unchanged.
     */
    override suspend fun importLibrary(input: InputStream, legacyServer: NavidromeServer?): LibraryImportResult {
        val incoming = withContext(Dispatchers.IO) { LibraryBackup.read(input) }
        if (legacyServer == null || incoming.tracks.none { NavidromeId.isLegacy(it.id) }) {
            return applyBackup(incoming, null)
        }
        val store = engine.navidromeStore
        return store.sessions.read {
            val account = store.account.first()?.takeIf { it.server == legacyServer }
                ?: throw LibraryBackupException.accountChanged()
            applyBackup(incoming, account.origin)
        }
    }

    private suspend fun applyBackup(incoming: ValidBackup, importOrigin: String?): LibraryImportResult =
        db.withTransaction {
            val before = snapshot()
            val old = before.tracks.associateBy { it.id }
            val linked = if (incoming.tracks.any { NavidromeId.isLegacy(it.id) }) {
                incoming.followSongLinks(sync.links().asSequence().songLinks())
            } else incoming
            val (plan, summary) = LibraryImportPlanner.plan(before, linked, importOrigin, sync.trackPlays())
            val stamp = sync.tick()
            if (plan.newTracks.isNotEmpty()) tracks.insertAllIgnore(plan.newTracks)
            sync.markAll(plan.newTracks.map { SyncMark(SAVE, it.syncTrackId(), stamp = stamp) })
            sync.putAll(plan.playSources)
            for (m in plan.trackMerges) {
                val previous = old.getValue(m.id)
                val key = previous.syncTrackId()
                val aliases = tracks.syncAliases(key)
                val history = aliases.maxWith(compareBy({ it.lastPlayedAt }, { it.lastPositionMs }))
                val newer = (m.lastPlayedAt ?: 0) > (history.lastPlayedAt ?: 0)
                val count = maxOf(m.playCount, aliases.maxOf { it.playCount })
                val favorite = m.favorite || aliases.any { it.favorite }
                val playedAt = if (newer) m.lastPlayedAt else history.lastPlayedAt
                val position = if (newer) m.lastPositionMs else history.lastPositionMs
                for (alias in aliases) tracks.mergeImported(alias.id, favorite, count, playedAt, position)
                if (favorite && aliases.any { !it.favorite }) sync.mark(SyncMark(FAVORITE, key, stamp = stamp))
                if (newer) sync.mark(SyncMark(POSITION, key, stamp = stamp))
            }
            for (p in plan.newPlaylists) {
                val id = insertPlaylist(p.name, p.createdAt, p.syncId)
                if (p.trackIds.isNotEmpty()) {
                    playlists.insertRefs(p.trackIds.mapIndexed { i, t -> PlaylistTrackRef(id, t, i) })
                    markAdded(id, p.trackIds)
                }
            }
            for (a in plan.appends) {
                playlists.insertRefs(a.trackIds.mapIndexed { i, t -> PlaylistTrackRef(a.playlistId, t, a.startPosition + i) })
                markAdded(a.playlistId, a.trackIds)
            }
            if (plan.newChannels.isNotEmpty()) channels.insertAllIgnore(plan.newChannels)
            sync.markAll(plan.newChannels.map { SyncMark(CHANNEL, it.id, stamp = stamp) })
            summary
        }

    private suspend fun snapshot() = LibrarySnapshot(tracks.all(), playlists.playlists(), playlists.refs(), channels.all())

    companion object {
        private const val TAG = "Library"
        private const val MAX_NEW_PER_CHANNEL = 10
    }
}
