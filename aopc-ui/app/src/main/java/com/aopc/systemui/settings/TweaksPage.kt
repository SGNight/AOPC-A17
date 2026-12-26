package com.aopc.systemui.settings

import android.content.Context
import android.os.BatteryManager
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.aopc.systemui.R

/**
 * AOPC-Tweaks: the desktop settings the stock Settings app buries.
 *
 * **Every row here is a real system setting, and every one of them was read out of the
 * framework before it was offered.** A row that writes a key nothing reads does nothing,
 * and a row that writes a key into the wrong table is rejected outright, so the table is
 * part of each row's definition and not a detail.
 *
 * What is *not* here is as deliberate as what is:
 *
 *  - **Nothing that needs a permission the shell does not have.** DeviceConfig and the
 *    aconfig flags behind the desktop-windowing developer options are
 *    `signature|verifier|configurator`; SystemUI holds only `READ_DEVICE_CONFIG`. The
 *    shell cannot write them, so it does not offer them.
 *  - **Nothing that turns off the framework's own safety.** `disable_secure_windows`
 *    really works on a `userdebug` build, and it would put a password field into every
 *    screenshot the user takes.
 *  - **Nothing whose key nothing reads.** `policy_control` is a dead key in this tree:
 *    its observer is registered and its URI is never handled.
 */
