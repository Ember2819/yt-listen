package dev.ytlisten.core

/**
 * SHARED CONTRACT between the UI layer (ui/) and the engine layer (data/, extract/,
 * download/, playback/). Change only with coordination — see ARCHITECTURE.md.
 */

/** A YouTube video as it appears in search results / channel listings. */
data class VideoItem(
    val id: String,              // 11-char YouTube video id
    val title: String,
    val channelName: String,
    val channelId: String?,      // "UC..." when known
    val durationSec: Long,       // -1 if unknown / live
    val thumbnailUrl: String?,
    val viewCount: Long = -1,
    val uploadedText: String? = null, // e.g. "3 days ago"
    val isLive: Boolean = false,
) {
    val url: String get() = "https://www.youtube.com/watch?v=$id"
}

data class ChannelItem(
    val id: String,              // "UC..." channel id
    val name: String,
    val avatarUrl: String?,
    val subscriberCount: Long = -1,
    val description: String? = null,
    val videoCount: Long = -1,
) {
    val url: String get() = "https://www.youtube.com/channel/$id"
}

sealed interface SearchItem {
    data class Video(val video: VideoItem) : SearchItem
    data class Channel(val channel: ChannelItem) : SearchItem
}

enum class SearchFilter { ALL, VIDEOS, CHANNELS }

/** Opaque pagination token; null = no more pages. */
data class Page<T>(val items: List<T>, val nextPage: Any?)

data class ChannelDetails(
    val channel: ChannelItem,
    val bannerUrl: String?,
    val videos: Page<VideoItem>,
)

enum class DownloadState { QUEUED, RESOLVING, DOWNLOADING, DONE, FAILED, PAUSED }

/** A video saved in the library. Audio is stored locally once [downloadState] == DONE. */
data class Track(
    val id: String,
    val title: String,
    val channelName: String,
    val channelId: String?,
    val durationSec: Long,
    val thumbnailUrl: String?,
    val addedAt: Long,
    val downloadState: DownloadState,
    val progress: Float,          // 0f..1f while DOWNLOADING
    val localPath: String?,       // absolute file path once DONE
    val fileSizeBytes: Long,
    val errorMessage: String?,
    val lastPlayedAt: Long?,
    val playCount: Int,
    val lastPositionMs: Long,     // resume position (used for long videos > 10min)
    val favorite: Boolean,
    val sourceUsed: String?,      // which extraction backend succeeded (shown in track info)
)

data class SavedChannel(
    val id: String,
    val name: String,
    val avatarUrl: String?,
    val addedAt: Long,
    /** When true, new uploads are auto-added to the library on refresh. */
    val autoDownload: Boolean,
)

data class Playlist(val id: Long, val name: String, val trackIds: List<String>, val createdAt: Long)

enum class RepeatMode { OFF, ALL, ONE }

data class PlayerState(
    val current: Track? = null,
    val queue: List<Track> = emptyList(),
    val currentIndex: Int = -1,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val bufferedMs: Long = 0,
    val shuffle: Boolean = false,
    val repeat: RepeatMode = RepeatMode.OFF,
    val speed: Float = 1f,
    val sleepTimerEndsAt: Long? = null, // epoch ms, null = off
    val sleepAtEndOfTrack: Boolean = false,
)

enum class SortOrder { RECENTLY_ADDED, RECENTLY_PLAYED, TITLE, CHANNEL, DURATION, MOST_PLAYED }
