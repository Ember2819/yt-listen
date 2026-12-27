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
        val remaining = cur.indices.toMutableList()
        val target = ArrayList<Int>(cur.size)
        for (id in orig) {
            val pos = remaining.indexOfFirst { cur[it] == id }
            if (pos >= 0) target += remaining.removeAt(pos)
        }
        target += remaining // items added while shuffled go at the end
        applyPermutation(target)
    }

    /** [target]`[k]` = current index of the item that should end up at position k. */
    private fun applyPermutation(target: List<Int>) {
        val working = target.indices.toMutableList() // working[pos] = original index currently at pos
        for (k in target.indices) {
            val from = working.indexOf(target[k])
            if (from != k) {
                exo.moveMediaItem(from, k)
                working.add(k, working.removeAt(from))
            }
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
