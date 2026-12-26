package com.aopc.keymapper

/*
 * The screens live in ui/ but keep the app's own package on purpose.
 *
 * The engine, the wire format, the palette and the overlay are package-private, and the
 * screens read all of them. Making five classes public to satisfy a directory name would be
 * the worse trade; the package is what Java's access rules follow, not the folder.
 */

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp

/**
 * The HUD's rows, in Material 3.
 *
 * <p>They live here and not in the pane that hosts them, and that is the arrangement the
 * editor's chrome uses too: the pane is the **root** of the composition and it provides the
 * theme ([AopcTheme]), and the drawing lives in a file of its own. A file that draws
 * Material's tokens and hosts a composition at the same time has to carry the theme itself,
 * or Compose falls back to the light baseline and the panel goes pale -- which is what the
 * lint in `tools/precheck-lint.py` checks.
 *
 * <p>The card is a dark, translucent surface and not the theme's: it floats over a game, and
 * the theme's surface is opaque. The fill is the one the framework half used --
 * `Color.argb(170, 20, 20, 20)` -- so the panel looks the same over the game as it did
 * before it became a card.
 */
@Composable
fun HudContent(
    rows: List<OverlayModels.HudRows.Row>,
    onMoved: (Float, Float) -> Unit,
    onDragEnded: () -> Unit,
) {
    Surface(
        color = Color(0xFF141414).copy(alpha = 170f / 255f),
        shape = RoundedCornerShape(8.dp),
    ) {
        Column(
            modifier = Modifier
                // The card is as wide as its widest row and not a pixel more: the panel
                // sits over a game, and a card that spreads the label and the value across
                // half the screen is a card that covers the game.
                //
                // `IntrinsicSize.Max` asks the column for the width of its widest child, so
                // the card hugs the text. The rows below fill that width and push the value
                // to the right edge, which is what keeps the values in a column.
                .width(IntrinsicSize.Max)
                .padding(horizontal = 12.dp, vertical = 6.dp)
                // The panel is draggable, and it takes touches only inside itself: the
                // window is NOT_TOUCH_MODAL, so a tap meant for the game outside the panel
                // still reaches the game.
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDrag = { change, dragAmount ->
                            change.consume()
                            onMoved(dragAmount.x, dragAmount.y)
                        },
                        onDragEnd = { onDragEnded() },
                        onDragCancel = { onDragEnded() },
                    )
                },
        ) {
            for (row in rows) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    // The label at the left, the value at the right, and the space between
                    // them is what is left over. The rows are all as wide as the widest
                    // one, so the values line up in a column without a fixed width and
                    // without a weight -- a weight would take the space the card is
                    // measured from and blow the card's width back up.
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = row.label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        // The label keeps a gap from the value even when the row is the
                        // widest one and the space between them is nothing: without it
                        // "NET (device)" and "0KB/S" run together as one word.
                        modifier = Modifier.padding(end = 8.dp),
                    )
                    // The value is the same size as the label: a number twice as big as
                    // the name beside it is a different kind of panel, and the owner asked
                    // for the two to match.
                    Text(
                        text = row.value,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}
