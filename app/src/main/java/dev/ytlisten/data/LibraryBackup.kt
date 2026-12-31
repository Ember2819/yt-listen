package dev.ytlisten.data

import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.LibraryImportResult
import dev.ytlisten.core.NavidromeId
import dev.ytlisten.core.SoundCloudId
import dev.ytlisten.core.XId
import dev.ytlisten.extract.YouTubeLinks
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * A library backup (`.listen` file): gzip-compressed JSON holding what the listener built up by hand — saved tracks
 * from every source (titles, favourites, when they were added, plays and resume positions), playlists in order
 * (empty ones too) and saved channels.
 *
 * Deliberately left out: audio and thumbnails on the device (paths and files), download state, recent searches,
 * daily listening stats, settings and Navidrome sign-in details. Legacy Navidrome song IDs include their account
 * namespace when known. Navidrome cover links are signed with the account's token (sometimes its password), so no
 * Navidrome thumbnail is ever written. YouTube thumbnails are rebuilt from the video id, and only SoundCloud's
 * and X's public CDN artwork links are kept.
 *
 * Importing never deletes or overwrites what is already there: see [LibraryImportPlanner].
 */
@Serializable
internal data class BackupFile(
    val format: String,
    val version: Int,
    val exportedAt: Long = 0,
    val tracks: List<BackupTrack> = emptyList(),
    val playlists: List<BackupPlaylist> = emptyList(),
    val channels: List<BackupChannel> = emptyList(),
)

@Serializable
internal data class BackupTrack(
    val id: String,
    val title: String = "",
    val channelName: String = "",
    val channelId: String? = null,
    val durationSec: Long = -1,
    val thumbnailUrl: String? = null,
    val addedAt: Long = 0,
    val favorite: Boolean = false,
    val playCount: Int = 0,
    val lastPlayedAt: Long? = null,
    val lastPositionMs: Long = 0,
    /** Helps match older backups across title edits. Never an account ID. */
    val legacyMatchKey: String? = null,
    val playSources: Map<String, Int> = emptyMap(),
)

@Serializable
internal data class BackupPlaylist(
    val name: String,
    val createdAt: Long = 0,
    val trackIds: List<String> = emptyList(),
    val syncId: String? = null,
)

@Serializable
internal data class BackupChannel(
    val id: String,
    val name: String = "",
    val avatarUrl: String? = null,
    val addedAt: Long = 0,
    val autoDownload: Boolean = false,
)

/** Only the header, read first so a newer file is reported as such even when the rest has changed shape. */
@Serializable
private data class BackupHeader(val format: String? = null, val version: Int? = null)

/**
 * Why a backup can't be written or read. A subclass of [IOException], so callers that already handle I/O failures
 * handle these too; [message] is written for the listener and can be shown as is.
 */
class LibraryBackupException(val reason: Reason, message: String, cause: Throwable? = null) : IOException(message, cause) {
    enum class Reason {
        /** Not gzip, or gzip that isn't a Listen backup. */
        NOT_A_BACKUP,
        /** Made by a newer Listen with a format this version can't read. */
        UNSUPPORTED_VERSION,
        /** Over [LibraryBackupLimits] (a huge library on export, or a file too big / too many items on import). */
        TOO_LARGE,
        /** A Listen backup that is cut short, corrupt or holds values that can't be imported. */
        INVALID,
        /** The account selected at confirmation is unavailable, or an older song has an ambiguous ID. */
        SERVER_ACCOUNT,
    }

    internal companion object {
        fun notABackup(cause: Throwable? = null) =
            LibraryBackupException(Reason.NOT_A_BACKUP, "This file isn’t a Listen library backup.", cause)
        fun newer() =
            LibraryBackupException(Reason.UNSUPPORTED_VERSION, "This backup was made by a newer version of Listen. Update the app to import it.")
        fun tooLargeToImport() = LibraryBackupException(Reason.TOO_LARGE, "This backup is too large to import.")
        fun tooLargeToExport() = LibraryBackupException(Reason.TOO_LARGE, "The library is too large to back up in one file.")
        fun invalid(detail: String, cause: Throwable? = null) =
            LibraryBackupException(Reason.INVALID, "This backup is damaged or incomplete.", cause ?: IllegalArgumentException(detail))
        fun accountChanged() = LibraryBackupException(Reason.SERVER_ACCOUNT,
            "The Navidrome account changed. Check your sign-in and import the backup again.")
        fun accountRequired() = LibraryBackupException(Reason.SERVER_ACCOUNT,
            "Import stopped because two songs share a server ID. For a backup from one account, connect to it and choose Link older songs. " +
                "For a mixed backup, link the songs on the original device and export again.")
    }
}

/**
 * Bounds for reading untrusted files (and, so every file written can be read back, for writing). Defaults allow far
 * bigger libraries than anyone keeps (a 10 000-track library is about 2 MB of JSON, ~400 KB compressed) while keeping
 * a hostile or corrupt file from exhausting memory.
 */
