package dev.ytlisten.ui.search

import androidx.lifecycle.viewModelScope
import dev.ytlisten.core.ChannelItem
import dev.ytlisten.core.LibraryRepository
import dev.ytlisten.core.Page
import dev.ytlisten.core.SearchFilter
import dev.ytlisten.core.SearchItem
import dev.ytlisten.core.SearchRepository
import dev.ytlisten.core.VideoItem
import dev.ytlisten.ui.common.AppViewModel
import dev.ytlisten.ui.common.UiDeps
import dev.ytlisten.ui.preview.FakeContainer
import java.io.IOException
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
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
class SearchViewModelTest {
    private lateinit var app: AppViewModel
    private lateinit var model: SearchViewModel
    private lateinit var library: LibraryRepository
    private val membershipReady = CompletableDeferred<Unit>()
    private var lookup: suspend (String, SearchFilter, Any?) -> Page<SearchItem> = { _, _, _ ->
        error("Unexpected search request")
    }
    private var suggest: suspend (String) -> List<String> = { error("Unexpected suggestion request") }

    @Before fun setup() {
        Dispatchers.setMain(StandardTestDispatcher())
        val base = FakeContainer.create(empty = true)
        val search = object : SearchRepository by base.search {
            override suspend fun search(query: String, filter: SearchFilter, page: Any?) = lookup(query, filter, page)
            override suspend fun suggestions(query: String) = suggest(query)
        }
        library = base.library
        val delayedLibrary = object : LibraryRepository by library {
            override fun channels() = flow {
                membershipReady.await()
                emitAll(library.channels())
            }
        }
        val deps = UiDeps(base.settings, search, delayedLibrary, base.player)
        app = AppViewModel(deps)
        model = SearchViewModel(deps, app)
    }

