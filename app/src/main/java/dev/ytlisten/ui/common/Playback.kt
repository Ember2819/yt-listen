package dev.ytlisten.ui.common

import dev.ytlisten.core.PlayerState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Which track is current: all a list needs, without recomposing on every position tick. */
data class PlaybackMarker(val id: String? = null, val playing: Boolean = false)

fun playbackMarker(state: Flow<PlayerState>): Flow<PlaybackMarker> =
    state.map { PlaybackMarker(it.current?.id, it.isPlaying) }.distinctUntilChanged()
