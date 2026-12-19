package dev.ytlisten.ui.dither

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import dev.ytlisten.core.AudioSpectrum
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max

/**
 * The spectrum as drawn: [bands] rise quickly and fall back more slowly, and each band's [peaks] cap holds its
 * recent high for a moment before dropping under gravity.
 */
@Stable
class VisualizerLevels {
    val bands = FloatArray(AudioSpectrum.BANDS)
    val peaks = FloatArray(AudioSpectrum.BANDS)
    private val hold = FloatArray(AudioSpectrum.BANDS)
    private val fall = FloatArray(AudioSpectrum.BANDS)
    private val raw = FloatArray(AudioSpectrum.BANDS)
    private var last = 0L
    var frame by mutableIntStateOf(0)
        private set

    internal fun update(now: Long, live: Boolean): Boolean {
        if (live) AudioSpectrum.read(now, raw) else raw.fill(0f)
        val dt = ((now - last) / 1e9f).coerceIn(0f, 0.08f)
        last = now
        // Time constants keep the same attack and release on 60, 90 and 120 Hz screens.
        val attack = 1f - exp(-dt / 0.032f)
        val release = 1f - exp(-dt / 0.14f)
        var changed = false
        var moving = false
        for (i in bands.indices) {
            val delta = raw[i] - bands[i]
            val level = if (abs(delta) < 0.001f) raw[i] else bands[i] + delta * (if (delta > 0) attack else release)
            var peak = peaks[i]
            when {
                level >= peak -> {
                    peak = level
                    hold[i] = PEAK_HOLD_S
                    fall[i] = 0f
                }
                hold[i] > 0f -> hold[i] -= dt
                else -> {
                    fall[i] += PEAK_GRAVITY * dt
                    peak = max(level, peak - fall[i] * dt).let { if (it < 0.002f) 0f else it }
                }
            }
            if (level != bands[i] || peak != peaks[i]) changed = true
            if (level > 0f || peak > 0f) moving = true
            bands[i] = level
            peaks[i] = peak
        }
        if (changed) frame++
        return moving
    }

    private companion object {
        const val PEAK_HOLD_S = 0.32f
        /** Full height per second, per second: a cap from the top lands in about 0.8 s. */
        const val PEAK_GRAVITY = 3f
    }
}

@Composable
fun rememberVisualizer(wanted: Boolean): VisualizerLevels {
    val levels = remember { VisualizerLevels() }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val running = wanted && lifecycle.isAtLeast(Lifecycle.State.STARTED)
    DisposableEffect(running) {
        AudioSpectrum.listening = running
        onDispose {
            AudioSpectrum.listening = false
            AudioSpectrum.clear()
        }
    }
    LaunchedEffect(running) {
        var last = 0L
        while (true) {
            val now = withFrameNanos { it }
            if (now - last < 16_000_000L) continue
            last = now
            if (!levels.update(now, running) && !running) break
        }
    }
    return levels
}
