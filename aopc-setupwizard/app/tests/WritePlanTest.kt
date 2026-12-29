package com.aopc.setupwizard

import com.aopc.setupwizard.model.Accent
import com.aopc.setupwizard.model.Choices
import com.aopc.setupwizard.model.Keyboard
import com.aopc.setupwizard.model.Theme
import com.aopc.setupwizard.model.Wallpaper
import com.aopc.setupwizard.model.WriteAction
import com.aopc.setupwizard.model.WritePlan
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The write plan is the part of the wizard that cannot be wrong quietly: the
 * order of the writes is what makes the flow work. The theme is applied before
 * the provisioning bits are written, the bits are written before the system
 * locale, and the wizard disables itself and raises the lock screen last.
 */
class WritePlanTest {

    private val full = Choices(
        languageTag = "en-GB",
        deviceName = "Workshop",
        theme = Theme.DARK,
        accent = Accent.BLUE,
        wallpaper = Wallpaper.LIGHT,
        timeZoneId = "Europe/London",
        keyboard = Keyboard.GB,
    )

    @Test
    fun theOrderIsFixed() {
        assertEquals(
            listOf(
                WriteAction.DeviceName("Workshop"),
                WriteAction.TimeZone("Europe/London"),
                WriteAction.KeyboardLayout("keyboard_layout_english_uk", "en-GB"),
                WriteAction.ImeSubtype("en-GB"),
                WriteAction.NightMode(Theme.DARK),
                WriteAction.AccentColor(Accent.BLUE.seed),
                WriteAction.Provision,
                WriteAction.SystemLocale("en-GB"),
                WriteAction.WallpaperImage("wallpapers/light.jpg"),
                WriteAction.DisableSelf,
                WriteAction.RaiseLockScreen,
            ),
            WritePlan.of(full),
        )
    }

    @Test
    fun aBlankDeviceNameIsNotWritten() {
        val plan = WritePlan.of(full.copy(deviceName = "   "))
        assertEquals(0, plan.count { it is WriteAction.DeviceName })
    }

    @Test
    fun anEmptyLanguageIsNotWritten() {
        val plan = WritePlan.of(full.copy(languageTag = ""))
        assertEquals(0, plan.count { it is WriteAction.SystemLocale })
    }

    @Test
    fun aKeyboardWithNoDeviceIsStillWritten() {
        val plan = WritePlan.of(full.copy(keyboard = Keyboard.US))
        assertEquals(
            listOf(
                WriteAction.KeyboardLayout("keyboard_layout_english_us", "en-US"),
                WriteAction.ImeSubtype("en-US"),
            ),
            plan.filter { it is WriteAction.KeyboardLayout || it is WriteAction.ImeSubtype },
        )
    }

    @Test
    fun theWizardMayDisableItselfWhenTheDeviceIsProvisioned() {
        assertEquals(true, WritePlan.mayDisableSelf(emptyList()))
    }

    @Test
    fun theWizardMayNotDisableItselfWhenTheProvisioningFailed() {
        // A wizard that disabled its own activity while the device is still
        // unprovisioned is a device with no way back to the wizard: the
        // framework keeps resolving HOME to a disabled activity and the port
        // comes up with no desktop.
        assertEquals(false, WritePlan.mayDisableSelf(listOf(WriteAction.Provision)))
    }

    @Test
    fun anotherFailureDoesNotKeepTheWizardAlive() {
        assertEquals(
            true,
            WritePlan.mayDisableSelf(listOf(WriteAction.WallpaperImage("wallpapers/dark.jpg"))),
        )
    }

    @Test
    fun theAccentIsWrittenWithItsOwnSeed() {
        val plan = WritePlan.of(full.copy(accent = Accent.RED))
        assertEquals(
            listOf(WriteAction.AccentColor(Accent.RED.seed)),
            plan.filter { it is WriteAction.AccentColor },
        )
    }

    @Test
    fun theAccentGoesWithTheThemeAndBeforeTheProvisioningBits() {
        val plan = WritePlan.of(full)
        val theme = plan.indexOfFirst { it is WriteAction.NightMode }
        val accent = plan.indexOfFirst { it is WriteAction.AccentColor }
        val provision = plan.indexOfFirst { it is WriteAction.Provision }
        assertEquals(true, theme in 0 until accent)
        assertEquals(true, accent in 0 until provision)
    }

    @Test
    fun theDefaultAccentIsTheOneThePortAlreadyHas() {
        assertEquals(Accent.PURPLE, Choices().accent)
    }
}
