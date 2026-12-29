package com.aopc.setupwizard.model

/**
 * One thing the wizard does.
 *
 * The order of these is the whole point of the type: the theme is applied
 * before the provisioning bits are written, the bits are written before the
 * system locale, and the wizard disables itself and raises the lock screen
 * last. Getting the order wrong is quiet, and quiet is what this type exists
 * to stop.
 */
sealed interface WriteAction {
    /** `Settings.Global.DEVICE_NAME` -- the name the user typed. */
    data class DeviceName(val value: String) : WriteAction

    /** The timezone. */
    data class TimeZone(val id: String) : WriteAction

    /** The physical keyboard layout, and the language it goes with. */
    data class KeyboardLayout(val layoutName: String, val languageTag: String) : WriteAction

    /** The IME's subtype: the hash of the enabled subtype for that language. */
    data class ImeSubtype(val languageTag: String) : WriteAction

    /** Light or dark. */
    data class NightMode(val mode: Theme) : WriteAction

    /** The accent colour: the seed the platform's palette is built from. */
    data class AccentColor(val seed: Int) : WriteAction

    /** The wallpaper to set. */
    data class WallpaperImage(val assetName: String) : WriteAction

    /** The system's language. */
    data class SystemLocale(val languageTag: String) : WriteAction

    /** `device_provisioned` and `user_setup_complete`: the device is set up. */
    data object Provision : WriteAction

    /** The wizard's own activity is disabled, so the wizard does not come back. */
    data object DisableSelf : WriteAction

    /** The lock screen comes up, and the port's boot gate opens. */
    data object RaiseLockScreen : WriteAction
}

/**
 * The plan of writes a set of choices produces.
 *
 * Everything the wizard does at the end is here, in one order, so that the
 * order can be tested without a device.
 */
object WritePlan {

    /**
     * Whether the wizard may disable its own activity yet.
     *
     * It may not, while the device is unprovisioned: a wizard that has
     * disabled itself can never run again, the framework keeps resolving HOME
     * to a disabled activity, and the port comes up with no desktop and no
     * way back except adb.  The provisioning write is what makes the device
     * provisioned, so its failure is what keeps the wizard alive.
     *
     * The rule is here, in the model, because this is the half that can be
     * tested without a device.
     */
    fun mayDisableSelf(failed: List<WriteAction>): Boolean {
        return !failed.contains(WriteAction.Provision)
    }

    fun of(choices: Choices): List<WriteAction> {
        val actions = mutableListOf<WriteAction>()

        // The name, if there is one. A blank name is not a name.
        if (choices.deviceName.isNotBlank()) {
            actions += WriteAction.DeviceName(choices.deviceName)
        }

        // The timezone, if one was picked.
        if (choices.timeZoneId.isNotBlank()) {
            actions += WriteAction.TimeZone(choices.timeZoneId)
        }

        // The keyboard: the physical layout and the IME's language, both of
        // them, always. A machine with no keyboard attached still gets the IME.
        val (layoutName, languageTag) = when (choices.keyboard) {
            Keyboard.US -> "keyboard_layout_english_us" to "en-US"
            Keyboard.GB -> "keyboard_layout_english_uk" to "en-GB"
        }
        actions += WriteAction.KeyboardLayout(layoutName, languageTag)
        actions += WriteAction.ImeSubtype(languageTag)

        // The theme, through the service.
        actions += WriteAction.NightMode(choices.theme)

        // The accent colour, with the theme: the seed the platform's Monet engine
        // builds the whole palette from. It goes here, before the wallpaper and
        // long before the provisioning bits, because the write re-applies the
        // platform's theme overlay -- and that overlay is what recreates the
        // activities under it.
        actions += WriteAction.AccentColor(choices.accent.seed)

        // The device is set up. This is what the keyguard's provisioning gate
        // and the framework's own gate both watch.
        actions += WriteAction.Provision

        // The system's language: it reconfigures the world, and the
        // provisioning bits have to be in place first.
        if (choices.languageTag.isNotBlank()) {
            actions += WriteAction.SystemLocale(choices.languageTag)
        }

        // The wallpaper last of the settings: it is the slow one, so it runs
        // while the progress indicator is already up, and still before the
        // lock screen lets the desktop through.
        actions += WriteAction.WallpaperImage(choices.wallpaper.assetName)

        // The wizard is done: it disables its own activity, so the framework
        // stops resolving HOME to it, and then it raises the lock screen, which
        // is what lets the desktop through the port's boot gate.
        actions += WriteAction.DisableSelf
        actions += WriteAction.RaiseLockScreen

        return actions
    }
}
