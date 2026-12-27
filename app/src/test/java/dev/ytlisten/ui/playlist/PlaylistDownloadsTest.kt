package dev.ytlisten.ui.playlist

import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.Track
import dev.ytlisten.core.hasLocalAudioFile
import dev.ytlisten.ui.preview.FakeLibraryRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PlaylistDownloadsTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun countsOnlyUsableFilesAsOfflineAndTreatsMissingFilesAsDownloadable() {
        val good = files.newFile("audio.m4a").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val missing = File(files.root, "missing.m4a")
        val empty = files.newFile("empty.m4a")
        val directory = files.newFolder("directory")
        val tracks = listOf(
            track("offline", DownloadState.DONE, good.path),
            track("missing", DownloadState.DONE, missing.path),
            track("empty", DownloadState.DONE, empty.path),
            track("directory", DownloadState.DONE, directory.path),
            track("noPath", DownloadState.DONE),
        )

        val summary = tracks.downloadSummary(Track::hasLocalAudioFile)
        assertEquals(PlaylistDownloadSummary(total = 5, offline = 1, inProgress = 0), summary)
        assertEquals(4, summary.missing)
    }

    @Test fun activeStatesCountAsInProgressAndRetryableStatesCountAsMissing() {
        val tracks = listOf(
            track("queued", DownloadState.QUEUED),
            track("resolving", DownloadState.RESOLVING),
            track("downloading", DownloadState.DOWNLOADING),
            track("failed", DownloadState.FAILED),
            track("paused", DownloadState.PAUSED),
            track("streaming", DownloadState.STREAMING),
        )

        val summary = tracks.downloadSummary { error("Only completed tracks need a file check") }
        assertEquals(PlaylistDownloadSummary(total = 6, offline = 0, inProgress = 3), summary)
        assertEquals(3, summary.missing)
    }

    @Test fun batchUsesConfirmedCurrentMembersAndCanBeRepeatedAcrossPlaylists() = runBlocking {
        val offline = track("sharedFile", DownloadState.DONE, "/preview/shared.m4a")
        val active = track("active", DownloadState.DOWNLOADING).copy(progress = 0.5f)
        val removed = track("removed", DownloadState.STREAMING)
        val added = track("added", DownloadState.STREAMING)
        val failed = track("sharedFailure", DownloadState.FAILED).copy(errorMessage = "Timed out", progress = 0.2f)
        val broken = track("missingFile", DownloadState.DONE)
        val library = FakeLibraryRepository(listOf(offline, active, removed, added, failed, broken), emptyList(), simulate = false)
        val playlist = library.createPlaylist("Saved playlist")
        val other = library.createPlaylist("Another playlist")
        val confirmed = listOf(offline, active, removed, failed, broken).map { it.id }.toSet()
        confirmed.forEach { library.addToPlaylist(playlist, it) }
        listOf(offline, failed).forEach { library.addToPlaylist(other, it.id) }
        library.removeFromPlaylist(playlist, removed.id)
        library.addToPlaylist(playlist, added.id)

        assertEquals(2, library.downloadPlaylist(playlist, confirmed))
        assertEquals(0, library.downloadPlaylist(playlist, confirmed))
        assertEquals(0, library.downloadPlaylist(other, confirmed))
        val after = library.snapshot.associateBy { it.id }
        listOf(offline, active, removed, added).forEach { assertEquals(it, after.getValue(it.id)) }
        assertEquals(failed.copy(downloadState = DownloadState.QUEUED, errorMessage = null, progress = 0f), after.getValue(failed.id))
        assertEquals(DownloadState.QUEUED, after.getValue(broken.id).downloadState)
    }

    private fun track(id: String, state: DownloadState, path: String? = null) = Track(
        id = id,
        title = id,
        channelName = "",
        channelId = null,
        durationSec = 120,
        thumbnailUrl = null,
        addedAt = 0,
        downloadState = state,
        progress = 0f,
        localPath = path,
        fileSizeBytes = 0,
        errorMessage = null,
        lastPlayedAt = null,
        playCount = 0,
        lastPositionMs = 0,
        favorite = false,
        sourceUsed = null,
    )
}
