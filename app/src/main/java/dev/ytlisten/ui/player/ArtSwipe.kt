package dev.ytlisten.ui.player

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import dev.ytlisten.ui.theme.Motion

/** Horizontal displacement of the large artwork while swiping between tracks. */
@Stable
class ArtSwipe {
    var offset by mutableFloatStateOf(0f)

    suspend fun settle() {
        animate(offset, 0f, animationSpec = Motion.snappy()) { value, _ -> offset = value }
    }

    /** Throw the artwork off one side, change track, and bring the new one in from the other. */
    suspend fun fling(direction: Int, width: Float, velocity: Float, change: () -> Unit) {
        animate(offset, direction * width, velocity, tween(170)) { value, _ -> offset = value }
        change()
        offset = -direction * width * 0.6f
        settle()
    }
}
