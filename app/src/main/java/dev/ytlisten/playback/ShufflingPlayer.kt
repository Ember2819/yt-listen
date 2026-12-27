package dev.ytlisten.playback

import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder

/**
 * Shuffle implemented by physically reordering the playlist (current item first, rest shuffled) while ExoPlayer
 * uses an identity shuffle order. This keeps "queue order == play order", so the UI's queue, "play next" and
 * drag-to-reorder behave intuitively, and works the same for every controller (notification, Bluetooth, Auto).
 * Turning shuffle off restores the original order.
 */
@UnstableApi
class ShufflingPlayer(private val exo: ExoPlayer) : ForwardingPlayer(exo) {
    /** Media ids in pre-shuffle order, or null if the current order is the original. */
    internal var originalOrder: List<String>? = null
        private set

    init {
        exo.setShuffleOrder(ShuffleOrder.UnshuffledShuffleOrder(0))
    }

    override fun setShuffleModeEnabled(shuffleModeEnabled: Boolean) {
        // Already on: the queue is shuffled, and doing it again would lose the original order.
        if (shuffleModeEnabled == exo.shuffleModeEnabled) return
        if (shuffleModeEnabled) shuffleNow() else unshuffleNow()
        exo.shuffleModeEnabled = shuffleModeEnabled
    }

    /** Restores the shuffle flag without reordering (used when restoring an already-shuffled persisted queue). */
    fun restoreShuffleFlag(enabled: Boolean, order: List<String>? = null) {
        originalOrder = order.takeIf { enabled }
        exo.shuffleModeEnabled = enabled
    }

    private fun ids(): List<String> = (0 until exo.mediaItemCount).map { exo.getMediaItemAt(it).mediaId }

    private fun shuffleNow() {
        originalOrder = ids()
        val n = exo.mediaItemCount
        if (n < 2) return
        val cur = exo.currentMediaItemIndex.coerceIn(0, n - 1)
        applyPermutation(listOf(cur) + (0 until n).filter { it != cur }.shuffled())
    }

    private fun unshuffleNow() {
        val orig = originalOrder ?: return
        originalOrder = null
        val cur = ids()
        // Match repeated ids in queue order. Scanning the whole queue for every id is quadratic.
        val positions = mutableMapOf<String, ArrayDeque<Int>>()
        cur.forEachIndexed { i, id -> positions.getOrPut(id) { ArrayDeque() }.addLast(i) }
        val used = BooleanArray(cur.size)
        val target = ArrayList<Int>(cur.size)
        for (id in orig) {
            val index = positions[id]?.removeFirstOrNull() ?: continue
            used[index] = true
            target += index
        }
        // Tracks added during shuffle follow the original queue in their current relative order.
        cur.indices.filterTo(target) { !used[it] }
        applyPermutation(target)
    }

    /** Keep the playing source (including its buffer and position) and replace only the ranges around it. */
    private fun applyPermutation(target: List<Int>) {
        if (target.indices.all { target[it] == it }) return
        val current = exo.currentMediaItemIndex
        val destination = target.indexOf(current)
        if (destination < 0) return
        // Read both sides first. Each change publishes a new timeline and can shift every subsequent index.
        val before = target.subList(0, destination).map(exo::getMediaItemAt)
        val after = target.subList(destination + 1, target.size).map(exo::getMediaItemAt)
        if (current > 0 || before.isNotEmpty()) exo.replaceMediaItems(0, current, before)
        if (current < target.lastIndex || after.isNotEmpty()) {
            exo.replaceMediaItems(destination + 1, exo.mediaItemCount, after)
        }
    }

    private fun afterNewPlaylist() {
        if (exo.shuffleModeEnabled) shuffleNow() else originalOrder = null
    }

    override fun setMediaItems(mediaItems: MutableList<MediaItem>) {
        super.setMediaItems(mediaItems); afterNewPlaylist()
    }

    override fun setMediaItems(mediaItems: MutableList<MediaItem>, resetPosition: Boolean) {
        super.setMediaItems(mediaItems, resetPosition); afterNewPlaylist()
    }

    override fun setMediaItems(mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long) {
        super.setMediaItems(mediaItems, startIndex, startPositionMs); afterNewPlaylist()
    }

    override fun setMediaItem(mediaItem: MediaItem) {
        super.setMediaItem(mediaItem); afterNewPlaylist()
    }

    override fun setMediaItem(mediaItem: MediaItem, startPositionMs: Long) {
        super.setMediaItem(mediaItem, startPositionMs); afterNewPlaylist()
    }

    override fun setMediaItem(mediaItem: MediaItem, resetPosition: Boolean) {
        super.setMediaItem(mediaItem, resetPosition); afterNewPlaylist()
    }
}
