package dev.ytlisten.playback

import androidx.media3.common.Player
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal const val BOOKMARK_SEEK_WINDOW_MS = 5_000L

/** Per-player bookmark and seek state. Called on the player thread. */
internal class PlaybackBookmarks(
    private val playerScope: CoroutineScope,
    private val saves: PlaybackSaveSequence,
    private val readPosition: suspend (String) -> Long,
    private val writePosition: suspend (String, Long) -> Unit,
) {
    data class Item(val id: String, val occurrence: Long)

    private var resumeLookup: Job? = null
    private var resumeItem: Item? = null
    private var autoTransitionFrom: String? = null
    private var seekToAnotherItem = false

    val isResuming: Boolean get() = resumeLookup?.isActive == true

    fun enqueueQueueSave(
        item: Item?,
        positionMs: Long,
        save: suspend (positionMs: Long, bookmarkSettled: Boolean) -> Unit,
    ) {
        val settled = !isResuming
        val pendingId = item?.takeIf { !settled && it == resumeItem && positionMs < BOOKMARK_SEEK_WINDOW_MS }?.id
        val read = readPosition
        saves.enqueue {
            // The service may be destroyed before it can apply the seek. Resolve the saved position in
            // write order, independently of the player lookup, and leave the library bookmark intact.
            val bookmark = if (pendingId == null) 0L else try {
                read(pendingId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                0L
            }
            save(bookmark.takeIf { it > 0 } ?: positionMs, settled)
        }
    }

    suspend fun resumePosition(id: String): Long = readAfterSave(id, saves.lastSave)

    private suspend fun readAfterSave(id: String, previous: Job?): Long {
        previous?.join()
        return readPosition(id)
    }

    fun onDiscontinuity(reason: Int, outgoingId: String?, windowChanged: Boolean) {
        // Media3 dispatches this before the matching item transition, if there is one.
        autoTransitionFrom = outgoingId.takeIf { reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION }
        seekToAnotherItem = reason == Player.DISCONTINUITY_REASON_SEEK && windowChanged
        if (reason == Player.DISCONTINUITY_REASON_SEEK || windowChanged) cancelResume()
    }

    fun onPlaylistChanged(currentItem: Item?) {
        if (resumeItem != currentItem) cancelResume()
    }

    fun onTransition(item: Item?, reason: Int, hasPlaybackError: Boolean, seek: (Item, Long) -> Unit) {
        cancelResume()
        val automatic = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO
        val repeated = reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
        val shouldResume = automatic || (reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK && seekToAnotherItem)
        // Require an item transition too. An automatic discontinuity can be within a single item.
        if ((automatic || repeated) && !hasPlaybackError) autoTransitionFrom?.let(::clear)
        finishEventBatch()
        if (item == null || !shouldResume) return
        resumeItem = item
        val previous = saves.lastSave
        resumeLookup = playerScope.launch {
            val position = readAfterSave(item.id, previous)
            ensureActive()
            if (position > 0) seek(item, position)
        }
    }

    fun finishEventBatch() {
        autoTransitionFrom = null
        seekToAnotherItem = false
    }

    fun onQueueEnded(id: String?, position: Long, duration: Long) {
        cancelResume()
        // Media3 can also enter ENDED after an edit or an unresolved seek.
        if (id != null && duration > 0 && position >= duration) clear(id)
    }

    private fun clear(id: String) {
        // Capture the writer alone so the application job drops all references to the player state.
        val write = writePosition
        saves.enqueue { write(id, 0) }
    }

    private fun cancelResume() {
        resumeLookup?.cancel()
        resumeLookup = null
        resumeItem = null
    }
}
