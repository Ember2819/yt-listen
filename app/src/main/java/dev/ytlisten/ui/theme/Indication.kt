package dev.ytlisten.ui.theme

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import kotlinx.coroutines.launch

private const val PRESSED = 0.08f
private const val FOCUSED = 0.14f

/** Press and focus feedback: a flat slate tint that arrives at once and lets go softly. No ripple. */
data class SlateIndication(private val tint: Color) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = TintNode(interactionSource, tint)

    private class TintNode(private val source: InteractionSource, private val tint: Color) : Modifier.Node(), DrawModifierNode {
        private val alpha = Animatable(0f)
        private var presses = 0
        private var focuses = 0

        override fun onAttach() {
            presses = 0
            focuses = 0
            coroutineScope.launch {
                source.interactions.collect { interaction ->
                    when (interaction) {
                        is PressInteraction.Press -> presses++
                        is PressInteraction.Release, is PressInteraction.Cancel -> presses--
                        is FocusInteraction.Focus -> focuses++
                        is FocusInteraction.Unfocus -> focuses--
                        else -> return@collect
                    }
                    val target = when {
                        presses > 0 -> PRESSED
                        focuses > 0 -> FOCUSED
                        else -> 0f
                    }
                    launch {
                        if (target > alpha.value) alpha.snapTo(target) else alpha.animateTo(target, tween(220)) { invalidateDraw() }
                        invalidateDraw()
                    }
                }
            }
        }

        override fun ContentDrawScope.draw() {
            drawContent()
            val value = alpha.value
            if (value > 0f) drawRect(tint, alpha = value)
        }
    }
}
