package dev.ytlisten.ui.home

import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.Track
import java.util.PriorityQueue

internal data class HomeTrackShelves(
    val offline: List<Track>,
    val downloads: List<Track>,
    val favourites: List<Track>,
    val rediscover: List<Track>,
)

private fun Track.isAvailableOffline(): Boolean = downloadState == DownloadState.DONE && localPath != null

private const val REDISCOVER_MIN_PLAYS = 3
private const val REDISCOVER_MIN_TRACKS = 3
private const val REDISCOVER_LIMIT = 10
private const val REDISCOVER_AGE_MS = 28 * 24 * 60 * 60 * 1000L

internal class HomeTrackShelfCache(private val nowMillis: () -> Long = System::currentTimeMillis) {
    private var previousTracks: List<Track> = emptyList()
    private var previousCutoff = Long.MIN_VALUE
    private var nextLastPlayedAt = Long.MAX_VALUE
    private var rediscoverIndices: List<Int> = emptyList()

    fun resolve(tracks: List<Track>): HomeTrackShelves {
        val cutoff = nowMillis() - REDISCOVER_AGE_MS
        val newSnapshot = tracks !== previousTracks
        var needsRanking = tracks.size != previousTracks.size ||
            cutoff < previousCutoff || nextLastPlayedAt <= cutoff
        val offline = mutableListOf<Track>()
        val downloads = mutableListOf<Track>()
        val favourites = mutableListOf<Track>()
        for ((index, track) in tracks.withIndex()) {
            if (track.isAvailableOffline()) offline.add(track)
            if (track.downloadState.showInDownloadStatus) downloads.add(track)
            if (track.favorite) favourites.add(track)
            // Reuse the existing library pass to check whether any ranking inputs changed.
            if (newSnapshot && !needsRanking && !track.hasSameRediscoverHistory(previousTracks[index])) {
                needsRanking = true
            }
        }
        if (needsRanking) rankRediscover(tracks, cutoff)
        previousTracks = tracks
        previousCutoff = cutoff
        return HomeTrackShelves(offline, downloads, favourites, rediscoverIndices.map(tracks::get))
    }

    private fun Track.hasSameRediscoverHistory(previous: Track): Boolean {
        if (this === previous) return true
        if (id != previous.id || playCount != previous.playCount || lastPlayedAt != previous.lastPlayedAt) return false
        return playCount < REDISCOVER_MIN_PLAYS || lastPlayedAt == null ||
            hasUnfinishedPosition() == previous.hasUnfinishedPosition()
    }

    /** Three or more plays, at least four weeks away, and no unfinished listening position. */
    private fun rankRediscover(tracks: List<Track>, cutoff: Long) {
        // Prefer more plays, then the most recent of the older listens, then a stable ID.
        val worstFirst = compareBy<Int> { tracks[it].playCount }
            .thenBy { tracks[it].lastPlayedAt }
            .thenByDescending { tracks[it].id }
        val top = PriorityQueue(REDISCOVER_LIMIT, worstFirst)
        nextLastPlayedAt = Long.MAX_VALUE
        for ((index, track) in tracks.withIndex()) {
            val lastPlayedAt = track.lastPlayedAt ?: continue
            if (track.playCount < REDISCOVER_MIN_PLAYS || lastPlayedAt <= 0 || track.hasUnfinishedPosition()) continue
            if (lastPlayedAt > cutoff) {
                nextLastPlayedAt = minOf(nextLastPlayedAt, lastPlayedAt)
                continue
            }
            if (top.size == REDISCOVER_LIMIT) {
                if (worstFirst.compare(index, top.peek()) <= 0) continue
                top.poll()
            }
            top.add(index)
        }
        rediscoverIndices = if (top.size < REDISCOVER_MIN_TRACKS) emptyList() else top.sortedWith(worstFirst.reversed())
    }
}

internal data class RediscoverQueue(val tracks: List<Track>, val index: Int)

internal fun rediscoverQueue(tracks: List<Track>, selectedId: String?, hasNetwork: Boolean): RediscoverQueue? {
    val available = if (hasNetwork) tracks else tracks.filter(Track::isAvailableOffline)
    val index = if (selectedId == null) 0 else available.indexOfFirst { it.id == selectedId }
    return if (available.isEmpty() || index < 0) null else RediscoverQueue(available, index)
}