    @After fun teardown() {
        model.viewModelScope.cancel()
        app.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test fun anXUsernameOpensAnAccountWithoutSearchingYouTube() = runTest {
        backgroundScope.launch { model.recents.collect {} }
        model.selectX()
        model.onQueryChange("@NASA")
        advanceTimeBy(500) // asking for suggestions would fail the test
        assertEquals("x-nasa", model.xAccount(model.query))
        assertEquals("x-nasa", model.xAccount("https://x.com/NASA/media"))
        assertNull(model.xAccount("two words"))
        assertNull(model.xAccount("https://youtu.be/dQw4w9WgXcQ"))
        runCurrent()
        assertEquals("x.com/NASA", model.recents.value?.first())
        assertNull(model.submitted)
    }

    @Test fun switchingToXKeepsWhatIsTypedAndDropsTheResults() = runTest {
        lookup = { _, _, _ -> Page(emptyList(), null) }
        suggest = { listOf("$it launch") }
        model.submit("nasa")
        runCurrent()
        model.selectX()
        assertTrue(model.onX)
        assertEquals("nasa", model.query)
        assertNull(model.submitted)

        model.selectFilter(SearchFilter.VIDEOS)
        advanceTimeBy(221)
        assertFalse(model.onX)
        assertEquals("nasa", model.query)
        assertEquals(SearchFilter.VIDEOS, model.filter)
        assertEquals(listOf("nasa launch"), model.suggestions)
    }

    @Test fun removingARecentOnlyDeletesTheExactStoredQuery() = runTest {
        library.addRecentSearch("header")
        library.addRecentSearch("Header")
        library.addRecentSearch("header mix")
        backgroundScope.launch { model.recents.collect {} }
        runCurrent()
        assertEquals(listOf("header mix", "Header", "header"), model.recents.value)

        val requests = mutableListOf<String>()
        lookup = { query, _, _ ->
            requests += query
            Page(emptyList(), null)
        }
        suggest = { query ->
            requests += query
            emptyList()
        }

        model.removeRecent(" header ")
        runCurrent()
        assertEquals(listOf("header mix", "Header", "header"), model.recents.value)

        model.removeRecent("header")
        model.removeRecent("header")
        advanceTimeBy(221)
        assertEquals(listOf("header mix", "Header"), model.recents.value)
        assertEquals("", model.query)
        assertNull(model.submitted)
        assertTrue(requests.isEmpty())

        model.clearRecents()
        runCurrent()
        assertEquals(emptyList<String>(), model.recents.value)
    }

    @Test fun channelSaveWaitsForMembershipAndSavesOnlyUnsavedResults() = runTest {
        val savedChannel = ChannelItem("saved", "Saved channel", null)
        val newChannel = ChannelItem("new", "New channel", null)
        library.saveChannel(savedChannel, autoDownload = true)
        val original = library.channels().first().single()
        backgroundScope.launch { model.savedChannelIds.collect {} }
        runCurrent()
        assertNull(model.savedChannelIds.value)

        model.saveChannel(savedChannel)
        model.saveChannel(newChannel)
        runCurrent()
        assertEquals(listOf(original), library.channels().first())
        assertNull(app.toasts.current)

        membershipReady.complete(Unit)
        runCurrent()
        assertEquals(setOf(savedChannel.id), model.savedChannelIds.value)
        model.saveChannel(savedChannel)
        runCurrent()
        assertNull(app.toasts.current)

        model.saveChannel(newChannel)
        runCurrent()
        assertEquals(setOf(savedChannel.id, newChannel.id), model.savedChannelIds.value)
        assertEquals(original, library.channels().first().first { it.id == savedChannel.id })
    }

    @Test fun editsClearSuggestionsAndLateResponsesCannotReappear() = runTest {
        val requests = mutableListOf<String>()
        lateinit var slow: Continuation<List<String>>
        suggest = { text ->
            requests += text
            when (text) {
                "beat" -> listOf("beat tape", "beat tape", "Beat tape")
                "bea" -> suspendCoroutine { slow = it }
                else -> listOf("$text mix")
            }
        }

        model.onQueryChange("beat")
        advanceTimeBy(221)
        assertEquals(listOf("beat tape", "Beat tape"), model.suggestions)

        model.onQueryChange("bea")
        assertTrue(model.suggestions.isEmpty())
        advanceTimeBy(221)
        model.onQueryChange("jazz")
        slow.resume(listOf("beat classics"))
        runCurrent()
        assertTrue(model.suggestions.isEmpty())
        advanceTimeBy(221)
        assertEquals(listOf("jazz mix"), model.suggestions)

        model.onQueryChange("jazz ")
        advanceTimeBy(221)
        assertEquals(listOf("beat", "bea", "jazz"), requests)
        assertEquals(listOf("jazz mix"), model.suggestions)

        model.onQueryChange("https://youtu.be/dQw4w9WgXcQ")
        assertTrue(model.suggestions.isEmpty())
        advanceTimeBy(221)
        assertEquals(listOf("beat", "bea", "jazz"), requests)
    }

    @Test fun changingFilterAndClearingRejectLateFirstPages() = runTest {
        lateinit var oldSearch: Continuation<Page<SearchItem>>
        lateinit var retry: Continuation<Page<SearchItem>>
        val requests = mutableListOf<Pair<String, SearchFilter>>()
        val videos = Page(listOf(video("video")), "video-page")
        lookup = { query, filter, _ ->
            requests += query to filter
            when (requests.size) {
                1 -> suspendCoroutine { oldSearch = it }
                2 -> videos
                3 -> throw IOException()
                4 -> suspendCoroutine { retry = it }
                else -> error("Unexpected search request")
            }
        }

        model.onQueryChange(" background beats ")
        model.submit()
        runCurrent()
        model.selectFilter(SearchFilter.VIDEOS)
        runCurrent()
        oldSearch.resumeWithException(IOException())
        runCurrent()
        assertEquals(videos.items, model.results.items)
        assertNull(model.results.error)

        model.submit("jazz")
        runCurrent()
        assertNotNull(model.results.error)
        model.retrySearch()
        model.retrySearch()
        runCurrent()
        assertTrue(model.results.loading)
        model.onQueryChange(" ")
        retry.resume(videos)
        advanceTimeBy(221)
        assertEquals(SearchResults(), model.results)
        assertNull(model.submitted)
        assertEquals(
            listOf("background beats" to SearchFilter.ALL, "background beats" to SearchFilter.VIDEOS,
                "jazz" to SearchFilter.VIDEOS, "jazz" to SearchFilter.VIDEOS),
            requests,
        )
    }

    @Test fun editingCancelsPaginationAndRevertingRestoresTheLoadedPage() = runTest {
        lateinit var oldPage: Continuation<Page<SearchItem>>
        var moreCalls = 0
        val first = video("first")
        val second = video("second")
        lookup = { _, _, token ->
            when {
                token == null -> Page(listOf(first), "next")
                ++moreCalls == 1 -> suspendCoroutine { oldPage = it }
                else -> Page(listOf(second), null)
            }
        }

        model.submit("beats")
        runCurrent()
        model.loadMore()
        runCurrent()
        assertTrue(model.results.loadingMore)
        model.onQueryChange("jazz")
        assertFalse(model.results.loadingMore)
        model.loadMore()
        runCurrent()
        assertEquals(1, moreCalls)

        model.revertQuery()
        oldPage.resume(Page(listOf(video("cancelled")), "obsolete"))
        runCurrent()
        assertEquals("beats", model.query)
        assertEquals(SearchResults(listOf(first), "next"), model.results)
        model.loadMore()
        advanceTimeBy(221)
        assertEquals(SearchResults(listOf(first, second)), model.results)
    }

    @Test fun duplicatePagesAdvanceAndRetryUsesTheFailedCursor() = runTest {
        val first = video("same-id")
        val channel = SearchItem.Channel(ChannelItem("same-id", "Channel", null))
        val second = video("second")
        val requests = mutableListOf<Any?>()
        var fail = true
        lookup = { _, _, token ->
            requests += token
            when (token) {
                null -> Page(listOf(first, first, channel), "overlap")
                "overlap" -> Page(listOf(first, channel), "empty")
                "empty" -> Page(emptyList(), "failed")
                "failed" -> if (fail) throw IOException() else Page(listOf(first, second, second), "overlap")
                else -> error("Unexpected cursor")
            }
        }

        model.submit("beats")
        runCurrent()
        model.loadMore()
        runCurrent()
        assertEquals(listOf(first, channel), model.results.items)
        assertEquals("failed", model.results.nextPage)
        assertFalse(model.results.loadingMore)
        assertNotNull(model.results.moreError)
        model.loadMore()
        runCurrent()
        assertEquals(listOf(null, "overlap", "empty", "failed"), requests)

        fail = false
        model.loadMore(manual = true)
        model.loadMore(manual = true)
        runCurrent()
        assertEquals(listOf(null, "overlap", "empty", "failed", "failed"), requests)
        assertEquals(SearchResults(listOf(first, channel, second)), model.results)
    }

    @Test fun emptyPagesPauseAutomaticPagingAndKeepTheirContinuation() = runTest {
        val requests = mutableListOf<Any?>()
        val found = video("found")
        lookup = { _, _, token ->
            requests += token
            when (token) {
                null -> Page(emptyList(), 1)
                4 -> Page(listOf(found), null)
                else -> Page(emptyList(), token as Int + 1)
            }
        }

        model.submit("beats")
        runCurrent()
        model.loadMore()
        runCurrent()
        assertTrue(model.results.pagingPaused)
        assertEquals(4, model.results.nextPage)
        model.loadMore()
        runCurrent()
        assertEquals(listOf(null, 1, 2, 3), requests)

        model.loadMore(manual = true)
        runCurrent()
        assertEquals(SearchResults(listOf(found)), model.results)
    }

    private fun video(id: String): SearchItem = SearchItem.Video(VideoItem(id, id, "Artist", null, 180, null))
}
