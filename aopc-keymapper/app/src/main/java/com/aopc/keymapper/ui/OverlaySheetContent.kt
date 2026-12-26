package com.aopc.keymapper

/*
 * The screens live in ui/ but keep the app's own package on purpose.
 *
 * The engine, the wire format, the palette and the overlay are package-private, and the
 * screens read all of them. Making five classes public to satisfy a directory name would be
 * the worse trade; the package is what Java's access rules follow, not the folder.
 */

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/**
 * The control sheet's rows, in Material 3.
 *
 * <p>They live here and not in the pane that hosts them, and that is the arrangement the
 * editor's chrome uses too: the pane is the **root** of the composition and it provides the
 * theme ([AopcTheme]), and the drawing lives in a file of its own. A file that draws
 * Material's tokens and hosts a composition at the same time has to carry the theme itself,
 * or Compose falls back to the light baseline and the panel goes pale -- which is what the
 * lint in `tools/precheck-lint.py` checks.
 *
 * <p>The rows themselves are the model's: [OverlayModels.SheetPlan] says which rows a
 * control of this type shows and in which order, and this draws what the plan says. The
 * plan is a plain-Kotlin model and it is host-tested, so the shape of a sheet is something
 * a test can check and not only something a screenshot can show.
 *
 * <p>The sheet's width is the platform dialog's own: a `Dialog` measures its content to
 * the width the theme gives it, so the rows fill the card and the width is not the
 * composition's business.
 */
