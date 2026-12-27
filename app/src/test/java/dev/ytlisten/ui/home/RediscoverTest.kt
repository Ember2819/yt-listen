package dev.ytlisten.ui.home

import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RediscoverTest {
    private var now = NOW
    private val cache = HomeTrackShelfCache { now }

    @Test fun requiresThreeEligibleSavedTracksAndRespondsToRemoval() {
        val eligible = listOf(
            saved("popular", plays = 8),
            saved("old", playedAt = NOW - 40 * DAY),
            saved("boundary", playedAt = NOW - 28 * DAY),
        )
        val excluded = listOf(
            saved("rare", plays = 2).copy(favorite = true),
            saved("recent", plays = 9, playedAt = NOW - 28 * DAY + 1),
            saved("future", plays = 9, playedAt = NOW + DAY),
            saved("undated", plays = 9, playedAt = null),
            saved("invalid", plays = 9, playedAt = 0),
            saved("unfinished", plays = 9).copy(durationSec = 1_800, lastPositionMs = 120_000),
            saved("barely-started", plays = 9).copy(durationSec = 1_800, lastPositionMs = 5_000),
        )
        val tracks = eligible + excluded
        assertEquals(listOf("popular", "boundary", "old"), project(tracks).map { it.id })
        assertTrue(project(tracks, hidden = setOf("popular")).isEmpty())
        assertEquals(3, project(tracks).size)
        assertTrue(project(tracks.drop(1)).isEmpty())
    }

    @Test fun ranksByPlayCountThenRecentOlderPlayThenIdAndCapsOneShelf() {
        val ties = List(14) { saved("tie-${it.toString().padStart(2, '0')}", plays = 5) }
        val mostPlayed = saved("most-played", plays = 6, playedAt = NOW - 80 * DAY)
        val freshest = saved("freshest", plays = 5, playedAt = NOW - 28 * DAY)
        val tracks = ties.reversed() + listOf(freshest, mostPlayed)
        val expected = listOf(mostPlayed, freshest) + ties.take(8)

        assertEquals(expected, project(tracks))
        assertEquals(expected, project(tracks.reversed()))
    }

    @Test fun agingUsesTheClockEvenWhenTheLibrarySnapshotStaysTheSame() {
        val tracks = listOf(saved("a"), saved("b"), saved("c", playedAt = NOW - 28 * DAY + 1))
        assertTrue(project(tracks).isEmpty())

        now++
        assertEquals(listOf("c", "a", "b"), project(tracks).map { it.id })

        now--
        assertTrue(project(tracks).isEmpty())
    }

    @Test fun newHistoryAndResumeEligibilityInvalidateTheRanking() {
        val longTrack = saved("long", plays = 5).copy(durationSec = 1_800, lastPositionMs = 120_000)
        val tracks = listOf(saved("a", plays = 2), saved("b"), saved("c"), longTrack)
        assertTrue(project(tracks).isEmpty())

        val repeated = tracks[0].copy(playCount = 3)
        assertEquals(listOf("a", "b", "c"), project(listOf(repeated) + tracks.drop(1)).map { it.id })

        val justPlayed = repeated.copy(lastPlayedAt = NOW)
        assertTrue(project(listOf(justPlayed) + tracks.drop(1)).isEmpty())

        val finishedLongTrack = longTrack.copy(lastPositionMs = 0)
        val updated = listOf(justPlayed, tracks[1], tracks[2], finishedLongTrack)
        assertEquals(listOf("long", "b", "c"), project(updated).map { it.id })
    }

    @Test fun downloadProgressUsesTheExistingTrackPassAndReturnsTheCurrentTrack() {
        val tracks = List(1_000) { saved("other-$it", plays = 2) } + listOf(saved("a"), saved("b"), saved("c"))
        assertEquals(3, cache.resolve(tracks).rediscover.size)

        val updated = tracks.dropLast(1) + tracks.last().copy(progress = 0.75f, downloadState = DownloadState.DOWNLOADING)
        var reads = 0
        val snapshot = object : AbstractList<Track>() {
            override val size = updated.size
            override fun get(index: Int): Track {
                reads++
                return updated[index]
            }
        }
        val shelves = cache.resolve(snapshot)
        assertEquals(updated.last(), shelves.rediscover.last())
        assertEquals(listOf(updated.last()), shelves.downloads)
        assertEquals(updated.size + shelves.rediscover.size, reads)
    }

    @Test fun offlineQueueRetainsOrderAndStartsAtTheTappedDownload() {
        val stream = saved("stream").copy(downloadState = DownloadState.STREAMING, localPath = null)
        val first = saved("first")
        val missingFile = saved("missing-file").copy(localPath = null)
        val partial = saved("partial").copy(downloadState = DownloadState.DOWNLOADING)
        val tapped = saved("tapped")
        val shelf = listOf(stream, first, missingFile, partial, tapped)

        assertEquals(RediscoverQueue(shelf, 4), rediscoverQueue(shelf, tapped.id, hasNetwork = true))
        assertEquals(RediscoverQueue(listOf(first, tapped), 1), rediscoverQueue(shelf, tapped.id, hasNetwork = false))
        assertEquals(RediscoverQueue(listOf(first, tapped), 0), rediscoverQueue(shelf, null, hasNetwork = false))
        assertNull(rediscoverQueue(shelf, stream.id, hasNetwork = false))
        assertNull(rediscoverQueue(listOf(stream, missingFile, partial), null, hasNetwork = false))
    }

    private fun project(tracks: List<Track>, hidden: Set<String> = emptySet()): List<Track> =
        homeState(tracks, emptyList(), emptyList(), hidden, trackShelfCache = cache).rediscover

    private fun saved(id: String, plays: Int = 3, playedAt: Long? = NOW - 35 * DAY) = Track(
        id = id,
        title = id,
        channelName = "Test artist",
        channelId = null,
        durationSec = 180,
        thumbnailUrl = null,
        addedAt = NOW - 90 * DAY,
        downloadState = DownloadState.DONE,
        progress = 1f,
        localPath = "/test/$id.m4a",
        fileSizeBytes = 0,
        errorMessage = null,
        lastPlayedAt = playedAt,
        playCount = plays,
        lastPositionMs = 0,
        favorite = false,
        sourceUsed = null,
    )

    private companion object {
        const val DAY = 86_400_000L
        const val NOW = 100 * DAY
    }
}