internal data class LibraryBackupLimits(
    val maxCompressedBytes: Long = 16L * 1024 * 1024,
    val maxJsonBytes: Int = 24 * 1024 * 1024,
    val maxTracks: Int = 100_000,
    val maxPlaylists: Int = 5_000,
    val maxPlaylistEntries: Int = 500_000,
    val maxChannels: Int = 10_000,
)

/** A backup that passed validation: ids are well formed and unique, every playlist entry names a track in the file. */
internal data class ValidBackup(
    val tracks: List<BackupTrack>,
    val playlists: List<BackupPlaylist>,
    val channels: List<BackupChannel>,
    /** Tracks of a source this version doesn't know (from a newer app); left out along with their playlist entries. */
    val skippedTracks: Int = 0,
)

internal object LibraryBackup {
    const val FORMAT = "dev.ytlisten.library"
    const val VERSION = 1

    private const val MAX_ID = 200
    private const val MAX_PLAY_WRITERS = 256
    const val MAX_TEXT = 1_000
    private const val MAX_URL = 2_000
    private const val MAX_POSITION_MS = 7L * 24 * 3600 * 1000

    private val CHANNEL_ID = Regex("^[A-Za-z0-9_-]{1,100}$")
    internal val MATCH_KEY = Regex("^[0-9a-f]{64}$")
    /** Public image CDNs whose links carry no account data. Anything else (proxies, private servers) is dropped. */
    private val PUBLIC_IMAGE_HOSTS = listOf("sndcdn.com", "ytimg.com", "ggpht.com", "googleusercontent.com", "twimg.com")

