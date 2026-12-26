// Copyright (C) 2026 The BoringDroid Project
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//      http://www.apache.org/licenses/LICENSE-2.0
package com.aopc.systemui.actioncenter

import com.aopc.systemui.PluginComposeView
import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.content.Context
import android.database.ContentObserver
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.FrameLayout
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.annotation.DrawableRes
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aopc.systemui.theme.AopcListDetailPaneScaffold
import com.aopc.systemui.theme.AopcMaterialTheme
import com.aopc.systemui.R
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.emptyFlow

/**
 * Compose-based Action Center panel per the M3 Expressive spec (M5.4).
 *
 * The panel is Material 3's **list-detail layout** (see [AopcListDetailPaneScaffold]):
 *
 * - The LIST pane (left) is the NOTIFICATION LIST: a [LazyColumn] of [NotificationFeed] rows
 *   with a bottom "Clear all" button that clears the feed.
 * - The DETAIL pane (right) is the QUICK SETTINGS: the grid of named quick-settings tiles
 *   backed by [QsTileStore], and the brightness slider under it.
 *
 * That is the Windows-11 order the panel already used when the two were stacked (the old
 * comment said "Windows-11 order: notifications first, quick settings last"), and it puts the
 * notifications in the pane that survives a narrow panel: the scaffold keeps the list when the
 * panel is too narrow for two panes.
 *
 * No clock header: the taskbar tray clock already shows time and date together.
 *
 * The existing test surface (`qs_wifi` / `qs_bluetooth` / `qs_dnd` / `notification_title` /
 * `notification_body`) is preserved so the pre-existing suite continues to match the same
 * `By.res(PLUGIN_PKG, …)` selectors. The outer `R.id.action_center_root` wrapper lives in
 * [ActionCenterWindow] and is untouched.
 */
@OptIn(ExperimentalComposeUiApi::class)
class ActionCenterLayout(
    context: Context,
    /**
     * The panel's own width in dp.
     *
     * A panel is an overlay window, not an Activity: there is no window metrics to ask, so the
     * pane scaffold's size class comes from the width the panel was given.
     */
    private val panelWidthDp: Dp,
) : FrameLayout(context) {
    private val composeView =
        PluginComposeView(context) { AopcMaterialTheme { ActionCenterPanel(panelWidthDp) } }

    init {
        composeView.layoutParams =
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        addView(composeView)
    }
}

/**
 * Compose writes the raw testTag into `AccessibilityNodeInfo.setViewIdResourceName` when
 * `testTagsAsResourceId = true`. Prefix every testTag with `pkg:id/` so UiAutomator's
 * `By.res(pkg, id)` matches — same convention as [com.aopc.systemui.taskbar.Taskbar].
 */
private const val ID = "com.android.systemui:id/"

@Composable
@OptIn(ExperimentalComposeUiApi::class, ExperimentalMaterial3AdaptiveApi::class)
private fun ActionCenterPanel(panelWidthDp: Dp) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    // One store for the panel: the editor and the tiles have to see the same pinned set, and
    // two stores would be two copies of one file.
    val store = remember(context) { ShortcutStore(context) }
    var editing by remember { mutableStateOf(false) }
    Surface(
        modifier =
            Modifier.fillMaxSize().semantics {
                testTagsAsResourceId = true
                testTag = ID + "action_center_panel"
            },
        color = colors.surface,
        // `extraLarge` defaults to 28dp, which reads as a bubbly, oversized corner on the
        // panel. `large` (16dp) matches the design's `.bd-notif-panel` rounding and keeps the
        // outer edge consistent with the inner QS tiles.
        shape = MaterialTheme.shapes.large,
        tonalElevation = 3.dp,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            AopcListDetailPaneScaffold(
                panelWidthDp = panelWidthDp,
                modifier = Modifier.fillMaxSize(),
                // The list pane: the notifications.
                listPane = { NotificationList(modifier = Modifier.fillMaxSize()) },
                // The detail pane: the edit pencil at the top, the quick settings at the
                // bottom, and the brightness slider pinned under them.
                detailPane = {
                    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Spacer(Modifier.weight(1f))
                            IconButton(
                                onClick = { editing = true },
                                modifier =
                                    Modifier.size(36.dp).semantics {
                                        testTagsAsResourceId = true
                                        testTag = ID + "qs_edit_button"
                                    },
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_edit),
                                    contentDescription = "Edit shortcuts",
                                    tint = colors.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                        Column(
                            modifier =
                                Modifier.weight(1f).fillMaxWidth()
                                    .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.Bottom,
                        ) {
                            ShortcutArea(store = store)
                        }
                        // The slider stays at the pane's bottom edge, not under the grid.
                        BrightnessSlider(
                            modifier = Modifier.padding(top = 16.dp, bottom = 16.dp)
                        )
                    }
                },
            )
            // The editor is drawn over the panel, not in a second window: the Action Center
            // hosts one Compose surface in one window, and a second window would mean a second
            // PluginComposeView, a second PluginLifecycleOwner and its own focus handling.
            AnimatedVisibility(visible = editing) {
                ShortcutEditor(store = store, onDone = { editing = false })
            }
        }
    }
}

