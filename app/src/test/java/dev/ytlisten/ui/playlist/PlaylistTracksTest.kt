package dev.ytlisten.ui.playlist

import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistTracksTest {
    private val late = track("late", "Late Set", "Harbour Radio", 120)
    private val night = track("night", "Night Set", "PIANO ROOM", 90)
    private val early = track("early", "Early Set", "harbour radio", 60)
    private val saved = listOf(late, night, early)

    @Test fun blankQueryKeepsTheCurrentOrder() {
        val sorted = saved.playlistMetadata().sortedForPlaylist(PlaylistSort.TITLE)
        assertSame(sorted, sorted.findInPlaylist(""))
        assertSame(sorted, sorted.findInPlaylist(" \t\n "))
    }

    @Test fun searchMatchesEveryTermAcrossTitleAndChannelIgnoringCase() {
        assertEquals(listOf(late, early), saved.visibleTracks(query = "  SET\tharbour\u00a0RADIO  "))
        assertEquals(listOf(night), saved.visibleTracks(query = "nig ROOM"))
        assertEquals(listOf(early), saved.visibleTracks(query = "EARLY"))
        assertTrue(saved.visibleTracks(query = "set missing").isEmpty())
        assertTrue(emptyList<Track>().visibleTracks(query = "set").isEmpty())
    }

    @Test fun searchPreservesTheSelectedSortAndDoesNotChangeTheSavedOrder() {
        val visible = saved.visibleTracks(PlaylistSort.TITLE, "harbour")
        assertEquals(listOf(early, late), visible)
        assertEquals(listOf(late, early), saved.visibleTracks(query = "harbour"))
        assertEquals(listOf(late, night, early), saved)
    }

    @Test fun downloadUpdatesReuseSearchInputsAndRowsUseCurrentProgress() {
        val metadata = saved.playlistMetadata()
        val matches = metadata.sortedForPlaylist(PlaylistSort.TITLE).findInPlaylist("harbour")
        val downloading = early.copy(downloadState = DownloadState.DOWNLOADING, progress = 0.6f)
        val updated = listOf(late, night, downloading)

        assertSame(metadata, updated.playlistMetadata(metadata))
        assertEquals(listOf(downloading, late), matches.tracksFrom(updated))

        val renamed = updated.dropLast(1) + downloading.copy(channelName = "Piano Room")
        val renamedMatches = renamed.playlistMetadata(metadata).sortedForPlaylist(PlaylistSort.TITLE).findInPlaylist("harbour")
        assertEquals(listOf(late), renamedMatches.tracksFrom(renamed))
    }

    @Test fun caseInsensitiveSortKeepsPlaylistOrderForTies() {
        val duplicateTitle = night.copy(id = "other", title = "late SET")
        assertEquals(listOf(early, late, duplicateTitle), listOf(late, duplicateTitle, early).visibleTracks(PlaylistSort.TITLE))
        assertEquals(listOf(late, early, night), saved.visibleTracks(PlaylistSort.CHANNEL))
    }

    @Test fun durationSortPlacesUnknownLengthsLastInTheirOriginalOrder() {
        val unknown = night.copy(durationSec = 0)
        val invalid = night.copy(id = "invalid", durationSec = -1)
        assertEquals(listOf(early, late, unknown, invalid), listOf(unknown, late, invalid, early).visibleTracks(PlaylistSort.DURATION))
    }

    @Test fun restoringASortedResultUsesItsSavedSlotAndUpdatesTheVisibleCount() {
        val visibleBefore = saved.visibleTracks(PlaylistSort.TITLE, "harbour")
        val removed = visibleBefore.first()
        val remaining = saved.filterNot { it.id == removed.id }.toMutableList()
        assertEquals(1, remaining.visibleTracks(PlaylistSort.TITLE, "harbour").size)

        val originalIds = saved.map { it.id }
        val index = playlistRestoreIndex(originalIds, originalIds.indexOf(removed.id), remaining.map { it.id })
        remaining.add(index, removed)

        assertEquals(saved, remaining)
        assertEquals(visibleBefore, remaining.visibleTracks(PlaylistSort.TITLE, "harbour"))
    }

    @Test fun undoUsesSurvivingNeighboursWhenMembershipChanges() {
        val original = listOf("first", "before", "removed", "after", "last")
        assertEquals(1, playlistRestoreIndex(original, 2, listOf("before", "last", "new")))
        assertEquals(2, playlistRestoreIndex(original, 2, listOf("first", "before", "new")))
        assertEquals(1, playlistRestoreIndex(original, 2, listOf("new")))
        assertEquals(0, playlistRestoreIndex(listOf("only"), 0, emptyList()))
    }

    private fun List<Track>.visibleTracks(sort: PlaylistSort = PlaylistSort.ORIGINAL, query: String = ""): List<Track> =
        playlistMetadata().sortedForPlaylist(sort).findInPlaylist(query).tracksFrom(this)

    private fun track(id: String, title: String, channel: String, duration: Long) = Track(
        id = id,
        title = title,
        channelName = channel,
        channelId = null,
        durationSec = duration,
        thumbnailUrl = null,
        addedAt = 0,
        downloadState = DownloadState.QUEUED,
        progress = 0f,
        localPath = null,
        fileSizeBytes = 0,
        errorMessage = null,
        lastPlayedAt = null,
        playCount = 0,
        lastPositionMs = 0,
        favorite = false,
        sourceUsed = null,
    )
}