    @OptIn(ExperimentalSerializationApi::class)
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = false
    }

    fun isSupportedTrackId(id: String) = YouTubeLinks.isVideoId(id) || SoundCloudId.isTrack(id) || XId.isTrack(id) || NavidromeId.isSong(id)

    /** Keep a stable identity across title edits without putting the previous title in a backup. */
    fun legacyMatchKey(id: String, title: String, addedAt: Long): String {
        val song = NavidromeId.songId(id) ?: id
        val original = "$song\u0000${addedAt.coerceAtLeast(0)}\u0000${title.take(MAX_TEXT)}"
        return MessageDigest.getInstance("SHA-256").digest(original.toByteArray()).toHexString()
    }

    // ---- export ----

    /** The backup of [library]: what's written, without anything device- or server-specific. */
    fun fromLibrary(
        library: LibrarySnapshot, exportedAt: Long, plays: List<Contribution> = emptyList(),
    ): BackupFile {
        val playSources = plays.filter { it.day == -1L && it.writer.isNotEmpty() && it.plays > 0 }
            .groupBy({ it.id }, { it.writer to it.plays }).mapValues { (_, parts) -> parts.toMap() }
        val refsByPlaylist = library.refs.groupBy { it.playlistId }
        val scopedIds = legacySongIds(library)
        return BackupFile(
            format = FORMAT,
            version = VERSION,
            exportedAt = exportedAt,
            tracks = library.tracks.sortedWith(compareByDescending<TrackEntity> { it.addedAt }.thenBy { it.id }).map { t ->
                BackupTrack(
                    id = t.id,
                    title = t.title,
                    channelName = t.channelName,
                    channelId = t.channelId,
                    durationSec = t.durationSec,
                    thumbnailUrl = exportedThumbnail(t.id, t.thumbnailUrl),
                    addedAt = t.addedAt,
                    favorite = t.favorite,
                    playCount = t.playCount,
                    lastPlayedAt = t.lastPlayedAt,
                    lastPositionMs = t.lastPositionMs,
                    legacyMatchKey = t.legacyMatchKey?.takeIf {
                        NavidromeId.isSong(t.id) && it != legacyMatchKey(t.id, t.title, t.addedAt)
                    },
                )
            }.remapTracks(scopedIds).map { track ->
                track.copy(playSources = playSources[track.id]?.takeIf { sources ->
                    sources.size <= MAX_PLAY_WRITERS && sources.values.sumOf(Int::toLong) <= track.playCount
                }.orEmpty())
            },
            playlists = library.playlists.sortedWith(compareBy<PlaylistEntity> { it.createdAt }.thenBy { it.id }).map { p ->
                BackupPlaylist(p.name, p.createdAt,
                    refsByPlaylist[p.id].orEmpty().sortedBy { it.position }.map { it.trackId }, p.syncId)
                    .remapTracks(scopedIds)
            },
            channels = library.channels.sortedWith(compareBy<ChannelEntity> { it.addedAt }.thenBy { it.id }).map { c ->
                BackupChannel(c.id, c.name, publicImage(c.avatarUrl), c.addedAt, c.autoDownload)
            },
        )
    }

    /**
     * Writes [backup] to [output] as gzip JSON. [output] is finished and flushed but not closed: the caller owns it.
     * On failure part of a file may have been written; the caller should delete the document.
     */
    @OptIn(ExperimentalSerializationApi::class)
    fun write(backup: BackupFile, output: OutputStream, limits: LibraryBackupLimits = LibraryBackupLimits()) {
        if (backup.tracks.size > limits.maxTracks || backup.playlists.size > limits.maxPlaylists ||
            backup.channels.size > limits.maxChannels || backup.playlists.sumOf { it.trackIds.size.toLong() } > limits.maxPlaylistEntries
        ) throw LibraryBackupException.tooLargeToExport()
        // Enforce the same limits in both directions, including gzip's header and trailer.
        if (backup.tracks.any { it.id.length !in 1..MAX_ID || !isSupportedTrackId(it.id) } ||
            backup.channels.any { !CHANNEL_ID.matches(it.id) }
        ) throw LibraryBackupException(LibraryBackupException.Reason.INVALID, "The library contains an unsupported track or channel.")
        GZIPOutputStream(LimitedOutputStream(output, limits.maxCompressedBytes), 64 * 1024).use { gzip ->
            json.encodeToStream(BackupFile.serializer(), backup, LimitedOutputStream(gzip, limits.maxJsonBytes.toLong()))
        }
    }

    // ---- import ----

    /**
     * Reads and validates a backup from [input] without touching the library. [input] is not closed. Throws
     * [LibraryBackupException] for anything that isn't a valid backup this version can import.
     */
    fun read(input: InputStream, limits: LibraryBackupLimits = LibraryBackupLimits()): ValidBackup =
        validate(decode(input, limits), limits)

    @OptIn(ExperimentalSerializationApi::class)
    internal fun decode(input: InputStream, limits: LibraryBackupLimits = LibraryBackupLimits()): BackupFile {
        val bytes = inflate(input, limits)
        val header = try {
            json.decodeFromStream(BackupHeader.serializer(), ByteArrayInputStream(bytes))
        } catch (e: SerializationException) {
            throw LibraryBackupException.notABackup(e)
        } catch (e: IllegalArgumentException) {
            throw LibraryBackupException.notABackup(e)
        }
        if (header.format != FORMAT) throw LibraryBackupException.notABackup()
        val version = header.version ?: throw LibraryBackupException.invalid("no version")
        if (version > VERSION) throw LibraryBackupException.newer()
        if (version < 1) throw LibraryBackupException.invalid("version $version")
        return try {
            json.decodeFromStream(BackupFile.serializer(), ByteArrayInputStream(bytes))
        } catch (e: SerializationException) {
            throw LibraryBackupException.invalid("unreadable JSON", e)
        } catch (e: IllegalArgumentException) {
            throw LibraryBackupException.invalid("unreadable JSON", e)
        }
    }

    /** Decompresses into memory, never reading more than the limits allow from the file or out of gzip. */
    private fun inflate(input: InputStream, limits: LibraryBackupLimits): ByteArray {
        val raw = LimitedInputStream(input, limits.maxCompressedBytes)
        val out = ByteArrayOutputStream()
        var opened = false
        try {
            GZIPInputStream(raw, 64 * 1024).use { gz ->
                opened = true // the gzip header parsed
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = gz.read(buf)
                    if (n < 0) break
                    if (out.size().toLong() + n > limits.maxJsonBytes) throw LibraryBackupException.tooLargeToImport()
                    out.write(buf, 0, n)
                }
            }
        } catch (e: LibraryBackupException) {
            throw e
        } catch (e: IOException) {
            if (raw.exceeded) throw LibraryBackupException.tooLargeToImport()
            // Before the header: not gzip at all ("Not in GZIP format", or an empty file). After: cut short or corrupt.
            throw if (opened) LibraryBackupException.invalid("bad gzip", e) else LibraryBackupException.notABackup(e)
        }
        if (raw.exceeded) throw LibraryBackupException.tooLargeToImport()
        return out.toByteArray()
    }

    internal fun validate(file: BackupFile, limits: LibraryBackupLimits = LibraryBackupLimits()): ValidBackup {
        if (file.format != FORMAT) throw LibraryBackupException.notABackup()
        if (file.version > VERSION) throw LibraryBackupException.newer()
        if (file.version < 1) throw LibraryBackupException.invalid("version ${file.version}")
        if (file.tracks.size > limits.maxTracks || file.playlists.size > limits.maxPlaylists ||
            file.channels.size > limits.maxChannels || file.playlists.sumOf { it.trackIds.size.toLong() } > limits.maxPlaylistEntries
        ) throw LibraryBackupException.tooLargeToImport()

        val seen = HashSet<String>()
        val skipped = HashSet<String>()
        val tracks = ArrayList<BackupTrack>(file.tracks.size)
        for (t in file.tracks) {
            if (t.id.isEmpty() || t.id.length > MAX_ID) throw LibraryBackupException.invalid("track id")
            if (!seen.add(t.id)) throw LibraryBackupException.invalid("duplicate track ${t.id}")
            if (!isSupportedTrackId(t.id)) {
                skipped += t.id
                continue
            }
            tracks += BackupTrack(
                id = t.id,
                title = t.title.take(MAX_TEXT),
                channelName = t.channelName.take(MAX_TEXT),
                channelId = t.channelId?.takeIf { CHANNEL_ID.matches(it) },
                durationSec = t.durationSec.coerceIn(-1, MAX_POSITION_MS / 1000),
                thumbnailUrl = exportedThumbnail(t.id, t.thumbnailUrl),
                addedAt = t.addedAt.coerceAtLeast(0),
                favorite = t.favorite,
                playCount = t.playCount.coerceAtLeast(0),
                lastPlayedAt = t.lastPlayedAt?.takeIf { it > 0 },
                legacyMatchKey = t.legacyMatchKey?.takeIf { NavidromeId.isSong(t.id) && MATCH_KEY.matches(it) },
                lastPositionMs = t.lastPositionMs.coerceIn(0, MAX_POSITION_MS),
                playSources = t.playSources.takeIf { sources ->
                    sources.size <= MAX_PLAY_WRITERS && sources.all { (writer, count) ->
                        SYNC_UUID.matches(writer) && count > 0
                    } && sources.values.sumOf(Int::toLong) <= t.playCount
                }.orEmpty(),
            )
        }

        val playlists = file.playlists.map { p ->
            for (id in p.trackIds) if (id !in seen) throw LibraryBackupException.invalid("playlist entry $id has no track")
            BackupPlaylist(
                name = playlistName(p.name),
                createdAt = p.createdAt.coerceAtLeast(0),
                trackIds = p.trackIds.filter { it !in skipped }.distinct(),
                syncId = p.syncId?.takeIf(SYNC_UUID::matches),
            )
        }

        val channelIds = HashSet<String>()
        val channels = file.channels.map { c ->
            if (!CHANNEL_ID.matches(c.id)) throw LibraryBackupException.invalid("channel id")
            if (!channelIds.add(c.id)) throw LibraryBackupException.invalid("duplicate channel ${c.id}")
            BackupChannel(c.id, c.name.take(MAX_TEXT), publicImage(c.avatarUrl), c.addedAt.coerceAtLeast(0), c.autoDownload)
        }
        return ValidBackup(tracks, playlists, channels, skipped.size)
    }

    /** Apply the playlist name rules and keep the result stable when truncation lands on whitespace. */
    fun playlistName(name: String) = name.trim().take(MAX_TEXT).trimEnd().ifEmpty { "Playlist" }

    /**
     * The thumbnail link worth keeping for a track: none for YouTube (rebuilt from the id) or Navidrome (signed with
     * the server account), and SoundCloud's or X's own artwork only when it's a plain public CDN link.
     */
    fun exportedThumbnail(id: String, url: String?): String? = if (SoundCloudId.isTrack(id) || XId.isTrack(id)) publicImage(url) else null

    /** [url] when it's an https link on a public image CDN with no credentials, query or fragment; else null. */
    fun publicImage(url: String?): String? {
        if (url == null || url.length > MAX_URL) return null
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null
        val publicHost = PUBLIC_IMAGE_HOSTS.any { host == it || host.endsWith(".$it") }
        val ok = uri.scheme.equals("https", ignoreCase = true) && publicHost && uri.rawUserInfo == null &&
            uri.rawQuery == null && uri.rawFragment == null && uri.port == -1
        return url.takeIf { ok }
    }
}

