package dev.ytlisten.ui.dither

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import design.dither.dither.VisualizerLevels
import dev.ytlisten.core.AudioSpectrum

/**
 * Levels that follow the music while [wanted] and the app is in the foreground; once stopped they settle to silence and the frame
 * loop ends. Tells the analyser to work only while someone is watching.
 */
@Composable
fun rememberVisualizer(wanted: Boolean): VisualizerLevels {
    val levels = remember { VisualizerLevels(AudioSpectrum.BANDS) }
    // Backgrounded with music playing, the screen stays composed: stop analysing anyway.
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val running = wanted && lifecycle.isAtLeast(Lifecycle.State.STARTED)
    DisposableEffect(running) {
        AudioSpectrum.listening = running
        onDispose { AudioSpectrum.listening = false }
    }
    LaunchedEffect(running) {
        val raw = FloatArray(AudioSpectrum.BANDS)
        while (true) {
            withFrameNanos { }
            val moving = if (running) levels.push(raw, AudioSpectrum.read(System.nanoTime(), raw)) else levels.push(null)
            if (!running && !moving) break
        }
    }
    return levels
}
