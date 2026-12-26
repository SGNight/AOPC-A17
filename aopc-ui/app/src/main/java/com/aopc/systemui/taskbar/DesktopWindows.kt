package com.aopc.systemui.taskbar

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.aopc.systemui.R
import com.aopc.systemui.wm.SnapPosition

/**
 * The snap layouts, as a row of buttons.
 *
 * **A desktop snaps by choosing a picture of the screen**, not by choosing a number: the
 * user does not think "left half", the user thinks "this window over there, and this one
 * next to it". So each button draws the layout it will produce -- the window's own place
 * on the screen, filled in -- and the six of them are the whole vocabulary.
 *
 * The buttons are drawn rather than labelled, so the row is a picture of the display with
 * one part of it picked out.
 */
@Composable
internal fun SnapLayoutRow(onSnap: (SnapPosition) -> Unit, modifier: Modifier = Modifier) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier,
    ) {
        SnapPosition.entries.forEach { position ->
            SnapLayoutButton(position = position, onClick = { onSnap(position) })
        }
    }
}

/**
 * One layout button: a small picture of the display with the target area filled in.
 *
 * The picture is the button: the filled part is the window's new home, and the outline is
 * the rest of the screen.
 */
@Composable
private fun SnapLayoutButton(position: SnapPosition, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val fraction = if (position == SnapPosition.LEFT || position == SnapPosition.RIGHT) 0.5f else 0.5f
    val alignment =
        when (position) {
            SnapPosition.LEFT -> Alignment.CenterStart
            SnapPosition.RIGHT -> Alignment.CenterEnd
            SnapPosition.TOP_LEFT -> Alignment.TopStart
            SnapPosition.TOP_RIGHT -> Alignment.TopEnd
            SnapPosition.BOTTOM_LEFT -> Alignment.BottomStart
            SnapPosition.BOTTOM_RIGHT -> Alignment.BottomEnd
        }
    Box(
        modifier =
            Modifier.size(SNAP_BUTTON_SIZE)
                .border(1.dp, colors.outlineVariant, MaterialTheme.shapes.extraSmall)
                .clickable(onClick = onClick),
        contentAlignment = alignment,
    ) {
        Box(
            modifier =
                Modifier.fillMaxWidth(fraction)
                    .fillMaxHeight(if (position == SnapPosition.LEFT || position == SnapPosition.RIGHT) 1f else fraction)
                    .background(colors.primary, MaterialTheme.shapes.extraSmall)
        )
    }
}

/** The size of a layout button. */
private val SNAP_BUTTON_SIZE = 34.dp

/**
 * The window preview: the app's windows, on a card, when the pointer rests on its icon.
 *
 * **What this shows and why.** The framework does not hand the shell a picture of a
 * window -- there is no thumbnail for a running task to draw, and the recents service's
 * snapshots are not reachable from a SystemUI-hosted process. So the card shows what the
 * shell *does* know: the app, each of its windows, the window's own size, and the two
 * things a user wants to do to a window they cannot see -- bring it forward and close it.
 *
 * That is the window switcher's job, and a desktop puts it under the pointer.
 */
@Composable
internal fun WindowPreview(
    entry: BdAppEntry,
    activeTaskId: Int,
    anchorBounds: IntRect?,
    /** The card's own hover source, so the caller can keep the card open while the
     * pointer is on it rather than on the icon. */
    cardInteraction: MutableInteractionSource,
    onSelectTask: (BdTaskInfo) -> Unit,
    onCloseTask: (BdTaskInfo) -> Unit,
    onDismiss: () -> Unit,
) {
    if (anchorBounds == null) return
    val gapPx = with(androidx.compose.ui.platform.LocalDensity.current) { 8.dp.roundToPx() }
    val positionProvider = remember(anchorBounds, gapPx) {
        AboveTaskbarIconPositionProvider(anchorBounds, gapPx)
    }
    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onDismiss,
        // Not focusable: the card is a peek, not a mode. The dock keeps the focus so the
        // keyboard still goes to the desktop behind it.
        properties = PopupProperties(focusable = false, clippingEnabled = false),
    ) {
        WindowPreviewCard(
            entry = entry,
            activeTaskId = activeTaskId,
            cardInteraction = cardInteraction,
            onSelectTask = onSelectTask,
            onCloseTask = onCloseTask,
        )
    }
}

/**
 * The card itself.
 *
 * The card's own hover keeps it open: the pointer leaves the icon to reach the card, and a
 * card that vanished the moment the pointer left the icon could never be used.
 */
@Composable
private fun WindowPreviewCard(
    entry: BdAppEntry,
    activeTaskId: Int,
    cardInteraction: MutableInteractionSource,
    onSelectTask: (BdTaskInfo) -> Unit,
    onCloseTask: (BdTaskInfo) -> Unit,
) {
    // The card reports its hover to the caller through the same interaction source, so
    // the icon can keep it open while the pointer is on the card.
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 3.dp,
        shadowElevation = 8.dp,
        modifier = Modifier.width(PREVIEW_WIDTH).hoverable(cardInteraction),
    ) {
        Column(modifier = Modifier.padding(vertical = 8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            ) {
                TaskIcon(
                    entry.icon,
                    contentDescription = entry.label,
                    iconFactor = 0.5f,
                )
                Text(
                    text = entry.label.takeIf { it.isNotBlank() } ?: entry.packageName,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            entry.tasks.forEach { task ->
                val active = task.id == activeTaskId
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier =
                        Modifier.fillMaxWidth()
                            .clickable { onSelectTask(task) }
                            .padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = task.label?.toString()?.takeIf { it.isNotBlank() }
                                ?: entry.packageName,
                            style = MaterialTheme.typography.bodyMedium,
                            color =
                                if (active) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                        )
                        Text(
                            text = windowSizeLabel(task),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = { onCloseTask(task) }) {
                        Icon(
                            painter = painterResource(R.drawable.ic_close),
                            contentDescription = stringResource(R.string.taskbar_close),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

/** The window's own size, as the desktop would say it. */
private fun windowSizeLabel(task: BdTaskInfo): String {
    val bounds = task.bounds
    if (bounds.width() <= 0 || bounds.height() <= 0) return ""
    return "${bounds.width()} x ${bounds.height()}"
}

/** The width of the preview card. */
private val PREVIEW_WIDTH = 232.dp
