package dev.ytlisten.playback

import dev.ytlisten.core.DownloadState
import dev.ytlisten.data.TrackEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DownloadedAudioTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun completedDownloadStopsSelectingLocalAudioWhenTruncatedOrRemoved() {
        val audio = files.newFile("audio.m4a").apply { writeBytes(byteArrayOf(1)) }
        val track = completedDownload(audio.path)

        assertEquals(audio.path, track.downloadedAudioPath())

        audio.writeBytes(byteArrayOf())
        assertNull(track.downloadedAudioPath())

        assertTrue(audio.delete())
        assertNull(track.downloadedAudioPath())
    }

    @Test fun rejectsUnfinishedDownloadsEvenWithNonemptyFiles() {
        val audio = files.newFile("partial.m4a").apply { writeBytes(byteArrayOf(1)) }
        val track = completedDownload(audio.path).copy(downloadState = DownloadState.DOWNLOADING.name)

        assertNull(track.downloadedAudioPath())
    }

    @Test fun detectsPartialAndOversizedFilesWithoutRequiringASizeOnLegacyRows() {
        val audio = files.newFile("changed.m4a").apply { writeBytes(byteArrayOf(1, 2)) }
        val track = completedDownload(audio.path)
        assertNull(track.copy(fileSizeBytes = 3).downloadedAudioPath())
        assertNull(track.copy(fileSizeBytes = 1).downloadedAudioPath())
        assertEquals(audio.path, track.copy(fileSizeBytes = 2).downloadedAudioPath())
        assertEquals(audio.path, track.copy(fileSizeBytes = 0).downloadedAudioPath())
    }

    @Test fun rejectsCompletedDownloadsWithDirectoriesOrNoPath() {
        assertNull(completedDownload(files.newFolder("audio").path).downloadedAudioPath())
        assertNull(completedDownload(null).downloadedAudioPath())
    }

    private fun completedDownload(path: String?) = TrackEntity(
        id = "video",
        title = "Track",
        channelName = "Artist",
        channelId = null,
        durationSec = 120,
        thumbnailUrl = null,
        localThumbPath = null,
        addedAt = 0,
        downloadState = DownloadState.DONE.name,
        progress = 1f,
        localPath = path,
        fileSizeBytes = 1,
        errorMessage = null,
        lastPlayedAt = null,
        playCount = 0,
        lastPositionMs = 0,
        favorite = false,
        sourceUsed = null,
        mimeType = null,
    )
}
