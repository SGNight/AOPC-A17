package com.aopc.systemui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import com.aopc.systemui.R
import com.aopc.systemui.actioncenter.StockShadeBridge
import com.aopc.systemui.actioncenter.StockShadePolicy
import com.aopc.systemui.taskbar.TaskbarState
import com.aopc.systemui.theme.SystemAccent
import kotlin.math.roundToInt

/**
 * The room the panel's shadow needs around it.
 *
 * The shadow is drawn outside the panel's own bounds, and the window is exactly as big
 * as its content, so without the room the window would cut the shadow off -- and a cut
 * shadow reads worse than no shadow at all.
 */
private val PANEL_SHADOW_ROOM = 12.dp

/** The pages the settings panel drills down into. */
enum class SettingsPage {
    ROOT,
    APPEARANCE,
    TASKBAR,
    TWEAKS,
}

/**
 * The settings panel.
 *
 * **A drill-down, not a long list.** The panel has three sections -- Appearance, Taskbar
 * and AOPC-Tweaks -- and the root page is the list of them. A desktop settings panel that
 * showed every row at once would be a wall: the tweaks alone are a dozen rows, and the
 * taskbar's own rows are another six, and nobody reads a wall.
 *
 * The panel measures itself (the window is WRAP_CONTENT), so the root page is short and a
 * page with many rows is tall, and the content scrolls when it outgrows the screen.
 */
@Composable
fun SettingsPanel(state: TaskbarState, pluginContext: android.content.Context, onClose: () -> Unit) {
    var page by remember { mutableStateOf(SettingsPage.ROOT) }
    val scroll = rememberScrollState()
    // The panel is a floating window, so there is no Activity to bound it: the room the
    // dock leaves is the bound. The panel is moved up by half the dock's height (see
    // SettingsWindow), so the space above the dock is exactly what it may use. The dock's
    // height is the live one -- the user can resize it -- and the dimen until the dock has
    // been laid out once.
    val dockPx =
        state.contentHeightPx.takeIf { it > 0 }
            ?: pluginContext.resources.getDimensionPixelSize(R.dimen.taskbar_window_height)
    val dockDp = with(LocalDensity.current) { dockPx.toDp().value.roundToInt() }
    // The shadow's room is inside the bound: the window measures the panel and the padding
    // with it, so the shadow needs its own space in the height the panel may take.
    val maxHeight =
        (LocalConfiguration.current.screenHeightDp - dockDp - 2 * PANEL_SHADOW_ROOM.value.toInt())
            .coerceAtLeast(240).dp
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.large,
        tonalElevation = 3.dp,
        // The stock popup's own edges: a hairline outline and a real shadow.
        //
        // The panel had neither, and a panel with neither reads as a flat rectangle
        // pasted on the desktop -- which is how it looked next to the stock network
        // popup, which has both.
        shadowElevation = 8.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        // The padding is the shadow's room: the shadow is drawn outside the surface's
        // own bounds, and the window is as big as its content, so without the room the
        // window would cut the shadow off.
        modifier =
            Modifier.padding(PANEL_SHADOW_ROOM)
                .semantics { testTagsAsResourceId = true; testTag = "settings_panel" },
    ) {
        Column(
            modifier =
                Modifier.widthIn(min = 320.dp, max = 520.dp).heightIn(max = maxHeight),
        ) {
            Column(modifier = Modifier.fillMaxWidth().verticalScroll(scroll)) {
                when (page) {
                    SettingsPage.ROOT -> RootPage(onOpen = { page = it }, onClose = onClose)
                    SettingsPage.APPEARANCE ->
                        AppearancePage(onBack = { page = SettingsPage.ROOT }, onClose = onClose)
                    SettingsPage.TASKBAR ->
                        TaskbarPage(
                            state = state,
                            pluginContext = pluginContext,
                            onBack = { page = SettingsPage.ROOT },
                            onClose = onClose,
                        )
                    SettingsPage.TWEAKS ->
                        TweaksPage(
                            pluginContext = pluginContext,
                            onBack = { page = SettingsPage.ROOT },
                            onClose = onClose,
                        )
                }
            }
        }
    }
}

/**
 * The colours every row of the panel is painted with.
 *
 * The rows are list items on a surface container, so they carry the container's own
 * colour: the panel reads as one surface with a list on it, and the dividers do the
 * separating, the way a Material list does.
 */
