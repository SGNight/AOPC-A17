package com.aopc.setupwizard.apply

import android.app.UiModeManager
import android.content.Context
import com.aopc.setupwizard.model.Theme

/**
 * Light or dark.
 *
 * The night mode is applied through the service and not by writing
 * Settings.Secure.UI_NIGHT_MODE: the service ignores that setting until the
 * setup wizard is complete, and setNightMode() applies at once.
 *
 * And setNightMode() is a no-op when the night mode is locked -- it logs and
 * returns -- so the mode is read back afterwards. That is the difference
 * between "the theme was set" and "the theme was asked for".
 */
object ThemeApplier {

    fun applyNightMode(context: Context, mode: Theme): Boolean {
        val uiModeManager =
            context.getSystemService(Context.UI_MODE_SERVICE) as UiModeManager
        val target = if (mode == Theme.DARK) {
            UiModeManager.MODE_NIGHT_YES
        } else {
            UiModeManager.MODE_NIGHT_NO
        }
        uiModeManager.setNightMode(target)
        return uiModeManager.nightMode == target
    }
}
