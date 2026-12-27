package dev.ytlisten.ui.playlist

import dev.ytlisten.core.OfflineDownloadStatus
import dev.ytlisten.core.Track
import dev.ytlisten.core.offlineDownloadStatus

internal data class PlaylistDownloadSummary(val total: Int, val offline: Int, val missingTrackIds: Set<String>) {
    val missing: Int get() = missingTrackIds.size
    val inProgress: Int get() = total - offline - missing
}

/** Owned by the playlist collector. File checks run on its IO dispatcher. */
internal class PlaylistDownloadCache(private val hasOfflineAudio: (Track) -> Boolean) {
    private data class CheckedAudio(val path: String?, val bytes: Long, val available: Boolean)

    private var completed = emptyMap<String, CheckedAudio>()
    private var previousTracks = emptyList<Track>()
    private var previousRefreshVersion = 0L
    private var summary = PlaylistDownloadSummary(0, 0, emptySet())

    fun summarize(tracks: List<Track>, refreshVersion: Long): PlaylistDownloadSummary {
        val refresh = refreshVersion != previousRefreshVersion
        val unchanged = !refresh && tracks.size == previousTracks.size && tracks.indices.all { index ->
            val current = tracks[index]
            val previous = previousTracks[index]
            current.id == previous.id && current.downloadState == previous.downloadState &&
                current.localPath == previous.localPath && current.fileSizeBytes == previous.fileSizeBytes
        }
        if (unchanged) return summary

        val reusable = if (refresh) emptyMap() else completed
        val checked = mutableMapOf<String, CheckedAudio>()
        val missing = mutableSetOf<String>()
        var offline = 0
        for (track in tracks) {
            val status = track.offlineDownloadStatus {
                val audio = reusable[track.id]?.takeIf { it.path == track.localPath && it.bytes == track.fileSizeBytes }
                    ?: CheckedAudio(track.localPath, track.fileSizeBytes, hasOfflineAudio(track))
                checked[track.id] = audio
                audio.available
            }
            when (status) {
                OfflineDownloadStatus.AVAILABLE -> offline++
                OfflineDownloadStatus.IN_PROGRESS -> Unit
                OfflineDownloadStatus.MISSING -> missing.add(track.id)
            }
        }
        completed = checked
        previousTracks = tracks
        previousRefreshVersion = refreshVersion
        summary = PlaylistDownloadSummary(tracks.size, offline, missing)
        return summary
    }
}