/**
 * Screen brightness slider, at the bottom of the quick-settings pane.
 *
 * The panel runs inside SystemUI, which holds WRITE_SETTINGS and CONTROL_DISPLAY_BRIGHTNESS,
 * so the value can be written straight to the display.
 *
 * Which path it takes depends on what the display can do. A display with brightness info gets
 * the stock path -- the display's own range, in the framework's gamma space, written as the
 * virtual brightness -- which is the only way to get below the panel's minimum. A display
 * without it keeps the panel-brightness setting, which is all it can write.
 */
@Composable
private fun BrightnessSlider(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val controller = remember(context) { BrightnessController(context) }

    val colors = MaterialTheme.colorScheme
    Column(modifier = modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // The icon wears the secondary container, the way Material draws a settings icon.
            Surface(
                shape = MaterialTheme.shapes.extraSmall,
                color = colors.secondaryContainer,
                contentColor = colors.onSecondaryContainer,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_brightness_full),
                    contentDescription = null,
                    modifier = Modifier.padding(4.dp).size(16.dp),
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = "Brightness",
                style = MaterialTheme.typography.labelLarge,
                color = colors.onSurfaceVariant,
            )
        }
        if (controller.supported) {
            VirtualBrightnessSlider(controller)
        } else {
            PanelBrightnessSlider(context.contentResolver)
        }
    }
}

/**
 * The slider on the display's own brightness range.
 *
 * The gamma space is the framework's: an int in 0..65535, which is what the stock Android 17
 * shade slider moves in too.
 */
@Composable
private fun VirtualBrightnessSlider(controller: BrightnessController) {
    val context = LocalContext.current
    val gamma by controller.gamma.collectAsState()

    // A brightness change made elsewhere (Settings, the stock panel) has to be picked up,
    // or the slider would fight the system on the next open. The brightness event arrives as
    // a display change, the same way the stock slider's repository hears it.
    DisposableEffect(controller) {
        val listener =
            object : DisplayManager.DisplayListener {
                override fun onDisplayAdded(displayId: Int) = Unit

                override fun onDisplayRemoved(displayId: Int) = Unit

                override fun onDisplayChanged(displayId: Int) {
                    controller.refresh()
                }
            }
        val manager = context.getSystemService(DisplayManager::class.java)
        manager.registerDisplayListener(
            listener,
            Handler(Looper.getMainLooper()),
            DisplayManager.EVENT_TYPE_DISPLAY_BRIGHTNESS,
        )
        onDispose { manager.unregisterDisplayListener(listener) }
    }

    Slider(
        value = gamma.toFloat(),
        onValueChange = { controller.setTemporary(it.roundToInt()) },
        onValueChangeFinished = { controller.commit(gamma) },
        valueRange =
            controller.gammaRange.first.toFloat()..controller.gammaRange.last.toFloat(),
        modifier =
            Modifier.fillMaxWidth().semantics {
                testTagsAsResourceId = true
                testTag = ID + "qs_brightness_slider"
            },
    )
}

