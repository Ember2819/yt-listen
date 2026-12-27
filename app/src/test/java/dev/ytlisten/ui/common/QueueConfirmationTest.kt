package dev.ytlisten.ui.common

import androidx.lifecycle.viewModelScope
import dev.ytlisten.core.PlayerController
import dev.ytlisten.core.PlayerState
import dev.ytlisten.core.Track
import dev.ytlisten.core.VideoItem
import dev.ytlisten.ui.preview.FakeContainer
import dev.ytlisten.ui.preview.FakePlayerController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class QueueConfirmationTest {
    private val tracks = (1..4).map { VideoItem("$it", "Track $it", "Artist", null, 180, null).asStreamTrack() }
    private lateinit var app: AppViewModel

    @Before fun setup() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After fun teardown() {
        if (::app.isInitialized) app.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    private fun startApp(player: PlayerController) {
        val base = FakeContainer.create(empty = true)
        app = AppViewModel(UiDeps(base.settings, base.search, base.library, player))
    }

    @Test fun bothConfirmationsOpenTheQueueWithoutChangingPlayback() = runTest {
        val player = FakePlayerController(tracks.take(2), simulate = false)
        startApp(player)
        player.playPause()
        player.seekTo(42_000)
        val before = player.state.value
        var opened = 0

        app.playNextTrack(tracks[2])
        runCurrent()
        val next = checkNotNull(app.toasts.current)
        assertEquals("Playing next", next.message.text)
        assertEquals("View queue", next.message.action?.label)
        app.toasts.activate(next) { opened++ }
        assertEquals(before.copy(queue = listOf(tracks[0], tracks[2], tracks[1]), queueRevision = before.queueRevision + 1), player.state.value)

        app.enqueueTrack(tracks[3])
        runCurrent()
        val added = checkNotNull(app.toasts.current)
        assertEquals("Added to queue", added.message.text)
        assertSame(UiMessageAction.OpenQueue, added.message.action)
        app.toasts.activate(added) { opened++ }
        assertEquals(before.copy(queue = listOf(tracks[0], tracks[2], tracks[1], tracks[3]), queueRevision = before.queueRevision + 2), player.state.value)
        assertEquals(2, opened)
    }

    @Test fun firstTrackConfirmsPlaybackIsStartingAndCanOpenBeforeTheControllerPublishes() = runTest {
        val pending = mutableListOf<Track>()
        val player = object : PlayerController by FakePlayerController(emptyList(), simulate = false) {
            override fun playQueue(tracks: List<Track>, startIndex: Int, shuffle: Boolean) {
                pending += tracks.single()
            }
        }
        startApp(player)
        var opened = 0

        app.enqueueTrack(tracks[0])
        runCurrent()
        val added = checkNotNull(app.toasts.current)
        assertEquals("Starting playback", added.message.text)
        app.toasts.activate(added) { opened++ }

        app.playNextTrack(tracks[1])
        runCurrent()
        val next = checkNotNull(app.toasts.current)
        assertEquals("Starting playback", next.message.text)
        app.toasts.activate(next) { opened++ }

        assertEquals(tracks.take(2), pending)
        assertEquals(PlayerState(), player.state.value)
        assertEquals(2, opened)
    }

    @Test fun staleAndConsumedToastActionsCannotOpenTheQueue() = runTest {
        startApp(FakePlayerController(tracks.take(1), simulate = false))
        app.enqueueTrack(tracks[1])
        runCurrent()
        val first = checkNotNull(app.toasts.current)
        app.enqueueTrack(tracks[2])
        runCurrent()
        val second = checkNotNull(app.toasts.current)
        var opened = 0

        app.toasts.activate(first) { opened++ }
        assertSame(second, app.toasts.current)
        app.toasts.activate(second) { opened++ }
        app.toasts.activate(second) { opened++ }
        assertNull(app.toasts.current)
        assertEquals(1, opened)

        app.enqueueTrack(tracks[3])
        runCurrent()
        val expired = checkNotNull(app.toasts.current)
        advanceTimeBy(expired.message.durationMs)
        runCurrent()
        app.toasts.activate(expired) { opened++ }
        assertNull(app.toasts.current)
        assertEquals(1, opened)
    }
}
