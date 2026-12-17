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

/** The front trace follows the spectrum. Each successive trace trails it a little further. */
@Stable
class VisualizerLevels {
    val traces = Array(7) { FloatArray(AudioSpectrum.BANDS) }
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
        val trail = 1f - exp(-dt / 0.052f)
        var changed = false
        var moving = false
        for (line in traces.indices) {
            val trace = traces[line]
            val target = if (line == 0) raw else traces[line - 1]
            for (i in trace.indices) {
                val delta = target[i] - trace[i]
                val rate = if (line > 0) trail else if (delta > 0) attack else release
                val next = if (abs(delta) < 0.001f) target[i] else trace[i] + delta * rate
                if (next != trace[i]) changed = true
                if (next > 0f) moving = true
                trace[i] = next
            }
        }
        if (changed) frame++
        return moving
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