/** What's in the library now, as read inside the import transaction. */
internal data class LibrarySnapshot(
    val tracks: List<TrackEntity>,
    val playlists: List<PlaylistEntity>,
    val refs: List<PlaylistTrackRef>,
    val channels: List<ChannelEntity>,
)

/** Different older rows can have come from different accounts, including ones now signed out. */
internal fun legacySongIds(library: LibrarySnapshot): Map<String, String> = buildMap {
    for (track in library.tracks) {
        val owner = track.legacyServerOrigin ?: continue
        if (!NavidromeId.isLegacy(track.id)) continue
        NavidromeId.of(track.id.removePrefix("nd."), owner)?.let { put(track.id, it) }
    }
}

/** A file exported before account linking may have the same attributed plays as
 * the scoped copy already present. Resolve the known link before planning an import. */
internal fun ValidBackup.followSongLinks(links: Map<Pair<String, String>, String>): ValidBackup {
    if (links.isEmpty()) return this
    val ids = tracks.filter { NavidromeId.isLegacy(it.id) }.mapNotNull { row ->
        links[row.id to row.oldSongKey()]?.let { row.id to it }
    }.toMap()
    if (ids.isEmpty()) return this
    return copy(tracks = tracks.remapTracks(ids), playlists = playlists.map { it.remapTracks(ids) })
}

private data class ResolvedOlderSongs(val backup: ValidBackup, val matchedScopedIds: Set<String> = emptySet())

