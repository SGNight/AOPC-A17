// Copyright (C) 2026 The BoringDroid Project
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//      http://www.apache.org/licenses/LICENSE-2.0
package com.aopc.systemui.actioncenter

import android.content.Context
import androidx.annotation.DrawableRes
import com.aopc.systemui.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * One entry in the notification area's catalogue: a shortcut the user can pin.
 *
 * [spec] is the stock quick-settings spec the tile is driven by -- "wifi", "bt",
 * "screenrecord" and so on. [tag] is the test tag the tile publishes, which is
 * not the same thing: the tiles that existed before the catalogue keep the tags
 * they had, so the device test's selectors still match.
 *
 * [label] is the name the catalogue lists the shortcut under; [caption] is the
 * short text on the tile itself. They differ because a tile is about 72dp wide
 * and "Airplane mode" does not fit in one line, while the editor list has room
 * for the full name.
 */
data class Shortcut(
    val spec: String,
    val tag: String,
    val label: String,
    val caption: String,
    @param:DrawableRes val iconRes: Int,
    val kind: Kind,
) {
    enum class Kind {
        /** A stock quick-settings tile, bridged out of the real `QSHost`. */
        Stock,

        /** The shell's own tile: this process owns that radio directly. */
        Local,
    }
}

/**
 * Every shortcut the user can pin, in the order the editor lists them.
 *
 * The catalogue is the only place that knows what the notification area can
 * show. Its order is the order the tiles appear in the grid, so it also fixes
 * the row order: the first [TILES_PER_ROW] entries are the first row.
 *
 * A stock entry here is a spec the DEVICE has, not one AOSP is able to
 * build: a spec in `quick_settings_tiles_stock` is not a tile on the device.
 * The bridge answers a spec it holds no tile for with "unavailable", and the
 * panel draws that dimmed and disabled -- a tile the user can see but cannot
 * use. So the catalogue lists only the specs the bridge really serves, and a
 * spec that publishes no state at all is taken out of it (measured on the live
 * device: "night" and "hotspot" publish none, so they are not offered; "cast"
 * does publish one, which simply reads dimmed while it is off).
 *
 * Pinning a stock entry is a matter of naming its spec, not of writing a tile:
 * the shell bridges them out of the real `QSHost`; see `AopcQsBridge` on the
 * SystemUI side.
 */
object ShortcutCatalogue {
    /** How many tiles fit across one row of the notification area's grid. */
    const val TILES_PER_ROW = 3

    /**
     * How many shortcuts a device starts with: two and a half rows of the grid.
     *
     * It was two rows, which left the quick-settings pane with a large empty area -- the
     * pane is 680dp tall and two rows of tiles are a third of that. The alarm and the mute
     * tiles are pinned by default too, so the grid starts with three rows.
     */
    const val DEFAULT_PINNED_COUNT = 10

    val all: List<Shortcut> =
        listOf(
            Shortcut(
                "wifi",
                "qs_wifi",
                "Wi-Fi",
                "Wi-Fi",
                R.drawable.ic_wifi,
                Shortcut.Kind.Stock,
            ),
            Shortcut(
                "bt",
                "qs_bluetooth",
                "Bluetooth",
                "Bluetooth",
                R.drawable.ic_qs_bluetooth,
                Shortcut.Kind.Stock,
            ),
            Shortcut(
                "dnd",
                "qs_dnd",
                "Do Not Disturb",
                "DND",
                R.drawable.ic_qs_dnd_on,
                Shortcut.Kind.Local,
            ),
            Shortcut(
                "screenrecord",
                "qs_screenrecord",
                "Screen record",
                "Screen record",
                R.drawable.ic_qs_screen_record,
                Shortcut.Kind.Stock,
            ),
            Shortcut(
                "airplane",
                "qs_airplane",
                "Airplane mode",
                "Airplane",
                R.drawable.ic_qs_airplane,
                Shortcut.Kind.Stock,
            ),
            Shortcut(
                "rotation",
                "qs_auto_rotate",
                "Auto-rotate",
                "Rotate",
                R.drawable.ic_qs_auto_rotate,
                Shortcut.Kind.Stock,
            ),
            Shortcut(
                "battery",
                "qs_battery_saver",
                "Battery saver",
                "Battery saver",
                R.drawable.ic_battery_charging,
                Shortcut.Kind.Stock,
            ),
            Shortcut(
                "dark",
                "qs_dark",
                "Dark theme",
                "Dark theme",
                R.drawable.ic_qs_dark_theme,
                Shortcut.Kind.Stock,
            ),
            Shortcut(
                "alarm",
                "qs_alarm",
                "Alarm",
                "Alarm",
                R.drawable.ic_qs_alarm,
                Shortcut.Kind.Stock,
            ),
            Shortcut(
                "mute",
                "qs_mute",
                "Mute",
                "Mute",
                R.drawable.ic_volume_off,
                Shortcut.Kind.Local,
            ),
            Shortcut(
                "cast",
                "qs_cast",
                "Cast",
                "Cast",
                R.drawable.ic_qs_cast,
                Shortcut.Kind.Stock,
            ),
            Shortcut(
                "reduce_brightness",
                "qs_reduce_brightness",
                "Reduce brightness",
                "Extra dim",
                R.drawable.ic_qs_extra_dim,
                Shortcut.Kind.Stock,
            ),
        )

    /** What a device starts with: the first rows of the catalogue. */
    val defaultPinned: List<String> = all.take(DEFAULT_PINNED_COUNT).map { it.spec }

    fun bySpec(spec: String): Shortcut? = all.firstOrNull { it.spec == spec }

    /** The catalogue's order for [spec], or [all.size] for a spec it does not know. */
    fun indexOf(spec: String): Int = all.indexOfFirst { it.spec == spec }
}

/**
 * The pinned set, and the only thing that survives a reboot about it.
 *
 * AOPCUI runs inside SystemUI and has no Activity to own saved state, so the
 * pinned specs live in SharedPreferences, the same way the taskbar's pins do.
 * The order is the catalogue's, not the order the user clicked in: the editor
 * lists the catalogue, and a pinned tile lands where the catalogue says it
 * belongs.
 */
class ShortcutStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val _pinned = MutableStateFlow(read())

    /** The pinned specs, in catalogue order. */
    val pinned: StateFlow<List<String>> = _pinned.asStateFlow()

    /** Replace the pinned set. Specs the catalogue does not know are dropped. */
    fun setPinned(specs: List<String>) {
        val known =
            specs
                .filter { ShortcutCatalogue.bySpec(it) != null }
                .distinct()
                .sortedBy { ShortcutCatalogue.indexOf(it) }
        prefs.edit().putString(KEY, known.joinToString(",")).apply()
        _pinned.value = known
    }

    /** Put the default set back. */
    fun reset() = setPinned(ShortcutCatalogue.defaultPinned)

    /**
     * The pinned set on disk.
     *
     * An unset key means the user never chose, so the default applies. A key
     * that is set but empty means the user unpinned everything, and that is
     * kept: an empty notification area is a choice, not a failure to read.
     */
    private fun read(): List<String> {
        if (!prefs.contains(KEY)) return ShortcutCatalogue.defaultPinned
        return prefs
            .getString(KEY, "")
            .orEmpty()
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            // A spec the catalogue no longer knows -- one of the tiles that turned out
            // not to exist on this device -- is dropped here rather than left behind as
            // a grid slot that never fills.
            .filter { ShortcutCatalogue.bySpec(it) != null }
    }

    private companion object {
        const val PREFS = "aopc_ui_shortcuts"
        const val KEY = "pinned_specs"
    }
}
