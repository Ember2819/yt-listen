package dev.ytlisten.ui.components

import kotlin.math.roundToInt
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
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Shape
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

/**
 * The expressive press: a round control squares off under the finger and springs back round on
 * release. [restPercent] and [pressedPercent] are corner sizes as a percentage of the short side
 * (50 is fully round). [selected] holds it at [selectedPercent], the way a toggled button reads.
 */
@Composable
fun rememberMorphShape(
    source: InteractionSource,
    restPercent: Float = 50f,
    pressedPercent: Float = 30f,
    selected: Boolean = false,
    selectedPercent: Float = 32f,
): Shape {
    val pressed by source.collectIsPressedAsState()
    val still = LocalReduceMotion.current
    val target = when {
        pressed && !still -> pressedPercent
        selected -> selectedPercent
        else -> restPercent
    }
    val percent by animateFloatAsState(target, if (pressed) Motion.press() else Motion.springy(), label = "morph")
    // CornerSize(Int) is a percentage of the short side; CornerSize(Float) would be pixels.
    return RoundedCornerShape(CornerSize(percent.coerceIn(0f, 50f).roundToInt()))
}
