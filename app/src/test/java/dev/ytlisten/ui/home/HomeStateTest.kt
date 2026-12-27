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

    @Test fun cachedPlaylistMembershipTracksHiddenIdsAndPlaylistEdits() {
        val tracks = List(6) { base.copy(id = it.toString()) }
        val playlist = Playlist(1, "Test", listOf("missing", "5", "4", "3", "2", "1", "0"), 0)
        val cache = HomePlaylistCache()
        fun entry(list: Playlist = playlist, hidden: Set<String> = emptySet()) =
            homeState(tracks, emptyList(), listOf(list), hidden, cache).playlists.single()

        assertEquals(listOf("5", "4", "3", "2"), entry().covers.map { it.id })
        val reordered = cache.resolve(tracks.reversed(), listOf(playlist)).all.single()
        assertEquals(listOf("5", "4", "3", "2"), reordered.covers.map { it.id })
        val hidden = entry(hidden = setOf("5"))
        assertEquals(5, hidden.count)
        assertEquals(listOf("4", "3", "2", "1"), hidden.covers.map { it.id })
        assertEquals(6, entry().count)
        val edited = entry(playlist.copy(name = "Edited", trackIds = listOf("0", "missing", "1")))
        assertEquals("Edited", edited.playlist.name)
        assertEquals(2, edited.count)
        assertEquals(listOf("0", "1"), edited.covers.map { it.id })
    }

    @Test fun shortcutsPreferPinnedPlayableListsAndKeepTheUsualFallbacks() {
        val track = base.copy(id = "present")
        val playlists = listOf(
            Playlist(1, "Mix", listOf(track.id), 0),
            Playlist(2, "Chill", listOf(track.id), 0),
            Playlist(3, "Empty", emptyList(), 0),
            Playlist(4, "Mix", listOf(track.id), 0),
            Playlist(5, "Missing", listOf("missing"), 0),
        )
        val cache = HomePlaylistCache()
        fun shortcuts(pins: List<Long>, hidden: Set<String> = emptySet()) =
            homeState(listOf(track), emptyList(), playlists, hidden, cache, pins).playlistShortcuts.map { it.playlist.id }

        assertEquals(listOf(1L, 2L), shortcuts(emptyList()))
        assertEquals(listOf(4L, 2L), shortcuts(listOf(3L, 99L, 5L, 4L, 2L)))
        assertEquals(listOf(4L, 1L), shortcuts(listOf(3L, 4L)))
        assertEquals(listOf(1L, 2L), shortcuts(listOf(3L, 4L), hidden = setOf(track.id)))
        assertEquals(listOf(4L, 1L), shortcuts(listOf(4L)))
    }

    @Test fun progressUpdatesDoNotWalkLargePlaylistReferencesAgain() {
        val tracks = List(5_000) { base.copy(id = it.toString(), downloadState = DownloadState.DOWNLOADING) }
        val ids = tracks.map { it.id }
        var reads = 0
        val refs = object : AbstractList<String>() {
            override val size = ids.size
            override fun get(index: Int): String {
                reads++
                return ids[index]
            }
        }
        val playlists = List(20) { Playlist(it.toLong(), "Playlist $it", refs, 0) }
        val cache = HomePlaylistCache()
        cache.resolve(tracks, playlists)
        assertEquals(100_000, reads)
        val pins = listOf(9L, 4L)
        val pinned = cache.resolve(tracks, playlists, pins)
        assertEquals(pins, pinned.shortcuts.map { it.playlist.id })
        assertTrue(pinned.shortcuts.all { it.pinned })
        assertEquals(100_000, reads)

        repeat(10) { step ->
            val updated = tracks.toMutableList()
            updated[0] = tracks[0].copy(progress = (step + 1) / 10f)
            val result = cache.resolve(updated, playlists, pins)
            assertEquals(updated[0], result.shortcuts.first().covers.first())
            assertEquals(tracks.size, result.all.last().count)
        }
        assertEquals(100_000, reads)
    }
}
