package dev.ytlisten.ui.server

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ytlisten.core.AlbumSort
import dev.ytlisten.core.NavidromeRepository
import dev.ytlisten.core.NavidromeServer
import dev.ytlisten.core.ServerAlbum
import dev.ytlisten.core.ServerArtist
import dev.ytlisten.core.ServerCollection
import dev.ytlisten.core.ServerPlaylist
import dev.ytlisten.core.ServerSearchResults
import dev.ytlisten.ui.common.AppViewModel
import dev.ytlisten.ui.common.ServerItem
import dev.ytlisten.ui.common.ServerItemKind
import dev.ytlisten.ui.common.UiDeps
import dev.ytlisten.ui.preview.FakeContainer
import dev.ytlisten.ui.preview.PreviewNavidrome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine

@OptIn(ExperimentalCoroutinesApi::class)
class ServerViewModelsTest {
    private val first = NavidromeServer("https://music.example", "one", "music.example")
    private val second = first.copy(user = "two")
    private val repository = FakeNavidrome(first)
    private val models = mutableListOf<ViewModel>()
    private lateinit var deps: UiDeps
    private lateinit var app: AppViewModel

    @Before fun setup() {
        Dispatchers.setMain(StandardTestDispatcher())
        val base = FakeContainer.create(empty = true)
        deps = UiDeps(base.settings, base.search, base.library, base.player, navidrome = repository)
        app = AppViewModel(deps).also { models += it }
    }

    @After fun teardown() {
        models.forEach { it.viewModelScope.cancel() }
        Dispatchers.resetMain()
    }

    @Test fun trimmedSearchDebouncesAndDropsLateResultsAfterAnEditOrClear() = runTest {
        val model = library()
        runCurrent()

        model.onQueryChange("M")
        advanceTimeBy(200)
        model.onQueryChange("Moon")
        advanceTimeBy(200)
        model.onQueryChange("  Moon ")
        advanceTimeBy(100)
        runCurrent()
        assertEquals(listOf("Moon"), repository.searches.map { it.key })

        model.onQueryChange("Sun")
        advanceTimeBy(300)
        runCurrent()
        val sun = searchResult("Sun")
        repository.searches[1].complete(sun)
        runCurrent()
        repository.searches[0].complete(searchResult("Moon"))
        runCurrent()
        assertEquals(Load.Ready(sun), model.results)

        model.onQueryChange("Stars")
        advanceTimeBy(300)
        runCurrent()
        model.onQueryChange("  ")
        repository.searches[2].fail("Old failure")
        runCurrent()
        assertEquals(Load.Ready(ServerSearchResults()), model.results)
        assertEquals(listOf("Moon", "Sun", "Stars"), repository.searches.map { it.key })
    }

    @Test fun failedSearchCanBeRetriedImmediatelyWithoutStartingDuplicates() = runTest {
        val model = library()
        runCurrent()
        model.onQueryChange("  Echo ")
        advanceTimeBy(300)
        runCurrent()
        repository.searches.single().fail("Try again")
        runCurrent()
        assertEquals(Load.Failed("Try again"), model.results)

        model.retrySearch()
        model.retrySearch()
        model.onQueryChange("Echo")
        runCurrent()
        assertEquals(listOf("Echo", "Echo"), repository.searches.map { it.key })
        val echo = searchResult("Echo")
        repository.searches.last().complete(echo)
        runCurrent()
        assertEquals(Load.Ready(echo), model.results)
    }

