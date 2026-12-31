package dev.ytlisten.core

import dev.ytlisten.extract.YouTubeLinks
import java.util.PriorityQueue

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
 * Ids of songs streamed from the listener's own Navidrome (Subsonic) server: `nd.<origin>~<song id>`.
 * Older entries use `nd.<song id>` without an account origin.
 */
object NavidromeId {
    private val ID = Regex("^nd\\.(?:([0-9a-f]{32})~)?([A-Za-z0-9_-]{1,120})$")

    /** The id of a server song, or null when [songId] can't make one. */
    fun of(songId: String): String? = "nd.$songId".takeIf { '~' !in songId && isSong(it) }

    internal fun of(songId: String, origin: String): String? = "nd.$origin~$songId".takeIf { isSong(it) }

    fun isSong(id: String) = ID.matches(id)

    internal fun isLegacy(id: String) = id.startsWith("nd.") && '~' !in id && isSong(id)

    /** The server's own id of the song, or null when [id] isn't a Navidrome song's. */
    fun songId(id: String): String? = ID.matchEntire(id)?.groups?.get(2)?.value

    internal fun origin(id: String): String? = ID.matchEntire(id)?.groups?.get(1)?.value

    /** Legacy song IDs are accepted until the caller can check their stored account binding. */
    internal fun matchesOrigin(id: String, expectedOrigin: String): Boolean {
        val match = ID.matchEntire(id) ?: return false
        val origin = match.groups[1]?.value
        return origin == null || origin == expectedOrigin
    }
}

/**
 * Ids for X (formerly Twitter). A posted video is `x.v.<post>.<n>`, the post's nth video; a livestream and its replay
 * are `x.b.<broadcast>`. An account is `x-<username>`, lower case, in the places a YouTube channel id goes. X looks
 * accounts up by username only, and the dash keeps the id valid in library backups, which older versions check.
 */
object XId {
    private val VIDEO = Regex("^x\\.v\\.([0-9]{1,20})\\.([1-9])$")
    private val BROADCAST = Regex("^x\\.b\\.([A-Za-z0-9]{5,40})$")
    private val ACCOUNT = Regex("^x-([a-z0-9_]{1,15})$")

    /** The id of [post]'s video number [index], counted from 1, or null when they can't make one. */
    fun video(post: String, index: Int): String? = "x.v.$post.$index".takeIf { VIDEO.matches(it) }
    fun broadcast(id: String): String? = "x.b.$id".takeIf { BROADCAST.matches(it) }
    fun account(username: String): String? = "x-${username.lowercase()}".takeIf { ACCOUNT.matches(it) }

    fun isTrack(id: String) = VIDEO.matches(id) || BROADCAST.matches(id)
    fun isLivestream(id: String) = BROADCAST.matches(id)
    fun isAccount(id: String) = ACCOUNT.matches(id)

    /** The post and the number of the video in it, or null when [id] isn't a posted video's. */
    fun videoParts(id: String): Pair<String, Int>? =
        VIDEO.matchEntire(id)?.destructured?.let { (post, index) -> post to index.toInt() }
    fun broadcastPart(id: String): String? = BROADCAST.matchEntire(id)?.groupValues?.get(1)
    fun username(id: String): String? = ACCOUNT.matchEntire(id)?.groupValues?.get(1)

    /** The page of a video or livestream on X, or null when [id] isn't one. */
    fun url(id: String): String? = videoParts(id)?.let { (post, index) -> "https://x.com/i/status/$post/video/$index" }
        ?: broadcastPart(id)?.let { "https://x.com/i/broadcasts/$it" }
}

/** Items that have a public page to link to. Songs on a private Navidrome server don't. */
fun isShareable(id: String): Boolean = !NavidromeId.isSong(id)

/** The public page of a saved or playable item: its SoundCloud track, its post on X or its YouTube video. */
fun sourceUrl(id: String): String = SoundCloudId.url(id) ?: XId.url(id) ?: "https://www.youtube.com/watch?v=$id"

/** A YouTube video as it appears in search results / channel listings, a SoundCloud track or a video on X. */
data class VideoItem(
    val id: String,              // 11-char YouTube video id, a SoundCloudId, an XId or a NavidromeId
    val title: String,
    val channelName: String,
    val channelId: String?,      // "UC..." or an XId account, when known
    val durationSec: Long,       // -1 if unknown / live
    val thumbnailUrl: String?,
    val viewCount: Long = -1,
    val uploadedText: String? = null, // e.g. "3 days ago"
    val isLive: Boolean = false,
) {
    val url: String get() = sourceUrl(id)
}

data class ChannelItem(
    val id: String,              // "UC..." channel id, or an XId account
    val name: String,
    val avatarUrl: String?,
    val subscriberCount: Long = -1,
    val description: String? = null,
    val videoCount: Long = -1,
) {
    val url: String get() = XId.username(id)?.let { "https://x.com/$it" } ?: "https://www.youtube.com/channel/$id"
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
    val needsServerLink: Boolean = false,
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
    /** Structural queue changes only. Two occurrences of one track have distinct identities. */
    val queueRevision: Long = 0,
    val queueOccurrences: List<Long> = emptyList(),
    /** The current track is a livestream that is still on: [durationMs] is how much of it can be gone back in, up to now. */
    val isLive: Boolean = false,
)

