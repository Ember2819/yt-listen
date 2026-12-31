package dev.ytlisten.data

import androidx.room.AutoMigration
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.NavidromeId
import dev.ytlisten.core.Track
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "tracks", indices = [Index("downloadState"), Index("channelId")])
data class TrackEntity(
    @PrimaryKey val id: String,
    val title: String,
    val channelName: String,
    val channelId: String?,
    val durationSec: Long,
    /** Remote thumbnail (YouTube CDN). */
    val thumbnailUrl: String?,
    /** Locally cached 16:9 thumbnail, once downloaded. */
    val localThumbPath: String?,
    val addedAt: Long,
    val downloadState: String,
    val progress: Float,
    val localPath: String?,
    val fileSizeBytes: Long,
    val errorMessage: String?,
    val lastPlayedAt: Long?,
    val playCount: Int,
    val lastPositionMs: Long,
    val favorite: Boolean,
    val sourceUsed: String?,
    val mimeType: String?,
    /** Account identity for pre-1.11 Navidrome IDs. New IDs already contain it. */
    val legacyServerOrigin: String? = null,
    /** Identifies a repeat import across renames. This never grants access to a server. */
    val legacyMatchKey: String? = null,
) {
    fun toTrack(): Track = Track(
        id = id,
        title = title,
        channelName = channelName,
        channelId = channelId,
        durationSec = durationSec,
        thumbnailUrl = localThumbPath?.let { "file://$it" } ?: thumbnailUrl?.takeUnless { NavidromeId.isSong(id) },
        addedAt = addedAt,
        downloadState = runCatching { DownloadState.valueOf(downloadState) }.getOrDefault(DownloadState.QUEUED),
        progress = progress,
        localPath = localPath,
        fileSizeBytes = fileSizeBytes,
        errorMessage = errorMessage,
        lastPlayedAt = lastPlayedAt,
        playCount = playCount,
        lastPositionMs = lastPositionMs,
        favorite = favorite,
        sourceUsed = sourceUsed,
        needsServerLink = legacyServerOrigin == null && NavidromeId.isLegacy(id),
    )
}

@Entity(tableName = "channels")
data class ChannelEntity(
    @PrimaryKey val id: String,
    val name: String,
    val avatarUrl: String?,
    val addedAt: Long,
    val autoDownload: Boolean,
    /** Newest upload id seen at the last refresh; uploads newer than this are "new". */
    val lastSeenVideoId: String?,
    val lastRefreshedAt: Long,
)

@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val createdAt: Long,
    @ColumnInfo(defaultValue = "''") val syncId: String = java.util.UUID.randomUUID().toString(),
)