private fun BackupTrack.matchesOlderSong(row: TrackEntity): Boolean {
    if (addedAt != row.addedAt) return false
    // A download can fill missing metadata on either the source device or the importing device.
    val localArtist = row.channelName.take(LibraryBackup.MAX_TEXT)
    if (channelName.isNotEmpty() && localArtist.isNotEmpty() && channelName != localArtist) return false
    if (channelId != null && row.channelId != null && channelId != row.channelId) return false
    if (durationSec > 0 && row.durationSec > 0 && durationSec != row.durationSec) return false
    if (title == row.title) return true
    if (row.legacyMatchKey != null && row.legacyMatchKey == (legacyMatchKey ?: LibraryBackup.legacyMatchKey(id, title, addedAt))) {
        return true
    }
    // Older renames and downloads can lack the original title. Only fall back to an exact artist
    // and duration on a known account. An unlinked ID may belong to any account.
    if (NavidromeId.isLegacy(row.id)) {
        if (row.legacyServerOrigin == null) return false
    } else if (row.legacyMatchKey != null && row.title.isNotEmpty() && row.title != id && row.title != row.id) {
        // A scoped import has its original key. Only a placeholder title can be filled by an older download.
        return false
    }
    val artistMatches = (channelId != null && channelId == row.channelId) ||
        (channelName.isNotBlank() && channelName == localArtist)
    return addedAt > 0 && artistMatches && durationSec > 0 && durationSec == row.durationSec
}

/**
 * An older export can contain songs saved under several accounts. Match an existing copy by the
 * original add time and song metadata before using a confirmed account for any new entries. Search
 * both forms of the ID so signing in or out between imports doesn't duplicate the same backup.
 */
private fun ValidBackup.resolveOlderSongs(
    have: Map<String, TrackEntity>,
    scopedIds: Map<String, String>,
    importOrigin: String?,
): ResolvedOlderSongs {
    val older = tracks.filter { NavidromeId.isLegacy(it.id) }.associateBy { it.id }
    if (older.isEmpty()) return ResolvedOlderSongs(this)

    // Reuse a scoped copy only when the match is unique and it isn't a separate entry in this file.
    val inBackup = tracks.mapTo(HashSet()) { it.id }
    val copies = HashMap<String, String?>()
    for (row in have.values) {
        if ('~' !in row.id || row.id in inBackup) continue
        val raw = NavidromeId.songId(row.id)?.let(NavidromeId::of) ?: continue
        if (older[raw]?.matchesOlderSong(row) == true) copies[raw] = if (raw in copies) null else row.id
    }
    val matchedScopedIds = HashSet<String>()
    val ids = buildMap {
        for ((id, track) in older) {
            val local = have[id]
            val copy = copies[id]
            val target = when {
                local != null && track.matchesOlderSong(local) -> scopedIds[id] ?: id
                copy != null -> copy.also { matchedScopedIds += it }
                importOrigin != null -> requireNotNull(NavidromeId.of(id.removePrefix("nd."), importOrigin))
                local != null -> throw LibraryBackupException.accountRequired()
                else -> id
            }
            if (target != id) put(id, target)
        }
    }
    if (ids.isEmpty()) return ResolvedOlderSongs(this)
    val resolved = copy(tracks = tracks.remapTracks(ids), playlists = playlists.map { it.remapTracks(ids) })
    return ResolvedOlderSongs(resolved, matchedScopedIds)
}

private fun List<BackupTrack>.remapTracks(ids: Map<String, String>): List<BackupTrack> {
    if (ids.isEmpty()) return this
    val byId = LinkedHashMap<String, BackupTrack>()
    for (track in this) {
        val id = ids[track.id] ?: track.id
        val first = byId[id]
        byId[id] = if (first == null) {
            if (id == track.id) track else track.copy(id = id)
        } else {
            val newer = track.playedAfter(first.lastPlayedAt)
            val plays = mergeBackupPlays(first.playCount, first.playSources, track.playCount, track.playSources)
            first.copy(
                favorite = first.favorite || track.favorite,
                playCount = plays.count,
                playSources = plays.sources,
                lastPlayedAt = if (newer) track.lastPlayedAt else first.lastPlayedAt,
                lastPositionMs = if (newer) track.lastPositionMs else first.lastPositionMs,
            )
        }
    }
    return byId.values.toList()
}

private fun BackupTrack.playedAfter(time: Long?) = lastPlayedAt != null && (time == null || lastPlayedAt > time)

private fun BackupPlaylist.remapTracks(ids: Map<String, String>): BackupPlaylist =
    if (ids.isEmpty()) this else copy(trackIds = trackIds.map { ids[it] ?: it }.distinct())

/** Plays, last played time, resume position and favourite merged into a track already in the library. */
internal data class TrackMerge(val id: String, val favorite: Boolean, val playCount: Int, val lastPlayedAt: Long?, val lastPositionMs: Long)

internal data class NewPlaylist(val name: String, val createdAt: Long, val trackIds: List<String>, val syncId: String)

/** Entries added to the end of a playlist already in the library, from [startPosition] on. */
internal data class PlaylistAppend(val playlistId: Long, val startPosition: Int, val trackIds: List<String>)

internal data class ImportPlan(
    val newTracks: List<TrackEntity>,
    val trackMerges: List<TrackMerge>,
    val newPlaylists: List<NewPlaylist>,
    val appends: List<PlaylistAppend>,
    val newChannels: List<ChannelEntity>,
    val playSources: List<Contribution>,
)

