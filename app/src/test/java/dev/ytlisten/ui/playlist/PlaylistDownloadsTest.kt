package dev.ytlisten.ui.playlist

import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.Track
import dev.ytlisten.core.hasLocalAudioFile
import dev.ytlisten.ui.preview.FakeLibraryRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PlaylistDownloadsTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun aNewCompletionSizeForTheSamePathInvalidatesTheCachedFileCheck() {
        val audio = files.newFile("replaced.m4a").apply { writeBytes(byteArrayOf(1, 2)) }
        val row = track("changed", DownloadState.DONE, audio.path).copy(fileSizeBytes = 3L)
        val cache = PlaylistDownloadCache(Track::hasLocalAudioFile)
        assertEquals(setOf(row.id), cache.summarize(listOf(row), 0).missingTrackIds)
        assertEquals(1, cache.summarize(listOf(row.copy(fileSizeBytes = 2L)), 0).offline)
        assertEquals(1, cache.summarize(listOf(row), 0).missing)
    }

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

        val cache = PlaylistDownloadCache(Track::hasLocalAudioFile)
        val summary = cache.summarize(tracks, refreshVersion = 1)
        assertEquals(PlaylistDownloadSummary(5, 1, setOf("missing", "empty", "directory", "noPath")), summary)
        assertEquals(4, summary.missing)

        check(good.delete())
        val reopened = cache.summarize(tracks, refreshVersion = 2)
        assertEquals(0, reopened.offline)
        assertEquals(tracks.map { it.id }.toSet(), reopened.missingTrackIds)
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

        val cache = PlaylistDownloadCache { error("Only completed tracks need a file check") }
        val summary = cache.summarize(tracks, refreshVersion = 1)
        assertEquals(PlaylistDownloadSummary(6, 0, setOf("failed", "paused", "streaming")), summary)
        assertEquals(3, summary.inProgress)
        assertEquals(3, summary.missing)
    }

    @Test fun probesOnlyNewCompletedPathsAndRechecksThemOnReopen() {
        val probes = mutableListOf<String?>()
        val cache = PlaylistDownloadCache { track ->
            probes.add(track.localPath)
            track.localPath != "missing.m4a"
        }
        val first = track("first", DownloadState.DONE, "first.m4a")
        val missing = track("missing", DownloadState.DONE, "missing.m4a")
        val active = track("active", DownloadState.DOWNLOADING)
        val original = listOf(first, missing, active)

        val summary = cache.summarize(original, refreshVersion = 1)
        assertSame(summary, cache.summarize(listOf(first, missing, active.copy(progress = 0.6f)), refreshVersion = 1))
        assertEquals(listOf("first.m4a", "missing.m4a"), probes)

        val moved = first.copy(localPath = "moved.m4a")
        cache.summarize(listOf(moved, missing, active), refreshVersion = 1)
        val retrying = cache.summarize(listOf(moved.copy(downloadState = DownloadState.RESOLVING), missing, active), refreshVersion = 1)
        assertEquals(2, retrying.inProgress)
        assertEquals(listOf("first.m4a", "missing.m4a", "moved.m4a"), probes)

        probes.clear()
        cache.summarize(listOf(moved, missing, active), refreshVersion = 1)
        assertEquals(listOf("moved.m4a"), probes)

        probes.clear()
        cache.summarize(listOf(moved, missing, active), refreshVersion = 2)
        assertEquals(listOf("moved.m4a", "missing.m4a"), probes)
    }

    @Test fun batchUsesConfirmedCurrentMembersAndCanBeRepeatedAcrossPlaylists() = runBlocking {
        val offline = track("sharedFile", DownloadState.DONE, "/preview/shared.m4a")
        val active = track("active", DownloadState.DOWNLOADING).copy(progress = 0.5f)
        val removed = track("removed", DownloadState.STREAMING)
        val added = track("added", DownloadState.STREAMING)
        val failed = track("sharedFailure", DownloadState.FAILED).copy(errorMessage = "Timed out", progress = 0.2f)
        val broken = track("missingFile", DownloadState.DONE)
        val membersAtConfirmation = listOf(offline, active, removed, failed, broken)
        val newlyFailed = active.copy(downloadState = DownloadState.FAILED, errorMessage = "Timed out")
        val newlyMissing = offline.copy(localPath = null)
        val library = FakeLibraryRepository(listOf(newlyMissing, newlyFailed, removed, added, failed, broken), emptyList(), simulate = false)
        val summary = PlaylistDownloadCache(library::hasOfflineAudio).summarize(membersAtConfirmation, refreshVersion = 1)
        val confirmed = summary.missingTrackIds
        assertEquals(setOf(removed.id, failed.id, broken.id), confirmed)
        assertEquals(confirmed.size, summary.missing)
        val playlist = library.createPlaylist("Saved playlist")
        val other = library.createPlaylist("Another playlist")
        membersAtConfirmation.forEach { library.addToPlaylist(playlist, it.id) }
        listOf(offline, failed).forEach { library.addToPlaylist(other, it.id) }
        library.removeFromPlaylist(playlist, removed.id)
        library.addToPlaylist(playlist, added.id)

        assertEquals(2, library.downloadPlaylist(playlist, confirmed))
        assertEquals(0, library.downloadPlaylist(playlist, confirmed))
        assertEquals(0, library.downloadPlaylist(other, confirmed))
        val after = library.snapshot.associateBy { it.id }
        listOf(newlyMissing, newlyFailed, removed, added).forEach { assertEquals(it, after.getValue(it.id)) }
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
