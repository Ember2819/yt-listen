package dev.ytlisten.ui.library

import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.Playlist
import dev.ytlisten.core.Track

data class TrackList(
    /** Everything in the library, ignoring the filters. */
    val total: List<Track>,
    val visible: List<Track>,
)

internal fun filterLibraryTracks(all: List<Track>, needle: String, favourites: Boolean): TrackList {
    val visible = if (needle.isEmpty() && !favourites) all else all.filter {
        (!favourites || it.favorite) &&
            (needle.isEmpty() || it.title.contains(needle, true) || it.channelName.contains(needle, true))
    }
    return TrackList(all, visible)
}

private val nameQuerySeparator = Regex("[\\s\\p{Z}]+")

internal fun <T> List<T>.filterLibraryNames(query: String, name: (T) -> String): List<T> {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return this
    val terms = trimmed.split(nameQuerySeparator)
    return filter { row ->
        val label = name(row)
        terms.all { label.contains(it, ignoreCase = true) }
    }
}

internal data class LibraryOverview(val trackCount: Int, val downloadBadgeCount: Int)

internal data class LibraryDownloads(
    val trackCount: Int,
    val active: List<Track>,
    val failed: List<Track>,
    val paused: List<Track>,
    val done: List<Track>,
)

internal fun groupLibraryDownloads(tracks: List<Track>): LibraryDownloads {
    val downloading = mutableListOf<Track>()
    val resolving = mutableListOf<Track>()
    val queued = mutableListOf<Track>()
    val failed = mutableListOf<Track>()
    val paused = mutableListOf<Track>()
    val done = mutableListOf<Track>()
    for (track in tracks) {
        when (track.downloadState) {
            DownloadState.DOWNLOADING -> downloading.add(track)
            DownloadState.RESOLVING -> resolving.add(track)
            DownloadState.QUEUED -> queued.add(track)
            DownloadState.FAILED -> failed.add(track)
            DownloadState.PAUSED -> paused.add(track)
            DownloadState.DONE -> done.add(track)
            DownloadState.STREAMING -> Unit
        }
    }
    downloading.addAll(resolving)
    downloading.addAll(queued)
    return LibraryDownloads(tracks.size, downloading, failed, paused, done)
}

internal data class LibraryPlaylist(
    val playlist: Playlist,
    val covers: List<String?>,
    val count: Int,
    val durationSec: Long,
    val pinned: Boolean = false,
)

internal fun <T : Any> List<T>.prioritizePinnedPlaylists(pinnedIds: List<Long>, id: (T) -> Long): List<T> {
    if (pinnedIds.isEmpty() || isEmpty()) return this
    val remaining = associateByTo(LinkedHashMap(), id)
    return buildList(size) {
        pinnedIds.mapNotNullTo(this, remaining::remove)
        addAll(remaining.values)
    }
}

internal fun orderLibraryPlaylists(rows: List<LibraryPlaylist>, pinnedIds: List<Long>): List<LibraryPlaylist> {
    if (pinnedIds.isEmpty()) return rows
    val pinned = pinnedIds.toHashSet()
    return rows.prioritizePinnedPlaylists(pinnedIds) { it.playlist.id }.map { row ->
        if (row.playlist.id in pinned) row.copy(pinned = true) else row
    }
}

// A change to progress or listening history cannot change the playlist rows.
internal fun samePlaylistMetadata(previous: List<Track>, current: List<Track>): Boolean =
    previous.size == current.size && previous.indices.all { index ->
        val old = previous[index]
        val new = current[index]
        old.id == new.id && old.thumbnailUrl == new.thumbnailUrl && old.durationSec == new.durationSec
    }

internal fun summarizePlaylists(tracks: List<Track>, playlists: List<Playlist>): List<LibraryPlaylist> {
    if (playlists.isEmpty()) return emptyList()
    val byId = tracks.associateBy { it.id }
    return playlists.map { playlist ->
        val covers = ArrayList<String?>(4)
        var count = 0
        var durationSec = 0L
        for (id in playlist.trackIds) {
            val track = byId[id] ?: continue
            if (covers.size < 4) covers.add(track.thumbnailUrl)
            count++
            durationSec += track.durationSec.coerceAtLeast(0)
        }
        LibraryPlaylist(playlist, covers, count, durationSec)
    }
}
