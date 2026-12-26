package com.aopc.keymapper

/*
 * The screens live in ui/ but keep the app's own package on purpose.
 *
 * The engine, the wire format, the palette and the overlay are package-private, and the
 * screens read all of them. Making five classes public to satisfy a directory name would
 * be the worse trade; the package is what Java's access rules follow, not the folder.
 */

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/**
 * The mouse panel's rows, in Material 3.
 *
 * <p>They live here and not in the pane that hosts them, and that is the arrangement the
 * editor's chrome uses too: the pane is the **root** of the composition and it provides the
 * theme ([AopcTheme]), and the drawing lives in a file of its own. A file that draws
 * Material's tokens and hosts a composition at the same time has to carry the theme itself,
 * or Compose falls back to the light baseline and the panel goes pale -- which is what the
 * lint in `tools/precheck-lint.py` checks.
 *
 * <p>It is the sheet's rows and not the sheet: the sheet is one control's own settings, and
 * this is the mouse's. The numbers are the same three, the density is the same one, and the
 * button that matches the sensitivity to the mouse is the same button -- so the two panels
 * cannot drift apart.
 */
@Composable
fun MousePanelContent(
    hasLook: Boolean,
    dpiValue: String,
    numbers: MouseNumbers,
    onInvertChanged: (Boolean) -> Unit,
    onLockChanged: (Boolean) -> Unit,
    listener: OverlayMousePanel.Listener,
) {
    // The card.
    //
    // The panel used to be a platform `Dialog`, and the `Dialog`'s own window was
    // the card's background. As a plain overlay window the background is the app's to
    // draw, and it is the bar's card: MD3's floating surface in the
    // surface-container-high colour, with the large (16dp) shape.
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(
            modifier = Modifier
                // The panel is as wide as the widest of its rows and not a pixel more: it
                // floats over a game, and a panel that spreads across half the screen is a
                // panel that covers the game.
                .widthIn(max = 360.dp)
                .padding(start = 24.dp, top = 16.dp, end = 24.dp, bottom = 16.dp),
        ) {
            // The title and the way out. The panel is not focusable, so the game keeps the
            // focus and a tap outside it never reaches the panel: the close button is the way
            // out.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.overlay_sensitivity),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { listener.onDismissTapped() }) {
                    Image(
                        painter = painterResource(R.drawable.ic_close),
                        contentDescription = stringResource(R.string.aim_sheet_close),
                    )
                }
            }
            if (!hasLook) {
                // The layout does not follow the mouse, so there is nothing to set yet. The
                // panel says so and offers the POV that makes it -- it does not add one
                // behind the player's back.
                Text(
                    text = stringResource(R.string.overlay_sens_no_mouse),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = { listener.onAddLookRequested() }) {
                    Text(stringResource(R.string.overlay_sens_add_look))
                }
                return@Column
            }
            AopcSlider(
                label = stringResource(R.string.aim_sens_x),
                value = numbers.lookHorizontal,
                valueRange = 0f..Sensitivity.STEPS.toFloat(),
                onChange = { listener.onLookChanged(EditorPanel.HORIZONTAL, it, false) },
                onRelease = { listener.onLookChanged(EditorPanel.HORIZONTAL, it, true) },
                readout = { Sensitivity.format(Sensitivity.value(it)) },
            )
            AopcSlider(
                label = stringResource(R.string.aim_sens_y),
                value = numbers.lookVertical,
                valueRange = 0f..Sensitivity.STEPS.toFloat(),
                onChange = { listener.onLookChanged(EditorPanel.VERTICAL, it, false) },
                onRelease = { listener.onLookChanged(EditorPanel.VERTICAL, it, true) },
                readout = { Sensitivity.format(Sensitivity.value(it)) },
            )
            AopcSlider(
                label = stringResource(R.string.overlay_sens_system),
                value = numbers.lookSystem,
                valueRange = 0f..Sensitivity.SYSTEM_STEPS.toFloat(),
                onChange = { listener.onLookChanged(EditorPanel.SYSTEM, it, false) },
                onRelease = { listener.onLookChanged(EditorPanel.SYSTEM, it, true) },
                readout = { Sensitivity.format(Sensitivity.systemValue(it)) },
            )
            // The switch that turns the look round.
            //
            // It is the mouse's own and not the layout's: the same mouse is in every game,
            // so it is the player's switch and not a number of the layout. It is off unless
            // the player turns it on, and the engine is told at once -- the look turns
            // round without the game being closed.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = 4.dp),
            ) {
                Text(
                    text = stringResource(R.string.overlay_sens_invert),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = numbers.invert,
                    onCheckedChange = { onInvertChanged(it) },
                )
            }
            // The switch that locks the mouse in.
            //
            // The free look is the only way into the look, and the middle mouse button
            // is what reaches it. A touchpad has no middle button and a mouse may not
            // have one either, so on this port the look could not be brought on at all
            // and the mouse's buttons never reached the game. The switch presses the same
            // binding the middle button presses: the engine does not care where the press
            // came from, and the look is a latch either way.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = 4.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.overlay_sens_lock),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.overlay_sens_lock_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = numbers.locked,
                    onCheckedChange = { onLockChanged(it) },
                )
            }
            // The mouse's density is the one number the framework does not know, so the user
            // says it. Tapping it opens the one field the calculation needs.
            Text(
                text = dpiValue,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(top = 4.dp)
                    .clickable { listener.onDpiTapped() },
            )
            TextButton(onClick = { listener.onMatchTapped() }) {
                Text(stringResource(R.string.overlay_sens_match))
            }
            // The button that writes the numbers down and is done. The sliders write
            // themselves when the finger comes off them and the density is written when its
            // own dialog closes, so this is the player saying "I am done": the layout is
            // written, the engine is told, and the panel goes away.
            TextButton(onClick = { listener.onSaveTapped() }) {
                Text(stringResource(R.string.overlay_sens_save))
            }
        }
    }
}