    @Test fun disconnectClearsLibraryAndReconnectsEvenWithTheSameAccount() = runTest {
        val model = library()
        runCurrent()
        model.selectSection(ServerSection.ARTISTS)
        model.onQueryChange("Echo")
        advanceTimeBy(300)
        runCurrent()
        val stale = repository.searches.single()
        val oldVersion = model.accountVersion

        repository.signedIn.value = null
        runCurrent()
        assertEquals(ServerStatus.None, model.status)
        assertEquals(Load.Loading, model.artists)
        assertEquals(Load.Ready(ServerSearchResults()), model.results)
        model.refresh()
        runCurrent()
        assertEquals(listOf(first), repository.artistAccounts)

        repository.signedIn.value = first
        runCurrent()
        assertEquals(ServerStatus.Connected(first), model.status)
        assertTrue(model.accountVersion > oldVersion)
        assertEquals(listOf(first, first), repository.artistAccounts)
        assertEquals(listOf(first, first), repository.searches.map { it.account })
        val fresh = searchResult("Fresh")
        repository.searches.last().complete(fresh)
        runCurrent()
        stale.complete(searchResult("Stale"))
        runCurrent()
        assertEquals(Load.Ready(fresh), model.results)
    }

    @Test fun switchingUsersOnTheSameServerReplacesListsAndSearch() = runTest {
        val model = library()
        runCurrent()
        model.selectSection(ServerSection.ARTISTS)
        runCurrent()
        model.selectSection(ServerSection.PLAYLISTS)
        model.onQueryChange("Echo")
        advanceTimeBy(300)
        runCurrent()
        repository.searches.single().complete(searchResult(first.user))
        runCurrent()

        repository.signedIn.value = second
        runCurrent()
        assertEquals(ServerStatus.Connected(second), model.status)
        assertEquals(Load.Loading, model.artists)
        assertEquals(Load.Ready(listOf(playlistEntry(second))), model.playlists)
        assertEquals(Load.Loading, model.results)
        assertEquals(listOf(first, second), repository.playlistAccounts)
        val fresh = searchResult(second.user)
        repository.searches.last().complete(fresh)
        model.selectSection(ServerSection.ARTISTS)
        runCurrent()
        assertEquals(Load.Ready(fresh), model.results)
        assertEquals(Load.Ready(listOf(artistEntry(second.user))), model.artists)
        assertEquals(listOf(first, second), repository.artistAccounts)
    }

    @Test fun detailRetriesCoalesceForAlbumsArtistsAndPlaylists() = runTest {
        for (kind in listOf(ServerItemKind.ALBUM, ServerItemKind.ARTIST, ServerItemKind.PLAYLIST)) {
            val item = ServerItem(kind, "same-id")
            val model = detail(item)
            runCurrent()
            model.load()
            runCurrent()
            val request = repository.details.last()
            assertEquals(item, request.key)
            request.fail("Timed out")
            runCurrent()
            assertEquals(Load.Failed("Timed out"), model.state)

            model.load()
            model.load()
            runCurrent()
            assertEquals(2, repository.details.count { it.key == item })
            val ready = collection(kind.name)
            repository.details.last().complete(ready)
            runCurrent()
            assertEquals(Load.Ready(ready), model.state)
        }
    }

    @Test fun switchingAccountsInvalidatesLoadedAndPendingDetailsWithTheSameId() = runTest {
        val playlist = ServerItem(ServerItemKind.PLAYLIST, "shared-id")
        val artist = ServerItem(ServerItemKind.ARTIST, "shared-id")
        val loaded = detail(playlist)
        val pending = detail(artist)
        runCurrent()
        repository.details.first { it.key == playlist }.complete(collection(first.user))
        runCurrent()
        assertEquals(Load.Ready(collection(first.user)), loaded.state)
        assertEquals(Load.Loading, pending.state)

        repository.signedIn.value = second
        runCurrent()
        repository.details.first { it.key == artist }.complete(collection(first.user))
        loaded.load()
        pending.load()
        runCurrent()
        assertTrue(loaded.accountUnavailable)
        assertTrue(pending.accountUnavailable)
        assertTrue(loaded.state is Load.Failed)
        assertTrue(pending.state is Load.Failed)
        assertEquals(listOf(first, first), repository.details.map { it.account })

        val reopened = detail(playlist)
        runCurrent()
        assertEquals(second, repository.details.last().account)
        repository.details.last().complete(collection(second.user))
        runCurrent()
        assertFalse(reopened.accountUnavailable)
        assertEquals(Load.Ready(collection(second.user)), reopened.state)
    }

