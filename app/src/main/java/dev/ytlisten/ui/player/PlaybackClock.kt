package dev.ytlisten.ui.player

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.ytlisten.core.PlayerController
import dev.ytlisten.core.PlayerState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private data class Tick(
    val id: String?,
    val position: Long,
    val duration: Long,
    val buffered: Long,
    val running: Boolean,
    val speed: Float,
)

private fun PlayerState.tick() = Tick(
    id = current?.id,
    position = positionMs,
    duration = if (durationMs > 0) durationMs else (current?.durationSec?.coerceAtLeast(0) ?: 0) * 1000,
    buffered = bufferedMs,
    running = isPlaying && !isBuffering,
    speed = speed,
)

/**
 * Playback position, smoothed between engine updates. All values are state-backed so that only
 * the draw lambdas and time labels that read them react to a tick.
 */
@Stable
class PlaybackClock {
    var positionMs by mutableLongStateOf(0L)
        internal set
    var durationMs by mutableLongStateOf(0L)
        internal set
    var bufferedMs by mutableLongStateOf(0L)
        internal set

    val fraction: Float
        get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f

    val bufferedFraction: Float
        get() = if (durationMs > 0) (bufferedMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
}

@Composable
fun rememberPlaybackClock(player: PlayerController): PlaybackClock {
    val clock = remember(player) { PlaybackClock() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(player, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            player.state.map { it.tick() }.distinctUntilChanged().collectLatest { tick ->
                clock.positionMs = tick.position
                clock.durationMs = tick.duration
                clock.bufferedMs = tick.buffered
                if (!tick.running) return@collectLatest
                val anchor = SystemClock.elapsedRealtime()
                while (true) {
                    delay(250)
                    // Never run far ahead of the engine if its updates stall.
                    val advanced = ((SystemClock.elapsedRealtime() - anchor) * tick.speed).toLong().coerceAtMost(4000)
                    val next = tick.position + advanced
                    clock.positionMs = if (tick.duration > 0) next.coerceAtMost(tick.duration) else next
                }
            }
        }
    }
    return clock
}