/** Players keep some seconds behind a livestream so that it doesn't stutter. This much still counts as keeping up. */
const val LIVE_EDGE_MS = 30_000L

/** How far playback is behind a livestream that can be gone back in for [durationMs], or 0 while it keeps up. */
fun behindLiveMs(positionMs: Long, durationMs: Long): Long = (durationMs - positionMs).takeIf { it > LIVE_EDGE_MS } ?: 0

/** A livestream playing or queued without being in the library, which only takes it once it has ended and has a length. */
val Track.isLiveStream: Boolean
    get() = addedAt == 0L && durationSec <= 0 && (YouTubeLinks.isVideoId(id) || XId.isLivestream(id))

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
            require(top >= 0) { "Requested element count $top is less than zero." }

            val byDay = HashMap<Long, DayTotal>()
            val tracks = HashMap<String, TrackTotals>()
            val channels = HashMap<String, ItemTotals>()
            var plays = 0
            for (record in records) {
                byDay.getOrPut(record.day) { DayTotal() }.listenedMs += record.listenedMs
                plays += record.plays

                val track = tracks.getOrPut(record.trackId) { TrackTotals(tracks.size, record) }
                track.add(record)
                // Keep the first record on the latest day when metadata differs.
                if (record.day > track.latest.day) track.latest = record

                val channel = record.channelName
                if (channel.isNotBlank()) {
                    channels.getOrPut(channel) { ItemTotals(channels.size) }.add(record)
                }
            }

            val weekStart = today - 7
            val monthStart = today - 30
            var totalMs = 0L
            var weekMs = 0L
            var monthMs = 0L
            var firstDay = Long.MAX_VALUE
            var activeDays = 0
            val streakDays = ArrayList<Long>()
            for ((day, totals) in byDay) {
                val listenedMs = totals.listenedMs
                totalMs += listenedMs
                firstDay = minOf(firstDay, day)
                if (day <= today) {
                    if (day > weekStart) weekMs += listenedMs
                    if (day > monthStart) monthMs += listenedMs
                }
                if (listenedMs > 0) activeDays++
                if (listenedMs >= STREAK_MIN_MS) streakDays.add(day)
            }

            streakDays.sort()
            var longestStreak = 0
            var run = 0
            var previousDay: Long? = null
            for (day in streakDays) {
                run = if (previousDay != null && day == previousDay + 1) run + 1 else 1
                longestStreak = maxOf(longestStreak, run)
                previousDay = day
            }
            fun listenedOn(day: Long) = byDay[day]?.listenedMs ?: 0L
            val todayMs = listenedOn(today)
            var streakDay = if (todayMs >= STREAK_MIN_MS) today else today - 1
            var currentStreak = 0
            while (listenedOn(streakDay) >= STREAK_MIN_MS) {
                currentStreak++
                streakDay--
            }

            return ListeningStats(
                totalMs = totalMs,
                todayMs = todayMs,
                weekMs = weekMs,
                monthMs = monthMs,
                plays = plays,
                distinctTracks = tracks.values.count { it.listenedMs > 0 || it.plays > 0 },
                activeDays = activeDays,
                currentStreak = currentStreak,
                longestStreak = longestStreak,
                firstDay = firstDay,
                lastDays = (13 downTo 0).map { listenedOn(today - it) },
                topTracks = tracks.best(top).map { (id, totals) ->
                    val latest = totals.latest
                    TopItem(id, latest.title.ifBlank { id }, latest.channelName, totals.listenedMs, totals.plays)
                },
                topChannels = channels.best(top).map { (name, totals) ->
                    TopItem(name, name, "", totals.listenedMs, totals.plays)
                },
            )
        }

        private class DayTotal(var listenedMs: Long = 0)

        private open class ItemTotals(val firstSeen: Int) {
            var listenedMs = 0L
            var plays = 0

            fun add(record: ListenRecord) {
                listenedMs += record.listenedMs
                plays += record.plays
            }
        }

        private class TrackTotals(firstSeen: Int, var latest: ListenRecord) : ItemTotals(firstSeen)

        private fun <T : ItemTotals> Map<String, T>.best(top: Int): List<Map.Entry<String, T>> {
            if (top == 0) return emptyList()
            val order = compareBy<Map.Entry<String, T>> { it.value.listenedMs }
                .thenBy { it.value.plays }
                .thenByDescending { it.value.firstSeen }
            if (top >= size) return entries.filter { it.value.listenedMs > 0 }.sortedWith(order.reversed())

            // Keep the lowest-ranked winner at the head so a stronger item can replace it.
            val winners = PriorityQueue(order)
            for (item in entries) {
                if (item.value.listenedMs <= 0) continue
                if (winners.size == top) {
                    if (order.compare(item, winners.peek()) <= 0) continue
                    winners.poll()
                }
                winners.add(item)
            }
            return winners.sortedWith(order.reversed())
        }
    }
}
