package dev.ytlisten.ui.components

import kotlin.math.roundToInt
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Constraints
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Shape
import dev.ytlisten.ui.theme.LocalReduceMotion
import dev.ytlisten.ui.theme.Motion
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Springy press feedback: the element gives a little under the finger. */
fun Modifier.pressScale(source: InteractionSource, target: Float = 0.97f): Modifier = this then PressScaleElement(source, target)

private data class PressScaleElement(val source: InteractionSource, val target: Float) : ModifierNodeElement<PressScaleNode>() {
    override fun create() = PressScaleNode(source, target)
    override fun update(node: PressScaleNode) = node.update(source, target)
    override fun InspectorInfo.inspectableProperties() {
        name = "pressScale"
        properties["target"] = target
    }
}

/**
 * A node rather than composed state: nearly everything in a list row can be pressed, and this way a row scrolling in
 * sets up no animation, and a press recomposes nothing.
 */
private class PressScaleNode(private var source: InteractionSource, private var target: Float) :
    Modifier.Node(), LayoutModifierNode, CompositionLocalConsumerModifierNode {
    private val scale = Animatable(1f)
    private var watching: Job? = null

    override fun onAttach() = watch()

    fun update(source: InteractionSource, target: Float) {
        this.target = target
        if (source === this.source) return
        this.source = source
        if (isAttached) watch()
    }

    private fun watch() {
        watching?.cancel()
        watching = coroutineScope.launch {
            // A reused or re-pointed node may have been left part way through a press.
            scale.snapTo(1f)
            val presses = ArrayList<PressInteraction.Press>()
            source.interactions.collect { interaction ->
                when (interaction) {
                    is PressInteraction.Press -> presses += interaction
                    is PressInteraction.Release -> presses -= interaction.press
                    is PressInteraction.Cancel -> presses -= interaction.press
                    else -> return@collect
                }
                val to = if (presses.isNotEmpty() && !currentValueOf(LocalReduceMotion)) target else 1f
                // Starting a new animation cancels the one running and keeps its velocity.
                launch { scale.animateTo(to, Motion.snappy()) }
            }
        }
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            placeable.placeWithLayer(0, 0) {
                scaleX = scale.value
                scaleY = scale.value
            }
        }
    }
}

@Composable
fun Modifier.tappable(
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    scale: Float = 0.97f,
    onClickLabel: String? = null,
    onLongClickLabel: String? = null,
    role: Role? = null,
    onSecondaryClick: (() -> Unit)? = onLongClick,
): Modifier {
    val source = remember { MutableInteractionSource() }
    val pointer = if (enabled) pointerHoverIcon(PointerIcon.Hand) else this
    // A mouse can open the same actions without holding down the primary button.
    val withMenu = if (enabled && onSecondaryClick != null) {
        val open by rememberUpdatedState(onSecondaryClick)
        pointer.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Main)
                    if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed &&
                        event.changes.none { it.isConsumed }
                    ) {
                        event.changes.forEach { it.consume() }
                        open()
                    }
                }
            }
        }
    } else pointer
    return withMenu.pressScale(source, scale).combinedClickable(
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
