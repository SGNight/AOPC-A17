package com.aopc.setupwizard.apply

import android.content.Context
import android.hardware.input.InputDeviceIdentifier
import android.hardware.input.InputManager
import android.hardware.input.InputManagerGlobal
import android.provider.Settings
import android.util.Log
import android.view.inputmethod.InputMethodManager
import com.aopc.setupwizard.model.Layouts
import com.aopc.setupwizard.model.SubtypeInfo
import com.aopc.setupwizard.model.SubtypeMatch

/**
 * The keyboard: the physical layout and the IME's language.
 *
 * The layout override is per input device -- the descriptor, the vendor id and
 * the product id -- so it covers the keyboards that are plugged in when the
 * wizard runs. A keyboard plugged in later falls back to the framework's own
 * matching, which follows the IME locale that was set here.
 */
object Keyboard {

    /**
     * Sets the layout on every input device that reports itself a full keyboard.
     *
     * @return the number of devices the layout was set on.
     */
    fun applyLayout(context: Context, layoutName: String): Int {
        val inputManager = context.getSystemService(Context.INPUT_SERVICE) as InputManager

        // The override takes a descriptor, not the name, so the descriptor is
        // looked up among the ones the platform reports.
        val descriptor = Layouts.find(inputManager.keyboardLayoutDescriptors, layoutName)
        if (descriptor == null) {
            Log.w(TAG, "the platform knows no keyboard layout named $layoutName")
            return 0
        }

        val global = InputManagerGlobal.getInstance()
        var count = 0
        for (id in inputManager.inputDeviceIds) {
            val device = inputManager.getInputDevice(id) ?: continue
            if (!device.isFullKeyboard) {
                continue
            }
            val identifier = InputDeviceIdentifier(
                device.descriptor, device.vendorId, device.productId,
            )
            global.setKeyboardLayoutOverrideForInputDevice(identifier, descriptor)
            count++
        }
        return count
    }

    /**
     * Switches the IME to the subtype for that language.
     *
     * The subtype is chosen by its language tag and written the way the platform
     * itself writes it: as the hash of the subtype in
     * Settings.Secure.SELECTED_INPUT_METHOD_SUBTYPE.
     *
     * @return whether a subtype was found and written.
     */
    fun applyImeSubtype(context: Context, languageTag: String): Boolean {
        val resolver = context.contentResolver
        val imeId = Settings.Secure.getString(resolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            ?: return false

        val imeManager =
            context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        val imi = imeManager.enabledInputMethodList.firstOrNull { it.id == imeId }
            ?: return false

        val subtypes = imeManager.getEnabledInputMethodSubtypeList(imi, true).map {
            SubtypeInfo(it.languageTag, it.hashCode())
        }
        val picked = SubtypeMatch.pick(subtypes, languageTag) ?: return false

        Settings.Secure.putInt(
            resolver, Settings.Secure.SELECTED_INPUT_METHOD_SUBTYPE, picked.hash,
        )
        return true
    }

    private const val TAG = "AopcSetupWizard"
}
