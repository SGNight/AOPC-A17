// Copyright (C) 2026 The BoringDroid Project
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//      http://www.apache.org/licenses/LICENSE-2.0
package com.aopc.systemui.actioncenter

import android.content.Context
import android.os.SystemProperties
import android.provider.Settings
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether the stock Android 17 top bar and notification shade are on.
 *
 * The port suppresses the stock `TYPE_STATUS_BAR` window -- the clock and battery row -- and
 * routes every shade-expand to AOPCUI's Action Center. That is right for a desktop, but the
 * stock window is also what delivers the pull-down gesture from the top edge, so a touch user
 * who prefers the stock notifications had no way to get them.
 *
 * This is the policy both sides read:
 *
 *  * the shell writes the user's choice here and flips [enabled];
 *  * the framework reads [enabled] when a gesture asks for the shade, and at boot to decide
 *    whether to create the stock window at all.
 *
 * [enabled] is a plain field rather than a settings read because the framework reads it on the
 * main thread during a gesture, and a settings read is a binder call to system_server -- which
 * is exactly how SystemUI ended up blocked in a toast last time.
 */
object StockShadePolicy {
    /** The `Settings.Global` key: "aopc_stock_shade_enabled". 1 is on, 0 is off. */
    const val SETTING = "aopc_stock_shade_enabled"

    /** The build property that keeps the stock bar off until the user asks for it. */
    private const val PROP_DISABLE_SYSTEM_STATUSBAR = "persist.aopc.disable_system_statusbar"

    /**
     * The live value.
     *
     * False until something reads the persisted choice, so the safe default is the port's: no
     * stock bar, and every gesture goes to the Action Center.
     */
    @Volatile
    var enabled: Boolean = false
        private set

    /**
     * The same choice as a flow.
     *
     * The SystemUI side has to re-lay out when the choice changes: the stock top bar's height
     * and the shade header's band are both read from the choice, and neither can change on its
     * own. A listener would do for a view, but the shade header is a view model, so the choice
     * is published as a flow instead.
     */
    private val _enabledFlow = MutableStateFlow(false)

    /** The live choice as a flow. See [enabled]. */
    val enabledFlow: StateFlow<Boolean> = _enabledFlow.asStateFlow()

    /** Told when the choice changes. */
    fun interface Listener {
        /** The choice has changed to [enabled]. */
        fun onStockShadeChanged(enabled: Boolean)
    }

    private val listeners = CopyOnWriteArrayList<Listener>()

    /**
     * Listen for the choice changing.
     *
     * The listener is called once with the current value and again on every change. The stock
     * status bar's content is laid out with a height that comes from this choice, and that
     * height is read when the view is inflated -- long before the user reaches the switch --
     * so the view has to be told when the answer moves. The listener is called on the thread
     * that changed the choice, which is the main thread.
     */
    fun addListener(listener: Listener) {
        listeners.add(listener)
        listener.onStockShadeChanged(enabled)
    }

    /** Stop listening for the choice changing. */
    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    /**
     * The user's choice, read from the settings and published in [enabled].
     *
     * A setting that was never written falls back to the build property, so the port's default
     * holds until the user says otherwise. The fallback is only consulted once: after the first
     * write the setting is the answer.
     */
    fun read(context: Context): Boolean {
        val persisted =
            Settings.Global.getInt(context.contentResolver, SETTING, UNSET).let {
                if (it == UNSET) {
                    !SystemProperties.getBoolean(PROP_DISABLE_SYSTEM_STATUSBAR, false)
                } else {
                    it == 1
                }
            }
        publish(persisted)
        return persisted
    }

    /** The user's choice: write it down and publish it. */
    fun set(context: Context, value: Boolean) {
        Settings.Global.putInt(context.contentResolver, SETTING, if (value) 1 else 0)
        publish(value)
    }

    /**
     * Publish a new value, and tell the listeners if it is not the one they already have.
     *
     * The listeners are only told about a change: the value is read at every attach of the
     * status bar window, and a read that did not change anything must not re-lay out the bar.
     */
    private fun publish(value: Boolean) {
        val changed = enabled != value
        enabled = value
        _enabledFlow.value = value
        if (changed) {
            listeners.forEach { it.onStockShadeChanged(value) }
        }
    }

    private const val UNSET = -1
}