/**
 * Works out what an import adds, keeping everything already in the library. Importing the same backup again adds
 * nothing:
 *  - Tracks are matched by id, reusing legacy Navidrome rows with the same owner. New ones are added *not downloaded*
 *    (STREAMING, to download by hand) with their title, added time, plays, position and favourite. Existing ones
 *    keep their title, added time and download. They gain the favourite if the backup has it, the higher play count
 *    (merging known writers), the later last-played time and the resume position that goes with it.
 *  - Playlists are matched by name and creation time, so two different playlists with the same name stay apart and
 *    one already imported is found again. If both fields coincide, prefer identical track memberships, then
 *    local playlists that contain all the backed-up tracks. Use these matches when they cover the smaller
 *    group. Otherwise pair in backup order to the oldest local IDs, keeping exact matches when containment
 *    is guaranteed to finish on reimport. A matched playlist keeps its order and gains missing tracks at the
 *    end. A playlist renamed since import counts as a different one.
 *  - Channels are matched by id; existing ones are left alone. New ones keep their auto-download setting, starting
 *    from the next refresh (only uploads published after that are added).
 */
internal object LibraryImportPlanner {
    data class Result(val plan: ImportPlan, val summary: LibraryImportResult)

    fun plan(
        existing: LibrarySnapshot,
        backup: ValidBackup,
        importOrigin: String? = null,
        existingPlays: List<Contribution> = emptyList(),
    ): Result {
        val sourcesByTrack = existingPlays.groupBy({ it.id }, { it.writer to it.plays })
            .mapValues { (_, parts) -> parts.toMap() }
        val importedSources = ArrayList<Contribution>()
        val have = existing.tracks.associateBy { it.id }
        val scopedIds = legacySongIds(existing)
        val (resolved, matchedScopedIds) = backup.resolveOlderSongs(have, scopedIds, importOrigin)
        val legacyIds = if (scopedIds.isEmpty()) emptyMap() else buildMap {
            val incoming = resolved.tracks.mapTo(HashSet()) { it.id }
            for ((legacy, scoped) in scopedIds) {
                // An older song can identify the actual scoped row even when its legacy alias exists.
                if (scoped in incoming && scoped !in matchedScopedIds) put(scoped, legacy)
            }
        }
        val newTracks = ArrayList<TrackEntity>()
        val merges = ArrayList<TrackMerge>()
        var favoritesAdded = 0
        for (b in resolved.tracks.remapTracks(legacyIds)) {
            val e = have[b.id]
            val syncId = scopedIds[b.id] ?: b.id
            val oldSources = sourcesByTrack[syncId].orEmpty()
            val plays = mergeBackupPlays(e?.playCount ?: 0, oldSources, b.playCount, b.playSources)
            for ((writer, count) in plays.sources) {
                if (count != oldSources[writer]) importedSources += Contribution(syncId, -1, writer, count)
            }
            if (e == null) {
                newTracks += importedTrack(b)
                if (b.favorite) favoritesAdded++
                continue
            }
            val favorite = e.favorite || b.favorite
            val playCount = plays.count
            val backupNewer = b.playedAfter(e.lastPlayedAt)
            val lastPlayedAt = if (backupNewer) b.lastPlayedAt else e.lastPlayedAt
            val position = if (backupNewer) b.lastPositionMs else e.lastPositionMs
            if (favorite != e.favorite || playCount != e.playCount || lastPlayedAt != e.lastPlayedAt || position != e.lastPositionMs) {
                merges += TrackMerge(e.id, favorite, playCount, lastPlayedAt, position)
            }
            if (favorite && !e.favorite) favoritesAdded++
        }

        // Keep history on the exact row selected above. Either known alias counts as membership
        // when matching playlists, including a raw row linked after the scoped copy was added.
        val refsByPlaylist = existing.refs.groupBy({ it.playlistId }) { ref ->
            scopedIds[ref.trackId]?.let { ref.copy(trackId = it) } ?: ref
        }
        val incomingPlaylists = resolved.playlists.map { it.remapTracks(legacyIds) }
        val memberships = if (scopedIds.isEmpty()) incomingPlaylists else incomingPlaylists.map { it.remapTracks(scopedIds) }
        val matches = matchPlaylists(existing.playlists, memberships, refsByPlaylist)
        val newPlaylists = ArrayList<NewPlaylist>()
        val usedIds = existing.playlists.mapTo(HashSet()) { it.syncId }
        val ordinals = mutableMapOf<Long, Int>()
        val appends = ArrayList<PlaylistAppend>()
        for ((index, p) in incomingPlaylists.withIndex()) {
            val ordinal = ordinals.getOrDefault(p.createdAt, 0)
            ordinals[p.createdAt] = ordinal + 1
            val match = matches[index]
            if (match == null) {
                val candidate = p.syncId ?: legacyListId(p.createdAt, ordinal)
                val syncId = if (usedIds.add(candidate)) candidate else {
                    java.util.UUID.randomUUID().toString().also { usedIds.add(it) }
                }
                newPlaylists += NewPlaylist(p.name, p.createdAt, p.trackIds, syncId)
                continue
            }
            val refs = refsByPlaylist[match.id].orEmpty()
            val present = refs.mapTo(HashSet()) { it.trackId }
            val missing = p.trackIds.filter { (scopedIds[it] ?: it) !in present }
            if (missing.isNotEmpty()) appends += PlaylistAppend(match.id, (refs.maxOfOrNull { it.position } ?: -1) + 1, missing)
        }

        val haveChannels = existing.channels.mapTo(HashSet()) { it.id }
        val newChannels = backup.channels.filter { it.id !in haveChannels }.map { c ->
            ChannelEntity(c.id, c.name, c.avatarUrl, c.addedAt, c.autoDownload, lastSeenVideoId = null, lastRefreshedAt = 0)
        }

        return Result(
            ImportPlan(newTracks, merges, newPlaylists, appends, newChannels, importedSources),
            LibraryImportResult(
                tracksAdded = newTracks.size,
                playlistsAdded = newPlaylists.size,
                channelsAdded = newChannels.size,
                favoritesAdded = favoritesAdded,
                tracksUpdated = merges.size,
                playlistsUpdated = appends.size,
                skippedTracks = backup.skippedTracks,
                serverTracksAdded = newTracks.count { NavidromeId.isSong(it.id) },
            ),
        )
    }

