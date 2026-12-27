package dev.ytlisten.ui.library

import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.Playlist
import dev.ytlisten.core.SavedChannel
import dev.ytlisten.ui.preview.SampleData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryContentTest {
    private val base = SampleData.tracks().first()

    @Test fun unfilteredListReusesInputAndFiltersKeepOrder() {
        val titleMatch = base.copy(id = "title", title = "Station", channelName = "Radio", favorite = true)
        val channelMatch = base.copy(id = "channel", title = "Evening", channelName = "STATION", favorite = false)
        val other = base.copy(id = "other", title = "Forecast", channelName = "Radio", favorite = true)
        val tracks = listOf(channelMatch, other, titleMatch)

        assertSame(tracks, filterLibraryTracks(tracks, "", false).visible)
        assertEquals(listOf(channelMatch, titleMatch), filterLibraryTracks(tracks, "station", false).visible)
        assertEquals(listOf(titleMatch), filterLibraryTracks(tracks, "station", true).visible)
        assertEquals(listOf(other, titleMatch), filterLibraryTracks(tracks, "", true).visible)
    }

    @Test fun playlistSearchKeepsDuplicateNamesAndPinnedOrder() {
        val playlists = listOf(
            Playlist(40, "Night Mix", emptyList(), 40),
            Playlist(30, "Morning Mix", emptyList(), 30),
            Playlist(20, "Night Mix", emptyList(), 20),
            Playlist(10, "Night Drive Mix", emptyList(), 10),
        )
        val rows = orderLibraryPlaylists(summarizePlaylists(emptyList(), playlists), listOf(30L, 10L, 20L))
        val matches = rows.filterLibraryNames("  mIX\tnig ", { it.playlist.name })

        assertEquals(listOf(10L, 20L, 40L), matches.map { it.playlist.id })
        assertEquals(listOf(true, true, false), matches.map { it.pinned })
        assertSame(rows, rows.filterLibraryNames("", { it.playlist.name }))
    }

    @Test fun channelSearchMatchesNameTermsAcrossWhitespace() {
        val first = SavedChannel("one", "  Harbour\t Radio\u00a0", null, 1, false)
        val second = first.copy(id = "two", autoDownload = true)
        val other = first.copy(id = "harbour-radio", name = "Weather")
        val channels = listOf(first, other, second)

        assertEquals(listOf(first, second), channels.filterLibraryNames("\u00a0hARBOUR\u2003radio  ", SavedChannel::name))
        assertSame(channels, channels.filterLibraryNames(" \t\u00a0", SavedChannel::name))
        assertTrue(channels.filterLibraryNames("harbour weather", SavedChannel::name).isEmpty())
        assertTrue(channels.filterLibraryNames("harbour-radio", SavedChannel::name).isEmpty())
    }

    @Test fun downloadsKeepStatusPriorityAndLibraryOrder() {
        val queued = base.copy(id = "queued", downloadState = DownloadState.QUEUED)
        val resolving = base.copy(id = "resolving", downloadState = DownloadState.RESOLVING)
        val first = base.copy(id = "first", downloadState = DownloadState.DOWNLOADING, progress = 0.25f)
        val second = first.copy(id = "second", progress = 0.5f)
        val done = base.copy(id = "done", downloadState = DownloadState.DONE)
        val paused = base.copy(id = "paused", downloadState = DownloadState.PAUSED)
        val failed = base.copy(id = "failed", downloadState = DownloadState.FAILED)
        val streaming = base.copy(id = "streaming", downloadState = DownloadState.STREAMING)
        val tracks = listOf(queued, done, first, paused, resolving, failed, second, streaming)

        val groups = groupLibraryDownloads(tracks)
        assertEquals(8, groups.trackCount)
        assertEquals(listOf(first, second, resolving, queued), groups.active)
        assertEquals(listOf(failed), groups.failed)
        assertEquals(listOf(paused), groups.paused)
        assertEquals(listOf(done), groups.done)
    }

    @Test fun playlistSummariesCountAllPresentMembersAndKeepOnlyFirstFourCovers() {
        val tracks = List(6) { base.copy(id = "$it", durationSec = it.toLong(), thumbnailUrl = "cover-$it") }
            .toMutableList().apply { this[2] = this[2].copy(durationSec = -1, thumbnailUrl = null) }
        val playlist = Playlist(1, "Test", listOf("5", "missing", "2", "3", "4", "1", "0"), 0)

        val summary = summarizePlaylists(tracks, listOf(playlist)).single()
        assertEquals(listOf("cover-5", null, "cover-3", "cover-4"), summary.covers)
        assertEquals(6, summary.count)
        assertEquals(13L, summary.durationSec)
    }

    @Test fun playlistMetadataIgnoresProgressButDetectsArtworkDurationAndMembershipChanges() {
        val track = base.copy(id = "member", thumbnailUrl = null)
        val tracks = listOf(track)
        assertTrue(samePlaylistMetadata(tracks, listOf(track.copy(progress = 0.5f, playCount = 42))))
        assertFalse(samePlaylistMetadata(tracks, listOf(track.copy(thumbnailUrl = "new"))))
        assertFalse(samePlaylistMetadata(tracks, listOf(track.copy(durationSec = track.durationSec + 1))))
        assertFalse(samePlaylistMetadata(tracks, listOf(track.copy(id = "replacement"))))
        assertFalse(samePlaylistMetadata(tracks, emptyList()))
    }

    @Test fun pinsKeepTheirOrderAndFollowIdsThroughRenameAndDeletion() {
        val playlists = listOf(
            Playlist(40, "Mix", emptyList(), 40),
            Playlist(30, "Other", emptyList(), 30),
            Playlist(20, "Mix", emptyList(), 20),
            Playlist(10, "Early", emptyList(), 10),
        )
        val pins = listOf(10L, 99L, 20L)
        val rows = summarizePlaylists(emptyList(), playlists)
        val ordered = orderLibraryPlaylists(rows, pins)

        assertSame(rows, orderLibraryPlaylists(rows, emptyList()))
        assertEquals(listOf(10L, 20L, 40L, 30L), ordered.map { it.playlist.id })
        assertEquals(listOf(true, true, false, false), ordered.map { it.pinned })
        assertEquals(listOf(20L, 40L, 30L, 10L), orderLibraryPlaylists(rows, listOf(20L)).map { it.playlist.id })

        val edited = playlists.filterNot { it.id == 10L }.map { if (it.id == 20L) it.copy(name = "Renamed") else it }
        val afterEdit = orderLibraryPlaylists(summarizePlaylists(emptyList(), edited), pins)
        assertEquals(listOf(20L, 40L, 30L), afterEdit.map { it.playlist.id })
        assertEquals("Renamed", afterEdit.first().playlist.name)
        assertEquals(listOf(20L), afterEdit.filter { it.pinned }.map { it.playlist.id })
    }
}