@Composable
fun TweaksPage(pluginContext: Context, onBack: () -> Unit, onClose: () -> Unit) {
    SettingsHeader(
        title = stringResource(R.string.settings_section_tweaks),
        onBack = onBack,
        onDone = onClose,
    )

    // ---- Windowing -------------------------------------------------------------
    SectionLabel(stringResource(R.string.tweaks_group_windowing))
    var resizable by remember { mutableStateOf(readInt(pluginContext, TweakTable.GLOBAL, KEY_FORCE_RESIZABLE, 0) != 0) }
    SettingRow(
        label = stringResource(R.string.tweaks_force_resizable),
        checked = resizable,
        onChange = {
            resizable = it
            writeInt(pluginContext, TweakTable.GLOBAL, KEY_FORCE_RESIZABLE, if (it) 1 else 0)
        },
        note = stringResource(R.string.tweaks_force_resizable_note),
    )
    HorizontalDivider()
    var nonResizable by
        remember {
            mutableStateOf(
                readInt(pluginContext, TweakTable.GLOBAL, KEY_NON_RESIZABLE_MULTI_WINDOW, 0) != 0
            )
        }
    SettingRow(
        label = stringResource(R.string.tweaks_non_resizable),
        checked = nonResizable,
        onChange = {
            nonResizable = it
            writeInt(
                pluginContext,
                TweakTable.GLOBAL,
                KEY_NON_RESIZABLE_MULTI_WINDOW,
                if (it) 1 else 0,
            )
        },
        note = stringResource(R.string.tweaks_non_resizable_note),
    )
    HorizontalDivider()
    var externalDesktop by
        remember {
            mutableStateOf(
                readInt(pluginContext, TweakTable.GLOBAL, KEY_DESKTOP_ON_EXTERNAL, 0) != 0
            )
        }
    SettingRow(
        label = stringResource(R.string.tweaks_desktop_external),
        checked = externalDesktop,
        onChange = {
            externalDesktop = it
            writeInt(pluginContext, TweakTable.GLOBAL, KEY_DESKTOP_ON_EXTERNAL, if (it) 1 else 0)
        },
        note = stringResource(R.string.tweaks_desktop_external_note),
    )
    HorizontalDivider()

    // ---- Mouse and keyboard ----------------------------------------------------
    SectionLabel(stringResource(R.string.tweaks_group_input))
    var pointerSpeed by
        remember { mutableFloatStateOf(readInt(pluginContext, TweakTable.SYSTEM, KEY_POINTER_SPEED, 0).toFloat()) }
    SettingSlider(
        label = stringResource(R.string.tweaks_pointer_speed),
        valueLabel = pointerSpeed.toInt().toString(),
        value = pointerSpeed,
        range = 0f..7f,
        enabled = true,
        onChange = {
            pointerSpeed = it
            writeInt(pluginContext, TweakTable.SYSTEM, KEY_POINTER_SPEED, it.toInt())
        },
    )
    HorizontalDivider()
    var pointerLocation by
        remember {
            mutableStateOf(readInt(pluginContext, TweakTable.SYSTEM, KEY_POINTER_LOCATION, 0) != 0)
        }
    SettingRow(
        label = stringResource(R.string.tweaks_pointer_location),
        checked = pointerLocation,
        onChange = {
            pointerLocation = it
            writeInt(pluginContext, TweakTable.SYSTEM, KEY_POINTER_LOCATION, if (it) 1 else 0)
        },
    )
    HorizontalDivider()
    var showTouches by
        remember {
            mutableStateOf(readInt(pluginContext, TweakTable.SYSTEM, KEY_SHOW_TOUCHES, 0) != 0)
        }
    SettingRow(
        label = stringResource(R.string.tweaks_show_touches),
        checked = showTouches,
        onChange = {
            showTouches = it
            writeInt(pluginContext, TweakTable.SYSTEM, KEY_SHOW_TOUCHES, if (it) 1 else 0)
        },
    )
    HorizontalDivider()
    var longPress by
        remember {
            mutableFloatStateOf(
                readInt(pluginContext, TweakTable.SECURE, KEY_LONG_PRESS_TIMEOUT, 500).toFloat()
            )
        }
    SettingSlider(
        label = stringResource(R.string.tweaks_long_press),
        valueLabel = "${longPress.toInt()} ms",
        value = longPress,
        range = 300f..1200f,
        enabled = true,
        onChange = {
            longPress = it
            writeInt(pluginContext, TweakTable.SECURE, KEY_LONG_PRESS_TIMEOUT, it.toInt())
        },
    )
    HorizontalDivider()

    // ---- Performance ------------------------------------------------------------
    SectionLabel(stringResource(R.string.tweaks_group_performance))
    var animationScale by
        remember {
            mutableFloatStateOf(
                readFloat(pluginContext, TweakTable.GLOBAL, KEY_WINDOW_ANIMATION_SCALE, 1f)
            )
        }
    SettingSlider(
        label = stringResource(R.string.tweaks_animation_scale),
        valueLabel = "${(animationScale * 100).toInt()}%",
        value = animationScale,
        range = 0f..2f,
        enabled = true,
        onChange = {
            animationScale = it
            // The three scales are written together: one "how fast do things move" control
            // is what a desktop wants, and the framework reads all three separately.
            writeFloat(pluginContext, TweakTable.GLOBAL, KEY_WINDOW_ANIMATION_SCALE, it)
            writeFloat(pluginContext, TweakTable.GLOBAL, KEY_TRANSITION_ANIMATION_SCALE, it)
            writeFloat(pluginContext, TweakTable.GLOBAL, KEY_ANIMATOR_DURATION_SCALE, it)
        },
        note = stringResource(R.string.tweaks_animation_scale_note),
    )
    HorizontalDivider()
    var freezer by
        remember {
            mutableStateOf(
                // ON only when the freezer is explicitly enabled. "device_default" is
                // the platform's own answer, which is not the same as "on".
                readString(
                        pluginContext,
                        TweakTable.GLOBAL,
                        KEY_CACHED_APPS_FREEZER,
                        FREEZER_DEVICE_DEFAULT,
                    ) == FREEZER_ENABLED
            )
        }
    SettingRow(
        label = stringResource(R.string.tweaks_freezer),
        checked = freezer,
        onChange = {
            freezer = it
            // "device_default" rather than "disabled": the freezer's own default is the
            // safe answer when the user does not want it.
            writeString(
                pluginContext,
                TweakTable.GLOBAL,
                KEY_CACHED_APPS_FREEZER,
                if (it) FREEZER_ENABLED else FREEZER_DEVICE_DEFAULT,
            )
        },
        note = stringResource(R.string.tweaks_freezer_note),
    )
    HorizontalDivider()
    var stayAwake by
        remember {
            mutableStateOf(
                readInt(pluginContext, TweakTable.GLOBAL, KEY_STAY_ON_WHILE_PLUGGED_IN, 0) != 0
            )
        }
    SettingRow(
        label = stringResource(R.string.tweaks_stay_awake),
        checked = stayAwake,
        onChange = {
            stayAwake = it
            writeInt(
                pluginContext,
                TweakTable.GLOBAL,
                KEY_STAY_ON_WHILE_PLUGGED_IN,
                if (it) PLUGGED_MASK else 0,
            )
        },
        note = stringResource(R.string.tweaks_stay_awake_note),
    )
    HorizontalDivider()

    // ---- System -----------------------------------------------------------------
    SectionLabel(stringResource(R.string.tweaks_group_system))
    var immersiveConfirmed by
        remember {
            mutableStateOf(
                readString(pluginContext, TweakTable.SECURE, KEY_IMMERSIVE_CONFIRMATIONS, "") ==
                    IMMERSIVE_CONFIRMED
            )
        }
    SettingRow(
        label = stringResource(R.string.tweaks_immersive_confirmations),
        checked = immersiveConfirmed,
        onChange = {
            immersiveConfirmed = it
            writeString(
                pluginContext,
                TweakTable.SECURE,
                KEY_IMMERSIVE_CONFIRMATIONS,
                if (it) IMMERSIVE_CONFIRMED else "",
            )
        },
        note = stringResource(R.string.tweaks_immersive_confirmations_note),
    )
    HorizontalDivider()
    var badging by
        remember {
            mutableStateOf(readInt(pluginContext, TweakTable.SECURE, KEY_NOTIFICATION_BADGING, 1) != 0)
        }
    SettingRow(
        label = stringResource(R.string.tweaks_badging),
        checked = badging,
        onChange = {
            badging = it
            writeInt(pluginContext, TweakTable.SECURE, KEY_NOTIFICATION_BADGING, if (it) 1 else 0)
        },
    )
    HorizontalDivider()
    var developerOptions by
        remember {
            mutableStateOf(
                readInt(pluginContext, TweakTable.GLOBAL, KEY_DEVELOPMENT_SETTINGS, 0) != 0
            )
        }
    SettingRow(
        label = stringResource(R.string.tweaks_developer_options),
        checked = developerOptions,
        onChange = {
            developerOptions = it
            writeInt(
                pluginContext,
                TweakTable.GLOBAL,
                KEY_DEVELOPMENT_SETTINGS,
                if (it) 1 else 0,
            )
        },
        note = stringResource(R.string.tweaks_developer_options_note),
    )
    // There is deliberately NO "USB debugging" row here.
    //
    // The framework's `adb_enabled` is the USB transport's switch, and the
    // framework watches it: turning it off calls stopAdbd(), which stops adbd
    // itself when the WiFi transport is off too.  On this port it IS off --
    // the port's adb is the TCP transport on 33445, and adbd is the process
    // that serves it -- so the switch would stop the port's only way in.  The
    // port has no USB gadget either, so there is no USB debugging to turn on.
    // Measured on the port: adb_enabled is 1 and adb_wifi_enabled is 0, and
    // adbd (pid 4434) is the process listening on 33445.
}

