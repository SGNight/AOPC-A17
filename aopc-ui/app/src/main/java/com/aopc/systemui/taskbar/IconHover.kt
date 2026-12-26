package com.aopc.systemui.taskbar

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale

/**
 * The hover treatment for a taskbar icon.
 *
 * The taskbar is a mouse-driven surface. The nav cluster already blooms a halo where the
 * pointer landed and the drag already lifts the icon it grabs, but every other icon in
 * the bar answered the pointer with the stock ripple, which spreads from the centre and
 * says nothing about where the mouse is.
 *
 * The treatment goes on the **icon glyph**, not on the 56dp touch box: the touch box
 * keeps its size so the hit target does not change, and the glyph inside scales.
 *
 * @param scale how far the icon grows under the pointer.
 */
@Composable
fun Modifier.taskbarHover(
    interactionSource: MutableInteractionSource,
    scale: Float = 1.06f,
): Modifier {
    val hovered by interactionSource.collectIsHoveredAsState()
    val animated by
        animateFloatAsState(
            targetValue = if (hovered) scale else 1f,
            animationSpec = spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMedium),
            label = "taskbarHoverScale",
        )
    // hoverable() is what turns the pointer's hover events into the state above. It only
    // listens to the hover stream, which is separate from the touch stream, so it does not
    // interfere with the click or the long press that sit on the same icon.
    return this.hoverable(interactionSource).scale(animated)
}