@Entity(
    tableName = "playlist_tracks",
    primaryKeys = ["playlistId", "trackId"],
    foreignKeys = [
        ForeignKey(entity = PlaylistEntity::class, parentColumns = ["id"], childColumns = ["playlistId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = TrackEntity::class, parentColumns = ["id"], childColumns = ["trackId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("trackId")],
)
data class PlaylistTrackRef(
    val playlistId: Long,
    val trackId: String,
    val position: Int,
)

@Entity(tableName = "recent_searches")
data class RecentSearchEntity(
    @PrimaryKey val query: String,
    @ColumnInfo(name = "at") val at: Long,
)

/**
 * Listening time per local day and track. Title and channel are copied in so stats survive the track
 * being removed from the library (and cover tracks streamed without saving).
 */
@Entity(tableName = "listening", primaryKeys = ["day", "trackId"], indices = [Index("trackId")])
data class ListenEntity(
    val day: Long,
    val trackId: String,
    val title: String,
    val channelName: String,
    val listenedMs: Long,
    val plays: Int,
)

@Dao
interface ListenDao {
    @Query("SELECT * FROM listening")
    suspend fun all(): List<ListenEntity>

    @Query("SELECT * FROM listening WHERE trackId = :id")
    suspend fun forTrack(id: String): List<ListenEntity>

    @Query("DELETE FROM listening WHERE trackId = :id")
    suspend fun deleteTrack(id: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putAll(rows: List<ListenEntity>)

    @Query("SELECT * FROM listening")
    fun observeAll(): Flow<List<ListenEntity>>

    @Query(
        """UPDATE listening SET listenedMs = listenedMs + :ms, plays = plays + :plays,
           title = CASE WHEN :title != '' THEN :title ELSE title END,
           channelName = CASE WHEN :channelName != '' THEN :channelName ELSE channelName END
           WHERE day = :day AND trackId = :trackId""",
    )
    suspend fun add(day: Long, trackId: String, title: String, channelName: String, ms: Long, plays: Int): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(e: ListenEntity): Long

    @Transaction
    suspend fun record(day: Long, trackId: String, title: String, channelName: String, ms: Long, plays: Int) {
        if (add(day, trackId, title, channelName, ms, plays) == 0) insert(ListenEntity(day, trackId, title, channelName, ms, plays))
    }

    @Query("DELETE FROM listening")
    suspend fun clear()
}

data class SearchableTrack(val id: String, val title: String, val channelName: String)
data class RetryableDownload(val id: String, val downloadState: String)
data class CompletedDownload(val id: String, val localPath: String?, val fileSizeBytes: Long)
data class PlaylistDownloadCandidate(val id: String, val downloadState: String, val localPath: String?, val fileSizeBytes: Long)

@Dao
interface TrackDao {
    @Query("SELECT * FROM tracks WHERE id = :scoped OR (id = :legacy AND legacyServerOrigin = :origin)")
    suspend fun aliases(scoped: String, legacy: String?, origin: String?): List<TrackEntity>

    @Query("SELECT id FROM tracks WHERE id GLOB 'nd.*' AND instr(id, '~') = 0 AND legacyServerOrigin = :origin")
    suspend fun legacyServerSongIds(origin: String): List<String>

    @Query("SELECT legacyServerOrigin FROM tracks WHERE id = :id")
    suspend fun legacyServerOrigin(id: String): String?

    @Query("UPDATE tracks SET legacyServerOrigin = :origin WHERE id = :id AND legacyServerOrigin IS NULL")
    suspend fun linkServerTrack(id: String, origin: String): Int

    @Query("SELECT id, title, channelName FROM tracks ORDER BY lastPlayedAt DESC, addedAt DESC")
    suspend fun searchable(): List<SearchableTrack>

    @Query("SELECT * FROM tracks ORDER BY addedAt DESC")
    fun byAdded(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks ORDER BY lastPlayedAt IS NULL, lastPlayedAt DESC, addedAt DESC")
    fun byPlayed(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks ORDER BY title COLLATE NOCASE ASC")
    fun byTitle(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks ORDER BY channelName COLLATE NOCASE ASC, addedAt DESC")
    fun byChannel(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks ORDER BY durationSec DESC, title COLLATE NOCASE ASC")
    fun byDuration(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks ORDER BY playCount DESC, lastPlayedAt DESC")
    fun byMostPlayed(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE id = :id")
    fun observe(id: String): Flow<TrackEntity?>

    @Query("SELECT * FROM tracks WHERE id IN (:ids)")
    fun observeByIds(ids: List<String>): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE id = :id")
    suspend fun get(id: String): TrackEntity?

    @Query(
        """SELECT tracks.id, downloadState, localPath, fileSizeBytes
           FROM playlist_tracks JOIN tracks ON tracks.id = playlist_tracks.trackId
           WHERE playlist_tracks.playlistId = :playlistId AND downloadState IN ('STREAMING','PAUSED','FAILED','DONE')
           ORDER BY playlist_tracks.position""",
    )
    suspend fun playlistDownloadCandidates(playlistId: Long): List<PlaylistDownloadCandidate>

    @Query("SELECT * FROM tracks WHERE id IN (:ids)")
    suspend fun getAll(ids: List<String>): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE favorite = 1 ORDER BY addedAt DESC")
    suspend fun favorites(): List<TrackEntity>

    @Query("SELECT * FROM tracks ORDER BY addedAt DESC LIMIT :limit")
    suspend fun recent(limit: Int): List<TrackEntity>

    @Query("SELECT EXISTS(SELECT 1 FROM tracks WHERE id = :id)")
    fun exists(id: String): Flow<Boolean>

    @Query("SELECT COALESCE(SUM(fileSizeBytes), 0) FROM tracks WHERE downloadState = 'DONE'")
    fun storageUsed(): Flow<Long>

    @Query("SELECT id, localPath, fileSizeBytes FROM tracks WHERE downloadState = 'DONE'")
    suspend fun completedDownloads(): List<CompletedDownload>

    @Query("SELECT id FROM tracks WHERE downloadState IN ('QUEUED','RESOLVING','DOWNLOADING')")
    suspend fun pendingIds(): List<String>

    @Query("SELECT id, downloadState FROM tracks WHERE id IN (:ids) AND downloadState IN ('STREAMING','PAUSED','FAILED')")
    suspend fun retryableDownloads(ids: List<String>): List<RetryableDownload>

    @Query("UPDATE tracks SET downloadState = 'QUEUED', progress = 0, errorMessage = NULL WHERE id IN (:ids) AND downloadState IN ('STREAMING','PAUSED','FAILED')")
    suspend fun queueDownloads(ids: List<String>)

    @Query("SELECT EXISTS(SELECT 1 FROM tracks WHERE id = :id AND downloadState = 'QUEUED' AND errorMessage IS NULL)")
    suspend fun awaitingSubmission(id: String): Boolean

    @Query("SELECT id FROM tracks")
    suspend fun allIds(): List<String>

    @Query("SELECT id FROM tracks")
    fun observeIds(): Flow<List<String>>

    @Query("SELECT * FROM tracks")
    suspend fun all(): List<TrackEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(tracks: List<TrackEntity>): List<Long>

    /** Merges a backup's plays, position and favourite into a track (see LibraryImportPlanner). */
    @Query("UPDATE tracks SET favorite = :favorite, playCount = :playCount, lastPlayedAt = :lastPlayedAt, lastPositionMs = :lastPositionMs WHERE id = :id")
    suspend fun mergeImported(id: String, favorite: Boolean, playCount: Int, lastPlayedAt: Long?, lastPositionMs: Long)

    @Upsert
    suspend fun upsert(track: TrackEntity)

    @Upsert
    suspend fun upsertAll(tracks: List<TrackEntity>)

    @Query("DELETE FROM tracks WHERE id = :id")
    suspend fun delete(id: String)

    @Query("UPDATE tracks SET favorite = :fav WHERE id = :id AND favorite != :fav")
    suspend fun setFavorite(id: String, fav: Boolean): Int

    @Query("UPDATE tracks SET title = :title WHERE id = :id AND title != :title")
    suspend fun setTitle(id: String, title: String): Int

    @Query("UPDATE tracks SET downloadState = 'PAUSED', progress = 0, localPath = NULL, fileSizeBytes = 0, errorMessage = NULL WHERE id = :id")
    suspend fun clearLocal(id: String)

    @Query(
        """UPDATE tracks SET downloadState = 'STREAMING', progress = 0, localPath = NULL,
           fileSizeBytes = 0, errorMessage = NULL, mimeType = NULL, sourceUsed = NULL
           WHERE id = :id AND downloadState = 'DONE' AND localPath IS :path AND fileSizeBytes = :bytes""",
    )
    suspend fun invalidateCompletedDownload(id: String, path: String?, bytes: Long)

    @Query("UPDATE tracks SET downloadState = :state, progress = :progress, errorMessage = :error WHERE id = :id")
    suspend fun setState(id: String, state: String, progress: Float, error: String?)

    /** Conditional transition so a cancelled worker can't overwrite a user action. Returns rows updated. */
    @Query("UPDATE tracks SET downloadState = :state, errorMessage = :error WHERE id = :id AND downloadState IN (:from)")
    suspend fun transition(id: String, from: List<String>, state: String, error: String?): Int

    @Query(
        """UPDATE tracks SET downloadState = 'FAILED', errorMessage = :error
           WHERE id = :id AND downloadState = 'QUEUED' AND errorMessage IS NULL""",
    )
    suspend fun failQueuedSubmission(id: String, error: String)

    @Query("UPDATE tracks SET progress = :progress, downloadState = 'DOWNLOADING' WHERE id = :id AND downloadState IN ('RESOLVING','DOWNLOADING')")
    suspend fun setProgress(id: String, progress: Float): Int

    @Query(
        """UPDATE tracks SET downloadState = 'DONE', progress = 1, localPath = :path, fileSizeBytes = :size,
           errorMessage = NULL, sourceUsed = :source, mimeType = :mime
           WHERE id = :id AND downloadState = 'DOWNLOADING'""",
    )
    suspend fun markDone(id: String, path: String, size: Long, source: String, mime: String?): Int

    @Query("UPDATE tracks SET progress = 0 WHERE id = :id AND downloadState != 'DONE'")
    suspend fun resetProgress(id: String)

    @Query("UPDATE tracks SET sourceUsed = :source WHERE id = :id")
    suspend fun setSource(id: String, source: String)

    @Query(
        """UPDATE tracks SET
           title = CASE WHEN :title IS NOT NULL AND (title = '' OR title = id) THEN :title ELSE title END,
           channelName = CASE WHEN :channelName IS NOT NULL AND channelName = '' THEN :channelName ELSE channelName END,
           channelId = COALESCE(channelId, :channelId),
           durationSec = CASE WHEN durationSec <= 0 AND :durationSec > 0 THEN :durationSec ELSE durationSec END
           WHERE id = :id""",
    )
    suspend fun backfill(id: String, title: String?, channelName: String?, channelId: String?, durationSec: Long)

    @Query("UPDATE tracks SET localThumbPath = :path WHERE id = :id")
    suspend fun setLocalThumb(id: String, path: String?)

    @Query("UPDATE tracks SET lastPositionMs = :pos WHERE id = :id AND lastPositionMs != :pos")
    suspend fun setPosition(id: String, pos: Long): Int

    @Query("UPDATE tracks SET playCount = :count, lastPlayedAt = :at WHERE id = :id")
    suspend fun setPlays(id: String, count: Int, at: Long?)
}

@Dao
interface ChannelDao {
    @Query("SELECT * FROM channels ORDER BY name COLLATE NOCASE ASC")
    fun observeAll(): Flow<List<ChannelEntity>>

    @Query("SELECT * FROM channels WHERE autoDownload = 1")
    suspend fun autoDownload(): List<ChannelEntity>

    @Query("SELECT * FROM channels WHERE id = :id")
    suspend fun get(id: String): ChannelEntity?

    @Query("SELECT * FROM channels")
    suspend fun all(): List<ChannelEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(channels: List<ChannelEntity>): List<Long>

    @Query("DELETE FROM channels WHERE id = :id")
    suspend fun delete(id: String)

    @Query("UPDATE channels SET autoDownload = :enabled WHERE id = :id")
    suspend fun setAutoDownload(id: String, enabled: Boolean)

    @Query("UPDATE channels SET lastSeenVideoId = :videoId, lastRefreshedAt = :at WHERE id = :id")
    suspend fun setLastSeen(id: String, videoId: String?, at: Long)
}

@Dao
interface PlaylistDao {
    @Query("SELECT syncId FROM playlists WHERE id = :id")
    suspend fun syncId(id: Long): String?

    @Query("SELECT EXISTS(SELECT 1 FROM playlist_tracks WHERE playlistId = :list AND trackId = :track)")
    suspend fun contains(list: Long, track: String): Boolean

    @Query("SELECT DISTINCT playlists.syncId FROM playlists JOIN playlist_tracks ON playlists.id = playlistId WHERE trackId = :id")
    suspend fun containing(id: String): List<String>

    @Query("SELECT * FROM playlists ORDER BY createdAt DESC")
    fun observePlaylists(): Flow<List<PlaylistEntity>>

    @Query("SELECT * FROM playlist_tracks ORDER BY playlistId, position, trackId")
    fun observeRefs(): Flow<List<PlaylistTrackRef>>

    @Query("SELECT * FROM playlists ORDER BY createdAt DESC")
    suspend fun playlists(): List<PlaylistEntity>

    @Query("SELECT trackId FROM playlist_tracks WHERE playlistId = :id ORDER BY position, trackId")
    suspend fun trackIds(id: Long): List<String>

    @Query("SELECT * FROM playlist_tracks ORDER BY playlistId, position, trackId")
    suspend fun refs(): List<PlaylistTrackRef>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertRefs(refs: List<PlaylistTrackRef>): List<Long>

    @Insert
    suspend fun insert(p: PlaylistEntity): Long

    @Query("DELETE FROM playlists WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("UPDATE playlists SET name = :name WHERE id = :id")
    suspend fun rename(id: Long, name: String)

    @Query("SELECT COALESCE(MAX(position), -1) FROM playlist_tracks WHERE playlistId = :id")
    suspend fun maxPosition(id: Long): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertRef(ref: PlaylistTrackRef): Long

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :playlistId AND trackId = :trackId")
    suspend fun deleteRef(playlistId: Long, trackId: String)

    @Transaction
    suspend fun append(playlistId: Long, trackId: String) {
        insertRef(PlaylistTrackRef(playlistId, trackId, maxPosition(playlistId) + 1))
    }

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :id")
    suspend fun clearRefs(id: Long)

    /** Puts a track at [index] in the playlist's order. Does nothing if it's already a member. */
    @Transaction
    suspend fun insertAt(playlistId: Long, trackId: String, index: Int) {
        val ids = trackIds(playlistId).toMutableList()
        if (trackId in ids) return
        ids.add(index.coerceIn(0, ids.size), trackId)
        clearRefs(playlistId)
        insertRefs(ids.mapIndexed { i, id -> PlaylistTrackRef(playlistId, id, i) })
    }
}

@Dao
interface RecentSearchDao {
    @Query("SELECT `query` FROM recent_searches ORDER BY at DESC LIMIT 20")
    fun observe(): Flow<List<String>>

    @Upsert
    suspend fun upsert(e: RecentSearchEntity)

    @Query("DELETE FROM recent_searches WHERE `query` NOT IN (SELECT `query` FROM recent_searches ORDER BY at DESC LIMIT 50)")
    suspend fun trim()

    @Query("DELETE FROM recent_searches WHERE `query` = :query")
    suspend fun delete(query: String)

    @Query("DELETE FROM recent_searches")
    suspend fun clear()
}

@Database(
    entities = [TrackEntity::class, ChannelEntity::class, PlaylistEntity::class, PlaylistTrackRef::class, RecentSearchEntity::class, ListenEntity::class, SyncMark::class, Contribution::class],
    version = DB_VERSION,
    exportSchema = true,
    autoMigrations = [AutoMigration(from = 1, to = 2)], // see Migrations.kt
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun tracks(): TrackDao
    abstract fun channels(): ChannelDao
    abstract fun playlists(): PlaylistDao
    abstract fun recentSearches(): RecentSearchDao
    abstract fun listening(): ListenDao

    internal abstract fun sync(): SyncDao

    companion object
}
