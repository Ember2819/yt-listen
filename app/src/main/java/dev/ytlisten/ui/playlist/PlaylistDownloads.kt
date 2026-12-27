package dev.ytlisten.ui.playlist

import dev.ytlisten.core.OfflineDownloadStatus
import dev.ytlisten.core.Track
import dev.ytlisten.core.offlineDownloadStatus

internal data class PlaylistDownloadSummary(val total: Int, val offline: Int, val inProgress: Int) {
    val missing: Int get() = total - offline - inProgress
}

internal fun List<Track>.downloadSummary(hasOfflineAudio: (Track) -> Boolean): PlaylistDownloadSummary {
    var offline = 0
    var inProgress = 0
    for (track in this) {
        when (track.offlineDownloadStatus(hasOfflineAudio)) {
            OfflineDownloadStatus.AVAILABLE -> offline++
            OfflineDownloadStatus.IN_PROGRESS -> inProgress++
            OfflineDownloadStatus.MISSING -> Unit
        }
    }
    return PlaylistDownloadSummary(size, offline, inProgress)
}