    @Test fun albumPageFailureKeepsTheListAndRetriesTheSameServerOffset() = runTest {
        val firstPage = (0 until 40).map { album(it) }
        val overlappingPage = (39 until 79).map { album(it) }
        var fail = true
        repository.albumsForOffset = { offset ->
            when (offset) {
                0 -> firstPage
                40 -> if (fail) throw IOException("Page failed") else overlappingPage
                80 -> listOf(album(79))
                else -> error("Unexpected offset $offset")
            }
        }
        val model = library()
        runCurrent()
        model.loadMoreAlbums()
        model.loadMoreAlbums()
        runCurrent()
        assertEquals(Load.Ready(firstPage), model.albums)
        assertEquals("Page failed", model.albumPageError)

        fail = false
        model.loadMoreAlbums()
        runCurrent()
        assertNull(model.albumPageError)
        assertEquals(Load.Ready((0 until 79).map { album(it) }), model.albums)
        model.loadMoreAlbums()
        runCurrent()
        assertEquals(listOf(0, 40, 40, 80), repository.albumOffsets)
        assertEquals(Load.Ready((0 until 80).map { album(it) }), model.albums)
        assertTrue(model.albumsEnded)
    }

    private fun library() = ServerViewModel(deps, app).also { models += it }
    private fun detail(item: ServerItem) = ServerItemViewModel(item, deps, app).also { models += it }

    private class FakeNavidrome(initial: NavidromeServer) : NavidromeRepository by PreviewNavidrome() {
        val signedIn = MutableStateFlow<NavidromeServer?>(initial)
        override val server = signedIn
        val searches = mutableListOf<Request<String, ServerSearchResults>>()
        val details = mutableListOf<Request<ServerItem, ServerCollection>>()
        val artistAccounts = mutableListOf<NavidromeServer>()
        val playlistAccounts = mutableListOf<NavidromeServer>()
        val albumOffsets = mutableListOf<Int>()
        var albumsForOffset: (Int) -> List<ServerAlbum> = { emptyList() }

        override suspend fun albums(sort: AlbumSort, offset: Int, size: Int): List<ServerAlbum> {
            albumOffsets += offset
            return albumsForOffset(offset)
        }

        override suspend fun artists(): List<ServerArtist> {
            val account = checkNotNull(signedIn.value)
            artistAccounts += account
            return listOf(artistEntry(account.user))
        }

        override suspend fun playlists(): List<ServerPlaylist> {
            val account = checkNotNull(signedIn.value)
            playlistAccounts += account
            return listOf(playlistEntry(account))
        }

        override suspend fun search(query: String) = searches.respond(query)
        override suspend fun album(id: String) = details.respond(ServerItem(ServerItemKind.ALBUM, id))
        override suspend fun artist(id: String) = details.respond(ServerItem(ServerItemKind.ARTIST, id))
        override suspend fun playlist(id: String) = details.respond(ServerItem(ServerItemKind.PLAYLIST, id))

        private suspend fun <K, T> MutableList<Request<K, T>>.respond(key: K): T = suspendCoroutine { continuation ->
            // Allow a response to arrive even after the caller cancels the request.
            add(Request(checkNotNull(signedIn.value), key, continuation))
        }
    }

    private class Request<K, T>(val account: NavidromeServer, val key: K, private val continuation: Continuation<T>) {
        fun complete(value: T) = continuation.resume(value)
        fun fail(message: String) = continuation.resumeWithException(IOException(message))
    }

    private companion object {
        fun album(id: Int) = ServerAlbum(id.toString(), "Album $id", "Artist", null, null, 0, 0, null)
        fun artistEntry(name: String) = ServerArtist(name, name, 0, null)
        fun playlistEntry(account: NavidromeServer) = ServerPlaylist(account.user, account.user, 0, 0, null, null)
        fun collection(name: String) = ServerCollection(name, "", null, emptyList())
        fun searchResult(name: String) = ServerSearchResults(artists = listOf(artistEntry(name)))
    }
}