@Composable
internal fun listRowColors() =
    ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer)

/**
 * The header of a page.
 *
 * The back arrow is the leading content and the title is the headline, so the title sits
 * where a Material top bar puts it -- next to the navigation, not centred between two
 * buttons.
 */
@Composable
internal fun SettingsHeader(
    title: String,
    onBack: (() -> Unit)? = null,
    onDone: () -> Unit,
) {
    ListItem(
        leadingContent =
            if (onBack != null) {
                {
                    IconButton(onClick = onBack) {
                        Icon(
                            painter = painterResource(R.drawable.ic_nav_back_24),
                            contentDescription = stringResource(R.string.settings_back),
                        )
                    }
                }
            } else {
                null
            },
        headlineContent = {
            Text(text = title, style = MaterialTheme.typography.titleLarge)
        },
        trailingContent = {
            TextButton(onClick = onDone) { Text(text = stringResource(R.string.settings_done)) }
        },
        colors = listRowColors(),
    )
    HorizontalDivider()
}

/**
 * The root page: the three sections.
 *
 * Each row says what the section is *for*, not just what it is called, and the Appearance
 * row says which accent is in force -- so the root page is a status board as well as a
 * menu.
 */
@Composable
private fun RootPage(onOpen: (SettingsPage) -> Unit, onClose: () -> Unit) {
    val accent by SystemAccent.state.collectAsState()
    val accentName =
        if (accent.fromWallpaper) {
            stringResource(R.string.settings_accent_wallpaper)
        } else {
            accent.preset?.label ?: stringResource(R.string.settings_accent_wallpaper)
        }
    SettingsHeader(title = stringResource(R.string.settings_title), onDone = onClose)
    SectionRow(
        title = stringResource(R.string.settings_section_appearance),
        summary = accentName,
        onClick = { onOpen(SettingsPage.APPEARANCE) },
    )
    HorizontalDivider()
    SectionRow(
        title = stringResource(R.string.settings_section_taskbar),
        summary = stringResource(R.string.settings_section_taskbar_summary),
        onClick = { onOpen(SettingsPage.TASKBAR) },
    )
    HorizontalDivider()
    SectionRow(
        title = stringResource(R.string.settings_section_tweaks),
        summary = stringResource(R.string.settings_section_tweaks_summary),
        onClick = { onOpen(SettingsPage.TWEAKS) },
    )
}

/** A row that opens a section. */
@Composable
private fun SectionRow(title: String, summary: String, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(text = title, style = MaterialTheme.typography.bodyLarge) },
        supportingContent = {
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        colors = listRowColors(),
        modifier = Modifier.clickable(onClick = onClick),
    )
}

/**
 * The taskbar page: the dock's own settings.
 *
 * The rows and the model behind them are the shell's existing ones -- see
 * [TaskbarState]: densityScale = max(sizeSetting, iconScale), and the hard limits live in
 * TaskbarState and are enforced on write, so the sliders cannot push values outside them.
 */
