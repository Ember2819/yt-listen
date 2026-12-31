package dev.ytlisten.playback

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.lang.reflect.Proxy
import java.util.IdentityHashMap

class ShufflingPlayerTest {
    private val items = ArrayList<MediaItem>()
    private var shuffle = false
    private var repeatMode = Player.REPEAT_MODE_OFF
    private var currentIndex = 0
    private var mutations = 0
    private var positionMs = 0L
    private var preparedIndex: Int? = null
    private var playWhenReady = false
    private var playbackState = Player.STATE_IDLE
    private var playerError: ExoPlaybackException? = null
    private var live = false
    private var wentLive = false

    /** Models playlist navigation and the app-visible playback state. */
    @Suppress("UNCHECKED_CAST")
    private val exo = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ExoPlayer::class.java)) { _, method, args ->
        when (method.name) {
            "getMediaItemCount" -> items.size
            "getMediaItemAt" -> items[args[0] as Int]
            "getCurrentMediaItemIndex" -> currentIndex
            "getPreviousMediaItemIndex" -> previousMediaItemIndex()
            "getPlaybackState" -> playbackState
            "isCurrentMediaItemLive" -> live
            "hasPreviousMediaItem" -> previousMediaItemIndex() != C.INDEX_UNSET
            "seekToDefaultPosition" -> { wentLive = true; null }
            "getPlayWhenReady" -> playWhenReady
            "getPlayerError" -> playerError
            "getShuffleModeEnabled" -> shuffle
            "setShuffleModeEnabled" -> { shuffle = args[0] as Boolean; null }
            "moveMediaItem" -> {
                val playing = items[currentIndex]
                items.add(args[1] as Int, items.removeAt(args[0] as Int))
                currentIndex = items.indexOfFirst { it === playing }
                mutations++
                null
            }
            "replaceMediaItems" -> {
                val start = args[0] as Int
                val end = args[1] as Int
                val replacement = args[2] as List<MediaItem>
                assertTrue("Must leave the playing source intact", currentIndex !in start until end)
                if (end <= currentIndex) currentIndex += replacement.size - (end - start)
                items.subList(start, end).clear()
                items.addAll(start, replacement)
                mutations++
                null
            }
            "setMediaItems" -> {
                items.clear()
                items += args[0] as List<MediaItem>
                if (args.size == 3) {
                    currentIndex = args[1] as Int
                    positionMs = args[2] as Long
                }
                null
            }
            "addMediaItems" -> {
                val index = if (args.size == 1) items.size else args[0] as Int
                items.addAll(index, args.last() as List<MediaItem>)
                null
            }
            // As in Media3, a skip while idle selects a track and leaves it unprepared.
            "seekToNext", "seekToNextMediaItem" -> {
                if (currentIndex < items.lastIndex) currentIndex++
                null
            }
            "seekToPrevious" -> {
                val previousIndex = previousMediaItemIndex()
                if (previousIndex != C.INDEX_UNSET && positionMs <= RESTART_THRESHOLD_MS) {
                    currentIndex = previousIndex
                }
                if (items.isNotEmpty()) positionMs = 0L
                null
            }
            "seekToPreviousMediaItem" -> {
                val previousIndex = previousMediaItemIndex()
                if (previousIndex != C.INDEX_UNSET) {
                    currentIndex = previousIndex
                    positionMs = 0L
                }
                null
            }
            "prepare" -> {
                preparedIndex = currentIndex
                playbackState = Player.STATE_BUFFERING
                playerError = null
                null
            }
            "play" -> { playWhenReady = true; null }
            "pause" -> { playWhenReady = false; null }
            "stop" -> { playbackState = Player.STATE_IDLE; null }
            else -> null
        }
    } as ExoPlayer

    private val ordered = (1..40).map { "t$it" }
    private fun ids() = items.map { it.mediaId }
    private fun item(id: String) = MediaItem.Builder().setMediaId(id).build()
    private fun queue() = ordered.mapTo(ArrayList(), ::item)

    // The app uses Media3's identity shuffle order over the physically reordered queue.
    private fun previousMediaItemIndex(): Int = when {
        currentIndex > 0 -> currentIndex - 1
        repeatMode == Player.REPEAT_MODE_ALL -> items.lastIndex
        else -> C.INDEX_UNSET
    }

    private fun loadError() = ExoPlaybackException.createForSource(
        IOException("Offline"), PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
    )

    private fun failLoad(playWhenReady: Boolean = true) {
        this.playWhenReady = playWhenReady
        playbackState = Player.STATE_IDLE
        playerError = loadError()
    }

    @Test fun nextAfterFailedPlaybackPreparesTheSelectedItem() {
        val player = ShufflingPlayer(exo)
        player.setMediaItems(arrayListOf(item("stream"), item("download")))
        failLoad()

        player.seekToNext()

        assertEquals(1, currentIndex)
        assertEquals(1, preparedIndex)
        assertEquals(listOf("stream", "download"), ids())
    }

    @Test fun previousAfterFailureAtAResumePositionPreparesThePreviousItemInOnePress() {
        val player = ShufflingPlayer(exo)
        player.setMediaItems(arrayListOf(item("download"), item("stream")), 1, 12_000L)
        failLoad()

        player.seekToPrevious()

        assertEquals(0, currentIndex)
        assertEquals(0, preparedIndex)
        assertEquals(listOf("download", "stream"), ids())
    }

    @Test fun previousInALivestreamGoesBackToLiveUnlessThereIsAnEarlierItem() {
        val player = ShufflingPlayer(exo)
        player.setMediaItems(arrayListOf(item("before"), item("live")), 1, 3_000_000L)
        live = true
        player.seekToPrevious()
        assertEquals(0, currentIndex)
        assertFalse(wentLive)

        player.seekToPrevious()
        assertEquals(0, currentIndex)
        assertTrue(wentLive)
    }

    @Test fun previousFromAFailedPausedItemSelectsThePreviousItemWithRepeatOne() {
        val player = ShufflingPlayer(exo)
        player.setMediaItems(arrayListOf(item("before"), item("failed")), 1, 12_000L)
        repeatMode = Player.REPEAT_MODE_ONE
        failLoad(playWhenReady = false)

        player.seekToPrevious()

        assertEquals(0, currentIndex)
        assertNull(preparedIndex)
        assertFalse(playWhenReady)
    }

    @Test fun previousFromAFailedItemWrapsInShuffledQueueOrderWithRepeatAll() {
        val player = ShufflingPlayer(exo)
        player.setMediaItems(arrayListOf(item("failed"), item("originalLast"), item("shuffledLast")), 0, 12_000L)
        player.restoreShuffleFlag(true, order = listOf("shuffledLast", "failed", "originalLast"))
        repeatMode = Player.REPEAT_MODE_ALL
        failLoad()

        player.seekToPrevious()

        assertEquals("shuffledLast", items[currentIndex].mediaId)
        assertEquals(2, preparedIndex)
    }

    @Test fun previousWithoutAnEarlierItemKeepsTheFailedPosition() {
        val player = ShufflingPlayer(exo)
        player.setMediaItems(arrayListOf(item("failed"), item("later")), 0, 12_000L)
        failLoad()

        player.seekToPrevious()

        assertEquals(0, currentIndex)
        assertEquals(12_000L, positionMs)
        assertNull(preparedIndex)
    }

    @Test fun previousWithRepeatAllAndOnlyAFailedItemKeepsTheFailedPosition() {
        val player = ShufflingPlayer(exo)
        player.setMediaItems(arrayListOf(item("failed")), 0, 12_000L)
        repeatMode = Player.REPEAT_MODE_ALL
        failLoad()

        player.seekToPrevious()

        assertEquals(0, currentIndex)
        assertEquals(12_000L, positionMs)
        assertNull(preparedIndex)
    }

    @Test fun previousPastTheRestartThresholdRestartsAnItemDuringNormalPlayback() {
        val player = ShufflingPlayer(exo)
        player.setMediaItems(arrayListOf(item("before"), item("playing")), 1, 12_000L)
        playbackState = Player.STATE_READY
        playWhenReady = true

        player.seekToPrevious()

        assertEquals(1, currentIndex)
        assertEquals(0L, positionMs)
        assertNull(preparedIndex)
        assertTrue(playWhenReady)
    }

    @Test fun skippingWithinARestoredQueueKeepsItUnprepared() {
        val player = ShufflingPlayer(exo)
        player.setMediaItems(arrayListOf(item("before"), item("after")))

        player.seekToNext()

        assertEquals(1, currentIndex)
        assertNull(preparedIndex)
    }

    @Test fun stoppingAfterAFailedLoadPreventsASkipFromRestartingPlayback() {
        val player = ShufflingPlayer(exo)
        player.setMediaItems(arrayListOf(item("before"), item("after")))
        failLoad()
        player.stop()

        player.seekToNext()

        assertEquals(1, currentIndex)
        assertNull(preparedIndex)
    }

    @Test fun stoppingBeforeTheLoadErrorArrivesPreventsNextFromRestartingPlayback() {
        val player = ShufflingPlayer(exo)
        player.setMediaItems(arrayListOf(item("before"), item("after")))
        playbackState = Player.STATE_BUFFERING
        playWhenReady = true

        player.stop()
        playerError = loadError()
        player.seekToNext()

        assertEquals(1, currentIndex)
        assertFalse(playWhenReady)
        assertNull(preparedIndex)
    }

    @Test fun mediaItemCommandsAlsoRecoverOnlyWhenPlaybackWasRequested() {
        val player = ShufflingPlayer(exo)
        player.setMediaItems(arrayListOf(item("before"), item("after")))
        failLoad()
        player.seekToNextMediaItem()
        assertEquals(1, preparedIndex)
        failLoad()
        player.seekToPreviousMediaItem()
        assertEquals(0, preparedIndex)
    }

    @Test fun anIdlePlayerWithNoErrorDoesNotStartOnSkip() {
        val player = ShufflingPlayer(exo)
        player.setMediaItems(arrayListOf(item("before"), item("after")))
        playWhenReady = true
        player.stop()
        player.seekToNext()
        assertNull(preparedIndex)
    }

    @Test fun skippingAfterAFailedPausedLoadKeepsPlaybackPaused() {
        val player = ShufflingPlayer(exo)
        player.setMediaItems(arrayListOf(item("before"), item("after")))
        failLoad(playWhenReady = false)

        player.seekToNext()

        assertEquals(1, currentIndex)
        assertNull(preparedIndex)
    }

    @Test fun nextAtTheEndKeepsTheFailedItemSelectedAndIdle() {
        val player = ShufflingPlayer(exo)
        player.setMediaItems(arrayListOf(item("only")))
        failLoad()

        player.seekToNext()

        assertEquals(0, currentIndex)
        assertNull(preparedIndex)
    }

    @Test fun anEmptyQueueStartsAtTheFirstTracksBookmark() {
        val player = ShufflingPlayer(exo)
        player.applyAddition(listOf(item("long"), item("next")), QueueAddition(false, 1_500_000L))
        assertEquals(listOf("long", "next"), ids())
        assertEquals(0, currentIndex)
        assertEquals(1_500_000L, positionMs)
        assertEquals(0, preparedIndex)
        assertTrue(playWhenReady)
    }

    @Test fun additionsRespectAQueueRestoredBeforeDispatch() {
        val player = ShufflingPlayer(exo)
        val request = QueueAddition(false, 1_500_000L)
        player.setMediaItems(arrayListOf(item("before"), item("paused"), item("later")), 1, 14_095L)
        player.applyAddition(listOf(item("a"), item("b")), request)
        player.applyAddition(listOf(item("next")), QueueAddition(true, 0))
        assertEquals(listOf("before", "paused", "next", "later", "a", "b"), ids())
        assertEquals(1, currentIndex)
        assertEquals(14_095L, positionMs)
        assertNull(preparedIndex)
        assertFalse(playWhenReady)
    }

    @Test fun turningShuffleOffRestoresTheOrder() {
        val player = ShufflingPlayer(exo)
        player.setMediaItems(queue())
        player.shuffleModeEnabled = true
        assertNotEquals(ordered, ids())
        player.shuffleModeEnabled = false
        assertEquals(ordered, ids())
    }

    @Test fun savesReuseIndicesUntilThePlaylistOrShuffleOrderChanges() {
        val player = ShufflingPlayer(exo)
        player.setMediaItems(queue())
        player.shuffleModeEnabled = true
        val first = player.snapshotOriginalOrder(1)
        assertSame(first, player.snapshotOriginalOrder(1))
        exo.moveMediaItem(2, 3)
        val reordered = player.snapshotOriginalOrder(2)
        assertNotEquals(first, reordered)
        assertEquals(ordered, reordered!!.map { items[it].mediaId })
        player.shuffleModeEnabled = false
        assertNull(player.snapshotOriginalOrder(2))
        player.restoreShuffleFlag(true, order = ordered.reversed())
        assertEquals(ordered.indices.reversed().toList(), player.snapshotOriginalOrder(2))
    }

    @Test fun shufflingANewQueueWhileAlreadyOnKeepsItsOrder() {
        val player = ShufflingPlayer(exo)
        player.setMediaItems(queue())
        player.shuffleModeEnabled = true
        // "Shuffle" on another list: a new queue, then shuffle on again.
        player.setMediaItems(queue())
        player.shuffleModeEnabled = true
        assertNotEquals(ordered, ids())
        player.shuffleModeEnabled = false
        assertEquals(ordered, ids())
    }

    @Test fun unshuffleAfterRestartRestoresRepeatedTracksAroundMissingAndAddedEntries() {
        val player = ShufflingPlayer(exo)
        player.setMediaItems(arrayListOf(item("a"), item("b"), item("a"), item("c")))
        currentIndex = 2
        player.shuffleModeEnabled = true
        items.add(1, item("a"))
        exo.moveMediaItem(ids().indexOf("b"), 0)
        val savedQueue = ids()
        val savedOrder = player.snapshotOriginalOrder()

        val rebuilt = savedQueue.filterNot { it == "b" }.map(::item)
        val restored = ShufflingPlayer(exo)
        exo.setMediaItems(rebuilt)
        currentIndex = 0
        restored.restoreShuffleFlag(true, savedOriginalIndices = savedOrder, savedQueueIds = savedQueue)
        assertEquals(rebuilt.map { it.mediaId }, ids())
        restored.shuffleModeEnabled = false

        assertEquals(listOf("a", "a", "c", "a"), ids())
        assertEquals(1, currentIndex)
        assertSame(rebuilt[0], items[currentIndex])
        assertSame(rebuilt[1], items.last())
        assertNull(restored.snapshotOriginalOrder())
    }

    @Test fun unshuffleReturnsThePlayingDuplicateToItsOriginalSlot() {
        val player = ShufflingPlayer(exo)
        val firstA = item("a")
        val secondA = item("a")
        player.setMediaItems(arrayListOf(firstA, item("b"), secondA, item("c")))
        currentIndex = 2
        player.shuffleModeEnabled = true
        assertEquals(0, currentIndex)
        assertSame(secondA, items[currentIndex])

        player.shuffleModeEnabled = false

        assertEquals(listOf("a", "b", "a", "c"), ids())
        assertEquals(2, currentIndex)
        assertSame(firstA, items[0])
        assertSame(secondA, items[currentIndex])
    }

    @Test fun occurrenceKeysSurviveRebuiltItemsAndQueueEdits() {
        val occurrences = IdentityHashMap<MediaItem, Long>()
        fun entry(id: String, occurrence: Long) = item(id).also { occurrences[it] = occurrence }
        val player = ShufflingPlayer(exo, occurrences::get)
        val firstA = entry("a", 1)
        player.setMediaItems(arrayListOf(firstA, entry("b", 2), entry("a", 3), entry("c", 4)))
        currentIndex = 2
        player.shuffleModeEnabled = true

        items.removeAt(items.indexOfFirst { it === firstA })
        val addedA = entry("a", 5)
        items.add(1, addedA)
        items.add(2, entry("d", 6))
        exo.moveMediaItem(1, items.lastIndex)
        val playing = entry("a", 3)
        items[0] = playing
        mutations = 0
        player.shuffleModeEnabled = false

        assertEquals(listOf("b", "a", "c", "d", "a"), ids())
        assertEquals(1, currentIndex)
        assertSame(playing, items[currentIndex])
        assertSame(addedA, items.last())
        assertTrue("$mutations timeline edits to restore", mutations <= 2)
    }

    @Test fun oldSnapshotsWithoutOriginalOrderKeepTheirQueue() {
        val player = ShufflingPlayer(exo)
        player.setMediaItems(queue())
        player.restoreShuffleFlag(true)
        player.shuffleModeEnabled = false
        assertEquals(ordered, ids())
    }

    @Test fun largeShuffleKeepsThePlayingSourceAndBoundsTimelineChanges() {
        val player = ShufflingPlayer(exo)
        val original = List(2_000) { MediaItem.Builder().setMediaId("track$it").build() }
        player.setMediaItems(ArrayList(original))
        currentIndex = 789
        player.shuffleModeEnabled = true
        assertSame(original[789], items[currentIndex])
        assertEquals(0, currentIndex)
        assertTrue("$mutations timeline edits to shuffle", mutations <= 2)
        currentIndex = 621 // playback has moved since shuffle was enabled
        val playing = items[currentIndex]
        mutations = 0
        player.shuffleModeEnabled = false
        assertEquals(original, items)
        assertSame(playing, items[currentIndex])
        assertTrue("$mutations timeline edits to restore", mutations <= 2)
    }

    @Test fun legacyOrderMatchesRepeatedIdsWithoutReplacingThePlayingOccurrence() {
        val player = ShufflingPlayer(exo)
        val shuffled = listOf("added", "a", "c", "a", "b", "last", "a")
        player.setMediaItems(shuffled.mapTo(ArrayList(), ::item))
        currentIndex = 3
        val playing = items[currentIndex]
        player.restoreShuffleFlag(true, listOf("b", "a", "removed", "a", "c"))
        player.shuffleModeEnabled = false
        assertEquals(listOf("b", "a", "a", "c", "added", "last", "a"), ids())
        assertSame(playing, items[currentIndex])
        assertEquals(2, currentIndex)
    }

    private companion object {
        const val RESTART_THRESHOLD_MS = 3_000L
    }
}
