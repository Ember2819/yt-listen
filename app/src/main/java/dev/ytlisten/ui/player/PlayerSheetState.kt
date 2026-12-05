package dev.ytlisten.ui.player

import androidx.compose.animation.core.animate
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import dev.ytlisten.ui.theme.Motion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Position of the player sheet between mini player (0) and full screen (1). */
@Stable
class PlayerSheetState(initiallyExpanded: Boolean, private val scope: CoroutineScope, private val onTarget: (Boolean) -> Unit) {
    /** Read this in layout or draw lambdas only; it changes every frame while moving. */
    var progress by mutableFloatStateOf(if (initiallyExpanded) 1f else 0f)
        private set

    /** Where the sheet is heading or resting. */
    var expanded by mutableStateOf(initiallyExpanded)
        private set

    /** Distance in pixels between the two rest positions. */
    var travel = 1f

    private var motion: Job? = null

    /** Follow the finger. Positive [delta] is downwards. */
    fun dragBy(delta: Float) {
        motion?.cancel()
        progress = (progress - delta / travel).coerceIn(0f, 1f)
    }

    /** Preview of a collapse while a predictive back gesture is held. */
    fun peek(back: Float) {
        motion?.cancel()
        progress = 1f - back.coerceIn(0f, 1f) * 0.28f
    }

    /** Spring to the nearer rest position, honouring a fling. [velocity] is in px/s, down positive. */
    fun settle(velocity: Float) {
        val target = when {
            velocity < -900f -> true
            velocity > 900f -> false
            expanded -> progress > 0.72f
            else -> progress > 0.28f
        }
        animateTo(target, -velocity / travel)
    }

    fun expand() = animateTo(true)

    fun collapse() = animateTo(false)

    private fun animateTo(target: Boolean, velocity: Float = 0f) {
        motion?.cancel()
        expanded = target
        onTarget(target)
        motion = scope.launch {
            animate(progress, if (target) 1f else 0f, velocity, Motion.sheet()) { value, _ ->
                progress = value.coerceIn(0f, 1f)
            }
        }
    }
}

@Composable
fun rememberPlayerSheetState(): PlayerSheetState {
    val scope = rememberCoroutineScope()
    val saved = rememberSaveable { mutableStateOf(false) }
    return remember { PlayerSheetState(saved.value, scope) { saved.value = it } }
}
