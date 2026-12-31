package dev.ytlisten.playback

import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder

/**
 * Shuffle implemented by physically reordering the playlist (current item first, rest shuffled) while ExoPlayer
 * uses an identity shuffle order. This keeps "queue order == play order", so the UI's queue, "play next" and
 * drag-to-reorder behave intuitively, and works the same for every controller (notification, Bluetooth, Auto).
 * Turning shuffle off restores the original order.
 *
 * @param queueOccurrence a stable token for each queue entry, or null if the entry has no token
 */
@UnstableApi
class ShufflingPlayer(
    private val exo: ExoPlayer,
    private val queueOccurrence: (MediaItem) -> Long? = { null },
) : ForwardingPlayer(exo) {
    /** Occurrence keys in pre-shuffle order, or null if the current order is the original. */
    private var originalOrder: List<Any>? = null
        set(value) {
            field = value
            savedIndices = null
        }
    private var savedIndices: Pair<Long, List<Int>>? = null

    init {
        exo.setShuffleOrder(ShuffleOrder.UnshuffledShuffleOrder(0))
    }

    override fun seekToNext() = skip(exo::seekToNext)

    override fun seekToPrevious() {
        if (exo.isCurrentMediaItemLive) {
            // The start of a livestream is only as far back as it can be rewound, which is no place to go back to.
            if (exo.hasPreviousMediaItem()) seekToPreviousMediaItem() else exo.seekToDefaultPosition()
            return
        }
        if (exo.playbackState != Player.STATE_IDLE || exo.playerError == null) {
            skip(exo::seekToPrevious)
            return
        }
        // Use the timeline's previous item even when the failed position is past the restart threshold.
        val previousIndex = exo.previousMediaItemIndex
        if (previousIndex != C.INDEX_UNSET && previousIndex != exo.currentMediaItemIndex) {
            seekToPreviousMediaItem()
        }
    }

    override fun seekToNextMediaItem() = skip(exo::seekToNextMediaItem)

    override fun seekToPreviousMediaItem() = skip(exo::seekToPreviousMediaItem)

    override fun stop() {
        // ExoPlayer retains playWhenReady on stop, and a queued load error can arrive later.
        exo.pause()
        exo.stop()
    }

    private inline fun skip(seek: () -> Unit) {
        val previousIndex = exo.currentMediaItemIndex
        seek()
        // An idle seek changes the selection without loading it. Honor the existing play intent
        // when a manual skip leaves a failed item.
        if (exo.currentMediaItemIndex != previousIndex && exo.playbackState == Player.STATE_IDLE &&
            exo.playWhenReady && exo.playerError != null
        ) {
            exo.prepare()
        }
    }

    override fun setShuffleModeEnabled(shuffleModeEnabled: Boolean) {
        // Already on: the queue is shuffled, and doing it again would lose the original order.
        if (shuffleModeEnabled == exo.shuffleModeEnabled) return
        if (shuffleModeEnabled) shuffleNow() else unshuffleNow()
        exo.shuffleModeEnabled = shuffleModeEnabled
    }

    /** Restores the shuffle flag without reordering (used when restoring an already-shuffled persisted queue). */
    fun restoreShuffleFlag(
        enabled: Boolean,
        order: List<String>? = null,
        savedOriginalIndices: List<Int>? = null,
        savedQueueIds: List<String> = emptyList(),
    ) {
        originalOrder = if (enabled && (savedOriginalIndices != null || order != null)) {
            val queue = items()
            val ids = queue.map { it.mediaId }
            val indices = savedOriginalIndices?.let { remapOriginalIndices(savedQueueIds, ids, it) }
                ?: order?.let { indicesInOriginalOrder(it, ids) }
            indices?.map { occurrenceKey(queue[it]) }
        } else {
            null
        }
        exo.shuffleModeEnabled = enabled
    }

    /** Position-only saves share one mapping per playlist revision. Unshuffle always reads the live queue. */
    internal fun snapshotOriginalOrder(queueRevision: Long? = null): List<Int>? {
        val order = originalOrder ?: return null
        if (queueRevision != null) savedIndices?.let { (revision, indices) ->
            if (revision == queueRevision) return indices
        }
        val indices = indicesInOriginalOrder(order, items().map(::occurrenceKey))
        if (queueRevision != null) savedIndices = queueRevision to indices
        return indices
    }

    private fun items(): List<MediaItem> = List(exo.mediaItemCount, exo::getMediaItemAt)

    private fun occurrenceKey(item: MediaItem): Any = queueOccurrence(item) ?: ItemReference(item)

    // Supports callers whose queue entries carry no occurrence token and retain their MediaItem instances.
    private class ItemReference(private val item: MediaItem) {
        override fun equals(other: Any?): Boolean = other is ItemReference && item === other.item
        override fun hashCode(): Int = System.identityHashCode(item)
    }

    private fun shuffleNow() {
        originalOrder = items().map(::occurrenceKey)
        val n = exo.mediaItemCount
        if (n < 2) return
        val cur = exo.currentMediaItemIndex.coerceIn(0, n - 1)
        applyPermutation(listOf(cur) + (0 until n).filter { it != cur }.shuffled())
    }

    private fun unshuffleNow() {
        val original = snapshotOriginalOrder() ?: return
        originalOrder = null
        val count = exo.mediaItemCount
        val used = BooleanArray(count)
        original.forEach { used[it] = true }
        val target = ArrayList<Int>(count)
        target.addAll(original)
        // Tracks added during shuffle follow the original queue in their current relative order.
        (0 until count).filterTo(target) { !used[it] }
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

    // Media3 reapplies the result of onPlaybackResumption with setMediaItems, even when startup
    // already installed those exact sources. A local tag keeps this distinct from a real playlist
    // replacement, including if another controller edits the queue before the callback returns.
    private object ResumeInstalledQueue

    internal fun itemsForResumption(): List<MediaItem> = List(exo.mediaItemCount) { index ->
        val item = exo.getMediaItemAt(index)
        if (index == 0) item.buildUpon().setTag(ResumeInstalledQueue).build() else item
    }

    private fun afterNewPlaylist() {
        if (exo.shuffleModeEnabled) shuffleNow() else originalOrder = null
    }

    override fun addMediaItems(mediaItems: MutableList<MediaItem>) {
        val addition = mediaItems.firstOrNull()?.localConfiguration?.tag as? QueueAddition
            ?: return super.addMediaItems(mediaItems)
        val items = mediaItems.toMutableList()
        items[0] = items.first().buildUpon().setTag(null).build()
        applyAddition(items, addition)
    }

    /** Decide on the player thread, after restore and any earlier commands. */
    internal fun applyAddition(items: List<MediaItem>, addition: QueueAddition) {
        if (exo.mediaItemCount == 0) {
            originalOrder = null
            exo.setMediaItems(items, 0, startPosition(addition.startMs))
            exo.prepare()
            exo.play()
        } else if (addition.playNext) {
            exo.addMediaItems(exo.currentMediaItemIndex + 1, items)
        } else {
            exo.addMediaItems(items)
        }
    }

    override fun setMediaItems(mediaItems: MutableList<MediaItem>) {
        super.setMediaItems(mediaItems); afterNewPlaylist()
    }

    override fun setMediaItems(mediaItems: MutableList<MediaItem>, resetPosition: Boolean) {
        super.setMediaItems(mediaItems, resetPosition); afterNewPlaylist()
    }

    override fun setMediaItems(mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long) {
        if (mediaItems.firstOrNull()?.localConfiguration?.tag === ResumeInstalledQueue) {
            if (exo.playbackState == Player.STATE_ENDED && startIndex == 0 && exo.mediaItemCount > 0) exo.seekToDefaultPosition(0)
            return
        }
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
