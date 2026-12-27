package dev.ytlisten.ui.playlist

import androidx.lifecycle.viewModelScope
import dev.ytlisten.ui.common.AppViewModel
import dev.ytlisten.ui.preview.FakeContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertFalse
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
}