/**
 * The fallback for a display with no brightness info: the panel brightness setting.
 *
 * The framework clamps that setting to the display's brightness range, so it cannot go
 * below the panel's own minimum. It is the best a display without brightness info can do.
 */
@Composable
private fun PanelBrightnessSlider(resolver: ContentResolver) {
    var brightness by remember { mutableIntStateOf(readBrightness(resolver)) }

    DisposableEffect(resolver) {
        val observer =
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    brightness = readBrightness(resolver)
                }
            }
        resolver.registerContentObserver(Settings.System.CONTENT_URI, true, observer)
        onDispose { resolver.unregisterContentObserver(observer) }
    }

    Slider(
        value = brightness / MAX_BRIGHTNESS,
        onValueChange = { brightness = (it * MAX_BRIGHTNESS).roundToInt() },
        onValueChangeFinished = { writeBrightness(resolver, brightness) },
        modifier =
            Modifier.fillMaxWidth().semantics {
                testTagsAsResourceId = true
                testTag = ID + "qs_brightness_slider"
            },
    )
}

/** The framework's brightness scale; 255 is the maximum the setting accepts. */
private const val MAX_BRIGHTNESS = 255f

/** The picture on the left of a notification row: the stock shade's own size. */
private val PICTURE_DP = 40.dp

/** The app's icon, badged into the picture's corner. */
private val BADGE_DP = 16.dp

private fun readBrightness(resolver: android.content.ContentResolver): Int =
    Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, 128)

private fun writeBrightness(resolver: android.content.ContentResolver, value: Int) {
    Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE, 0)
    Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, value.coerceIn(1, 255))
}

/**
 * The quick-settings area: every pinned shortcut in one grid, and the pencil that edits
 * what is pinned.
 *
 * It is one continuous grid now, three tiles to a row, anchored to the bottom of the
 * detail pane above the brightness slider so the empty room is above the grid rather
 * than below it. The number of tiles is the user's choice and the pane grows upward.
 *
 * Every tile is the framework's own quick-settings tile, bridged out of the real `QSHost` by
 * `AopcQsBridge`; the catalogue decides which of them are pinned. DND is the one the shell
 * drives itself, because this process owns that radio directly.
 */
@Composable
private fun ShortcutArea(
    store: ShortcutStore,
    modifier: Modifier = Modifier,
) {
    val pinned by store.pinned.collectAsState()
    val bridged by (QsHostBridge.get()?.tiles ?: emptyFlow()).collectAsState(emptyList())
    val dnd by QsTileStore.dnd.collectAsState()
    val mute by QsTileStore.mute.collectAsState()

    Column(modifier = modifier.fillMaxWidth()) {
        ShortcutGrid(specs = pinned, bridged = bridged, dnd = dnd, mute = mute)
    }
}

