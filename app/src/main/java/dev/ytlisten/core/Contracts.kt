package dev.ytlisten.core

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/** Online discovery. Implementations must never require API keys and must fall back across backends. */
interface SearchRepository {
    suspend fun search(query: String, filter: SearchFilter, page: Any? = null): Page<SearchItem>
    suspend fun suggestions(query: String): List<String>
    /** A YouTube channel, or an account on X by its [XId]. */
    suspend fun channel(channelIdOrUrl: String): ChannelDetails
    suspend fun channelVideos(channelId: String, page: Any?): Page<VideoItem>
    /** A YouTube channel's live and past streams, which its videos leave out. An account on X lists its own among its videos. */
    suspend fun channelLivestreams(channelId: String, page: Any?): Page<VideoItem>
    /** Accepts a pasted youtube / youtu.be / music.youtube / shorts link, or an X post, livestream or account. Returns null if not a recognised link. */
    suspend fun resolveLink(text: String): SearchItem?
    /** Metadata for several videos, in order; ids that fail to resolve are skipped. */
    suspend fun resolveVideos(ids: List<String>): List<VideoItem>
    /** Public YouTube or YouTube Music playlist, in source order. */
    suspend fun youtubePlaylist(id: String, onProgress: (Int) -> Unit = {}): YouTubePlaylist
    /**
     * Accepts text holding a Spotify, SoundCloud or Pandora link (song, album, playlist or artist). SoundCloud tracks
     * are returned as they are where SoundCloud streams them; every other song is found on YouTube, the only service
     * ever searched. Returns null if [text] holds no such link.
     * [onProgress] is called with (songs looked up so far, songs in total) from a background thread.
     */
    suspend fun resolveMusicLink(text: String, onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }): MusicLinkMatches?
}

fun interface LyricsRepository {
    /** Called only while the listener has the lyrics view open. Null indicates no match. */
    suspend fun lookup(track: Track): Lyrics?
}

fun interface ChaptersRepository {
    /** [track]'s chapters, in order; empty while they aren't known and when it has none. */
    fun chapters(track: Track): Flow<List<Chapter>>
}

/** Local library (Room-backed). Adding a video enqueues its audio download automatically. */
interface LibraryRepository {
    fun tracks(sort: SortOrder = SortOrder.RECENTLY_ADDED): Flow<List<Track>>
    /** Saved tracks matching [ids], in unspecified order. Missing IDs are omitted. */
    fun tracksByIds(ids: Set<String>): Flow<List<Track>> =
        if (ids.isEmpty()) flowOf(emptyList()) else tracks().map { rows -> rows.filter { it.id in ids } }

    fun track(id: String): Flow<Track?>
    fun channels(): Flow<List<SavedChannel>>
    fun playlists(): Flow<List<Playlist>>
    fun isInLibrary(videoId: String): Flow<Boolean>
    /** The ids of every saved track, for lists that mark many videos at once. */
    fun trackIds(): Flow<Set<String>>
    fun recentSearches(): Flow<List<String>>
    /** Total bytes used by downloaded audio. */
    fun storageUsed(): Flow<Long>
    /** Whether local audio matches the size recorded at completion. Call off the main thread. */
    fun hasOfflineAudio(track: Track): Boolean = track.hasLocalAudioFile()
    /** Refresh saved download records against local storage. */
    suspend fun reconcileCompletedDownloads() = Unit

    suspend fun addVideo(video: VideoItem)
    suspend fun addVideos(videos: List<VideoItem>)
    suspend fun removeTrack(id: String)          // also deletes the audio file
    suspend fun retryDownload(id: String)
    suspend fun cancelDownload(id: String)
    /** Deletes the downloaded audio but keeps the track in the library (state PAUSED; it can be re-downloaded or streamed). */
    suspend fun clearDownload(id: String)
    suspend fun setFavorite(id: String, favorite: Boolean)
    /** Sets a user-chosen display title for a track (blank is ignored). */
    suspend fun renameTrack(id: String, title: String)
    /** Link an older unassigned song to the account the listener just confirmed. */
    suspend fun linkServerTrack(id: String, server: NavidromeServer): Boolean

    suspend fun saveChannel(channel: ChannelItem, autoDownload: Boolean = false)
    suspend fun removeChannel(id: String)
    suspend fun setChannelAutoDownload(id: String, enabled: Boolean)
    /** Checks saved channels with autoDownload for new uploads; returns number added. */
    suspend fun refreshChannels(): Int

