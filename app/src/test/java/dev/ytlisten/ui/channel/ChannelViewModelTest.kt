package dev.ytlisten.ui.channel

import androidx.lifecycle.viewModelScope
import dev.ytlisten.core.ChannelDetails
import dev.ytlisten.core.ChannelItem
import dev.ytlisten.core.LibraryRepository
import dev.ytlisten.core.Page
import dev.ytlisten.core.SavedChannel
import dev.ytlisten.core.SearchRepository
import dev.ytlisten.core.VideoItem
import dev.ytlisten.ui.common.AppViewModel
import dev.ytlisten.ui.common.UiDeps
import dev.ytlisten.ui.preview.FakeContainer
import dev.ytlisten.ui.preview.FakeLibraryRepository
import java.io.IOException
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChannelViewModelTest {
    private data class Cursor(val value: String)

    private val resolvedChannel = ChannelItem("resolved-channel", "Channel", null)
    private val first = video("first")
    private val second = video("second")
    private val third = video("third")
    private lateinit var app: AppViewModel
    private lateinit var model: ChannelViewModel

    @Before fun setup() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After fun teardown() {
        if (::model.isInitialized) model.viewModelScope.cancel()
        if (::app.isInitialized) app.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test fun staleSavePreservesTheChannelAndExplicitActionsStillWork() = runTest {
        val original = SavedChannel(resolvedChannel.id, "Original name", "original-avatar", 123L, autoDownload = true)
        val storage = FakeLibraryRepository(emptyList(), listOf(original), simulate = false)
        val observed = MutableStateFlow<List<SavedChannel>?>(null)
        val library = object : LibraryRepository by storage {
            override fun channels() = observed.filterNotNull()
        }
        createModel(firstPage = { details(emptyList(), null) }, library = library) { error("Unexpected page request") }
        backgroundScope.launch { model.savedChannels.collect {} }
        runCurrent()
        assertEquals(resolvedChannel, model.details?.channel)
        assertNull(model.savedChannels.value)

        model.setSaved(shouldSave = true)
        model.setSaved(shouldSave = false)
        model.setAutoAdd(false)
        runCurrent()
        assertEquals(listOf(original), storage.channels().first())
        assertNull(app.toasts.current)

        // The last observation can still say unsaved when a Save reaches the repository.
        observed.value = emptyList()
        runCurrent()
        model.setSaved(shouldSave = true)
        runCurrent()
        assertEquals(listOf(original), storage.channels().first())

        observed.value = listOf(original)
        runCurrent()
        model.setSaved(shouldSave = true)
        model.setAutoAdd(false)
        runCurrent()
        assertEquals(listOf(original.copy(autoDownload = false)), storage.channels().first())

        model.setAutoAdd(true)
        runCurrent()
        assertEquals(listOf(original), storage.channels().first())

        model.setSaved(shouldSave = false)
        runCurrent()
        assertTrue(storage.channels().first().isEmpty())
        val undo = checkNotNull(app.toasts.current)
        assertEquals("Undo", undo.message.action?.label)
        app.toasts.activate(undo) {}
        runCurrent()
        assertTrue(storage.channels().first().single().autoDownload)
    }

    @Test fun duplicateAndEmptyPagesAdvanceAndCyclesKeepTheLastVideos() = runTest {
        val requests = mutableListOf<Any?>()
        val overlap = Cursor("overlap")
        createModel(firstPage = { details(listOf(first, first), overlap) }) { token ->
            requests += token
            when (token) {
                overlap -> Page(listOf(first.copy(title = "Duplicate")), "empty")
                "empty" -> Page(emptyList(), "new")
                "new" -> Page(listOf(first, second, second), "last")
                "last" -> Page(listOf(third), overlap.copy())
                else -> error("Unexpected token $token")
            }
        }
        runCurrent()
        assertEquals(listOf(first), model.videos)
        model.startSelecting(first.id)
        model.toggle("unloaded")

        model.loadMore()
        model.loadMore()
        runCurrent()
        assertEquals(listOf(overlap, "empty", "new"), requests)
        assertEquals(listOf(first, second), model.videos)
        assertEquals(setOf(first.id), model.selection)
        assertEquals("last", model.nextPage)
        model.toggleAll()
        assertEquals(setOf(first.id, second.id), model.selection)

        model.loadMore()
        runCurrent()
        assertEquals(listOf(overlap, "empty", "new", "last"), requests)
        assertEquals(listOf(first, second, third), model.videos)
        assertNull(model.nextPage)
        assertFalse(model.pagingPaused)
        assertFalse(model.loadingMore)
    }

    @Test fun emptyFirstPageCanPauseAndResumeAtItsAdvancingToken() = runTest {
        val requests = mutableListOf<Any?>()
        createModel(firstPage = { details(emptyList(), 1) }) { token ->
            requests += token
            when (token) {
                1, 2, 3 -> Page(emptyList(), (token as Int) + 1)
                4 -> Page(listOf(first), 4)
                else -> error("Unexpected token $token")
            }
        }
        runCurrent()
        model.loadMore()
        runCurrent()
        assertTrue(model.videos.isEmpty())
        assertTrue(model.pagingPaused)
        assertFalse(model.loadingMore)
        assertEquals(4, model.nextPage)

        model.loadMore()
        runCurrent()
        assertEquals(listOf(1, 2, 3), requests)
        model.loadMore(retry = true)
        runCurrent()
        assertEquals(listOf(1, 2, 3, 4), requests)
        assertEquals(listOf(first), model.videos)
        assertNull(model.nextPage)
        assertFalse(model.pagingPaused)
    }

    @Test fun retryRequestsOnlyTheFailedPageAndRemainsManualUntilItSucceeds() = runTest {
        val requests = mutableListOf<Any?>()
        var fail = true
        createModel(firstPage = { details(listOf(first), "overlap") }) { token ->
            requests += token
            when (token) {
                "overlap" -> Page(listOf(first), "failed")
                "failed" -> if (fail) throw IOException() else Page(listOf(second), null)
                else -> error("Unexpected token $token")
            }
        }
        runCurrent()
        model.loadMore()
        runCurrent()
        assertEquals("failed", model.nextPage)
        assertNotNull(model.moreError)
        assertFalse(model.loadingMore)
        model.loadMore()
        runCurrent()
        assertEquals(listOf("overlap", "failed"), requests)

        fail = false
        model.loadMore(retry = true)
        model.loadMore(retry = true)
        runCurrent()
        assertEquals(listOf("overlap", "failed", "failed"), requests)
        assertEquals(listOf(first, second), model.videos)
        assertNull(model.nextPage)
        assertNull(model.moreError)
        assertFalse(model.loadingMore)
    }

    @Test fun reloadDiscardsStaleFailuresAndResetsTokensAndSelections() = runTest {
        lateinit var oldPage: Continuation<Page<VideoItem>>
        lateinit var oldLoad: Continuation<ChannelDetails>
        lateinit var newPage: Continuation<Page<VideoItem>>
        var loads = 0
        val requests = mutableListOf<Any?>()
        createModel(firstPage = {
            when (++loads) {
                1 -> details(listOf(first, second), "overlap")
                2 -> suspendCoroutine { oldLoad = it }
                3 -> details(listOf(second), "overlap")
                4 -> details(emptyList(), null)
                else -> error("Unexpected channel load")
            }
        }) { token ->
            requests += token
            when (requests.size) {
                1 -> Page(emptyList(), "pending")
                2 -> suspendCoroutine { oldPage = it }
                3 -> Page(emptyList(), "pending")
                4 -> suspendCoroutine { newPage = it }
                else -> error("Unexpected token $token")
            }
        }
        runCurrent()
        model.startSelecting("unloaded")
        assertTrue(model.selection.isEmpty())
        model.toggleAll()
        model.loadMore()
        runCurrent()
        assertTrue(model.loadingMore)
        model.load()
        model.loadMore()
        runCurrent()
        assertTrue(model.loading)
        assertFalse(model.loadingMore)
        assertEquals(listOf("overlap", "pending"), requests)

        model.load()
        runCurrent()
        assertEquals(listOf(second), model.videos)
        assertEquals(setOf(second.id), model.selection)
        assertTrue(model.selecting)
        model.loadMore()
        runCurrent()
        oldLoad.resumeWithException(IOException())
        oldPage.resumeWithException(IOException())
        runCurrent()
        assertNull(model.error)
        assertNull(model.moreError)
        assertTrue(model.loadingMore)
        assertEquals("pending", model.nextPage)

        newPage.resume(Page(listOf(third), "overlap"))
        runCurrent()
        assertEquals(listOf("overlap", "pending", "overlap", "pending"), requests)
        assertEquals(listOf(second, third), model.videos)
        assertNull(model.nextPage)
        assertFalse(model.loadingMore)

        model.load()
        runCurrent()
        assertTrue(model.videos.isEmpty())
        assertTrue(model.selection.isEmpty())
        assertFalse(model.selecting)
    }

    @Test fun filteringAnXAccountPausesWhenPagesHaveNothingOfThatKind() = runTest {
        val clip = video("x.v.1.1")
        val live = video("x.b.live01")
        val requests = mutableListOf<Any?>()
        createModel(firstPage = { details(listOf(clip, live), 1) }, id = "x-account") { token ->
            requests += token
            val n = token as Int
            Page(listOf(video(if (n == 5) "x.b.live05" else "x.v.9.$n")), if (n < 6) n + 1 else null)
        }
        runCurrent()
        model.startSelecting(clip.id)
        model.selectKind(UploadKind.LIVESTREAMS)
        assertEquals(listOf(live), model.shown)
        assertFalse(model.selecting)
        assertTrue(model.selection.isEmpty())
        model.toggleAll()
        assertEquals(setOf(live.id), model.selection)

        repeat(5) { model.loadMore(); runCurrent() }
        assertEquals(listOf<Any?>(1, 2, 3), requests)
        assertTrue(model.pagingPaused)
        assertEquals(5, model.videos.size)

        // Asking for more goes on from there, and finding one lifts the pause.
        model.loadMore(retry = true); runCurrent()
        assertFalse(model.pagingPaused)
        model.loadMore(); runCurrent()
        assertEquals(listOf(live.id, "x.b.live05"), model.shown.map { it.id })
        assertFalse(model.pagingPaused)

        model.selectKind(UploadKind.VIDEOS)
        assertEquals(5, model.shown.size)
        model.selectKind(UploadKind.ALL)
        assertEquals(model.videos, model.shown)
    }

    @Test fun aYouTubeChannelsLivestreamsAreAListOfTheirOwn() = runTest {
        val onAir = video("onair").copy(isLive = true, durationSec = -1)
        val requests = mutableListOf<Any?>()
        var fail = true
        createModel(
            firstPage = { details(listOf(first), "more videos") },
            livestreams = { page ->
                requests += page
                when {
                    fail -> throw IOException()
                    page == null -> Page(listOf(onAir, second), "older")
                    else -> Page(listOf(third), null)
                }
            },
        ) { Page(listOf(video("fourth")), null) }
        runCurrent()
        assertEquals(listOf(UploadKind.VIDEOS, UploadKind.LIVESTREAMS), model.kinds)
        assertEquals(listOf(first), model.shown)
        assertTrue(requests.isEmpty())

        // Opened, its first page is still to come, and a failure can be retried.
        model.selectKind(UploadKind.LIVESTREAMS)
        assertTrue(model.shown.isEmpty())
        assertNotNull(model.nextPage)
        model.loadMore(); runCurrent()
        assertNotNull(model.moreError)
        fail = false
        model.loadMore(retry = true); runCurrent()
        assertEquals(listOf(onAir, second), model.shown)
        assertEquals("older", model.nextPage)

        // What is still on can't be saved, so it isn't selected with the rest.
        model.startSelecting(onAir.id)
        assertTrue(model.selection.isEmpty())
        model.toggle(onAir.id)
        model.toggleAll()
        assertEquals(setOf(second.id), model.selection)

        // Each list keeps its own place.
        model.selectKind(UploadKind.VIDEOS)
        assertEquals(listOf(first), model.shown)
        assertEquals("more videos", model.nextPage)
        model.loadMore(); runCurrent()
        assertEquals(listOf(first.id, "fourth"), model.shown.map { it.id })
        model.selectKind(UploadKind.LIVESTREAMS)
        model.loadMore(); runCurrent()
        assertEquals(listOf(onAir, second, third), model.shown)
        assertEquals(listOf(null, null, "older"), requests)
        assertNull(model.nextPage)
    }

    private fun createModel(
        firstPage: suspend () -> ChannelDetails,
        library: LibraryRepository? = null,
        id: String = "@handle",
        livestreams: suspend (Any?) -> Page<VideoItem> = { error("Unexpected livestreams request") },
        more: suspend (Any?) -> Page<VideoItem>,
    ) {
        val base = FakeContainer.create(empty = true)
        val search = object : SearchRepository by base.search {
            override suspend fun channel(channelIdOrUrl: String): ChannelDetails {
                assertEquals(id, channelIdOrUrl)
                return firstPage()
            }

            override suspend fun channelVideos(channelId: String, page: Any?): Page<VideoItem> {
                assertEquals(resolvedChannel.id, channelId)
                return more(page)
            }

            override suspend fun channelLivestreams(channelId: String, page: Any?): Page<VideoItem> {
                assertEquals(resolvedChannel.id, channelId)
                return livestreams(page)
            }
        }
        val deps = UiDeps(base.settings, search, library ?: base.library, base.player)
        app = AppViewModel(deps)
        model = ChannelViewModel(id, deps, app)
    }

    private fun details(items: List<VideoItem>, token: Any?) = ChannelDetails(resolvedChannel, null, Page(items, token))

    private fun video(id: String) = VideoItem(id, id, "Channel", resolvedChannel.id, 180, null)
}
