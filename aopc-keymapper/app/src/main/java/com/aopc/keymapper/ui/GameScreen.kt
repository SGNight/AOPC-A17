package com.aopc.keymapper

/*
 * The game page: the hub for one game.
 *
 * It used to be a form with a button on it. It is now the page a player opens to find out
 * what the mapper will do for this game -- how it starts, which controls are bound, and
 * where the editor is -- so the controls are on the page instead of being reachable only
 * through the overlay over a running game.
 */

import android.graphics.drawable.Drawable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap


/** One bound control on the game page: its name and what it does. */
data class ControlEntry(val name: String, val type: String, val icon: String = "")

/**
 * A field with a drop down of the values the port knows.
 *
 * The field stays editable, because the list is a list of the usual answers and not the
 * only ones: a renderer the port has never heard of is a perfectly good answer. That is
 * why the anchor is PrimaryEditable: the menu opens without taking the typing away.
 */
/** The game page. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun GameScreen(
    title: String,
    icon: Drawable?,
    profile: String,
    fullscreen: Boolean,
    cleanData: Boolean,
    allowlist: String,
    controls: List<ControlEntry>,
    ownLayout: Boolean,
    status: String,
    launching: Boolean,
    identityOn: Boolean,
    identityLoaded: Boolean,
    identityAvailable: Boolean,
    onIdentityChange: (Boolean) -> Unit,
    onProfile: (String) -> Unit,
    onFullscreen: (Boolean) -> Unit,
    onCleanDataChange: (Boolean) -> Unit,
    onLaunch: () -> Unit,
    onAddKeymapping: () -> Unit,
    onEdit: () -> Unit,
    onRemove: () -> Unit,
    onBack: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            painterResource(R.drawable.ic_back),
                            contentDescription = stringResource(R.string.back_desc),
                        )
                    }
                },
            )
        },
    ) { padding ->
        // Two columns.
        //
        // The page was one column: the launch card on top, the controls under it, each
        // control a row of its own with a 24dp icon at the far left and its type at the far
        // right of a 1920-wide screen. That is a phone's list stretched across a desktop
        // monitor, and it read as portrait -- the owner said so. The launch card takes the
        // left third and the controls take the rest, and the controls are drawn at the size
        // a 1920x1080 screen can carry.
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                // The cards are apart from each other: the column is a stack of
                // sections, and a stack with no air in it reads as one block.
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                if (icon != null) {
                    Image(
                        bitmap = remember(icon) { icon.toBitmap().asImageBitmap() },
                        contentDescription = null,
                        modifier = Modifier
                            .size(96.dp)
                            .padding(top = 8.dp),
                    )
                }

                // The launch card: how the game starts.
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        // The launch card holds four things -- the profile, the
                        // window, the button and the switch -- and they were 12dp
                        // apart, which on a 1920-wide screen reads as one paragraph.
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.game_launch_card),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.profile_header),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            SingleChoiceSegmentedButtonRow {
                                SegmentedButton(
                                    shape = SegmentedButtonDefaults.itemShape(
                                        index = 0,
                                        count = 2,
                                        baseShape = RoundedCornerShape(8.dp),
                                    ),
                                    selected = profile != Profiles.GAMEPAD,
                                    onClick = { onProfile(Profiles.DESKTOP) },
                                ) {
                                    Text(stringResource(R.string.profile_desktop))
                                }
                                SegmentedButton(
                                    shape = SegmentedButtonDefaults.itemShape(
                                        index = 1,
                                        count = 2,
                                        baseShape = RoundedCornerShape(8.dp),
                                    ),
                                    selected = profile == Profiles.GAMEPAD,
                                    onClick = { onProfile(Profiles.GAMEPAD) },
                                ) {
                                    Text(stringResource(R.string.profile_gamepad))
                                }
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.fullscreen_hint),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            SingleChoiceSegmentedButtonRow {
                                SegmentedButton(
                                    shape = SegmentedButtonDefaults.itemShape(
                                        index = 0,
                                        count = 2,
                                        baseShape = RoundedCornerShape(8.dp),
                                    ),
                                    selected = fullscreen,
                                    onClick = { onFullscreen(true) },
                                ) {
                                    Text(stringResource(R.string.fullscreen_full))
                                }
                                SegmentedButton(
                                    shape = SegmentedButtonDefaults.itemShape(
                                        index = 1,
                                        count = 2,
                                        baseShape = RoundedCornerShape(8.dp),
                                    ),
                                    selected = !fullscreen,
                                    onClick = { onFullscreen(false) },
                                ) {
                                    Text(stringResource(R.string.fullscreen_window))
                                }
                            }
                        }
                        Text(
                            text = allowlist,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        // The launch button: a green play arrow, and a spinner while the
                        // game is coming up.
                        //
                        // The game takes a while to start -- Modern Strike needed 25 seconds
                        // on this port -- and the button used to sit there doing nothing,
                        // which reads as a dead button. The spinner says the press was
                        // heard.
                        //
                        // A game with **no key mapping of its own** gets the other button:
                        // the owner asked for a yellow "Add Keymapping" there instead of the
                        // launch, because a game that is launched unmapped is a game the
                        // mapper has nothing to say about. Tapping it maps the game with
                        // the catalogue's own controls, the game joins the mapped section,
                        // and this button becomes the launch button.
                        if (ownLayout) {
                            Button(
                                onClick = onLaunch,
                                enabled = !launching,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(56.dp),
                            ) {
                                if (launching) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(22.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary,
                                    )
                                    Spacer(Modifier.width(12.dp))
                                    Text(stringResource(R.string.launching_game))
                                } else {
                                    // The arrow is the ink ON the accent: the button
                                    // itself is the system's accent colour, and the
                                    // arrow that sits on it has to be the ink that
                                    // belongs on that accent -- otherwise the arrow
                                    // is a colour of the app's own, and it is a
                                    // green arrow on a blue button. The green
                                    // belongs to the app's icon and to nothing else.
                                    Icon(
                                        painterResource(R.drawable.ic_launch_play),
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onPrimary,
                                        modifier = Modifier.size(28.dp),
                                    )
                                    Spacer(Modifier.width(12.dp))
                                    Text(stringResource(R.string.launch_game))
                                }
                            }
                        } else {
                            Button(
                                onClick = onAddKeymapping,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(56.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = colorResource(R.color.add_mapping_yellow),
                                    contentColor = colorResource(R.color.on_add_mapping_yellow),
                                ),
                            ) {
                                Icon(
                                    painterResource(R.drawable.ic_keyboard),
                                    contentDescription = null,
                                    tint = colorResource(R.color.on_add_mapping_yellow),
                                    modifier = Modifier.size(28.dp),
                                )
                                Spacer(Modifier.width(12.dp))
                                Text(stringResource(R.string.add_keymapping))
                            }
                        }
                        // The one switch that is left on the page.
                        //
                        // The identity section and the graphics card are gone: the
                        // identity is the framework's and the graphics are the drirc's,
                        // and neither of them is set from here any more. What is left is
                        // the switch that says whether THIS game carries the port's
                        // identity, and it is in force at the next launch of the game --
                        // the framework reads the list at every fork.
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.game_identity_switch),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                Text(
                                    text = stringResource(R.string.game_identity_switch_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = identityOn,
                                onCheckedChange = onIdentityChange,
                                // The switch is dead until the list has been read, and it
                                // is dead when there is no list: a switch that cannot be
                                // turned on would be a lie.
                                enabled = identityLoaded && identityAvailable,
                            )
                        }
                        // The clean-data control.
                        //
                        // Off unless the player turns it on: erasing a game's data is
                        // destructive and slow -- the game downloads its assets again
                        // -- so it is the player's choice, and the page says what the
                        // switch does before it is turned on.
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.game_clean_data_switch),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                Text(
                                    text = stringResource(R.string.game_clean_data_switch_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = cleanData,
                                onCheckedChange = onCleanDataChange,
                            )
                        }
                        // What the last launch did, said where the button is.
                        //
                        // The line used to sit at the bottom of this column, under the
                        // graphics card: a launch that could not map the game said so down
                        // where the player has to scroll to find it, and a button that
                        // answers in a place nobody looks is a button that looks dead.
                        // The button is the thing that was pressed, so the answer belongs
                        // under it.
                        if (status.isNotEmpty()) {
                            Text(
                                text = status,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                // Removing the mapping is the one destructive thing on the page, so it sits
                // at the bottom in an error-toned container.
                //
                // The title says what the section is and the button says what it does. The
                // two used to carry the same sentence, so the page said "Remove the mapping
                // for this game" twice -- once as a heading and once on a button that was
                // half the size of the Launch button above it.
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.game_remove_mapping_title),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        // The button is an outline, and only the outline is red.
                        //
                        // It used to be a filled button in the error colour, on a card in
                        // the error colour: the whole corner of the page was red for one
                        // action, and the red was louder than the thing it was for. The
                        // button now says what it does -- "Remove Key Mapping" -- and the
                        // red is the line around it.
                        OutlinedButton(
                            onClick = onRemove,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(56.dp),
                        ) {
                            Icon(
                                painterResource(R.drawable.ic_close),
                                contentDescription = null,
                                modifier = Modifier.size(24.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(stringResource(R.string.game_remove_mapping_action))
                        }
                    }
                }
            }

            // The controls card: what the mapper will do for this game.
            Card(
                modifier = Modifier
                    .weight(2f)
                    .fillMaxSize(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
            ) {
                // The list is the scroll: a lazy column inside a scrolling column has no
                // height to lay out in, and a game with a hundred controls is a hundred
                // rows that are not all composed to be looked at.
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.game_controls_card),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = onEdit) {
                                Text(stringResource(R.string.game_edit_controls))
                            }
                        }
                    }
                    if (controls.isEmpty()) {
                        item {
                            Text(
                                text = stringResource(R.string.game_no_controls),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (!ownLayout && controls.isNotEmpty()) {
                        // The catalog's default layout stands in for every game with no layout
                        // of its own, so the page says so rather than let the player read a
                        // list of controls as this game's own.
                        item {
                            Text(
                                text = stringResource(R.string.game_default_controls),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    // The controls are Material's own list item: the icon in front, the
                    // name in the middle and the type at the end, with the padding and the
                    // type scale the component brings with it. A hand-built row is the same
                    // picture with none of the spacing, and the spacing is what makes a list
                    // read as a list.
                    itemsIndexed(controls) { index, control ->
                        Column {
                            ListItem(
                                headlineContent = {
                                    Text(
                                        text = control.name,
                                        style = MaterialTheme.typography.titleMedium,
                                    )
                                },
                                leadingContent = {
                                    Icon(
                                        // The control's own icon when it has one -- the
                                        // fire is the fire's icon and not the icon of every
                                        // control that is held -- and the type's icon when
                                        // it does not. The icon is decorative: the item's
                                        // own headline is the control's name, and the chip
                                        // at the end of the row is its type.
                                        painter = painterResource(
                                            iconOf(control.icon, control.type)
                                        ),
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        // A 24dp icon is a phone's icon. This screen is 1920 wide.
                                        modifier = Modifier.size(40.dp),
                                    )
                                },
                                trailingContent = {
                                    // The chip says the control's type, and it says it
                                    // for the screen reader too: the framework's chip is a
                                    // button whose click does nothing, and an unnamed
                                    // disabled button is announced as exactly that --
                                    // "button, disabled", with the type a text node
                                    // beside it.
                                    //
                                    // The description is on the node **around** the chip
                                    // and the chip's own semantics are cleared, so the
                                    // type is one named thing and not a nameless button
                                    // with a label beside it.
                                    val typeLabel = stringResource(
                                        R.string.game_control_type,
                                        control.type,
                                    )
                                    Box(
                                        modifier = Modifier.clearAndSetSemantics {
                                            contentDescription = typeLabel
                                        },
                                    ) {
                                        AssistChip(
                                            onClick = {},
                                            enabled = false,
                                            label = { Text(control.type) },
                                        )
                                    }
                                },
                                colors = ListItemDefaults.colors(
                                    containerColor = Color.Transparent,
                                ),
                            )
                            if (index < controls.size - 1) {
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outlineVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * The picture a control's row shows.
 *
 * <p>The control's own picture when it has one -- the fire is the fire's picture and not the
 * picture of every control that is held -- and the **type's** picture when it has none. A
 * control the game brings with no picture of its own is still shown, with the picture that
 * says what kind of control it is.
 */
private fun iconOf(icon: String, type: String): Int {
    if (icon.isNotEmpty()) {
        val id = TypeIcons.byName(icon)
        if (id != 0) {
            return id
        }
    }
    return TypeIcons.of(type)
}