    suspend fun createPlaylist(name: String): Long
    /** Save the playlist and missing tracks together. Reuse an exact match of name and ordered membership. */
    suspend fun savePlaylist(name: String, videos: List<VideoItem>, download: Boolean): Long
    /** Save the current order without scheduling downloads. Null if no eligible occurrences remain. */
    suspend fun saveQueuePlaylist(name: String, entries: List<QueuePlaylistEntry>): Long? =
        entries.playlistVideos().takeIf { it.isNotEmpty() }?.let { savePlaylist(name, it, download = false) }
    /** Queue downloads for confirmed tracks that still belong to this playlist. Returns the number queued. */
    suspend fun downloadPlaylist(id: Long, confirmedTrackIds: Set<String>): Int
    suspend fun deletePlaylist(id: Long)
    suspend fun renamePlaylist(id: Long, name: String)
    /** Saved membership in playlist order, or null if the playlist no longer exists. */
    suspend fun playlistTrackIds(id: Long): List<String>?
    /** Adds at [index] in the playlist's order, or at the end when null. Does nothing if the playlist is missing. */
    suspend fun addToPlaylist(playlistId: Long, trackId: String, index: Int? = null)
    suspend fun removeFromPlaylist(playlistId: Long, trackId: String)

    suspend fun addRecentSearch(query: String)
    /** Removes the exact stored [query] returned by [recentSearches]. */
    suspend fun removeRecentSearch(query: String)
    suspend fun clearRecentSearches()

    /** One foreground LAN exchange. Null hosts and publishes a one-time QR until a peer connects. */
    suspend fun syncDevices(scanned: String?, hostAddress: String? = null, showCode: (String?) -> Unit): String?

    /** Portable metadata only. The caller owns both streams. */
    suspend fun exportLibrary(output: OutputStream)
    /** Only associate old server IDs with the account shown when the listener confirmed the import. */
    suspend fun importLibrary(input: InputStream, legacyServer: NavidromeServer? = null): LibraryImportResult

    /** Listening time and plays since installation, with daily ranges ending on [today]. */
    fun listeningStats(today: LocalDate): Flow<ListeningStats>
    suspend fun clearListeningStats()
}

internal fun Track.hasLocalAudioFile(): Boolean =
    downloadState == DownloadState.DONE && hasLocalAudioFile(localPath, fileSizeBytes)

internal fun hasLocalAudioFile(path: String?, expectedBytes: Long): Boolean {
    val file = path?.let(::File) ?: return false
    if (!file.isFile) return false
    val actual = file.length()
    // Older rows without a recorded size still require a nonempty file.
    return actual > 0 && (expectedBytes <= 0 || actual == expectedBytes)
}

internal enum class OfflineDownloadStatus { AVAILABLE, IN_PROGRESS, MISSING }

internal fun Track.offlineDownloadStatus(
    hasOfflineAudio: (Track) -> Boolean = Track::hasLocalAudioFile,
): OfflineDownloadStatus = when (downloadState) {
    DownloadState.QUEUED, DownloadState.RESOLVING, DownloadState.DOWNLOADING -> OfflineDownloadStatus.IN_PROGRESS
    DownloadState.FAILED, DownloadState.PAUSED, DownloadState.STREAMING -> OfflineDownloadStatus.MISSING
    DownloadState.DONE -> if (hasOfflineAudio(this)) OfflineDownloadStatus.AVAILABLE else OfflineDownloadStatus.MISSING
}

/**
 * The listener's Navidrome or Subsonic-compatible server. Songs come back as [VideoItem]s with [NavidromeId]s.
 * Saving a mix sends a playlist name and the server’s own song IDs.
 */
interface NavidromeRepository {
    /** The server signed in to, or null. */
    val server: Flow<NavidromeServer?>

    /**
     * Checks the address and stores a salted token, or the encoded password if the server rejects tokens.
     * Throws with a message for the listener when sign-in fails.
     */
    suspend fun connect(url: String, user: String, password: String): NavidromeServer
    suspend fun disconnect()

    suspend fun albums(sort: AlbumSort, offset: Int = 0, size: Int = 40): List<ServerAlbum>
    suspend fun artists(): List<ServerArtist>
    suspend fun playlists(): List<ServerPlaylist>
    suspend fun album(id: String): ServerCollection
    suspend fun artist(id: String): ServerCollection
    suspend fun playlist(id: String): ServerCollection
    suspend fun search(query: String): ServerSearchResults
    /** Songs picked at random from the whole server, for shuffling everything. */
    suspend fun randomSongs(size: Int = 100): List<VideoItem>
    /** Build a preview without writing to the server. */
    suspend fun mix(kind: ServerMix, server: NavidromeServer): List<VideoItem>
    /** Create a new server playlist in preview order, only on the original account. */
    suspend fun saveMix(server: NavidromeServer, name: String, songIds: List<String>)
}

