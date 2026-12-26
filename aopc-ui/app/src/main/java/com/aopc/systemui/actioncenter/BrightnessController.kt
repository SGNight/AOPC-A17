// Copyright (C) 2026 The BoringDroid Project
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//      http://www.apache.org/licenses/LICENSE-2.0
package com.aopc.systemui.actioncenter

import android.content.Context
import android.hardware.display.DisplayManager
import android.provider.Settings
import android.view.Display
import com.android.settingslib.display.BrightnessUtils
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The brightness slider's model: the display's own brightness range, in the framework's gamma
 * space, written through the virtual brightness.
 *
 * The AOPC slider used to write `Settings.System.SCREEN_BRIGHTNESS`, and that is the *panel*
 * brightness: the framework clamps it to the display's brightness range, so it floors at the
 * panel's own minimum -- about 30 % of the range on this device. Stock Android 17's shade
 * slider does not write that setting at all. It works in the framework's gamma space over the
 * display's own `brightnessMinimum .. brightnessMaximum` and writes the *virtual* brightness
 * through [DisplayManager], which the framework maps to a panel brightness plus a dimming layer.
 * That is why the stock slider can go lower, and this is the same path, with the same maths:
 * the conversion is the framework's own, not a copy of it.
 *
 * The gamma space is the framework's too: an int in `[0, 65535]`.
 *
 * WHERE THE FLOOR IS. The slider's left end is the display's declared minimum, and that
 * minimum is a *framework* number, not the panel's: the HAL turns it into the panel's
 * backlight through the HLG OETF
 * (`external/drm_hwcomposer/utils/BacklightController.cpp`, `HlgOetf`), which lifts the
 * dark end a long way. AOSP's own minimum (0.0354) therefore reached 32.6 % of the panel
 * here, and every brightness slider on the device stopped there -- this one and the
 * platform's own brightness row in the volume panel alike. The port's overlay lowers the
 * declared minimum to the value that puts the panel at 5 %
 * (`config_screenBrightnessSettingMinimumFloat` in
 * `device/aopc/aopc/overlay/frameworks/base/core/res/res/values/config.xml`), so the
 * left end is the panel's 5 % and the two sliders agree again.
 */
class BrightnessController(context: Context) {
    private val appContext = context.applicationContext
    private val displayManager = appContext.getSystemService(DisplayManager::class.java)
    private val displayId = appContext.display?.displayId ?: Display.DEFAULT_DISPLAY
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The display's brightness range in linear space, or null when it has none. */
    val bounds: Pair<Float, Float>? =
        displayManager.getDisplay(displayId)?.brightnessInfo
            ?.let { it.brightnessMinimum to it.brightnessMaximum }
            ?.takeIf { (min, max) -> max > min }

    /**
     * False when the display reports no brightness info, or a range that cannot be used.
     * The caller then falls back to the panel-brightness setting.
     */
    val supported: Boolean = bounds != null

    private val _gamma = MutableStateFlow(readGamma())

    /** The current position in the framework's gamma space, 0..65535. */
    val gamma: StateFlow<Int> = _gamma.asStateFlow()

    /** The slider's range in the gamma space. */
    val gammaRange: IntRange = BrightnessUtils.GAMMA_SPACE_MIN..BrightnessUtils.GAMMA_SPACE_MAX

    /**
     * Move the display while the user is dragging.
     *
     * Temporary, so the framework does not fight the drag: the value is not the one that
     * survives a reboot.
     */
    fun setTemporary(gamma: Int) {
        val (min, max) = bounds ?: return
        displayManager.setTemporaryBrightness(
            displayId,
            BrightnessUtils.convertGammaToLinearFloat(gamma, min, max),
        )
        _gamma.value = gamma
    }

    /** Keep the value: the display keeps it and the shell remembers it for the next start. */
    fun commit(gamma: Int) {
        val (min, max) = bounds ?: return
        // Manual mode, or the framework's automatic-brightness policy overrides the value
        // the user just chose.
        Settings.System.putInt(
            appContext.contentResolver,
            Settings.System.SCREEN_BRIGHTNESS_MODE,
            0,
        )
        displayManager.setBrightness(
            displayId,
            BrightnessUtils.convertGammaToLinearFloat(gamma, min, max),
        )
        prefs.edit().putInt(KEY, gamma).apply()
        _gamma.value = gamma
    }

    /**
     * The display's brightness changed somewhere else -- the Settings app, the stock panel,
     * a key press. The slider has to follow it, or it would fight the system.
     */
    fun refresh() {
        val (min, max) = bounds ?: return
        val linear = displayManager.getBrightness(displayId)
        if (linear < 0f) return
        _gamma.value = BrightnessUtils.convertLinearToGammaFloat(linear, min, max)
    }

    /**
     * The position to start from.
     *
     * The display's own brightness first, and the remembered position only when the display
     * has none to report: the remembered value is what the user chose, and the framework's
     * boot-time restore of `SCREEN_BRIGHTNESS` does not know about it.
     *
     * The remembered value is a GAMMA, so it is clamped into the gamma space. It used to be
     * clamped into the display's *linear* range instead, which is 0 to 1 on this port: a
     * remembered position of 40000 came back as 1, and the slider started at the far left
     * with the display at its brightest.
     */
    private fun readGamma(): Int {
        val (min, max) = bounds ?: return BrightnessUtils.GAMMA_SPACE_MAX
        val linear = displayManager.getBrightness(displayId)
        if (linear < 0f) {
            return prefs
                .getInt(KEY, BrightnessUtils.GAMMA_SPACE_MAX)
                .coerceIn(BrightnessUtils.GAMMA_SPACE_MIN, BrightnessUtils.GAMMA_SPACE_MAX)
        }
        return BrightnessUtils.convertLinearToGammaFloat(linear, min, max)
    }

    private companion object {
        const val PREFS = "aopc_ui_brightness"
        const val KEY = "brightness_gamma"
    }
}
