package dev.ytlisten.playback

import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class ShufflingPlayerTest {
    private val items = ArrayList<MediaItem>()
    private var shuffle = false
    private var currentIndex = 0
    private var mutations = 0

    /** Just the playlist half of an ExoPlayer. */
    @Suppress("UNCHECKED_CAST")
    private val exo = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ExoPlayer::class.java)) { _, method, args ->
        when (method.name) {
            "getMediaItemCount" -> items.size
            "getMediaItemAt" -> items[args[0] as Int]
            "getCurrentMediaItemIndex" -> currentIndex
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
            "setMediaItems" -> { items.clear(); items += args[0] as List<MediaItem>; null }
            else -> null
        }
    } as ExoPlayer

    private val ordered = (1..40).map { "t$it" }
    private fun ids() = items.map { it.mediaId }
    private fun queue() = ordered.mapTo(ArrayList()) { MediaItem.Builder().setMediaId(it).build() }

    @Test fun turningShuffleOffRestoresTheOrder() {
        val player = ShufflingPlayer(exo)
        player.setMediaItems(queue())
        player.shuffleModeEnabled = true
        assertNotEquals(ordered, ids())
        player.shuffleModeEnabled = false
        assertEquals(ordered, ids())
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

    @Test fun unshuffleAfterRestartRestoresTheOriginalOrderAndKeepsEdits() {
        val player = ShufflingPlayer(exo)
        player.setMediaItems(queue())
        player.shuffleModeEnabled = true
        val original = player.originalOrder
        val removed = items.removeAt(4).mediaId
        items.add(2, MediaItem.Builder().setMediaId("added").build())
        val shuffled = ids()
        val restored = ShufflingPlayer(exo)
        restored.restoreShuffleFlag(true, original)
        assertEquals(shuffled, ids())
        restored.shuffleModeEnabled = false
        assertEquals(ordered - removed + "added", ids())
        assertEquals(null, restored.originalOrder)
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

    @Test fun restoresRepeatedIdsWithoutReplacingThePlayingOccurrence() {
        val player = ShufflingPlayer(exo)
        val shuffled = listOf("added", "a", "c", "a", "b", "last", "a")
        player.setMediaItems(shuffled.mapTo(ArrayList()) { MediaItem.Builder().setMediaId(it).build() })
        currentIndex = 3
        val playing = items[currentIndex]
        player.restoreShuffleFlag(true, listOf("b", "a", "removed", "a", "c"))
        player.shuffleModeEnabled = false
        assertEquals(listOf("b", "a", "a", "c", "added", "last", "a"), ids())
        assertSame(playing, items[currentIndex])
        assertEquals(2, currentIndex)
    }
}
