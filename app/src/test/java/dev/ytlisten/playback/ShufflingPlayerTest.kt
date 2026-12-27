package dev.ytlisten.playback

import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.lang.reflect.Proxy

class ShufflingPlayerTest {
    private val items = ArrayList<MediaItem>()
    private var shuffle = false

    /** Just the playlist half of an ExoPlayer. */
    @Suppress("UNCHECKED_CAST")
    private val exo = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ExoPlayer::class.java)) { _, method, args ->
        when (method.name) {
            "getMediaItemCount" -> items.size
            "getMediaItemAt" -> items[args[0] as Int]
            "getCurrentMediaItemIndex" -> 0
            "getShuffleModeEnabled" -> shuffle
            "setShuffleModeEnabled" -> { shuffle = args[0] as Boolean; null }
            "moveMediaItem" -> { items.add(args[1] as Int, items.removeAt(args[0] as Int)); null }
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
}
