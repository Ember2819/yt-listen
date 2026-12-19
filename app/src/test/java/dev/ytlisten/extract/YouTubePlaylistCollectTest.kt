package dev.ytlisten.extract

import dev.ytlisten.core.VideoItem
import dev.ytlisten.core.YouTubePlaylist
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Offline tests of how a playlist's pages are put together; the backends themselves are covered live. */
@OptIn(ExperimentalCoroutinesApi::class)
class YouTubePlaylistCollectTest {
    /** A valid 11-character video id per number. */
    private fun vid(n: Int) = "v" + n.toString().padStart(10, '0')
    private fun video(n: Int, title: String = "Song $n", duration: Long = 200) =
        VideoItem(vid(n), title, "Artist", null, duration, null)
    private fun videos(range: IntRange) = range.map { video(it) }
    private fun ids(p: YouTubePlaylist) = p.items.map { it.id }

    /** Pages keyed by the cursor that reaches them; counts every request. */
    private class FakeSource(val pages: Map<Any, PlaylistPage>) {
        val requests = ArrayList<Any>()
        suspend fun next(cursor: Any): PlaylistPage {
            requests += cursor
            return pages[cursor] ?: throw java.io.IOException("no page $cursor")
        }
    }

    @Test fun readsEveryPageInOrderSkippingRepeatsAndUnavailable() = runTest {
        val first = PlaylistPage("  Mixtape ", videos(1..3), next = "p2")
        val src = FakeSource(mapOf(
            "p2" to PlaylistPage(null, listOf(video(3), video(4), video(99, "[Private video]", -1), video(5)), unavailable = 2, next = "p3"),
            "p3" to PlaylistPage(null, listOf(video(6), video(1), VideoItem("not-an-id", "x", "", null, 10, null), video(98, "[Deleted video]", 0))),
        ))
        val p = YouTubePlaylists.collect(first) { src.next(it) }
        assertEquals("Mixtape", p.name)
        assertEquals((1..6).map(::vid), ids(p))
        assertEquals(2 + 1 + 1 + 1, p.unavailable) // 2 reported by the backend, private, bad id, deleted
        assertFalse(p.truncated)
        assertEquals(listOf<Any>("p2", "p3"), src.requests)
    }

    @Test fun progressCountsOnlyTracksThatCanBeSaved() = runTest {
        val progress = mutableListOf<Int>()
        val first = PlaylistPage("Mix", listOf(video(1), video(2).copy(isLive = true)), next = 2)
        val playlist = YouTubePlaylists.collect(first, onProgress = { progress += it }) {
            PlaylistPage(null, listOf(video(1), video(3)))
        }
        assertEquals(listOf(1, 2), progress)
        assertEquals(listOf(vid(1), vid(3)), ids(playlist))
        assertEquals(1, playlist.unavailable)
    }

    @Test fun bracketedTitlesOnRealVideosAreKept() {
        assertFalse(YouTubePlaylists.isPlaceholder(video(1, "[Official Audio]", 215)))
        assertTrue(YouTubePlaylists.isPlaceholder(video(1, "[Vidéo privée]", -1)))
        assertFalse(YouTubePlaylists.isPlaceholder(video(1, "Song", -1)))
    }

    @Test fun emptyPlaylistIsNotAnError() = runTest {
        val p = YouTubePlaylists.collect(PlaylistPage(null, emptyList())) { error("no next page") }
        assertEquals("YouTube playlist", p.name)
        assertTrue(p.items.isEmpty())
        assertEquals(0, p.unavailable)
        assertFalse(p.truncated)
    }

    @Test fun onlyUnavailableEntries() = runTest {
        val p = YouTubePlaylists.collect(PlaylistPage("Gone", listOf(video(1, "[Deleted video]", -1)), unavailable = 3)) { error("no next page") }
        assertTrue(p.items.isEmpty())
        assertEquals(4, p.unavailable)
        assertFalse(p.truncated)
    }

    @Test fun cursorPointingBackStopsTheLoop() = runTest {
        val src = FakeSource(mapOf(
            "p2" to PlaylistPage(null, videos(4..6), next = "p3"),
            "p3" to PlaylistPage(null, videos(7..9), next = "p2"),
        ))
        val p = YouTubePlaylists.collect(PlaylistPage("L", videos(1..3), next = "p2")) { src.next(it) }
        assertEquals((1..9).map(::vid), ids(p))
        assertTrue(p.truncated)
        assertEquals(listOf<Any>("p2", "p3"), src.requests)
    }

    @Test fun pagesThatAddNothingStopTheLoop() = runTest {
        var n = 0
        val p = YouTubePlaylists.collect(PlaylistPage("L", videos(1..3), next = 0)) { cursor ->
            n++
            PlaylistPage(null, videos(1..3), next = (cursor as Int) + 1) // fresh cursor, same old videos
        }
        assertEquals(3, p.items.size)
        assertEquals(YouTubePlaylists.Limits().maxIdlePages, n)
        assertTrue(p.truncated)
    }

    @Test fun pagesOfOnlyUnavailableEntriesKeepGoing() = runTest {
        val src = FakeSource(mapOf(
            "p2" to PlaylistPage(null, emptyList(), unavailable = 100, next = "p3"),
            "p3" to PlaylistPage(null, emptyList(), unavailable = 100, next = "p4"),
            "p4" to PlaylistPage(null, videos(4..5)),
        ))
        val p = YouTubePlaylists.collect(PlaylistPage("L", videos(1..3), next = "p2")) { src.next(it) }
        assertEquals(5, p.items.size)
        assertEquals(200, p.unavailable)
    }

