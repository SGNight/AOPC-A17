package com.aopc.setupwizard.apply

import android.app.AlarmManager
import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.WindowManagerGlobal
import com.aopc.setupwizard.model.WriteAction
import com.aopc.setupwizard.model.WritePlan

/**
 * Does what the write plan says, one action at a time.
 *
 * The order is the plan's, not this class's: [apply] walks the list as it
 * comes. One failure does not stop the rest -- a device that got its timezone
 * but not its wallpaper is still better than one that got nothing -- but every
 * failure is reported, and the two that cannot be lived with (the provisioning
 * bits and the lock screen) are in [Outcome.failed] so that the wizard can say
 * so on its last screen.
 */
class Applier(private val context: Context) {

    /**
     * What happened: one line per action, and whether anything did not work.
     *
     * The failures are a flag and not a list of actions because the outcome has
     * to survive the activity being recreated: the accent write re-applies the
     * platform's theme overlay, and that overlay is what recreates the
     * activities under it. A list of actions cannot go into a bundle, and an
     * outcome that is lost is a failure the user never sees.
     */
    data class Outcome(val lines: List<String>, val failed: Boolean)

    fun apply(actions: List<WriteAction>): Outcome {
        val lines = mutableListOf<String>()
        val failed = mutableListOf<WriteAction>()
        for (action in actions) {
            // The wizard does not disable itself while the device is unprovisioned.
            //
            // The provisioning write is what makes the device provisioned, and a
            // wizard that has disabled its own activity can never run again: the
            // framework keeps resolving HOME to a disabled activity, and the port
            // comes up with no desktop and no way back except adb.  So when that
            // write fails, the wizard stays and says so.  The rule is the model's.
            if (action is WriteAction.DisableSelf && !WritePlan.mayDisableSelf(failed)) {
                lines += "DisableSelf: skipped, the device is not provisioned"
                continue
            }
            try {
                lines += perform(action)
            } catch (e: Exception) {
                Log.w(TAG, "the wizard could not do ${action::class.simpleName}", e)
                lines += "${action::class.simpleName}: failed (${e.javaClass.simpleName}: ${e.message})"
                failed += action
            }
        }
        // The lines are what the wizard shows on its last screen when an action
        // threw. When nothing threw, the wizard finishes and that screen is
        // gone -- so the lines go to the log as well. That is where the three
        // soft answers live: a write that reported that it did not happen (no
        // IME subtype for the language, no keyboard to set the layout on, a
        // night mode that is locked) is not an exception, and without this it
        // would be lost.
        lines.forEach { Log.i(TAG, it) }
        return Outcome(lines, failed.isNotEmpty())
    }

    private fun perform(action: WriteAction): String = when (action) {
        is WriteAction.DeviceName -> {
            Settings.Global.putString(
                context.contentResolver, Settings.Global.DEVICE_NAME, action.value,
            )
            "the device name is ${action.value}"
        }

        is WriteAction.TimeZone -> {
            val alarm = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            alarm.setTimeZone(action.id)
            "the timezone is ${action.id}"
        }

        is WriteAction.KeyboardLayout -> {
            val devices = Keyboard.applyLayout(context, action.layoutName)
            "the keyboard layout is ${action.layoutName} on $devices device(s)"
        }

        is WriteAction.ImeSubtype -> {
            if (Keyboard.applyImeSubtype(context, action.languageTag)) {
                "the keyboard's language is ${action.languageTag}"
            } else {
                "the keyboard's language was left alone: no subtype for ${action.languageTag}"
            }
        }

        is WriteAction.NightMode -> {
            if (ThemeApplier.applyNightMode(context, action.mode)) {
                "the theme is ${action.mode}"
            } else {
                // setNightMode() logs and returns when the night mode is locked, so this
                // is the only way to know that nothing happened.
                "the theme did not change: the night mode is locked on this device"
            }
        }

        is WriteAction.AccentColor -> {
            AccentApplier.applySeed(context, action.seed)
            "the accent colour is ${Integer.toHexString(action.seed).uppercase()}"
        }

        is WriteAction.WallpaperImage -> {
            context.assets.open(action.assetName).use { stream ->
                WallpaperManager.getInstance(context).setStream(stream)
            }
            "the wallpaper is ${action.assetName}"
        }

        is WriteAction.SystemLocale -> {
            LocaleApplier.applySystemLocale(context, action.languageTag)
            "the language is ${action.languageTag}"
        }

        WriteAction.Provision -> {
            // The wizard owns these two bits. While they are 0 the device is
            // unprovisioned, and that is what keeps the lock screen down and lets
            // the wizard have the screen to itself.
            Settings.Global.putInt(
                context.contentResolver, Settings.Global.DEVICE_PROVISIONED, 1,
            )
            Settings.Secure.putInt(
                context.contentResolver, Settings.Secure.USER_SETUP_COMPLETE, 1,
            )
            "the device is provisioned"
        }

        WriteAction.DisableSelf -> {
            // The ACTIVITY, not the package: a package-level disable would take the
            // wizard out of the framework's setup-wizard query as well, and the
            // framework wants exactly one package with that category.
            val component = ComponentName(
                context.packageName, "${context.packageName}.MainActivity",
            )
            context.packageManager.setComponentEnabledSetting(
                component,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP,
            )
            "the wizard's activity is disabled"
        }

        WriteAction.RaiseLockScreen -> {
            // The lock screen is what opens the port's boot gate: the system server
            // publishes that the keyguard has been up, and the desktop waits for that
            // before it draws itself.
            val windowManager = WindowManagerGlobal.getWindowManagerService()
                ?: throw IllegalStateException("the window manager is not there")
            windowManager.lockNow(Bundle())
            "the lock screen is up"
        }
    }

    private companion object {
        const val TAG = "AopcSetupWizard"
    }
}
