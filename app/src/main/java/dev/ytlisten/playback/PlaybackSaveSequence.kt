package dev.ytlisten.playback

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Enqueue saves and capture their tail on the player thread. The writes outlive any one service. */
internal class PlaybackSaveSequence(private val writeScope: CoroutineScope) {
    var lastSave: Job? = null
        private set

    fun enqueue(save: suspend () -> Unit) {
        val previous = lastSave
        lastSave = writeScope.launch {
            previous?.join()
            save()
        }
    }
}
