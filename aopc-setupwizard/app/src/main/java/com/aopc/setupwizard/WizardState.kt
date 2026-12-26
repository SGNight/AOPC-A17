package com.aopc.setupwizard

import android.os.Bundle
import androidx.compose.runtime.mutableStateOf
import com.aopc.setupwizard.model.Accent
import com.aopc.setupwizard.model.Choices
import com.aopc.setupwizard.model.Keyboard
import com.aopc.setupwizard.model.Theme
import com.aopc.setupwizard.model.Wallpaper

/**
 * The five screens, in the order they come.
 *
 * The language first, then the look of the device, then where it is, and the
 * name of the device last: the name is the one thing a person can change
 * later without thinking about it, so it is the one that asks last.
 */
enum class Step { WELCOME, THEME, REGION, DEVICE_NAME, FINISH }

/**
 * What the wizard knows so far.
 *
 * The state lives in the activity and is saved in the instance state, because
 * the wizard's own settings change under it: the theme it applies
 * reconfigures the activity, and so does the language. Without the saved
 * state, the person setting the machine up would be sent back to the welcome
 * screen every time they chose something.
 *
 * The two fields are Compose state, so a screen that shows a choice redraws
 * when the choice changes.
 */
class WizardState(initial: Choices = Choices()) {

    private val chosen = mutableStateOf(initial)
    private val current = mutableStateOf(Step.WELCOME)

    /** What the five screens have collected so far. */
    val choices: Choices get() = chosen.value

    /** The screen that is on. */
    val step: Step get() = current.value

    /** Records a choice. */
    fun update(changes: Choices) {
        chosen.value = changes
    }

    /** Goes to a screen. */
    fun goTo(step: Step) {
        current.value = step
    }

    /** One step back, or false when there is no step back to go to. */
    fun back(): Boolean {
        val previous = Step.values().getOrNull(current.value.ordinal - 1) ?: return false
        current.value = previous
        return true
    }

    fun save(out: Bundle) {
        out.putString(KEY_LANGUAGE, choices.languageTag)
        out.putString(KEY_NAME, choices.deviceName)
        out.putString(KEY_THEME, choices.theme.name)
        out.putString(KEY_ACCENT, choices.accent.name)
        out.putString(KEY_WALLPAPER, choices.wallpaper.name)
        out.putString(KEY_ZONE, choices.timeZoneId)
        out.putString(KEY_KEYBOARD, choices.keyboard.name)
        out.putString(KEY_STEP, step.name)
    }

    fun restore(saved: Bundle) {
        chosen.value = Choices(
            languageTag = saved.getString(KEY_LANGUAGE) ?: "",
            deviceName = saved.getString(KEY_NAME) ?: "",
            theme = themeOf(saved.getString(KEY_THEME)),
            accent = accentOf(saved.getString(KEY_ACCENT)),
            wallpaper = wallpaperOf(saved.getString(KEY_WALLPAPER)),
            timeZoneId = saved.getString(KEY_ZONE) ?: "",
            keyboard = keyboardOf(saved.getString(KEY_KEYBOARD)),
        )
        current.value = Step.values().firstOrNull { it.name == saved.getString(KEY_STEP) }
            ?: Step.WELCOME
    }

    private fun themeOf(name: String?): Theme =
        Theme.values().firstOrNull { it.name == name } ?: Theme.LIGHT

    private fun accentOf(name: String?): Accent =
        Accent.values().firstOrNull { it.name == name } ?: Accent.PURPLE

    private fun wallpaperOf(name: String?): Wallpaper =
        Wallpaper.values().firstOrNull { it.name == name } ?: Wallpaper.DARK

    private fun keyboardOf(name: String?): Keyboard =
        Keyboard.values().firstOrNull { it.name == name } ?: Keyboard.US

    private companion object {
        const val KEY_LANGUAGE = "language"
        const val KEY_NAME = "name"
        const val KEY_THEME = "theme"
        const val KEY_ACCENT = "accent"
        const val KEY_WALLPAPER = "wallpaper"
        const val KEY_ZONE = "zone"
        const val KEY_KEYBOARD = "keyboard"
        const val KEY_STEP = "step"
    }
}
