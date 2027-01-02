package org.quietly.app.ui

import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** A flat tint while something is pressed or under the pointer, and a ring when the keyboard got there. */
internal class PressIndication(private val tint: Color, private val ring: Color) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = Node(interactionSource, tint, ring)
    override fun equals(other: Any?) = other is PressIndication && other.tint == tint && other.ring == ring
    override fun hashCode() = 31 * tint.hashCode() + ring.hashCode()

    private class Node(private val source: InteractionSource, private val tint: Color, private val ring: Color) :
        Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {
        private val active = mutableSetOf<Interaction>()

        override fun onAttach() {
            coroutineScope.launch {
                source.interactions.collect {
                    when (it) {
                        is PressInteraction.Press, is HoverInteraction.Enter, is FocusInteraction.Focus -> active += it
                        is PressInteraction.Release -> active -= it.press
                        is PressInteraction.Cancel -> active -= it.press
                        is HoverInteraction.Exit -> active -= it.enter
                        is FocusInteraction.Unfocus -> active -= it.focus
                    }
                    invalidateDraw()
                }
            }
        }

        override fun ContentDrawScope.draw() {
            drawContent()
            if (active.any { it !is FocusInteraction }) drawRect(tint)
            val keys: InputModeManager = currentValueOf(LocalInputModeManager)
            if (keys.inputMode == InputMode.Keyboard && active.any { it is FocusInteraction }) {
                val w = 2.dp.toPx()
                drawRoundRect(ring, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), CornerRadius(12.dp.toPx()), Stroke(w))
            }
        }
    }
}
