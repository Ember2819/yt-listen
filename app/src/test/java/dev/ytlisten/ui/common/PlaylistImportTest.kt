package dev.ytlisten.ui.common

import androidx.lifecycle.viewModelScope
import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.SearchRepository
import dev.ytlisten.core.VideoItem
import dev.ytlisten.core.YouTubePlaylist
import dev.ytlisten.extract.PlaylistUnavailableException
import dev.ytlisten.ui.preview.FakeContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaylistImportTest {
    private val id = "PLBCF2DAC6FFB574DE"
    private val url = "https://www.youtube.com/playlist?list=$id"
    private val videos = listOf("dQw4w9WgXcQ", "abcdefghijk").map { VideoItem(it, it, "Artist", null, 180, null) }
    private lateinit var deps: UiDeps
    private lateinit var app: AppViewModel
    private var online = true
    private val requests = mutableListOf<String>()
    private var lookup: suspend ((Int) -> Unit) -> YouTubePlaylist = {
        YouTubePlaylist("Sample", videos, unavailable = 2, truncated = true)
    }

    @Before fun setup() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val base = FakeContainer.create(empty = true)
        val search = object : SearchRepository by base.search {
            override suspend fun youtubePlaylist(id: String, onProgress: (Int) -> Unit): YouTubePlaylist {
                requests += id
                return lookup(onProgress)
            }
        }
        deps = UiDeps(base.settings, search, base.library, base.player, hasNetwork = { online })
        app = AppViewModel(deps, StandardTestDispatcher())
    }

    @After fun teardown() {
        if (::app.isInitialized) app.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test fun previewIsReadOnlyAndSavingPreservesOrderWithoutSchedulingDownloads() = runTest {
        app.openLink("Listen to this playlist $url")
        val preview = app.linkState.value as LinkState.FoundCollection
        assertTrue(preview.youtubePlaylist)
        assertTrue(preview.note.orEmpty().contains("2 unavailable"))
        assertTrue(preview.note.orEmpty().contains("first 2"))
        assertTrue(deps.library.playlists().first().isEmpty())
        assertTrue(deps.library.tracks().first().isEmpty())
        var opened: Long? = null
        app.saveCollection(preview.name, preview.items, download = false) { opened = it }
        val playlist = deps.library.playlists().first().single()
        assertEquals(opened, playlist.id)
        assertEquals("Sample", playlist.name)
        assertEquals(videos.map { it.id }, playlist.trackIds)
        assertEquals(2, deps.library.tracks().first().count { it.downloadState == DownloadState.STREAMING })
        assertFalse(app.wantsNotifications.value)
    }

    @Test fun exactRepeatReopensThePlaylistButADifferentOrderIsPreserved() = runTest {
        val opened = mutableListOf<Long>()
        for (items in listOf(videos, videos, videos.reversed())) {
            app.saveCollection("Sample", items, download = false) { opened += it }
        }
        assertEquals(3, opened.size)
        assertEquals(opened[0], opened[1])
        assertTrue(opened[0] != opened[2])
        assertEquals(2, deps.library.playlists().first().size)
        assertEquals(2, deps.library.tracks().first().size)
    }

    @Test fun watchLinkOffersAChoiceAndPersonalListDoesNotBlockTheVideo() {
        val watch = "https://www.youtube.com/watch?v=${videos.first().id}&list="
        app.openLink(watch + id)
        assertEquals(LinkState.VideoOrPlaylist(videos.first().id, id), app.linkState.value)
        assertTrue(requests.isEmpty())
        app.openPlaylistLink(id)
        assertEquals(listOf(id), requests)
        app.openLink(watch + "WL")
        assertTrue(app.linkState.value is LinkState.Found)
        assertEquals(listOf(id), requests)
    }

    @Test fun dismissedPageCannotReopenTheSheet() {
        lateinit var progress: (Int) -> Unit
        lookup = {
            progress = it
            it(101)
            awaitCancellation()
        }
        app.openLink(url)
        assertTrue((app.linkState.value as LinkState.Resolving).text.contains("101"))
        app.dismissLink()
        progress(202)
        assertEquals(LinkState.Idle, app.linkState.value)
    }

    @Test fun privatePlaylistDoesNotOfferAFutileRetry() {
        lookup = { throw PlaylistUnavailableException("private") }
        app.openLink(url)
        val failure = app.linkState.value as LinkState.Failed
        assertFalse(failure.canRetry)
        assertTrue(failure.message.contains("private"))
    }

    @Test fun savingOneHiddenTrackDoesNotUndoOtherPendingRemovals() = runTest {
        app.saveCollection("First", videos, download = false) {}
        app.removeTracks(deps.library.tracks().first())
        app.saveCollection("Second", videos.take(1), download = false) {}
        assertEquals(setOf(videos.last().id), app.hidden.value)
        advanceTimeBy(5_001)
        assertEquals(videos.first().id, deps.library.tracks().first().single().id)
        assertTrue(app.hidden.value.isEmpty())
    }

    @Test fun mixedPlaylistStreamsInOrderAndFiltersToDownloadsWhenOffline() = runTest {
        val stream = videos.first().asStreamTrack().copy(downloadState = DownloadState.STREAMING)
        val local = videos.last().asStreamTrack().copy(downloadState = DownloadState.DONE, localPath = "/preview/local.m4a")
        val missing = stream.copy(id = "01234567890", downloadState = DownloadState.DONE)
        val queued = stream.copy(id = "23456789012", downloadState = DownloadState.QUEUED)
        val tracks = listOf(stream, local, missing, queued)
        app.playAll(tracks)
        assertEquals(tracks, deps.player.state.value.queue)
        online = false
        app.playAll(tracks)
        runCurrent()
        assertEquals(listOf(local), deps.player.state.value.queue)
    }
}
