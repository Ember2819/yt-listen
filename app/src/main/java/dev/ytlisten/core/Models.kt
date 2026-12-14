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

/** Music services whose links Listen opens by finding each song on YouTube. Nothing is played from them. */
enum class MusicService(val label: String) { SPOTIFY("Spotify"), SOUNDCLOUD("SoundCloud"), PANDORA("Pandora") }

/** What a music link points to. ARTIST means the artist's top (or, on SoundCloud, latest) tracks. */
enum class MusicLinkKind { TRACK, ALBUM, PLAYLIST, ARTIST }

/**
 * The songs of a music link (Spotify, SoundCloud, Pandora), each matched to a YouTube upload of the same
 * recording; audio is only ever streamed and downloaded from YouTube. [items] keeps the service's order;
 * [total] counts the songs the service listed, so `total - items.size` were not found on YouTube.
 */
data class MusicLinkMatches(
    val service: MusicService,
    val kind: MusicLinkKind,
    val name: String,
    val items: List<VideoItem>,
    val total: Int,
)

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

/** One day's listening to one track, as recorded by the player. [day] is a local epoch day. */
data class ListenRecord(
    val day: Long,
    val trackId: String,
    val title: String,
    val channelName: String,
    val listenedMs: Long,
    val plays: Int,
)

data class TopItem(val id: String, val title: String, val subtitle: String, val listenedMs: Long, val plays: Int)

/** Listening totals derived from the records. Counting starts the day the stats feature was installed. */
data class ListeningStats(
    val totalMs: Long = 0,
    val todayMs: Long = 0,
    val weekMs: Long = 0,          // last 7 days, today included
    val monthMs: Long = 0,         // last 30 days, today included
    val plays: Int = 0,
    val distinctTracks: Int = 0,
    val activeDays: Int = 0,
    val currentStreak: Int = 0,    // consecutive days with listening, ending today (or yesterday)
    val longestStreak: Int = 0,
    val firstDay: Long? = null,    // epoch day of the earliest record
    /** Minutes for each of the last 14 days, oldest first; the last entry is today. */
    val lastDays: List<Long> = List(14) { 0L },
    val topTracks: List<TopItem> = emptyList(),
    val topChannels: List<TopItem> = emptyList(),
) {
    val isEmpty: Boolean get() = totalMs <= 0 && plays == 0

    companion object {
        /** A listening day needs at least this much playback to count toward a streak. */
        const val STREAK_MIN_MS = 60_000L

        fun from(records: List<ListenRecord>, today: Long, top: Int = 5): ListeningStats {
            if (records.isEmpty()) return ListeningStats()
            val byDay = records.groupBy { it.day }.mapValues { (_, r) -> r.sumOf { it.listenedMs } }
            fun since(days: Int) = byDay.filterKeys { it > today - days && it <= today }.values.sum()
            val active = byDay.filterValues { it >= STREAK_MIN_MS }.keys.sorted()
            var longest = 0
            var run = 0
            var prev: Long? = null
            for (d in active) {
                run = if (prev != null && d == prev + 1) run + 1 else 1
                longest = maxOf(longest, run)
                prev = d
            }
            val activeSet = active.toHashSet()
            var streakEnd = if (today in activeSet) today else today - 1
            var streak = 0
            while (streakEnd in activeSet) { streak++; streakEnd-- }
            val tracks = records.groupBy { it.trackId }.map { (id, r) ->
                val latest = r.maxBy { it.day }
                TopItem(id, latest.title.ifBlank { id }, latest.channelName, r.sumOf { it.listenedMs }, r.sumOf { it.plays })
            }
            val channels = records.filter { it.channelName.isNotBlank() }.groupBy { it.channelName }.map { (name, r) ->
                TopItem(name, name, "", r.sumOf { it.listenedMs }, r.sumOf { it.plays })
            }
            fun List<TopItem>.best() = filter { it.listenedMs > 0 }
                .sortedWith(compareByDescending<TopItem> { it.listenedMs }.thenByDescending { it.plays }).take(top)
            return ListeningStats(
                totalMs = byDay.values.sum(),
                todayMs = byDay[today] ?: 0,
                weekMs = since(7),
                monthMs = since(30),
                plays = records.sumOf { it.plays },
                distinctTracks = tracks.count { it.listenedMs > 0 || it.plays > 0 },
                activeDays = byDay.count { it.value > 0 },
                currentStreak = streak,
                longestStreak = longest,
                firstDay = byDay.keys.min(),
                lastDays = (13 downTo 0).map { byDay[today - it] ?: 0L },
                topTracks = tracks.best(),
                topChannels = channels.best(),
            )
        }
    }
}
