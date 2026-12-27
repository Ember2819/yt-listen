package dev.ytlisten.ui.playlist

import androidx.lifecycle.viewModelScope
import dev.ytlisten.core.LibraryRepository
import dev.ytlisten.core.Playlist
import dev.ytlisten.ui.common.AppViewModel
import dev.ytlisten.ui.common.UiDeps
import dev.ytlisten.ui.preview.FakeContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaylistViewModelTest {
    @Test fun onlyNewDownloadsRequestTheSharedNotificationPrompt() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val deps = FakeContainer.create()
        val app = AppViewModel(deps)
        val playlist = deps.library.playlists().first().first()
        val model = PlaylistViewModel(playlist.id, deps, app)
        try {
            val id = playlist.trackIds.first()
            model.download(setOf(id))
            runCurrent()
            assertFalse(app.wantsNotifications.value)

            deps.library.clearDownload(id)
            model.download(setOf(id))
            assertTrue(model.queueingDownloads.value)
            runCurrent()
            assertFalse(model.queueingDownloads.value)
            assertTrue(app.wantsNotifications.value)

            app.notificationsHandled()
            model.download(setOf(id))
            runCurrent()
            assertFalse(app.wantsNotifications.value)
        } finally {
            model.viewModelScope.coroutineContext.job.cancelAndJoin()
            app.viewModelScope.coroutineContext.job.cancelAndJoin()
            Dispatchers.resetMain()
        }
    }

    @Test fun undoUsesTargetedMembershipAndRestoresOrderAfterAnEdit() = testUndo { app, model, library, playlist ->
        val (first, removed) = playlist.trackIds
        model.removeWithUndo(removed)
        runCurrent()
        assertEquals(playlist.trackIds - removed, library.playlistTrackIds(playlist.id))

        library.removeFromPlaylist(playlist.id, first)
        library.addToPlaylist(playlist.id, first, index = 2)
        val remaining = checkNotNull(library.playlistTrackIds(playlist.id))
        app.toasts.activate(checkNotNull(app.toasts.current)) {}
        runCurrent()

        assertEquals(listOf(removed) + remaining, library.playlistTrackIds(playlist.id))
    }

    @Test fun undoRestoresTheLastMemberOfAnExistingPlaylist() = testUndo { app, model, library, playlist ->
        val last = playlist.trackIds.last()
        playlist.trackIds.dropLast(1).forEach { library.removeFromPlaylist(playlist.id, it) }

        model.removeWithUndo(last)
        runCurrent()
        assertEquals(emptyList<String>(), library.playlistTrackIds(playlist.id))
        app.toasts.activate(checkNotNull(app.toasts.current)) {}
        runCurrent()

        assertEquals(listOf(last), library.playlistTrackIds(playlist.id))
    }

    @Test fun undoQuietlySkipsAPlaylistDeletedWhileTheActionIsVisible() = testUndo { app, model, library, playlist ->
        model.removeWithUndo(playlist.trackIds.first())
        runCurrent()
        val toast = checkNotNull(app.toasts.current)
        assertEquals("Removed from playlist", toast.message.text)

        library.deletePlaylist(playlist.id)
        app.toasts.activate(toast) {}
        runCurrent()

        assertNull(library.playlistTrackIds(playlist.id))
        assertNull(app.toasts.current)
    }

    private fun testUndo(
        verify: suspend TestScope.(AppViewModel, PlaylistViewModel, LibraryRepository, Playlist) -> Unit,
    ) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val fake = FakeContainer.create()
        val playlist = fake.library.playlists().first().first()
        val library = object : LibraryRepository by fake.library {
            override fun playlists() = flow<List<Playlist>> { error("Undo should use targeted membership") }

            override suspend fun addToPlaylist(playlistId: Long, trackId: String, index: Int?) {
                check(playlistTrackIds(playlistId) != null)
                fake.library.addToPlaylist(playlistId, trackId, index)
            }
        }
        val deps = UiDeps(fake.settings, fake.search, library, fake.player)
        val app = AppViewModel(deps)
        val model = PlaylistViewModel(playlist.id, deps, app)
        try {
            verify(app, model, library, playlist)
        } finally {
            model.viewModelScope.coroutineContext.job.cancelAndJoin()
            app.viewModelScope.coroutineContext.job.cancelAndJoin()
            Dispatchers.resetMain()
        }
    }
}