/** Thin facade over the Media3 MediaController. Safe to call from the main thread. */
interface PlayerController {
    val state: StateFlow<PlayerState>
    fun playQueue(tracks: List<Track>, startIndex: Int = 0, shuffle: Boolean = false)
    fun playPause()
    fun next()
    fun previous()
    fun seekTo(positionMs: Long)
    /** Catches up with a live stream after pausing or going back in it. */
    fun seekToLive()
    fun skipToQueueIndex(index: Int)
    /** Inserts after the current item, or starts playback if the queue is empty at dispatch. */
    fun playNext(track: Track)
    fun addToQueue(track: Track) = addToQueue(listOf(track))
    /** Appends in list order, or starts playback if the queue is empty at dispatch. */
    fun addToQueue(tracks: List<Track>)
    fun removeFromQueue(index: Int, expected: PlayerState)
    /** Removes the suffix after the current occurrence if the confirmed queue and index still match. */
    fun clearUpNext(expected: PlayerState)
    fun moveInQueue(from: Int, to: Int, expected: PlayerState)
    fun setShuffle(enabled: Boolean)
    fun setRepeat(mode: RepeatMode)
    fun setSpeed(speed: Float)
    /** minutes <= 0 cancels. */
    fun setSleepTimer(minutes: Int)
    fun setSleepAtEndOfTrack(enabled: Boolean)
}

/** User preferences (DataStore). */
data class Settings(
    val downloadOnWifiOnly: Boolean = false,
    val audioQuality: AudioQuality = AudioQuality.BEST,
    val ditherIntensity: Float = 1f,     // 0 = off
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val palette: ColorPalette = ColorPalette.SLATE,
    val skipSilence: Boolean = false,
    val normalizeVolume: Boolean = false,
    /** When the queue runs out (and repeat is off), start again from its first track. */
    val loopQueue: Boolean = false,
    /** Pulse the vibration motor with the kick drum and bass while music plays. */
    val hapticBass: Boolean = false,
    val enableYtDlpFallback: Boolean = true,
    val pipedInstance: String? = null,   // custom override; null = automatic
    /** Public GitHub repo to pull app updates from, e.g. "https://github.com/owner/repo" or "owner/repo". */
    val updateRepo: String? = null,
    val autoCheckUpdates: Boolean = true,
    val includePrereleases: Boolean = false,
    val visualizer: Boolean = true,
    val wallpaperBlur: Float = 0.28f,
    // Existing installs with a private photo keep it. With no photo this uses the theme background.
    val wallpaperStyle: WallpaperStyle = WallpaperStyle.PHOTO,
    /** Opt in to extra player and navigation textures at the existing dither intensity. */
    val ditherAccents: Boolean = false,
    /** Local playlist IDs, most recently pinned first. */
    val pinnedPlaylistIds: List<Long> = emptyList(),
)
enum class WallpaperStyle(val label: String) {
    NONE("None"), PHOTO("Photo"), ECLIPSE("Eclipse"), DUNES("Dunes"), TIDE("Tide"), PRISM("Prism")
}
enum class AudioQuality { BEST, BALANCED, DATA_SAVER }

/** Light or dark. BLACK is dark with true-black backgrounds, for OLED screens. Names are persisted. */
enum class ThemeMode { SYSTEM, LIGHT, DARK, BLACK }

/** The app's color palette; each has a light and a dark variant. Names are persisted. */
/** Saved by name: only ever append, never rename. */
enum class ColorPalette { SLATE, GRAPHITE, MOSS, DUNE, PLUM, HARBOR, ROSE, COBALT, CITRUS, BLOSSOM, BUBBLEGUM, PEACH, LILAC, MINT, BUTTER }

interface SettingsRepository {
    val settings: Flow<Settings>
    suspend fun update(transform: (Settings) -> Settings)
}

/** A release found on the configured GitHub repo. */
data class AppUpdate(
    val versionName: String,     // tag without leading "v"
    val title: String,
    val notes: String,           // release body (markdown)
    val publishedAt: Long,
    val apkUrl: String,          // asset matching this device's ABI (or a universal APK)
    val apkSizeBytes: Long,
    val htmlUrl: String,
    val apkAssetId: Long? = null,
    val apkSha256: String? = null,
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data class UpToDate(val checkedAt: Long) : UpdateState
    data class Available(val update: AppUpdate) : UpdateState
    data class Downloading(val update: AppUpdate, val progress: Float) : UpdateState
    /** APK downloaded; installer prompt shown (or needs "install unknown apps" permission). */
    data class ReadyToInstall(val update: AppUpdate, val needsPermission: Boolean) : UpdateState
    data class Failed(val message: String) : UpdateState
}

/** Self-updater backed by GitHub Releases of a public repo (no API key; unauthenticated API). */
interface UpdateManager {
    val state: kotlinx.coroutines.flow.StateFlow<UpdateState>
    val currentVersion: String
    /** Validates "owner/repo" or a github.com URL; returns normalised "owner/repo" or null. */
    fun parseRepo(input: String): String?
    suspend fun check(userInitiated: Boolean = true)
    /** Downloads the APK for [update] and launches the system installer. */
    suspend fun downloadAndInstall(update: AppUpdate)
    fun dismiss()
}