@Composable
fun SheetContent(
    plan: List<OverlayModels.SheetPlan.Row>,
    control: MapDocument.Binding,
    stickRows: List<SheetKeyRow>,
    typeValue: String,
    directionValue: String,
    modifierValue: String,
    dpiValue: String,
    numbers: SheetNumbers,
    listener: OverlaySheet.Listener,
) {
    Column(
        modifier = Modifier
            // A look control's sheet is taller than a phone's screen, and the delete row
            // is the last one: a sheet that cannot scroll hides the way out of it.
            .verticalScroll(rememberScrollState())
            .padding(start = 24.dp, top = 16.dp, end = 24.dp, bottom = 16.dp),
    ) {
        // The title and the way out. The sheet is not focusable, so the game keeps the
        // focus and a tap outside it never reaches the sheet: the close button is the way
        // out.
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.overlay_sheet_title),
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
        for (row in plan) {
            when (row) {
                OverlayModels.SheetPlan.Row.KEY -> {
                    // A movement control is four directions, and each of them has a key of
                    // its own. So the rows are the four directions: the row says the
                    // direction and the key that pushes it, and the tap picks that key.
                    // There is no row for the control as a whole, because the control has
                    // no key of its own.
                    if (stickRows.isNotEmpty()) {
                        for (stick in stickRows) {
                            SheetValueRow(stick.label, stick.value) {
                                listener.onKeyTapped(stick.binding)
                            }
                        }
                    } else {
                        SheetValueRow(
                            stringResource(R.string.overlay_physical_key),
                            KeyCatalog.display(control.key),
                        ) {
                            listener.onKeyTapped(control)
                        }
                    }
                }

                OverlayModels.SheetPlan.Row.TYPE -> {
                    SheetValueRow(stringResource(R.string.overlay_binding_type), typeValue) {
                        listener.onTypeTapped(control)
                    }
                }

                OverlayModels.SheetPlan.Row.DIRECTION -> {
                    SheetValueRow(stringResource(R.string.overlay_direction), directionValue) {
                        listener.onDirectionTapped(control)
                    }
                }

                OverlayModels.SheetPlan.Row.RECOIL -> {
                    // The recoil's own number: how fast it pulls the view down while the
                    // key is held. It is a number and not a slider, because the rate is the
                    // one number a player wants to type rather than hunt for.
                    SheetValueRow(
                        stringResource(R.string.overlay_recoil_rate),
                        stringResource(
                            R.string.overlay_recoil_rate_value,
                            (MapDocument.recoilRate(control) * 100f).toInt(),
                        ),
                    ) {
                        listener.onRecoilTapped(control)
                    }
                }

                OverlayModels.SheetPlan.Row.AXIS_Y -> {
                    // The second axis of an analog stick: the first one is the
                    // control's own key, the row above.
                    SheetValueRow(
                        stringResource(R.string.overlay_second_axis),
                        KeyCatalog.display(control.axisY),
                    ) {
                        listener.onAxisYTapped(control)
                    }
                }

                OverlayModels.SheetPlan.Row.DEADZONE -> {
                    // The dead zone: how far the axes have to leave the centre
                    // before the stick moves at all. It is a number and not a
                    // slider, because the zone is a radius and a radius is a thing
                    // a player types rather than hunts for.
                    SheetValueRow(
                        stringResource(R.string.overlay_deadzone),
                        stringResource(
                            R.string.overlay_deadzone_value,
                            (control.deadzone * 100f).toInt(),
                        ),
                    ) {
                        listener.onDeadzoneTapped(control)
                    }
                }

                OverlayModels.SheetPlan.Row.NOTE_FREE_LOOK_KEY -> {
                    // The free look does not offer its key: the middle mouse button is the
                    // free look, and a free look on another key is one the middle button
                    // cannot reach. So the sheet says so instead of offering a row that
                    // would do nothing the player could not predict.
                    SheetNote(stringResource(R.string.overlay_sheet_lock_note))
                }

                OverlayModels.SheetPlan.Row.NOTE_MOUSE_LOCK -> {
                    SheetNote(stringResource(R.string.aim_sheet_lock_middle))
                }

                OverlayModels.SheetPlan.Row.LOOK_X -> {
                    AopcSlider(
                        label = stringResource(R.string.aim_sens_x),
                        value = numbers.lookHorizontal,
                        valueRange = 0f..Sensitivity.STEPS.toFloat(),
                        onChange = {
                            listener.onLookChanged(control, EditorPanel.HORIZONTAL, it, false)
                        },
                        onRelease = {
                            listener.onLookChanged(control, EditorPanel.HORIZONTAL, it, true)
                        },
                        readout = { Sensitivity.format(Sensitivity.value(it)) },
                    )
                }

                OverlayModels.SheetPlan.Row.LOOK_Y -> {
                    AopcSlider(
                        label = stringResource(R.string.aim_sens_y),
                        value = numbers.lookVertical,
                        valueRange = 0f..Sensitivity.STEPS.toFloat(),
                        onChange = {
                            listener.onLookChanged(control, EditorPanel.VERTICAL, it, false)
                        },
                        onRelease = {
                            listener.onLookChanged(control, EditorPanel.VERTICAL, it, true)
                        },
                        readout = { Sensitivity.format(Sensitivity.value(it)) },
                    )
                }

                OverlayModels.SheetPlan.Row.LOOK_SYSTEM -> {
                    AopcSlider(
                        label = stringResource(R.string.overlay_sens_system),
                        value = numbers.lookSystem,
                        valueRange = 0f..Sensitivity.SYSTEM_STEPS.toFloat(),
                        onChange = {
                            listener.onLookChanged(control, EditorPanel.SYSTEM, it, false)
                        },
                        onRelease = {
                            listener.onLookChanged(control, EditorPanel.SYSTEM, it, true)
                        },
                        readout = { Sensitivity.format(Sensitivity.systemValue(it)) },
                    )
                }

                OverlayModels.SheetPlan.Row.PAN_WIDTH -> {
                    AopcSlider(
                        label = stringResource(R.string.aim_pan_width),
                        value = numbers.panWidth,
                        valueRange = 0f..SheetModel.PAN_STEPS.toFloat(),
                        onChange = {
                            listener.onLookChanged(control, EditorPanel.PAN_WIDTH, it, false)
                        },
                        onRelease = {
                            listener.onLookChanged(control, EditorPanel.PAN_WIDTH, it, true)
                        },
                        readout = { SheetModel.panAreaText(SheetModel.panWidthValue(it)) },
                    )
                }

                OverlayModels.SheetPlan.Row.PAN_HEIGHT -> {
                    AopcSlider(
                        label = stringResource(R.string.aim_pan_height),
                        value = numbers.panHeight,
                        valueRange = 0f..SheetModel.PAN_STEPS.toFloat(),
                        onChange = {
                            listener.onLookChanged(control, EditorPanel.PAN_HEIGHT, it, false)
                        },
                        onRelease = {
                            listener.onLookChanged(control, EditorPanel.PAN_HEIGHT, it, true)
                        },
                        readout = { SheetModel.panAreaText(SheetModel.panHeightValue(it)) },
                    )
                }

                OverlayModels.SheetPlan.Row.DPI -> {
                    // The mouse's density is the one number the framework does not know, so
                    // the user says it. Tapping it opens the one field the calculation
                    // needs.
                    Text(
                        text = dpiValue,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.clickable { listener.onDpiTapped() },
                    )
                }

                OverlayModels.SheetPlan.Row.MATCH -> {
                    TextButton(onClick = { listener.onMatchTapped(control) }) {
                        Text(stringResource(R.string.overlay_sens_match))
                    }
                }

                OverlayModels.SheetPlan.Row.SAVE -> {
                    // The mouse's numbers are written down when the sheet closes, but the
                    // player asked for a button that says so, and a button that writes
                    // them down and closes the sheet is worth having on its own: it is
                    // the end of the editing, said out loud.
                    TextButton(onClick = { listener.onSaveTapped() }) {
                        Text(stringResource(R.string.overlay_sens_save))
                    }
                }

                OverlayModels.SheetPlan.Row.MODIFIER -> {
                    // A binding is a (key, modifier) pair, so "ctrl + X" is one control.
                    SheetValueRow(stringResource(R.string.overlay_modifier), modifierValue) {
                        listener.onModifierTapped(control)
                    }
                }

                OverlayModels.SheetPlan.Row.SIZE -> {
                    // The same slider the handle drives: one number, two ways into it.
                    SheetNote(stringResource(R.string.overlay_key_size_hint))
                    AopcSlider(
                        label = stringResource(R.string.overlay_key_size),
                        value = numbers.size,
                        valueRange = 0f..SheetModel.SIZE_STEPS.toFloat(),
                        onChange = { listener.onSizeChanged(control, it, false) },
                        onRelease = { listener.onSizeChanged(control, it, true) },
                        readout = { "${SheetModel.sizeValue(it)} dp" },
                    )
                }

                OverlayModels.SheetPlan.Row.INTERVAL -> {
                    // The interval, for the controls the engine reads it on: a tap's
                    // length, a rapid repeat's gap, a swipe's length. The number means
                    // something different for each kind of control, and the row says
                    // which: a tap's length is not a rapid's gap.
                    SheetNote(stringResource(R.string.overlay_interval_hint))
                    AopcSlider(
                        label = stringResource(
                            if ("tap".equals(control.type)) R.string.overlay_tap_length
                            else R.string.overlay_interval
                        ),
                        value = numbers.interval,
                        valueRange = 0f..SheetModel.INTERVAL_STEPS.toFloat(),
                        onChange = { listener.onIntervalChanged(control, it, false) },
                        onRelease = { listener.onIntervalChanged(control, it, true) },
                        readout = { "${SheetModel.intervalValue(it)} ms" },
                    )
                }

                OverlayModels.SheetPlan.Row.MULTIPLY_COUNT -> {
                    // A Multiply's is a gap and not a length -- two taps that overlap are
                    // one tap and a drag -- so it has a row of its own with a floor of the
                    // tap's own length, and the count that goes with it.
                    SheetNote(stringResource(R.string.overlay_multiply_hint))
                    AopcSlider(
                        label = stringResource(R.string.overlay_multiply_taps),
                        value = numbers.multiplyCount,
                        valueRange = 0f..SheetModel.MULTIPLY_COUNT_STEPS.toFloat(),
                        onChange = { listener.onMultiplyCountChanged(control, it, false) },
                        onRelease = { listener.onMultiplyCountChanged(control, it, true) },
                        readout = { SheetModel.multiplyCountValue(it).toString() },
                    )
                }

                OverlayModels.SheetPlan.Row.MULTIPLY_INTERVAL -> {
                    AopcSlider(
                        label = stringResource(R.string.overlay_multiply_every),
                        value = numbers.multiplyInterval,
                        valueRange = 0f..SheetModel.MULTIPLY_INTERVAL_STEPS.toFloat(),
                        onChange = { listener.onMultiplyIntervalChanged(control, it, false) },
                        onRelease = { listener.onMultiplyIntervalChanged(control, it, true) },
                        readout = { "${SheetModel.multiplyIntervalValue(it)} ms" },
                    )
                }

                OverlayModels.SheetPlan.Row.ORDER_POINTS -> {
                    // An Order's points: how many there are and how long each one waits.
                    //
                    // The places themselves are not here: a point is a place on the screen,
                    // and the board is where places are. The sheet says the delays and the
                    // board says where.
                    SheetNote(stringResource(R.string.overlay_order_hint))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = stringResource(
                                R.string.overlay_order_points,
                                numbers.orderDelays.size,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        // The count is changed with the list: the player adds a point and
                        // takes one away. One point is the floor -- a sequence of one point
                        // is a tap, and the Multiply is the control that taps -- and ten is
                        // the ceiling, the library's own.
                        TextButton(
                            onClick = {
                                listener.onOrderPointsChanged(control, numbers.orderDelays.size - 1)
                            },
                            enabled = numbers.orderDelays.size > MapDocument.ORDER_POINTS_MIN,
                        ) {
                            Text(stringResource(R.string.overlay_order_remove))
                        }
                        TextButton(
                            onClick = {
                                listener.onOrderPointsChanged(control, numbers.orderDelays.size + 1)
                            },
                            enabled = numbers.orderDelays.size < MapDocument.ORDER_POINTS_MAX,
                        ) {
                            Text(stringResource(R.string.overlay_order_add))
                        }
                    }
                    // One row per point: the point's number and the delay before it fires.
                    for (i in numbers.orderDelays.indices) {
                        AopcSlider(
                            label = stringResource(R.string.overlay_order_point, i + 1),
                            value = SheetModel.orderDelayPosition(numbers.orderDelays[i]),
                            valueRange = 0f..SheetModel.ORDER_DELAY_STEPS.toFloat(),
                            onChange = {
                                listener.onOrderPointDelayChanged(
                                    control,
                                    i,
                                    SheetModel.orderDelayValue(it),
                                )
                            },
                            onRelease = {
                                listener.onOrderPointDelayChanged(
                                    control,
                                    i,
                                    SheetModel.orderDelayValue(it),
                                )
                            },
                            readout = { "${SheetModel.orderDelayValue(it)} ms" },
                        )
                    }
                }

                OverlayModels.SheetPlan.Row.ANOTHER_PLACE -> {
                    // The same key in another place: one press fires both. A movement
                    // control is one control, so it has no second place: a copy of one of
                    // its directions would be a second direction on the same stick.
                    TextButton(onClick = { listener.onAnotherPlaceTapped(control) }) {
                        Text(stringResource(R.string.overlay_more_positions))
                    }
                }

                OverlayModels.SheetPlan.Row.DELETE -> {
                    // It is a row and not a corner button, so it cannot be hit by accident
                    // while the control is being dragged around.
                    Text(
                        text = stringResource(R.string.overlay_delete_key),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.clickable { listener.onDeleteTapped(control) },
                    )
                }
            }
        }
    }
}

/**
 * A row of the sheet: what the setting is, and the control that changes it.
 *
 * <p>It is the sheet's way of saying "this is a choice" without hiding the choice behind a
 * list: the row says what the control has now, and the tap opens the list.
 */
@Composable
private fun SheetValueRow(label: String, value: String, onTap: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onTap) {
            Text(value)
        }
    }
}

/**
 * A line of the sheet that says something rather than setting something.
 *
 * <p>It is there for the settings that are no longer a choice: the free look is the middle
 * mouse button, and the sheet says so instead of offering a row that would do nothing the
 * player could not predict.
 */
@Composable
private fun SheetNote(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
