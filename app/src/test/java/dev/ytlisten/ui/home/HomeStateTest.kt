package dev.ytlisten.ui.home

import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.Playlist
import dev.ytlisten.ui.preview.SampleData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeStateTest {
    private val base = SampleData.tracks().first()

    @Test fun recentHistoryIsBoundedAndRespectsPendingRemovals() {
        val tracks = List(200) { base.copy(id = it.toString(), lastPlayedAt = it.toLong()) }
        val lists = listOf(Playlist(1, "Test", listOf("199", "missing", "28", "4"), 0))
        val home = homeState(tracks, emptyList(), lists, setOf("199"))
        assertEquals(listOf("198", "197", "196", "195", "194"), home.shortcuts.map { it.id })
        assertEquals(10, home.continueListening.size)
        assertEquals("198", home.continueListening.first().id)
        assertTrue(home.favourites.none { it.id == "199" })
        assertEquals(2, home.playlists.single().count)
        assertEquals(listOf("28", "4"), home.playlists.single().covers.map { it.id })
        assertEquals(tracks.take(12), home.recent)
    }

    @Test fun offlineRequiresACompletedFileAndResumeSkipsTheEnds() {
        val missing = base.copy(id = "missing", localPath = null, lastPositionMs = 1_000)
        val paused = base.copy(id = "paused", downloadState = DownloadState.PAUSED, lastPositionMs = base.durationSec * 1000 - 1)
        val home = homeState(listOf(missing, paused, base), emptyList(), emptyList(), emptySet())
        assertEquals(listOf(base), home.offline)
        assertEquals(listOf(base), home.continueListening)
        assertTrue(home.downloads.isEmpty())
    }

    @Test fun playsWithoutTimestampsSortAfterDatedHistory() {
        val tracks = SampleData.tracks()
        val home = homeState(tracks, emptyList(), SampleData.playlists(tracks), emptySet())
        assertEquals(listOf(tracks[1], tracks[3], tracks[5], tracks[7]), home.shortcuts)
        assertEquals(2, home.playlistShortcuts.size)
        assertEquals(listOf(tracks[0], tracks[2], tracks[6]), home.continueListening)
    }

    @Test fun sparseHistoryIncludesOlderDownloadsWithoutRepeatingShortcuts() {
        val tracks = List(12) { base.copy(id = it.toString(), lastPlayedAt = null, playCount = 0,
            lastPositionMs = 0, favorite = it == 4) }
        val home = homeState(tracks, emptyList(), emptyList(), emptySet())
        assertEquals(listOf("4", "3", "5", "6", "7", "8"), home.shortcuts.map { it.id })
    }

    @Test fun anEmptyPlaylistStillHasAHome() {
        val empty = Playlist(1, "New", emptyList(), 0)
        assertFalse(homeState(emptyList(), emptyList(), listOf(empty), emptySet()).isEmpty)
        assertTrue(homeState(emptyList(), emptyList(), emptyList(), emptySet()).isEmpty)
    }
}