/** The tile grid: three tiles across, as many rows down as the pinned set needs. */
@Composable
private fun ShortcutGrid(
    specs: List<String>,
    bridged: List<QsTileInfo>,
    dnd: QsState,
    mute: QsState,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        specs.chunked(ShortcutCatalogue.TILES_PER_ROW).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { spec ->
                    val shortcut = ShortcutCatalogue.bySpec(spec)
                    if (shortcut != null) {
                        val state =
                            when (shortcut.kind) {
                                Shortcut.Kind.Stock -> bridgedTile(bridged, shortcut.spec, shortcut.label)
                                Shortcut.Kind.Local -> localTile(shortcut.spec, dnd, mute)
                            }
                        QsTile(
                            tag = shortcut.tag,
                            iconRes = shortcut.iconRes,
                            label = shortcut.caption,
                            state = state,
                            onToggle = { toggleShortcut(shortcut, bridged) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                // A short last row keeps its tiles the same width as the rows above.
                repeat(ShortcutCatalogue.TILES_PER_ROW - row.size) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

/**
 * The editor: the whole catalogue, one row per shortcut, a checkbox to pin it.
 *
 * It is a Material 3 sheet: a surface over the panel, at a higher elevation than the panel
 * itself, with Material's own buttons and checkbox. It is not an `AlertDialog`, because a
 * dialog is a window of its own and this panel is a window that does not take the focus: a
 * second window here would need its own token and its own lifecycle.
 *
 * The changes apply as they are made, so the panel behind the sheet is already right when
 * "Done" closes it.
 */
@Composable
private fun ShortcutEditor(store: ShortcutStore, onDone: () -> Unit) {
    val pinned by store.pinned.collectAsState()
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier =
            Modifier.fillMaxSize().semantics {
                testTagsAsResourceId = true
                testTag = ID + "qs_edit_sheet"
            },
        color = colors.surface,
        shape = MaterialTheme.shapes.large,
        tonalElevation = 6.dp,
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Shortcuts",
                style = MaterialTheme.typography.titleLarge,
                color = colors.onSurface,
            )
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(vertical = 4.dp),
            ) {
                items(ShortcutCatalogue.all) { shortcut ->
                    val checked = shortcut.spec in pinned
                    Row(
                        modifier =
                            Modifier.fillMaxWidth()
                                .clickable { store.setPinned(pinned.toggle(shortcut.spec)) }
                                .semantics {
                                    testTagsAsResourceId = true
                                    testTag = ID + "qs_edit_" + shortcut.spec
                                }
                                .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { store.setPinned(pinned.toggle(shortcut.spec)) },
                        )
                        Spacer(Modifier.width(8.dp))
                        Icon(
                            painter = painterResource(shortcut.iconRes),
                            contentDescription = null,
                            tint = colors.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = shortcut.label,
                            style = MaterialTheme.typography.bodyLarge,
                            color = colors.onSurface,
                        )
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    onClick = { store.reset() },
                    modifier =
                        Modifier.semantics {
                            testTagsAsResourceId = true
                            testTag = ID + "qs_edit_reset"
                        },
                ) {
                    Text("Reset to default")
                }
                FilledTonalButton(
                    onClick = onDone,
                    modifier =
                        Modifier.semantics {
                            testTagsAsResourceId = true
                            testTag = ID + "qs_edit_done"
                        },
                ) {
                    Text("Done")
                }
            }
        }
    }
}

/** Pin the shortcut if it is not pinned, unpin it if it is. */
private fun List<String>.toggle(spec: String): List<String> =
    if (spec in this) this - spec else this + spec

/** Stock spec of the bridged tile, or an unavailable placeholder so the slot still renders. */
private fun bridgedTile(tiles: List<QsTileInfo>, spec: String, label: String): QsState =
    tiles.firstOrNull { it.spec == spec }?.let {
        QsState(it.label.ifEmpty { label }, it.isOn, it.isAvailable)
    } ?: QsState(label, isOn = false, isAvailable = false)

/**
 * The state of a tile the shell drives itself.
 *
 * Two radios are the shell's own: the interruption filter and the music stream's mute.
 * Both are kept in [QsTileStore], which the controller follows.
 */
private fun localTile(spec: String, dnd: QsState, mute: QsState): QsState =
    when (spec) {
        QsTileStore.LABEL_DND -> dnd
        QsTileStore.LABEL_MUTE -> mute
        else -> QsState(spec, isOn = false, isAvailable = false)
    }

/** No-op when the tile is absent or unavailable: it can go unavailable between render and tap. */
private fun toggle(tiles: List<QsTileInfo>, spec: String) {
    val bridge = QsHostBridge.get() ?: return
    if (tiles.firstOrNull { it.spec == spec }?.isAvailable == true) bridge.toggle(spec)
}

/** Toggle a shortcut: the stock tiles through the bridge, the rest through the shell's own radios. */
private fun toggleShortcut(shortcut: Shortcut, tiles: List<QsTileInfo>) {
    when (shortcut.kind) {
        Shortcut.Kind.Stock -> toggle(tiles, shortcut.spec)
        Shortcut.Kind.Local -> QsController.instance?.toggleLocal(shortcut.spec)
    }
}

/**
 * One quick-settings tile: a Material 3 surface that is itself the button.
 *
 * The surface wears the container role of the tile's state -- the primary container when the
 * tile is on, the neutral surface container when it is off -- and Material's own clickable
 * gives it the ripple, the pressed state and the disabled state.
 *
 * `clearAndSetSemantics` is what publishes the test tag and the content description on ONE
 * accessibility node: the clickable's own node and a plain `Modifier.semantics` node are two
 * separate nodes, so `By.res(PLUGIN_PKG, "qs_wifi").descContains("on")` would match a node
 * that has the tag and not the description. The click itself is untouched by this -- the touch
 * dispatcher is independent of the accessibility tree, and UiAutomator's `.click()` is a raw
 * tap at the node's bounds.
 */
@Composable
@OptIn(ExperimentalComposeUiApi::class)
private fun QsTile(
    tag: String,
    @DrawableRes iconRes: Int,
    label: String,
    state: QsState,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val container = if (state.isOn) colors.primaryContainer else colors.surfaceContainerHigh
    val content = if (state.isOn) colors.onPrimaryContainer else colors.onSurfaceVariant
    // An unavailable tile keeps its slot but reads as disabled: the icon and label fade rather
    // than the tile disappearing, so the grid does not reflow when hardware state changes.
    val alpha = if (state.isAvailable) 1f else 0.38f
    Surface(
        onClick = onToggle,
        enabled = state.isAvailable,
        modifier =
            modifier.aspectRatio(1f).clearAndSetSemantics {
                testTagsAsResourceId = true
                testTag = ID + tag
                contentDescription = state.contentDescription
            },
        shape = MaterialTheme.shapes.large,
        color = container,
        contentColor = content,
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(6.dp).alpha(alpha),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
@OptIn(ExperimentalComposeUiApi::class)
private fun NotificationList(modifier: Modifier = Modifier) {
    val items by NotificationFeed.flow.collectAsState()
    val context = LocalContext.current
    Column(modifier = modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        if (items.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "No notifications",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            return@Column
        }
        LazyColumn(
            modifier =
                Modifier.fillMaxWidth().weight(1f).semantics {
                    testTagsAsResourceId = true
                    testTag = ID + "notif_list"
                },
            contentPadding = PaddingValues(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(items, key = { it.key }) { item -> NotificationRow(item) }
        }
        if (items.isNotEmpty()) {
            TextButton(
                onClick = {
                    // Clear them for real, not just in this list: the panel and the stock
                    // shade have to show the same thing, and a "clear" that only empties the
                    // panel leaves the notifications posted and the stock shade still listing
                    // them. The service re-reads the system afterwards, so the panel shows
                    // what the system still holds -- the ongoing ones it will not let go of.
                    NotificationMirrorService.cancelAll()
                },
                modifier =
                    Modifier.align(Alignment.End).semantics {
                        testTagsAsResourceId = true
                        testTag = ID + "clear_all_button"
                    },
            ) {
                Text(text = stringResource(R.string.action_center_clear_all))
            }
        }
    }
}

/**
 * One notification, as a Material 3 list item.
 *
 * The app's icon on the left, the app's name and the time on the first line, the title and the
 * body under them, and the notification's own picture on the right when the app posted one.
 * The panel used to draw the title and the body as two lines of text on a grey card, which
 * made every notification look the same and made it impossible to tell which app had posted
 * it.
 */
@Composable
@OptIn(ExperimentalComposeUiApi::class)
private fun NotificationRow(item: SbnSummary) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    ListItem(
        headlineContent = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = appLabel(context, item.packageName),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = notificationTime(context, item.postTime),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                Text(
                    text = item.title ?: appLabel(context, item.packageName),
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier =
                        Modifier.semantics {
                            testTagsAsResourceId = true
                            testTag = ID + "notification_title"
                        },
                )
            }
        },
        supportingContent = {
            if (!item.body.isNullOrEmpty()) {
                Text(
                    text = item.body,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier =
                        Modifier.semantics {
                            testTagsAsResourceId = true
                            testTag = ID + "notification_body"
                        },
                )
            }
        },
        leadingContent = {
            // The stock shade's own shape: ONE picture on the left, and the app's icon
            // as a small badge in its corner when the picture is not the app's icon.
            NotificationIcon(item)
        },
        colors = ListItemDefaults.colors(containerColor = colors.surfaceContainerHigh),
        modifier =
            Modifier.fillMaxWidth().clickable {
                // The notification's own action: open the app where it makes sense. A
                // notification with no action is inert, and the tap does nothing.
                runCatching { item.contentIntent?.send() }
            },
    )
}

/**
 * The picture on the left of a notification row, the way the stock shade draws it.
 *
 * The stock shade shows ONE picture per row: the notification's own picture when the app
 * posted one, and the app's icon when it did not. When the picture is the notification's
 * own, the app's icon is a small badge in its corner.
 *
 * The row used to draw the app's icon on the left AND the notification's picture on the
 * right, and most apps post their own icon as that picture -- so the app's icon was
 * drawn twice in every row that carried one.
 */
@Composable
private fun NotificationIcon(item: SbnSummary) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    // The drawables are remembered with the notification: loading them again on every
    // recomposition would throw the bitmaps away and rasterise new ones.
    val large = remember(item.largeIcon) { item.largeIcon?.loadDrawable(context) }
    val appIcon = remember(item.packageName) { appIconOf(context, item.packageName) }
    Box(modifier = Modifier.size(PICTURE_DP)) {
        if (large != null) {
            NotificationPicture(large, size = PICTURE_DP)
            if (appIcon != null) {
                // The badge: the app's icon in the picture's corner, on a disc of the row's
                // own colour, so it reads over a picture as well as over a flat background.
                Box(
                    modifier =
                        Modifier.align(Alignment.BottomStart)
                            .size(BADGE_DP)
                            .clip(CircleShape)
                            .background(colors.surfaceContainerHigh)
                            .padding(1.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    NotificationPicture(appIcon, size = BADGE_DP - 2.dp, shape = CircleShape)
                }
            }
        } else if (appIcon != null) {
            NotificationPicture(appIcon, size = PICTURE_DP)
        }
    }
}

/**
 * The app's own icon: the adaptive icon, as the package manager draws it.
 *
 * Nothing is returned when the package cannot be resolved: a row with no picture is
 * still a row.
 */
private fun appIconOf(context: Context, packageName: String): Drawable? =
    runCatching {
        val pm = context.packageManager
        pm.getApplicationIcon(packageName)
    }.getOrNull()

/**
 * A notification picture, drawn through a small bitmap.
 *
 * The icon is a `Drawable`, and Compose draws a `Painter`. The bitmap is the shortest way
 * between the two, and the picture is 40dp: rasterising it once per notification is cheaper
 * than any of the alternatives.
 */
@Composable
private fun NotificationPicture(drawable: Drawable, size: Dp, shape: Shape = RoundedCornerShape(8.dp)) {
    val density = LocalDensity.current
    val px = with(density) { size.roundToPx() }.coerceAtLeast(1)
    val bitmap =
        remember(drawable, px) {
            runCatching {
                val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                drawable.setBounds(0, 0, px, px)
                drawable.draw(canvas)
                bmp
            }.getOrNull()
        }
    if (bitmap != null) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = null,
            modifier = Modifier.size(size).clip(shape),
        )
    }
}

/**
 * The name the app gives itself, the way the stock notification header says it.
 *
 * Falls back to the last segment of the package name when the package cannot be resolved, so a
 * row is never nameless.
 */
private fun appLabel(context: Context, packageName: String): String =
    runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
    }.getOrElse { packageName.substringAfterLast('.') }

/**
 * The time the notification arrived, in the device's own 12- or 24-hour format.
 *
 * The time of day and not the age: the rows are drawn again every time the panel is opened,
 * and an age would have to be recomputed to stay true.
 */
private fun notificationTime(context: Context, postTime: Long): String =
    android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(postTime))
