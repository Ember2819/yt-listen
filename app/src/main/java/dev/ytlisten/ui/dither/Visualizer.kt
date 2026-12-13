package dev.ytlisten.ui.dither

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import dev.ytlisten.core.AudioSpectrum
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlin.math.exp

/**
 * Smoothed music levels for drawing: bands rise quickly and fall slowly, the way a meter's
 * needle does, and [pulse] jumps to 1 on each beat and decays. Everything is read while drawing;
 * [frame] changes once per update so draws that read it are invalidated.
 */
@Stable
class VisualizerLevels {
    val bands = FloatArray(AudioSpectrum.BANDS)
    private val raw = FloatArray(AudioSpectrum.BANDS)

    var frame by mutableIntStateOf(0)
        private set

    /** Low end, 0..1. */
    var bass by mutableFloatStateOf(0f)
        private set

    /** Mean of all bands, 0..1. */
    var energy by mutableFloatStateOf(0f)
        private set

    /** 1 at a beat, decaying over about half a second. */
    var pulse by mutableFloatStateOf(0f)
        private set

    /** Seconds since the last beat (large when there was none). */
    var beatAge by mutableFloatStateOf(99f)
        private set

    internal fun update(now: Long, live: Boolean): Boolean {
        val age = if (live) AudioSpectrum.read(now, raw) else {
            raw.fill(0f)
            99f
        }
        var sum = 0f
        for (i in bands.indices) {
            val target = raw[i]
            val current = bands[i]
            bands[i] = current + (target - current) * if (target > current) 0.55f else 0.13f
            sum += bands[i]
        }
        energy = sum / bands.size
        bass = (bands[0] + bands[1] + bands[2]) / 3f
        beatAge = age
        pulse = if (age < 3f) exp(-age * 5.5f) else 0f
        frame++
        return energy > 0.002f || pulse > 0.002f
    }
}

/**
 * Levels that follow the music while [wanted] and the app is in the foreground; once stopped they settle to silence and the frame
 * loop ends. Tells the analyser to work only while someone is watching.
 */
@Composable
fun rememberVisualizer(wanted: Boolean): VisualizerLevels {
    val levels = remember { VisualizerLevels() }
    // Backgrounded with music playing, the screen stays composed: stop analysing anyway.
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val running = wanted && lifecycle.isAtLeast(Lifecycle.State.STARTED)
    DisposableEffect(running) {
        AudioSpectrum.listening = running
        onDispose { AudioSpectrum.listening = false }
    }
    LaunchedEffect(running) {
        while (true) {
            withFrameNanos { }
            val moving = levels.update(System.nanoTime(), running)
            if (!running && !moving) break
        }
    }
    return levels
}