@Composable
private fun TaskbarPage(
    state: TaskbarState,
    pluginContext: android.content.Context,
    onBack: () -> Unit,
    onClose: () -> Unit,
) {
    val auto by state.sizeAuto.collectAsState()
    val manual by state.manualScale.collectAsState()
    val icon by state.iconScale.collectAsState()
    val effective by state.densityScale.collectAsState()
    val autoHide by state.autoHideMaximized.collectAsState()
    SettingsHeader(title = stringResource(R.string.settings_section_taskbar), onBack = onBack, onDone = onClose)
    SettingRow(
        label = stringResource(R.string.taskbar_settings_auto_size),
        checked = auto,
        onChange = { state.setSizeAuto(it) },
    )
    HorizontalDivider()
    SettingSlider(
        label = stringResource(R.string.taskbar_settings_size),
        valueLabel = "${((if (auto) effective else manual) * 100).toInt()}%",
        value = if (auto) effective else manual,
        range = TaskbarState.MANUAL_MIN..TaskbarState.MANUAL_MAX,
        enabled = !auto,
        onChange = { state.setManualScale(it) },
    )
    HorizontalDivider()
    SettingSlider(
        label = stringResource(R.string.taskbar_settings_icon_size),
        valueLabel = "${(icon * 100).toInt()}%",
        value = icon,
        range = TaskbarState.ICON_MIN..TaskbarState.ICON_MAX,
        enabled = true,
        onChange = { state.setIconScale(it) },
        note = "Icons above the bar setting grow the bar with them.",
    )
    HorizontalDivider()
    SettingRow(
        label = stringResource(R.string.taskbar_settings_hide_maximized),
        checked = autoHide,
        onChange = { state.setAutoHideMaximized(it) },
    )
    HorizontalDivider()
    // The stock top bar and the stock shade, for the people who would rather pull down
    // from the top edge than use the Action Center. Off by default: the port is a
    // desktop, and the top edge is meant to be empty.
    var stockShade by remember { mutableStateOf(StockShadePolicy.enabled) }
    SettingRow(
        label = stringResource(R.string.taskbar_settings_stock_shade),
        checked = stockShade,
        onChange = { value ->
            stockShade = value
            StockShadePolicy.set(pluginContext, value)
            StockShadeBridge.get()?.setEnabled(value)
        },
        switchModifier =
            Modifier.semantics {
                testTagsAsResourceId = true
                testTag = "taskbar_settings_stock_shade"
            },
        note = stringResource(R.string.taskbar_settings_stock_shade_note),
    )
    HorizontalDivider()
    RestorePinsRow(state)
}

/**
 * The way back to the dock's factory defaults.
 *
 * The defaults are seeded once and gated on a version key, so a pin the user removed never
 * comes back on its own. That is right for a normal boot, but it left a user whose dock
 * had been emptied with no way to get the defaults back. This is that way back, and the
 * only one. It is a button and not a switch: there is no "off" state to show.
 */
@Composable
private fun RestorePinsRow(state: TaskbarState) {
    ListItem(
        headlineContent = {
            TextButton(
                onClick = { state.restoreDefaultPins() },
                modifier =
                    Modifier.semantics {
                        testTagsAsResourceId = true
                        testTag = "taskbar_settings_restore_pins"
                    },
            ) {
                Text(text = stringResource(R.string.taskbar_settings_restore_pins))
            }
        },
        supportingContent = {
            Text(
                text = stringResource(R.string.taskbar_settings_restore_pins_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        colors = listRowColors(),
    )
}

/**
 * A label and its switch.
 *
 * The row is a Material 3 list item: the label is its headline and the switch is its
 * trailing content, so every switch in the panel lines up with every other one at the
 * right-hand edge and a long label wraps inside the row instead of pushing its switch
 * out of line.
 */
@Composable
internal fun SettingRow(
    label: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    switchModifier: Modifier = Modifier,
    note: String? = null,
) {
    ListItem(
        headlineContent = { Text(text = label, style = MaterialTheme.typography.bodyLarge) },
        supportingContent =
            if (note != null) {
                {
                    Text(
                        text = note,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                null
            },
        trailingContent = { Switch(checked = checked, onCheckedChange = onChange, modifier = switchModifier) },
        colors = listRowColors(),
    )
}

/**
 * A label, the value it is set to, and the slider that sets it.
 *
 * The label is on the left and the slider is on the right, on one row: a slider that
 * spans the whole panel under its label reads as a separate thing. The slider has a fixed
 * width so that every slider in the panel lines up with every other one and with the
 * switches above and below them.
 */
@Composable
internal fun SettingSlider(
    label: String,
    valueLabel: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    onChange: (Float) -> Unit,
    note: String? = null,
) {
    ListItem(
        headlineContent = {
            Column {
                Text(text = label, style = MaterialTheme.typography.bodyLarge)
                Text(
                    text = valueLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        supportingContent =
            if (note != null) {
                {
                    Text(
                        text = note,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                null
            },
        trailingContent = {
            Slider(
                value = value,
                onValueChange = onChange,
                valueRange = range,
                enabled = enabled,
                modifier = Modifier.width(SETTING_SLIDER_WIDTH),
            )
        },
        colors = listRowColors(),
    )
}

/**
 * The width of a settings slider.
 *
 * Fixed, so that the sliders line up with each other and with the switches above and
 * below them, and so that the label keeps a readable width whatever the panel's own width
 * is.
 */
internal val SETTING_SLIDER_WIDTH = 160.dp
