package dev.ytlisten.core

/**
 * SHARED CONTRACT between the UI layer (ui/) and the engine layer (data/, extract/,
 * download/, playback/). Change only with coordination — see ARCHITECTURE.md.
 */

/**
 * Ids of tracks that play straight from SoundCloud: `sc.<artist>.<track>`, the two parts of the track's address.
 * The dots keep them apart from YouTube's ids, which never contain one, and safe to use in file names and URIs.
 */
object SoundCloudId {
    private val ID = Regex("^sc\\.([a-z0-9_-]+)\\.([a-z0-9_-]+)$")
    /** Ids name files (plus a suffix), and file names end at 255 bytes. */
    private const val MAX_LENGTH = 200

    /** The id of a track's address parts, or null when they can't make one. */
    fun of(artist: String, track: String): String? =
        "sc.${artist.lowercase()}.${track.lowercase()}".takeIf { it.length <= MAX_LENGTH && isTrack(it) }

    fun isTrack(id: String) = ID.matches(id)

    /** The track's page on SoundCloud, or null when [id] isn't a SoundCloud track's. */
    fun url(id: String): String? = ID.matchEntire(id)?.destructured?.let { (artist, track) -> "https://soundcloud.com/$artist/$track" }
}

/**
 * Ids of songs streamed from the listener's own Navidrome (Subsonic) server: `nd.<song id>`. Navidrome's ids are
 * letters and digits, so they stay apart from YouTube's (no dot) and SoundCloud's (`sc.` and two parts).
 */
object NavidromeId {
    private val ID = Regex("^nd\\.([A-Za-z0-9_-]{1,120})$")

    /** The id of a server song, or null when [songId] can't make one. */
    fun of(songId: String): String? = "nd.$songId".takeIf { isSong(it) }

    fun isSong(id: String) = ID.matches(id)

    /** The server's own id of the song, or null when [id] isn't a Navidrome song's. */
    fun songId(id: String): String? = ID.matchEntire(id)?.groupValues?.get(1)
}

/** Items that have a public page to link to. Songs on a private Navidrome server don't. */
fun isShareable(id: String): Boolean = !NavidromeId.isSong(id)

/** The public page of a saved or playable item: its SoundCloud track or its YouTube video. */
fun sourceUrl(id: String): String = SoundCloudId.url(id) ?: "https://www.youtube.com/watch?v=$id"

/** A YouTube video as it appears in search results / channel listings, or a SoundCloud track. */
data class VideoItem(
    val id: String,              // 11-char YouTube video id, a SoundCloudId or a NavidromeId
    val title: String,
    val channelName: String,
    val channelId: String?,      // "UC..." when known
    val durationSec: Long,       // -1 if unknown / live
    val thumbnailUrl: String?,
    val viewCount: Long = -1,
    val uploadedText: String? = null, // e.g. "3 days ago"
    val isLive: Boolean = false,
) {
    val url: String get() = sourceUrl(id)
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

/**
 * Music services whose links Listen opens. SoundCloud tracks play from SoundCloud where it offers them; every other
 * song is found on YouTube.
 */
enum class MusicService(val label: String) { SPOTIFY("Spotify"), SOUNDCLOUD("SoundCloud"), PANDORA("Pandora") }

/** What a music link points to. ARTIST means the artist's top (or, on SoundCloud, latest) tracks. */
enum class MusicLinkKind { TRACK, ALBUM, PLAYLIST, ARTIST }

/**
 * The songs of a music link (Spotify, SoundCloud, Pandora): SoundCloud's own tracks where it streams them, otherwise
 * a YouTube upload of the same recording. [items] keeps the service's order; [direct] of them come from the service
 * itself; [total] counts the songs it listed, so `total - items.size` were not found.
 */
data class MusicLinkMatches(
    val service: MusicService,
    val kind: MusicLinkKind,
    val name: String,
    val items: List<VideoItem>,
    val total: Int,
    val direct: Int = 0,
)

/** A Navidrome server the app is signed in to. [name] is what to call it: its host. */
data class NavidromeServer(val url: String, val user: String, val name: String)

/** An album on the Navidrome server. [coverUrl] already carries the sign-in, so it loads like any image. */
data class ServerAlbum(
    val id: String,
    val name: String,
    val artist: String,
    val artistId: String?,
    val year: Int?,
    val songCount: Int,
    val durationSec: Long,
    val coverUrl: String?,
)

data class ServerArtist(val id: String, val name: String, val albumCount: Int, val coverUrl: String?)

data class ServerPlaylist(val id: String, val name: String, val songCount: Int, val durationSec: Long, val coverUrl: String?, val owner: String?)

/** What a server album, playlist or artist holds. Songs are [VideoItem]s with [NavidromeId]s, ready to play. */
data class ServerCollection(
    val name: String,
    val subtitle: String,
    val coverUrl: String?,
    val songs: List<VideoItem>,
    /** An artist's albums; empty for albums and playlists. */
    val albums: List<ServerAlbum> = emptyList(),
)

data class ServerSearchResults(
    val artists: List<ServerArtist> = emptyList(),
    val albums: List<ServerAlbum> = emptyList(),
    val songs: List<VideoItem> = emptyList(),
) {
    val isEmpty: Boolean get() = artists.isEmpty() && albums.isEmpty() && songs.isEmpty()
}

/** How to list the server's albums; [api] is the Subsonic name. */
enum class AlbumSort(val label: String, val api: String) {
    NEWEST("Recently added", "newest"),
    RECENT("Recently played", "recent"),
    FREQUENT("Most played", "frequent"),
    RANDOM("Random", "random"),
    NAME("A–Z", "alphabeticalByName"),
}

/** Opaque pagination token; null = no more pages. */
data class Page<T>(val items: List<T>, val nextPage: Any?)

data class ChannelDetails(
    val channel: ChannelItem,
    val bannerUrl: String?,
    val videos: Page<VideoItem>,
)

enum class DownloadState {
    QUEUED, RESOLVING, DOWNLOADING, DONE, FAILED, PAUSED,
    /** Imported metadata. No download was requested. */
    STREAMING;

    val showInDownloadStatus: Boolean get() = this != DONE && this != PAUSED && this != STREAMING
}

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

data class YouTubePlaylist(
    val name: String,
    val items: List<VideoItem>,
    val unavailable: Int = 0,
    val truncated: Boolean = false,
)

data class LibraryImportResult(
    val tracksAdded: Int,
    val playlistsAdded: Int,
    val channelsAdded: Int,
    val favoritesAdded: Int,
    val tracksUpdated: Int = 0,
    val playlistsUpdated: Int = 0,
    val skippedTracks: Int = 0,
    val serverTracksAdded: Int = 0,
)

/** A named part of a long track: a song in a mix, a topic in a podcast. It lasts until the next one starts. */
data class Chapter(val startMs: Long, val title: String)

data class LyricLine(val timeMs: Long, val text: String)

data class Lyrics(
    val synced: List<LyricLine> = emptyList(),
    val plain: String? = null,
    val instrumental: Boolean = false,
    val source: String = "LRCLIB",
)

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