    private fun matchPlaylists(
        existing: List<PlaylistEntity>,
        incoming: List<BackupPlaylist>,
        refsByPlaylist: Map<Long, List<PlaylistTrackRef>>,
    ): Array<PlaylistEntity?> {
        val matches = arrayOfNulls<PlaylistEntity>(incoming.size)
        // File imports stay additive. Among same-name, same-time copies, exact membership and
        // containment take precedence. Only newly created rows inherit an incoming sync identity.
        val existingByKey = existing.sortedBy { it.id }.groupBy { LibraryBackup.playlistName(it.name) to it.createdAt }
        for ((key, group) in incoming.withIndex().groupBy { it.value.name to it.value.createdAt }) {
            val candidates = existingByKey[key] ?: continue
            if (group.size == 1 && candidates.size == 1) {
                matches[group.single().index] = candidates.single()
                continue
            }

            val memberships = candidates.associateWith { playlist ->
                refsByPlaylist[playlist.id].orEmpty().mapTo(HashSet()) { it.trackId }
            }
            val byMembership = candidates.groupBy { memberships.getValue(it) }.mapValues { ArrayDeque(it.value) }
            var unmatched = minOf(group.size, candidates.size)
            for ((index, playlist) in group) {
                val match = byMembership[playlist.trackIds.toHashSet()]?.removeFirstOrNull() ?: continue
                matches[index] = match
                unmatched--
                if (unmatched == 0) break
            }
            if (unmatched == 0) continue

            // Exact pairs are safe to keep during the search. If two other pairs used their endpoints,
            // their remaining endpoints could pair by transitivity of containment.
            val used = group.mapNotNullTo(HashSet()) { matches[it.index] }
            val remainingCandidates = candidates.filter { it !in used }
            val remainingIncoming = group.filter { matches[it.index] == null }
            // Search from the end so any copies left to create are the earliest of their membership.
            // On reimport those copies are matched exactly first, leaving the same successful searches.
            val searchOrder = remainingIncoming.asReversed()
            // Size the budget from the whole backup group so newly exact copies leave it unchanged.
            val budget = minOf(2_000_000L, group.sumOf { 256L + 8L * it.value.trackIds.size })
            val owners = matchByContainment(searchOrder, remainingCandidates.map { memberships.getValue(it) }, unmatched, budget)
            if (owners == null) {
                // Keeping exact pairs leaves a full containment matching after appends. The same exact
                // pairs and any new copies can be matched exactly on reimport, so the remaining work can
                // be bounded by today's unmatched lists. Each search visits each possible pair at most once.
                val checksPerCandidate = remainingIncoming.sumOf { 1L + it.value.trackIds.size }
                if (checksPerCandidate <= budget / remainingIncoming.size / remainingCandidates.size) {
                    remainingIncoming.forEachIndexed { offset, playlist ->
                        matches[playlist.index] = remainingCandidates.getOrNull(offset)
                    }
                } else {
                    // A search that runs out of budget on reimport needs the same ID-order pairing,
                    // even if appends have changed which playlists match exactly.
                    group.forEachIndexed { offset, playlist -> matches[playlist.index] = candidates.getOrNull(offset) }
                }
            } else {
                for ((local, owner) in owners.withIndex()) {
                    if (owner >= 0) matches[searchOrder[owner].index] = remainingCandidates[local]
                }
            }
        }
        return matches
    }

