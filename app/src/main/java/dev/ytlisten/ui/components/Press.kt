package dev.ytlisten.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import dev.ytlisten.ui.theme.LocalReduceMotion
import dev.ytlisten.ui.theme.Motion

/** Springy press feedback: the element gives a little under the finger. */
fun Modifier.pressScale(source: InteractionSource, target: Float = 0.97f): Modifier = composed {
    val pressed by source.collectIsPressedAsState()
    val still = LocalReduceMotion.current
    val scale = animateFloatAsState(if (pressed && !still) target else 1f, Motion.snappy(), label = "press")
    Modifier.graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }
}

fun Modifier.tappable(
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    scale: Float = 0.97f,
    onClickLabel: String? = null,
    onLongClickLabel: String? = null,
    role: Role? = null,
): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    pressScale(source, scale).combinedClickable(
        interactionSource = source,
        indication = LocalIndication.current,
        enabled = enabled,
        onClickLabel = onClickLabel,
        role = role,
        onLongClickLabel = onLongClickLabel,
        onLongClick = onLongClick,
        onClick = onClick,
    )
}
