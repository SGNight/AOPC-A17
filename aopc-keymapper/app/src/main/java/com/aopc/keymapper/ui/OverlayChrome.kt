package com.aopc.keymapper

/*
 * The screens live in ui/ but keep the app's own package on purpose.
 *
 * The engine, the wire format, the palette and the overlay are package-private, and the
 * screens read all of them. Making five classes public to satisfy a directory name would be
 * the worse trade; the package is what Java's access rules follow, not the folder.
 */

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.focused
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp

/**
 * The overlay's own Material 3: the pieces the mapper draws over the game.
 *
 * <p>They live here and not in the panes that host them, and that is the arrangement the
 * editor's chrome uses too: the pane is the **root** of the composition and it provides the
 * theme ([AopcTheme]), and the drawing lives in a file of its own. A file that draws
 * Material's tokens and hosts a composition at the same time has to carry the theme
 * itself, or Compose falls back to the light baseline and the panel goes pale -- which is
 * what the lint in `tools/precheck-lint.py` checks.
 */

/**
 * The bar itself: the app's icon, the state, the switch and the actions.
 *
 * <p>The card is MD3's floating surface: Compose's own `Surface` in the surface-container-high
 * colour, with the large (16dp) shape.
 *
 * <p>The mouse button is back: it opens the mouse's sensitivity -- the horizontal and the
 * vertical axis, the system multiplier over both, the mouse's own density and "Match the
 * mouse". It was gone from 2026-11-17 to 2026-11-22, when the sensitivity was only on a
 * control's own sheet, which is in the editor and not over the game.
 */
@Composable
fun BarContent(
    statusText: String,
    dotColor: Color,
    enabled: Boolean,
    icon: ImageBitmap,
    switchDescription: String,
    listener: OverlayBar.Listener,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(
            modifier = Modifier.padding(start = 10.dp, top = 8.dp, end = 6.dp, bottom = 8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(
                    bitmap = icon,
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                )
                Box(
                    modifier = Modifier
                        .padding(start = 8.dp)
                        .size(9.dp)
                        .background(dotColor, CircleShape),
                )
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .padding(horizontal = 10.dp)
                        .clickable { listener.onStatusTapped() },
                )
                // The switch has no label of its own next to it, so it says what it is
                // for the screen reader.
                //
                // The name is on the node around the switch, and the node carries the
                // switch's own three things as well -- the role, the state and the
                // action -- because a description on the switch's own modifier is a
                // **second** node beside it and not a name for it. Measured on the port:
                // the description landed on a node of its own, one that is not
                // focusable, and the switch stayed "switch, on" with no name at all.
                //
                // The focus is written down too, and it is the one line here that is
                // not what it says: the framework marks a node focusable by having the
                // focus state on it at all, and the switch inside is cleared, so the
                // node has to carry it for itself. It says "not focused", and that is
                // true until a screen reader moves the focus onto it -- which the
                // framework's own focus handling does not see.
                Box(
                    modifier = Modifier
                        .padding(start = 4.dp)
                        .clearAndSetSemantics {
                            contentDescription = switchDescription
                            role = Role.Switch
                            toggleableState =
                                if (enabled) ToggleableState.On else ToggleableState.Off
                            focused = false
                            onClick {
                                listener.onEnabledChanged(!enabled)
                                true
                            }
                        },
                ) {
                    BarSwitch(enabled) { listener.onEnabledChanged(it) }
                }
                BarIconButton(R.drawable.ic_mouse, R.string.overlay_sensitivity) {
                    listener.onMouseTapped()
                }
                BarIconButton(R.drawable.ic_edit, R.string.overlay_keys) {
                    listener.onKeysTapped()
                }
                BarIconButton(R.drawable.ic_visibility, R.string.overlay_hide) {
                    listener.onHideTapped()
                }
                BarIconButton(R.drawable.ic_close, R.string.overlay_bar_close) {
                    listener.onCloseTapped()
                }
            }
        }
    }
}

/**
 * The bar's own switch: the mapper's on and off.
 *
 * <p>Material's `Switch` is 52 by 32 dp, and the bar's text is a 14sp line and its icons are
 * 21dp: the switch was twice the height of everything beside it and wider than the game's
 * own icon. The bar is a row of tools over a game, and the switch is one of them, so it is
 * drawn here at the size the row works at.
 *
 * <p>What it says to the framework is not drawn here: the node around it carries the role,
 * the state and the action, because a description on the switch's own modifier is a second
 * node beside the switch and not a name for it.
 */
@Composable
private fun BarSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val track = if (checked) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val thumb = if (checked) {
        MaterialTheme.colorScheme.onPrimary
    } else {
        MaterialTheme.colorScheme.outline
    }
    val offset by animateDpAsState(
        targetValue = if (checked) {
            (BAR_SWITCH_WIDTH - BAR_SWITCH_THUMB - BAR_SWITCH_INSET).dp
        } else {
            BAR_SWITCH_INSET.dp
        },
        label = "barSwitchThumbOffset",
    )
    Box(
        modifier = Modifier
            .size(BAR_SWITCH_WIDTH.dp, BAR_SWITCH_HEIGHT.dp)
            .clip(RoundedCornerShape(BAR_SWITCH_HEIGHT.dp / 2))
            .background(track)
            .clickable { onCheckedChange(!checked) },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .padding(start = offset)
                .size(BAR_SWITCH_THUMB.dp)
                .clip(CircleShape)
                .background(thumb),
        )
    }
}

/** The width of the bar's switch. */
private const val BAR_SWITCH_WIDTH = 34

/** The height of the bar's switch. */
private const val BAR_SWITCH_HEIGHT = 18

/** The size of the knob on the bar's switch. */
private const val BAR_SWITCH_THUMB = 12

/** How far the knob sits from the end of the track it is at. */
private const val BAR_SWITCH_INSET = 3

/**
 * One of the bar's icon buttons.
 *
 * <p>The vector carries its own tint, so it is an `Image` and not an `Icon`: an `Icon`
 * would paint it in the content colour and the drawable's own tint would be lost.
 *
 * <p>The button is a `Box` and not Material's `IconButton`, because `IconButton` holds its
 * touch target at Material's 48dp and the bar's width is five of those: the icons are drawn
 * at a size the text can carry, but the buttons around them would still have taken half a
 * metre of screen between them. The target is 40dp, which is a comfortable target for the
 * mouse the bar is about, and the button says what it is for the screen reader the same way
 * an `IconButton` does.
 */
@Composable
private fun BarIconButton(iconRes: Int, descriptionRes: Int, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .padding(start = 2.dp)
            .size(BAR_BUTTON_DP.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(iconRes),
            contentDescription = stringResource(descriptionRes),
            modifier = Modifier.size(BAR_ICON_DP.dp),
        )
    }
}

/**
 * The size the bar's icons are drawn at: one and a half times the bar's own text.
 *
 * <p>The text is [TypeScale.LABEL_LARGE_SP], and the icon is that times one and a half.
 */
private const val BAR_ICON_DP = 21

/**
 * The size of the button around an icon: the target the player aims at.
 *
 * <p>Material's own is 48dp, and five of them are wider than the bar's text and its switch
 * together.
 */
private const val BAR_BUTTON_DP = 40
