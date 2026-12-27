package dev.ytlisten.ui.common

import androidx.lifecycle.viewModelScope
import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.LibraryRepository
import dev.ytlisten.core.PlayerController
import dev.ytlisten.core.PlayerState
import dev.ytlisten.core.Track
import dev.ytlisten.core.VideoItem
import dev.ytlisten.core.hasLocalAudioFile
import dev.ytlisten.ui.preview.FakeContainer
import dev.ytlisten.ui.preview.FakePlayerController
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class QueueConfirmationTest {
    @get:Rule val files = TemporaryFolder()

    private val base = FakeContainer.create(empty = true)
    private val tracks = (1..4).map { VideoItem("$it", "Track $it", "Artist", null, 180, null).asStreamTrack() }
    private lateinit var app: AppViewModel

    @Before fun setup() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After fun teardown() {
        if (::app.isInitialized) app.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    private fun startApp(
        player: PlayerController,
        library: LibraryRepository = base.library,
        hasNetwork: () -> Boolean = { true },
        offlineDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ) {
        app = AppViewModel(UiDeps(base.settings, base.search, library, player, hasNetwork = hasNetwork), offlineDispatcher)
    }

    @Test fun unsavedStreamsHaveNoDownloadOrLibraryMetadata() {
        val video = VideoItem("abc", "Song", "Artist", "channel", 250, "https://example.com/cover")
        val stream = video.asStreamTrack()
        assertEquals(video, stream.asVideo())
        assertEquals(DownloadState.STREAMING, stream.downloadState)
        assertEquals(0L, stream.addedAt)

        val removed = stream.copy(
            downloadState = DownloadState.DONE, progress = 1f, localPath = "/old",
            fileSizeBytes = 500L, addedAt = 30L, favorite = true, sourceUsed = "old",
        )
        assertEquals(stream, removed.asVideo().asStreamTrack())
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
        val afterNext = before.copy(
            queue = listOf(tracks[0], tracks[2], tracks[1]),
            queueOccurrences = listOf(1L, 3L, 2L),
            queueRevision = before.queueRevision + 1,
        )
        assertEquals(afterNext, player.state.value)

        app.enqueueTrack(tracks[3])
        runCurrent()
        val added = checkNotNull(app.toasts.current)
        assertEquals("Added to queue", added.message.text)
        assertSame(UiMessageAction.OpenQueue, added.message.action)
        app.toasts.activate(added) { opened++ }
        assertEquals(
            afterNext.copy(
                queue = afterNext.queue + tracks[3],
                queueOccurrences = afterNext.queueOccurrences + 4L,
                queueRevision = before.queueRevision + 2,
            ),
            player.state.value,
        )
        assertEquals(2, opened)
    }

    @Test fun pendingQueueAdditionsUseTheQueueAtDispatchAndCanOpenBeforePublication() = runTest {
        val live = FakePlayerController(emptyList(), simulate = false)
        val pending = mutableListOf<() -> Unit>()
        val player = object : PlayerController by live {
            override val state = MutableStateFlow(PlayerState())

            override fun playQueue(tracks: List<Track>, startIndex: Int, shuffle: Boolean) {
                error("Queue additions must not replace the controller's queue")
            }

            override fun addToQueue(track: Track) {
                pending += { live.addToQueue(track) }
            }

            override fun addToQueue(tracks: List<Track>) {
                pending += { live.addToQueue(tracks) }
            }

            override fun playNext(track: Track) {
                pending += { live.playNext(track) }
            }
        }
        startApp(player)
        var opened = 0

        app.enqueuePlaylist { listOf(tracks[0], tracks[2]) }
        runCurrent()
        val added = checkNotNull(app.toasts.current)
        assertEquals("Added to queue", added.message.text)
        app.toasts.activate(added) { opened++ }

        app.playNextTrack(tracks[1])
        runCurrent()
        val next = checkNotNull(app.toasts.current)
        assertEquals("Playing next", next.message.text)
        app.toasts.activate(next) { opened++ }

        app.enqueueTrack(tracks[3])
        assertEquals(3, pending.size)
        assertEquals(PlayerState(), live.state.value)
        pending.forEach { it() }
        assertEquals(PlayerState(), player.state.value)
        assertEquals(tracks, live.state.value.queue)
        assertEquals(tracks.first(), live.state.value.current)
        assertTrue(live.state.value.isPlaying)
        assertEquals(2, opened)
    }

    @Test fun onlinePlaylistAppendsOneOrderedBatchAndPreservesPausedPlayback() = runTest {
        val live = FakePlayerController(tracks.take(3), simulate = false)
        live.skipToQueueIndex(1)
        live.setShuffle(true)
        live.playPause()
        live.seekTo(42_000)
        val before = live.state.value
        val batches = mutableListOf<List<Track>>()
        val player = object : PlayerController by live {
            override fun addToQueue(tracks: List<Track>) {
                batches += tracks
                live.addToQueue(tracks)
            }
        }
        val library = object : LibraryRepository by base.library {
            override fun hasOfflineAudio(track: Track) = error("Online additions should not probe downloads")
        }
        startApp(player, library)
        app.removeTracks(listOf(tracks[2]))
        val savedOrder = listOf(tracks[3], tracks[2], tracks[0])
        val added = listOf(tracks[3], tracks[0])

        app.enqueuePlaylist { savedOrder }
        runCurrent()

        assertEquals(listOf(added), batches)
        val expected = before.copy(
            queue = before.queue + added,
            queueOccurrences = before.queueOccurrences + listOf(4L, 5L),
            queueRevision = before.queueRevision + 1,
        )
        assertEquals(expected, live.state.value)
        assertTrue(app.wantsNotifications.value)
        assertSame(UiMessageAction.OpenQueue, app.toasts.current?.message?.action)
    }

    @Test fun playlistStartsPlayingOnAnEmptyQueueInSavedOrder() = runTest {
        val player = FakePlayerController(emptyList(), simulate = false)
        player.setShuffle(true)
        startApp(player)
        val savedOrder = tracks.reversed()

        app.enqueuePlaylist { emptyList() }
        runCurrent()
        assertTrue(player.state.value.queue.isEmpty())
        assertFalse(app.wantsNotifications.value)
        assertNull(app.toasts.current)

        app.enqueuePlaylist { savedOrder }
        runCurrent()

        assertEquals(savedOrder, player.state.value.queue)
        assertEquals(savedOrder.first(), player.state.value.current)
        assertEquals(0, player.state.value.currentIndex)
        assertTrue(player.state.value.isPlaying)
        assertTrue(player.state.value.shuffle)
    }

    @Test fun offlinePlaylistChecksFilesOnTheOfflineDispatcherAndRechecksHiddenTracks() = runTest {
        val offline = TestCoroutineScheduler()
        val player = FakePlayerController(emptyList(), simulate = false)
        val checked = mutableListOf<Track>()
        val library = object : LibraryRepository by base.library {
            override fun hasOfflineAudio(track: Track): Boolean {
                checked += track
                return track.hasLocalAudioFile()
            }
        }
        val first = tracks[3].downloadedAt(files.newFile("first").apply { writeBytes(byteArrayOf(1)) })
        val missing = tracks[2].downloadedAt(File(files.root, "missing"))
        val hidden = tracks[1].downloadedAt(files.newFile("hidden").apply { writeBytes(byteArrayOf(1)) })
        val last = tracks[0].downloadedAt(files.newFile("last").apply { writeBytes(byteArrayOf(1)) })
        val savedOrder = listOf(first, missing, hidden, last)
        startApp(player, library, hasNetwork = { false }, offlineDispatcher = StandardTestDispatcher(offline))

        app.enqueuePlaylist { savedOrder }
        runCurrent()
        assertTrue(checked.isEmpty())
        offline.runCurrent()
        assertEquals(savedOrder, checked)
        assertTrue(player.state.value.queue.isEmpty())
        app.removeTracks(listOf(hidden))
        runCurrent()
        assertEquals(listOf(first, last), player.state.value.queue)
        assertSame(UiMessageAction.OpenQueue, app.toasts.current?.message?.action)

        val before = player.state.value
        app.notificationsHandled()
        app.enqueuePlaylist { listOf(missing) }
        runCurrent()
        offline.runCurrent()
        runCurrent()
        assertEquals(before, player.state.value)
        assertFalse(app.wantsNotifications.value)
        assertEquals("Connect to the internet to stream these tracks.", app.toasts.current?.message?.text)
    }

    @Test fun newerPlaybackSupersedesAnOfflinePlaylistResultWaitingToAppend() = runTest {
        val offline = TestCoroutineScheduler()
        val player = FakePlayerController(emptyList(), simulate = false)
        val library = object : LibraryRepository by base.library {
            override fun hasOfflineAudio(track: Track) = true
        }
        startApp(player, library, hasNetwork = { false }, offlineDispatcher = StandardTestDispatcher(offline))

        app.enqueuePlaylist { tracks.take(2) }
        runCurrent()
        offline.runCurrent()
        app.play(listOf(tracks.last()))
        val newer = player.state.value
        runCurrent()

        assertEquals(listOf(tracks.last()), newer.queue)
        assertEquals(newer, player.state.value)
        assertNull(app.toasts.current)
    }

    @Test fun pendingSingleTrackAdditionsCannotCancelNewerPlayNow() = runTest {
        val player = FakePlayerController(emptyList(), simulate = false)
        val added = CompletableDeferred<Track>()
        val played = CompletableDeferred<Track>()
        val lookups = mutableListOf<String>()
        val library = object : LibraryRepository by base.library {
            override fun track(id: String) = flow<Track?> {
                lookups += id
                emit(if (id == tracks[0].id) added.await() else played.await())
            }
        }
        startApp(player, library)

        app.playNext(tracks[0].asVideo())
        app.enqueue(tracks[0].asVideo())
        runCurrent()
        val playNow = app.playNow(tracks[1].asVideo())
        runCurrent()
        assertEquals(listOf(tracks[0].id, tracks[0].id, tracks[1].id), lookups)

        added.complete(tracks[0])
        runCurrent()
        assertTrue(playNow.isActive)
        assertTrue(player.state.value.queue.isEmpty())
        assertNull(app.toasts.current)

        played.complete(tracks[1])
        runCurrent()
        assertEquals(listOf(tracks[1]), player.state.value.queue)
        assertEquals(tracks[1], player.state.value.current)
    }

    @Test fun continuingOfflineSeeksOnlyAfterTheRequestedFileIsAvailable() = runTest {
        val player = FakePlayerController(tracks.take(1), simulate = false)
        val audio = files.newFile("resume")
        val selected = tracks[1].downloadedAt(audio).copy(lastPositionMs = 43_000)
        val library = object : LibraryRepository by base.library {
            override fun hasOfflineAudio(track: Track) = track.hasLocalAudioFile()
        }
        startApp(player, library, hasNetwork = { false }, offlineDispatcher = StandardTestDispatcher(testScheduler))
        val original = player.state.value

        app.resume(selected)
        runCurrent()
        assertEquals(original, player.state.value)
        assertEquals("Connect to the internet to stream these tracks.", app.toasts.current?.message?.text)

        audio.writeBytes(byteArrayOf(1))
        app.resume(selected)
        runCurrent()
        assertEquals(selected, player.state.value.current)
        assertEquals(43_000L, player.state.value.positionMs)
    }

    @Test fun offlineSearchResultsUseTheSavedCopyAndNeverReplacePlaybackWithAMissingStream() = runTest {
        val player = FakePlayerController(tracks.take(1), simulate = false)
        val saved = tracks[1].downloadedAt(files.newFile("saved").apply { writeBytes(byteArrayOf(1)) })
        val library = object : LibraryRepository by base.library {
            override fun track(id: String) = flow { emit(saved.takeIf { it.id == id }) }
            override fun hasOfflineAudio(track: Track) = track.hasLocalAudioFile()
        }
        startApp(player, library, hasNetwork = { false }, offlineDispatcher = StandardTestDispatcher(testScheduler))
        app.playNow(saved.asVideo())
        runCurrent()
        val playing = player.state.value
        assertEquals(saved, playing.current)

        app.playNow(tracks[2].asVideo())
        runCurrent()
        assertEquals(playing, player.state.value)
        assertEquals("Connect to the internet to stream these tracks.", app.toasts.current?.message?.text)
    }

    @Test fun additionsResolveInParallelAndCommitAfterPendingOfflineShuffleInTapOrder() = runTest {
        val offline = TestCoroutineScheduler()
        val player = FakePlayerController(emptyList(), simulate = false)
        val playlist = CompletableDeferred<List<Track>>()
        var online = false
        var trackResolved = false
        val library = object : LibraryRepository by base.library {
            override fun track(id: String) = flow<Track?> {
                trackResolved = true
                emit(tracks[2])
            }

            override fun hasOfflineAudio(track: Track) = true
        }
        startApp(player, library, hasNetwork = { online }, offlineDispatcher = StandardTestDispatcher(offline))

        app.playAll(listOf(tracks[0]), shuffle = true)
        runCurrent()
        online = true
        app.enqueuePlaylist { playlist.await() }
        app.enqueue(tracks[2].asVideo())
        app.enqueueTrack(tracks[3])
        runCurrent()
        assertTrue(trackResolved)

        playlist.complete(listOf(tracks[1]))
        runCurrent()
        assertTrue(player.state.value.queue.isEmpty())
        assertNull(app.toasts.current)

        offline.runCurrent()
        runCurrent()
        assertEquals(tracks, player.state.value.queue)
        assertEquals(tracks[0], player.state.value.current)
        assertTrue(player.state.value.shuffle)
    }

    @Test fun playNextWaitsForAnEarlierPlayNowLookup() = runTest {
        val player = FakePlayerController(emptyList(), simulate = false)
        val played = CompletableDeferred<Track>()
        val library = object : LibraryRepository by base.library {
            override fun track(id: String) = flow<Track?> { emit(played.await()) }
        }
        startApp(player, library)

        val playNow = app.playNow(tracks[0].asVideo())
        runCurrent()
        app.playNextTrack(tracks[1])
        runCurrent()
        assertTrue(playNow.isActive)
        assertTrue(player.state.value.queue.isEmpty())

        played.complete(tracks[0])
        runCurrent()
        assertEquals(tracks.take(2), player.state.value.queue)
        assertEquals(tracks[0], player.state.value.current)
    }

    @Test fun newerPlaybackSupersedesPendingOfflinePlayAndItsAdditions() = runTest {
        val offline = TestCoroutineScheduler()
        val player = FakePlayerController(emptyList(), simulate = false)
        val library = object : LibraryRepository by base.library {
            override fun hasOfflineAudio(track: Track) = true
        }
        startApp(player, library, hasNetwork = { false }, offlineDispatcher = StandardTestDispatcher(offline))

        app.playAll(listOf(tracks[0]))
        runCurrent()
        app.enqueueTrack(tracks[1])
        app.play(listOf(tracks[2]))
        app.enqueueTrack(tracks[3])
        runCurrent()
        val newer = player.state.value
        assertEquals(tracks.drop(2), newer.queue)
        assertEquals(2L, newer.queueRevision)

        offline.runCurrent()
        runCurrent()
        assertEquals(newer, player.state.value)
    }

    @Test fun offlinePlayExcludesATrackDeletedBeforeTheFileCheckResultCommits() = runTest {
        val offline = TestCoroutineScheduler()
        val player = FakePlayerController(emptyList(), simulate = false)
        val deletedFile = files.newFile("deleted").apply { writeBytes(byteArrayOf(1)) }
        val deletedTrack = tracks[0].downloadedAt(deletedFile)
        val retainedTrack = tracks[1].downloadedAt(files.newFile("retained").apply { writeBytes(byteArrayOf(1)) })
        val removed = mutableListOf<String>()
        val library = object : LibraryRepository by base.library {
            override fun hasOfflineAudio(track: Track) = track.hasLocalAudioFile()
            override suspend fun removeTrack(id: String) {
                removed += id
                deletedFile.delete()
            }
        }
        startApp(player, library, hasNetwork = { false }, offlineDispatcher = StandardTestDispatcher(offline))

        app.playAll(listOf(deletedTrack, retainedTrack))
        runCurrent()
        app.removeTracks(listOf(deletedTrack))
        advanceTimeBy(5_000)
        // The check posts a positive result behind the deletion already scheduled at this time.
        offline.runCurrent()
        runCurrent()

        assertEquals(listOf(deletedTrack.id), removed)
        assertFalse(deletedFile.exists())
        assertTrue(app.hidden.value.isEmpty())
        assertEquals(listOf(retainedTrack), player.state.value.queue)
    }

    @Test fun additionsCommitInTapOrderWhileAnOfflineFileCheckIsPending() = runTest {
        val offline = TestCoroutineScheduler()
        val player = FakePlayerController(emptyList(), simulate = false)
        val resolved = CompletableDeferred<Track>()
        var online = false
        var onlinePlaylistLoaded = false
        val library = object : LibraryRepository by base.library {
            override fun track(id: String) = flow<Track?> { emit(resolved.await()) }
            override fun hasOfflineAudio(track: Track) = true
        }
        startApp(player, library, hasNetwork = { online }, offlineDispatcher = StandardTestDispatcher(offline))

        app.enqueuePlaylist { listOf(tracks[0]) }
        runCurrent()
        online = true
        app.enqueue(tracks[1].asVideo())
        app.enqueuePlaylist {
            onlinePlaylistLoaded = true
            listOf(tracks[2])
        }
        app.enqueueTrack(tracks[3])
        runCurrent()
        assertTrue(onlinePlaylistLoaded)
        resolved.complete(tracks[1])
        runCurrent()
        assertTrue(player.state.value.queue.isEmpty())
        assertNull(app.toasts.current)

        offline.runCurrent()
        runCurrent()
        assertEquals(tracks, player.state.value.queue)
        assertEquals(tracks[0], player.state.value.current)
        assertTrue(player.state.value.isPlaying)
    }

    @Test fun newGenerationCanAddToTheQueueBeforeAnOldFileCheckReturns() = runTest {
        val offline = TestCoroutineScheduler()
        val player = FakePlayerController(emptyList(), simulate = false)
        val library = object : LibraryRepository by base.library {
            override fun hasOfflineAudio(track: Track) = true
        }
        startApp(player, library, hasNetwork = { false }, offlineDispatcher = StandardTestDispatcher(offline))

        app.enqueuePlaylist { listOf(tracks[0]) }
        app.enqueueTrack(tracks[1])
        runCurrent()
        app.play(listOf(tracks[2]))
        app.enqueueTrack(tracks[3])
        runCurrent()
        assertEquals(tracks.drop(2), player.state.value.queue)

        offline.runCurrent()
        runCurrent()
        assertEquals(tracks.drop(2), player.state.value.queue)
    }

    @Test fun cancelledAndFailedAdditionsLeaveLaterRequestsInOrder() = runTest {
        val player = FakePlayerController(emptyList(), simulate = false)
        val first = CompletableDeferred<Track>()
        val failed = CompletableDeferred<List<Track>>()
        val library = object : LibraryRepository by base.library {
            override fun track(id: String) = flow<Track?> { emit(first.await()) }
        }
        startApp(player, library)

        val firstAddition = app.enqueue(tracks[0].asVideo())
        val cancelled = app.enqueue(tracks[1].asVideo())
        app.enqueuePlaylist { failed.await() }
        app.enqueueTrack(tracks[3])
        cancelled.cancel()
        failed.completeExceptionally(IllegalStateException("Playlist lookup failed"))
        runCurrent()
        assertTrue(player.state.value.queue.isEmpty())

        firstAddition.cancel()
        runCurrent()
        assertEquals(listOf(tracks[3]), player.state.value.queue)
        assertEquals(tracks[3], player.state.value.current)
    }

    @Test fun additionsSkipTracksDeletedWhileWaitingForTheirTurn() = runTest {
        val player = FakePlayerController(emptyList(), simulate = false)
        val first = CompletableDeferred<List<Track>>()
        startApp(player)

        app.enqueuePlaylist { first.await() }
        app.enqueueTrack(tracks[1])
        app.enqueuePlaylist { tracks.drop(1) }
        app.removeTracks(tracks.subList(1, 3))
        advanceTimeBy(5_000)
        runCurrent()
        assertTrue(app.hidden.value.isEmpty())

        first.complete(listOf(tracks[0]))
        runCurrent()
        assertEquals(listOf(tracks[0], tracks[3]), player.state.value.queue)
    }

    private fun Track.downloadedAt(file: File) = copy(downloadState = DownloadState.DONE, localPath = file.path)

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
