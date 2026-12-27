package dev.ytlisten.playback

import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.hasLocalAudioFile
import dev.ytlisten.data.TrackEntity

/** Returns the path of a usable download. Probes the filesystem, so call off the main thread. */
internal fun TrackEntity.downloadedAudioPath(): String? =
    localPath?.takeIf { downloadState == DownloadState.DONE.name && hasLocalAudioFile(it, fileSizeBytes) }
