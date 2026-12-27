package dev.ytlisten.ui.common

import androidx.lifecycle.viewModelScope
import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.LibraryRepository
import dev.ytlisten.core.QueuePlaylistEntry
import dev.ytlisten.core.RepeatMode
import dev.ytlisten.core.Track
import dev.ytlisten.core.VideoItem
import dev.ytlisten.core.canSaveQueue
import dev.ytlisten.core.playlistVideos
import dev.ytlisten.ui.preview.FakeContainer
import dev.ytlisten.ui.preview.FakeLibraryRepository
import dev.ytlisten.ui.preview.FakePlayerController
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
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
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class QueuePlaylistTest {
    private val base = FakeContainer.create(empty = true)
    private lateinit var app: AppViewModel

    @Before fun setup() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After fun teardown() {
        if (::app.isInitialized) app.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    private fun track(id: String, title: String = id, artwork: String? = null): Track =
        VideoItem(id, title, "Artist", "channel", 180, artwork).asStreamTrack()

    private fun startApp(player: FakePlayerController, library: LibraryRepository = base.library) {
        val deps = UiDeps(base.settings, base.search, library, player, hasNetwork = { error("Saving a local playlist is offline") })
        app = AppViewModel(deps, StandardTestDispatcher())
    }

    @Test fun savesTheWholeDisplayedOrderWithFirstOccurrencesAndPreservesPlaybackAndSavedRows() = runTest {
        val first = track("abcdefghijk", "First occurrence", "https://example.org/first.jpg")
        val second = track("lmnopqrstuv")
        val third = track("01234567890")
        val saved = second.copy(
            title = "My title", downloadState = DownloadState.DONE, favorite = true,
            localPath = "/saved/audio.m4a", fileSizeBytes = 1000, playCount = 2, lastPositionMs = 42_000,
        )
        val storage = FakeLibraryRepository(listOf(saved), emptyList(), simulate = false)
        val submissions = mutableListOf<List<VideoItem>>()
        val library = object : LibraryRepository by storage {
            override suspend fun saveQueuePlaylist(name: String, entries: List<QueuePlaylistEntry>): Long? {
                submissions += entries.playlistVideos()
                return storage.saveQueuePlaylist(name, entries)
            }
        }
        val player = FakePlayerController(listOf(first, second, first.copy(title = "Later occurrence"), third), simulate = false)
        player.skipToQueueIndex(1)
        startApp(player, library)
        val draft = app.draftQueuePlaylist(player.state.value)

        player.skipToQueueIndex(2)
        player.seekTo(24_500)
        player.playPause()
        player.setRepeat(RepeatMode.ONE)
        player.setShuffle(true)
        player.setSpeed(1.25f)
        val beforeSave = player.state.value
        app.saveQueueAsPlaylist(draft, "  Evening queue  ")
        app.dismissQueuePlaylist(draft)
        runCurrent()

        assertEquals(listOf(first, second, third).map { it.asVideo() }, submissions.single())
        val playlist = library.playlists().first().single()
        assertEquals("Evening queue", playlist.name)
        assertEquals(listOf(first.id, second.id, third.id), playlist.trackIds)
        assertEquals(saved, library.track(saved.id).first())
        assertEquals(DownloadState.STREAMING, library.track(first.id).first()?.downloadState)
        assertSame(beforeSave, player.state.value)
        assertFalse(app.wantsNotifications.value)
    }

    @Test fun keepsPublicArtworkAndStripsLocalArtworkAndServerCredentialsAtTheSaveBoundary() = runTest {
        val tracks = listOf(
            track("abcdefghijk", artwork = "content://dev.ytlisten.artwork/abcdefghijk"),
            track("lmnopqrstuv", artwork = "file:///data/cover.png").copy(
                downloadState = DownloadState.DONE, localPath = "/old/audio.m4a", fileSizeBytes = 123,
            ),
            track("01234567890", artwork = "/data/cover.png"),
            track("nd.song", artwork = "https://example.org/rest/getCoverArt?u=user&t=token&s=salt&id=cover"),
            track("sc.artist.song", artwork = "https://example.org/rest/getCoverArt?u=user&p=encoded&id=cover"),
            track("sc.artist.public", artwork = "https://example.org/cover.jpg"),
        )
        val player = FakePlayerController(tracks, simulate = false)
        startApp(player)
        app.saveQueueAsPlaylist(app.draftQueuePlaylist(player.state.value), "Artwork")
        runCurrent()

        assertEquals(tracks.map { it.id }, base.library.playlists().first().single().trackIds)
        assertEquals(
            listOf(null, null, null, null, null, tracks.last().thumbnailUrl),
            tracks.map { base.library.track(it.id).first()?.thumbnailUrl },
        )
        val previouslyDownloaded = checkNotNull(base.library.track("lmnopqrstuv").first())
        assertEquals(DownloadState.STREAMING, previouslyDownloaded.downloadState)
        assertNull(previouslyDownloaded.localPath)
    }

    @Test fun aTemporaryPlayNextTimelineCannotBeSaved() = runTest {
        val player = FakePlayerController(listOf(track("abcdefghijk"), track("lmnopqrstuv")), simulate = false)
        startApp(player)
        val confirmed = player.state.value
        assertTrue(confirmed.canSaveQueue())
        for (tokens in listOf(emptyList(), listOf(1L), listOf(1L, 0L))) {
            val pending = confirmed.copy(queueOccurrences = tokens)
            assertFalse(pending.canSaveQueue())
            assertFalse(QueuePlaylistDraft(pending).matches(pending))
            assertFalse(QueuePlaylistDraft(confirmed).matches(pending))
            app.saveQueueAsPlaylist(app.draftQueuePlaylist(pending), "Pending")
        }
        runCurrent()
        assertTrue(base.library.playlists().first().isEmpty())
    }

    @Test fun rejectsAReorderOrAReplacementWithTheSameIdsWhileNaming() = runTest {
        val tracks = listOf(track("abcdefghijk"), track("lmnopqrstuv"))
        val player = FakePlayerController(tracks, simulate = false)
        startApp(player)

        val original = app.draftQueuePlaylist(player.state.value)
        player.moveInQueue(0, 1, player.state.value)
        app.saveQueueAsPlaylist(original, "Reordered")
        runCurrent()

        val reordered = app.draftQueuePlaylist(player.state.value)
        player.playQueue(tracks.reversed(), startIndex = 1)
        app.saveQueueAsPlaylist(reordered, "Replaced")
        runCurrent()

        assertTrue(base.library.playlists().first().isEmpty())
        assertTrue(base.library.tracks().first().isEmpty())
    }

    @Test fun skipsBothPendingAndFinishingRemovalsWithoutRevivingTheirRows() = runTest {
        val finishing = track("abcdefghijk")
        val pending = track("lmnopqrstuv")
        val remaining = track("01234567890")
        val player = FakePlayerController(listOf(finishing, pending, remaining), simulate = false)
        val storage = FakeLibraryRepository(listOf(finishing, pending), emptyList(), simulate = false)
        val finishRemoval = CompletableDeferred<Unit>()
        val library = object : LibraryRepository by storage {
            override suspend fun removeTrack(id: String) {
                if (id == finishing.id) finishRemoval.await()
                storage.removeTrack(id)
            }
        }
        startApp(player, library)
        app.removeTracks(listOf(finishing))
        val draft = app.draftQueuePlaylist(player.state.value)
        advanceTimeBy(5_000)
        runCurrent()
        app.removeTracks(listOf(pending))

        app.saveQueueAsPlaylist(draft, "After removals")
        app.dismissQueuePlaylist(draft)
        runCurrent()
        assertTrue(library.playlists().first().isEmpty())
        finishRemoval.complete(Unit)
        runCurrent()

        assertEquals(listOf(remaining.id), library.playlists().first().single().trackIds)
        assertEquals(setOf(pending.id), app.hidden.value)
        advanceTimeBy(5_001)
        assertEquals(listOf(remaining.id), library.tracks().first().map { it.id })
        assertTrue(app.hidden.value.isEmpty())
    }
}