    @Test fun stopsAtTheItemLimit() = runTest {
        val limits = YouTubePlaylists.Limits(maxItems = 5)
        val src = FakeSource(mapOf("p2" to PlaylistPage(null, videos(4..6), next = "p3")))
        val p = YouTubePlaylists.collect(PlaylistPage("L", videos(1..3), next = "p2"), limits) { src.next(it) }
        assertEquals((1..5).map(::vid), ids(p))
        assertTrue(p.truncated)
        assertEquals(listOf<Any>("p2"), src.requests) // p3 never requested
    }

    @Test fun exactlyFullListWithNoMorePagesIsComplete() = runTest {
        val p = YouTubePlaylists.collect(PlaylistPage("L", videos(1..5)), YouTubePlaylists.Limits(maxItems = 5)) { error("no next page") }
        assertEquals(5, p.items.size)
        assertFalse(p.truncated)
    }

    @Test fun mixesAreCutShort() = runTest {
        val limits = YouTubePlaylists.Limits(maxMixItems = 4)
        var page = 0
        val p = YouTubePlaylists.collect(PlaylistPage("Mix", videos(1..3), next = 1, endless = true), limits) {
            page++
            PlaylistPage(null, videos(page * 10..page * 10 + 2), next = page + 1, endless = true)
        }
        assertEquals(4, p.items.size)
        assertTrue(p.truncated)
        assertEquals(1, page)
    }

    @Test fun stopsAtThePageLimit() = runTest {
        var n = 0
        val p = YouTubePlaylists.collect(PlaylistPage("L", videos(1..1), next = 1), YouTubePlaylists.Limits(maxPages = 3)) {
            n++
            PlaylistPage(null, listOf(video(100 + n)), next = n + 1)
        }
        assertEquals(3, p.items.size)
        assertEquals(2, n)
        assertTrue(p.truncated)
    }

    @Test fun stopsWhenTheTimeBudgetIsSpent() = runTest {
        var clock = 0L
        var n = 0
        val p = YouTubePlaylists.collect(
            PlaylistPage("L", videos(1..1), next = 1),
            YouTubePlaylists.Limits(budgetMs = 10_000),
            now = { clock },
        ) {
            n++
            clock += 4_000
            PlaylistPage(null, listOf(video(100 + n)), next = n + 1)
        }
        assertEquals(3, n) // 4s, 8s, 12s: the fourth request would start past the budget
        assertEquals(4, p.items.size)
        assertTrue(p.truncated)
    }

    @Test fun failedPageIsRetriedOnce() = runTest {
        var tries = 0
        val p = YouTubePlaylists.collect(PlaylistPage("L", videos(1..2), next = "p2")) {
            if (++tries == 1) throw java.io.IOException("reset")
            PlaylistPage(null, videos(3..4))
        }
        assertEquals(2, tries)
        assertEquals(4, p.items.size)
        assertFalse(p.truncated)
    }

    @Test fun pageThatKeepsFailingGivesWhatWasRead() = runTest {
        var tries = 0
        val p = YouTubePlaylists.collect(PlaylistPage("L", videos(1..2), next = "p2")) {
            tries++
            throw java.io.IOException("HTTP 500")
        }
        assertEquals(1 + YouTubePlaylists.Limits().retries, tries)
        assertEquals(2, p.items.size)
        assertTrue(p.truncated)
    }

    @Test fun pageThatHangsTimesOutAndGivesWhatWasRead() = runTest {
        var tries = 0
        val p = YouTubePlaylists.collect(PlaylistPage("L", videos(1..2), next = "p2"), YouTubePlaylists.Limits(pageTimeoutMs = 1_000)) {
            tries++
            awaitCancellation()
        }
        assertEquals(2, tries)
        assertEquals(2, p.items.size)
        assertTrue(p.truncated)
    }

    @Test fun cancellingTheCallerIsNotSwallowed() = runTest {
        var tries = 0
        var result: YouTubePlaylist? = null
        var cancelled = false
        val job = launch {
            try {
                result = YouTubePlaylists.collect(PlaylistPage("L", videos(1..2), next = "p2")) {
                    tries++
                    delay(5_000)
                    PlaylistPage(null, videos(3..4))
                }
            } catch (e: CancellationException) {
                cancelled = true
                throw e
            }
        }
        advanceTimeBy(1_000)
        runCurrent()
        job.cancel()
        job.join()
        assertTrue(cancelled)
        assertNull(result)
        assertEquals(1, tries) // not retried after the caller gave up
    }

    @Test fun normalizesIds() {
        assertEquals("PLrAXtmErZgOeiKm4sgNOknGvNjby9efdf", YouTubePlaylists.normalizeId(" PLrAXtmErZgOeiKm4sgNOknGvNjby9efdf "))
        assertEquals("PLrAXtmErZgOeiKm4sgNOknGvNjby9efdf", YouTubePlaylists.normalizeId("VLPLrAXtmErZgOeiKm4sgNOknGvNjby9efdf"))
        assertEquals("OLAK5uy_kXmSn9QXkzOw0dRb-0bBzKhGmZmzE0e7Q", YouTubePlaylists.normalizeId("OLAK5uy_kXmSn9QXkzOw0dRb-0bBzKhGmZmzE0e7Q"))
        assertEquals("RDCLAK5uy_kmPRjHDECIcuVwnKsx2Ng7fyNgFKWNJFs", YouTubePlaylists.normalizeId("RDCLAK5uy_kmPRjHDECIcuVwnKsx2Ng7fyNgFKWNJFs"))
        listOf("WL", "LL", "LM").forEach { assertThrows(PlaylistUnavailableException::class.java) { YouTubePlaylists.normalizeId(it) } }
        listOf("", "PL", "PL abc def ghi", "https://www.youtube.com/playlist?list=PLx").forEach {
            assertThrows(IllegalArgumentException::class.java) { YouTubePlaylists.normalizeId(it) }
        }
    }
}
