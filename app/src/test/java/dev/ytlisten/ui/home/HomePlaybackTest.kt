package dev.ytlisten.ui.home

import androidx.lifecycle.viewModelScope
import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.LibraryRepository
import dev.ytlisten.core.Track
import dev.ytlisten.core.VideoItem
import dev.ytlisten.core.hasLocalAudioFile
import dev.ytlisten.ui.common.AppViewModel
import dev.ytlisten.ui.common.UiDeps
import dev.ytlisten.ui.common.asStreamTrack
import dev.ytlisten.ui.preview.FakeContainer
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class HomePlaybackTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun onlineRediscoverStartsImmediatelyInShelfOrderWithoutCheckingFiles() = playbackTest { fixture ->
        fixture.online = true
        val stream = track("stream")
        val hidden = track("hidden")
        val selected = track("selected")
        fixture.app.removeTracks(listOf(hidden))

        fixture.home.playRediscover(listOf(stream, hidden, selected), selected.id)

        assertEquals(listOf(stream, selected), fixture.playback.queue)
        assertEquals(1, fixture.playback.currentIndex)
        assertFalse(fixture.playback.shuffle)
        assertTrue(fixture.checked.isEmpty())
    }

    @Test fun offlineRediscoverKeepsPlayableOrderAndRequiresTheSelectedFile() = playbackTest { fixture ->
        val first = track("first", audioFile("first"))
        val missing = track("missing", File(files.root, "missing"))
        val empty = track("empty", files.newFile("empty"))
        val partial = track("partial", audioFile("partial")).copy(downloadState = DownloadState.DOWNLOADING)
        val hidden = track("hidden", audioFile("hidden"))
        val selected = track("selected", audioFile("selected"))
        val shelf = listOf(first, missing, empty, partial, hidden, selected)
        fixture.app.removeTracks(listOf(hidden))

        fixture.home.playRediscover(shelf, selected.id)
        runCurrent()
        val started = fixture.playback
        assertEquals(listOf(first, selected), started.queue)
        assertEquals(1, started.currentIndex)
        assertFalse(started.shuffle)
        assertFalse(hidden.id in fixture.checked)

        fixture.home.playRediscover(shelf, empty.id)
        runCurrent()
        assertEquals(started, fixture.playback)
        assertEquals("Connect to the internet to stream these tracks.", fixture.app.toasts.current?.message?.text)

        fixture.home.playRediscover(shelf)
        runCurrent()
        assertEquals(listOf(first, selected), fixture.playback.queue)
        assertEquals(started.queueRevision + 1, fixture.playback.queueRevision)
        assertTrue(fixture.playback.shuffle)
        assertTrue(fixture.playback.currentIndex in fixture.playback.queue.indices)
    }

    @Test fun offlinePlayAllRechecksFilesForEachAction() = playbackTest { fixture ->
        val truncated = audioFile("truncated")
        val removed = audioFile("removed")
        val first = track("first", truncated)
        val second = track("second", removed)
        val filteredPlaylist = listOf(track("stream"), first, second)

        fixture.app.playAll(filteredPlaylist)
        assertTrue(fixture.checked.isEmpty())
        runCurrent()
        val started = fixture.playback
        assertEquals(listOf(first, second), started.queue)
        assertEquals(0, started.currentIndex)

        truncated.writeBytes(byteArrayOf())
        assertTrue(removed.delete())
        fixture.app.playAll(filteredPlaylist)
        runCurrent()

        assertEquals(started, fixture.playback)
        val ids = filteredPlaylist.map { it.id }
        assertEquals(ids + ids, fixture.checked)
        assertEquals("Connect to the internet to stream these tracks.", fixture.app.toasts.current?.message?.text)
    }

    @Test fun newerPlaybackSupersedesAnOfflineResultWaitingToStart() = playbackTest { fixture ->
        val offline = track("offline", audioFile("offline"))
        val newer = track("newer")
        fixture.onCheck = {
            // Queue the newer action on Main before the checked result is posted back there.
            fixture.app.viewModelScope.launch { fixture.app.play(listOf(newer)) }
        }
        val revision = fixture.playback.queueRevision

        fixture.home.playRediscover(listOf(offline), offline.id)
        runCurrent()

        assertEquals(listOf(offline.id), fixture.checked)
        assertEquals(listOf(newer), fixture.playback.queue)
        assertEquals(revision + 1, fixture.playback.queueRevision)
    }

    private fun audioFile(name: String) = files.newFile(name).apply { writeBytes(byteArrayOf(1)) }

    private fun track(id: String, audio: File? = null): Track {
        val track = VideoItem(id, id, "Artist", null, 180, null).asStreamTrack()
        return if (audio == null) track else track.copy(
            downloadState = DownloadState.DONE,
            localPath = audio.path,
        )
    }

    private fun playbackTest(test: suspend TestScope.(Fixture) -> Unit) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val fixture = Fixture(StandardTestDispatcher(testScheduler))
        try {
            test(this, fixture)
        } finally {
            fixture.home.viewModelScope.coroutineContext.job.cancelAndJoin()
            fixture.app.viewModelScope.coroutineContext.job.cancelAndJoin()
            Dispatchers.resetMain()
        }
    }

    private class Fixture(offlineDispatcher: CoroutineDispatcher) {
        private val base = FakeContainer.create(empty = true)
        var online = false
        var onCheck: () -> Unit = {}
        val checked = mutableListOf<String>()
        private val library = object : LibraryRepository by base.library {
            override fun hasOfflineAudio(track: Track): Boolean {
                val available = track.hasLocalAudioFile()
                checked += track.id
                onCheck()
                return available
            }
        }
        private val deps = UiDeps(base.settings, base.search, library, base.player, hasNetwork = { online })
        val app = AppViewModel(deps, offlineDispatcher)
        val home = HomeViewModel(deps, app)
        val playback get() = deps.player.state.value
    }
}