// ---- The keys, the tables and the defaults -------------------------------------

private const val KEY_FORCE_RESIZABLE = "force_resizable_activities"
private const val KEY_NON_RESIZABLE_MULTI_WINDOW = "enable_non_resizable_multi_window"
private const val KEY_DESKTOP_ON_EXTERNAL = "force_desktop_mode_on_external_displays"
private const val KEY_POINTER_SPEED = "pointer_speed"
private const val KEY_POINTER_LOCATION = "pointer_location"
private const val KEY_SHOW_TOUCHES = "show_touches"
private const val KEY_LONG_PRESS_TIMEOUT = "long_press_timeout"
private const val KEY_WINDOW_ANIMATION_SCALE = "window_animation_scale"
private const val KEY_TRANSITION_ANIMATION_SCALE = "transition_animation_scale"
private const val KEY_ANIMATOR_DURATION_SCALE = "animator_duration_scale"
private const val KEY_CACHED_APPS_FREEZER = "cached_apps_freezer"
private const val KEY_STAY_ON_WHILE_PLUGGED_IN = "stay_on_while_plugged_in"
private const val KEY_IMMERSIVE_CONFIRMATIONS = "immersive_mode_confirmations"
private const val KEY_NOTIFICATION_BADGING = "notification_badging"
private const val KEY_DEVELOPMENT_SETTINGS = "development_settings_enabled"

private const val FREEZER_ENABLED = "enabled"
private const val FREEZER_DISABLED = "disabled"
private const val FREEZER_DEVICE_DEFAULT = "device_default"

private const val IMMERSIVE_CONFIRMED = "confirmed"

/** Every way a device can be plugged in: the bitmask the framework expects. */
private val PLUGGED_MASK =
    BatteryManager.BATTERY_PLUGGED_AC or
        BatteryManager.BATTERY_PLUGGED_USB or
        BatteryManager.BATTERY_PLUGGED_WIRELESS or
        BatteryManager.BATTERY_PLUGGED_DOCK

private fun readInt(context: Context, table: TweakTable, key: String, default: Int): Int =
    Tweaks.readInt(context, table, key, default)

private fun readFloat(context: Context, table: TweakTable, key: String, default: Float): Float =
    Tweaks.readFloat(context, table, key, default)

private fun readString(context: Context, table: TweakTable, key: String, default: String): String =
    Tweaks.readString(context, table, key, default)

private fun writeInt(context: Context, table: TweakTable, key: String, value: Int): Boolean =
    Tweaks.writeInt(context, table, key, value)

private fun writeFloat(context: Context, table: TweakTable, key: String, value: Float): Boolean =
    Tweaks.writeFloat(context, table, key, value)

private fun writeString(context: Context, table: TweakTable, key: String, value: String): Boolean =
    Tweaks.writeString(context, table, key, value)
