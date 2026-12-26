package com.aopc.keymapper

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope

/**
 * The crosshair: a small cross in the middle of the screen, over the game.
 *
 * <p>The ink is white with a dark line under it, so the cross reads on a bright game and
 * on a dark one: a white line on white art is nothing at all.
 */
@Composable
internal fun CrosshairCanvas(
    /** The distance from the centre to the tip of an arm, in pixels. */
    arm: Float,
    /** The line's thickness, in pixels. */
    stroke: Float,
) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        // The gap in the middle: the point the player aims with is a hole, not a blob.
        val gap = Math.max(1f, arm * 0.18f)

        // The dark line under the white one, so the cross reads on any art.
        arms(cx, cy, gap, arm, Color(0x8C000000), stroke * 2f)
        arms(cx, cy, gap, arm, Color(0xE6FFFFFF), stroke)
    }
}

/** The four arms of the cross. */
private fun DrawScope.arms(
    cx: Float,
    cy: Float,
    gap: Float,
    arm: Float,
    color: Color,
    width: Float,
) {
    drawLine(color, Offset(cx - arm, cy), Offset(cx - gap, cy), width, StrokeCap.Square)
    drawLine(color, Offset(cx + gap, cy), Offset(cx + arm, cy), width, StrokeCap.Square)
    drawLine(color, Offset(cx, cy - arm), Offset(cx, cy - gap), width, StrokeCap.Square)
    drawLine(color, Offset(cx, cy + gap), Offset(cx, cy + arm), width, StrokeCap.Square)
}