    // Bound candidate visits and track lookups for each group. The rare-track index avoids storing
    // an edge for every containing pair, and the iterative search avoids a stack proportional to the input.
    private fun matchByContainment(
        incoming: List<IndexedValue<BackupPlaylist>>,
        candidates: List<Set<String>>,
        needed: Int,
        budget: Long,
    ): IntArray? {
        var checksLeft = budget
        val byTrack = HashMap<String, MutableList<Int>>()
        for ((_, playlist) in incoming) {
            for (track in playlist.trackIds) byTrack.getOrPut(track) { ArrayList() }
        }
        for ((local, tracks) in candidates.withIndex()) {
            for (track in tracks) byTrack[track]?.add(local)
        }
        val allCandidates = candidates.indices.toList()
        val options = incoming.map { (_, playlist) ->
            // Any superset must include the rarest backed-up track. An empty playlist fits every candidate.
            val rarest = playlist.trackIds.minByOrNull { byTrack.getValue(it).size }
            if (rarest == null) allCandidates else byTrack.getValue(rarest)
        }

        val owners = IntArray(candidates.size) { -1 }
        val seen = IntArray(candidates.size)
        val parent = IntArray(candidates.size)
        val viaLocal = IntArray(incoming.size)
        val queue = IntArray(incoming.size)
        var matched = 0
        for (start in incoming.indices) {
            if (matched + incoming.size - start < needed) return null
            // Search iteratively for a free local playlist, moving earlier pairs only if needed.
            var head = 0
            var tail = 0
            queue[tail++] = start
            viaLocal[start] = -1
            var freeLocal = -1
            while (head < tail && freeLocal < 0) {
                val offset = queue[head++]
                val tracks = incoming[offset].value.trackIds
                for (local in options[offset]) {
                    if (--checksLeft < 0) return null
                    if (seen[local] == start + 1 || candidates[local].size < tracks.size) continue
                    checksLeft -= tracks.size
                    if (checksLeft < 0) return null
                    if (!candidates[local].containsAll(tracks)) continue
                    seen[local] = start + 1
                    parent[local] = offset
                    val owner = owners[local]
                    if (owner < 0) {
                        freeLocal = local
                        break
                    }
                    viaLocal[owner] = local
                    queue[tail++] = owner
                }
            }

            if (freeLocal < 0) continue
            var local = freeLocal
            while (local >= 0) {
                val owner = parent[local]
                owners[local] = owner
                local = viaLocal[owner]
            }
            matched++
            if (matched == needed) return owners
        }
        return null
    }

    internal fun importedTrack(b: BackupTrack) = TrackEntity(
        id = b.id,
        title = b.title,
        legacyMatchKey = if (NavidromeId.isSong(b.id)) {
            b.legacyMatchKey ?: LibraryBackup.legacyMatchKey(b.id, b.title, b.addedAt)
        } else null,
        channelName = b.channelName,
        channelId = b.channelId,
        durationSec = b.durationSec,
        thumbnailUrl = if (YouTubeLinks.isVideoId(b.id)) YouTubeLinks.videoThumbnail(b.id) else b.thumbnailUrl,
        localThumbPath = null,
        addedAt = b.addedAt,
        // Not queued: importing never starts downloads. The track streams until the listener downloads it.
        downloadState = DownloadState.STREAMING.name,
        progress = 0f,
        localPath = null,
        fileSizeBytes = 0,
        errorMessage = null,
        lastPlayedAt = b.lastPlayedAt,
        playCount = b.playCount,
        lastPositionMs = b.lastPositionMs,
        favorite = b.favorite,
        sourceUsed = null,
        mimeType = null,
    )
}

/** Fails the write once more than [limit] bytes went through, so export never makes a file import would refuse. */
private class LimitedOutputStream(out: OutputStream, private val limit: Long) : FilterOutputStream(out) {
    private var count = 0L
    override fun write(b: Int) {
        check(1)
        out.write(b)
    }
    override fun write(b: ByteArray, off: Int, len: Int) {
        check(len)
        out.write(b, off, len)
    }
    private fun check(n: Int) {
        count += n
        if (count > limit) throw LibraryBackupException.tooLargeToExport()
    }
    override fun close() = flush() // The caller owns the underlying stream.
}

/** Reads at most [limit] bytes, then reports end of input and sets [exceeded]; never closes the stream under it. */
private class LimitedInputStream(input: InputStream, private val limit: Long) : FilterInputStream(input) {
    private var count = 0L
    var exceeded = false
        private set

    override fun read(): Int {
        if (count >= limit) return over()
        val b = super.read()
        if (b >= 0) count++
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (count >= limit) return over()
        val n = super.read(b, off, minOf(len.toLong(), limit - count).toInt())
        if (n > 0) count += n
        return n
    }

    /** At the limit: end of input if the file ends here too, otherwise it's over the limit. */
    private fun over(): Int {
        if (super.read() >= 0) exceeded = true
        return -1
    }

    override fun skip(n: Long): Long {
        var skipped = 0L
        while (skipped < n && read() >= 0) skipped++
        return skipped
    }
    override fun available(): Int = 0
    override fun markSupported() = false
    override fun close() {}
}
