package com.aopc.setupwizard.apply

import android.content.Context
import android.provider.Settings
import android.util.Log
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * The accent colour: the seed the platform's palette is built from.
 *
 * The platform's own theme service owns the Material You palette. It keeps the
 * user's theme settings as a JSON blob in
 * `Settings.Secure.THEME_CUSTOMIZATION_OVERLAY_PACKAGES` and watches that
 * setting: a write is picked up, the palette is regenerated from the seed and
 * the overlay is re-applied -- so the whole system follows, the launcher and
 * the Settings app and the shell alike.
 *
 * The keys are the platform's own (`ThemeSettingsManager.toJson()` writes
 * exactly these) and the blob is merged rather than replaced, so a field the
 * platform added and this does not know about survives the write. The seed
 * goes in twice, the way the platform's own writer does it: the first entry
 * of the seed list is the system's palette, the second is the accent.
 *
 * The setting's own constant is a hidden `@SystemApi` in the framework, so
 * the key is written out here, the same way the port's own shell writes it.
 */
object AccentApplier {

    private const val TAG = "AccentApplier"

    /** The secure setting the theme service reads and writes. */
    const val SETTING = "theme_customization_overlay_packages"

    private const val KEY_TIMESTAMP = "_applied_timestamp"
    private const val KEY_STYLE = "android.theme.customization.theme_style"
    private const val KEY_COLOR_SOURCE = "android.theme.customization.color_source"
    private const val KEY_SEED_LIST = "android.theme.customization.seed_color_list"
    private const val KEY_SYSTEM_PALETTE = "android.theme.customization.system_palette"
    private const val KEY_ACCENT_COLOR = "android.theme.customization.accent_color"

    /** The colour source that uses the seed colour the user picked. */
    private const val SOURCE_PRESET = "preset"

    /** The palette style the port's own shell offers by default. */
    private const val STYLE = "TONAL_SPOT"

    /**
     * Put [seed] in force as the accent colour.
     *
     * @throws IllegalStateException when the provider refused the write, so the
     * wizard reports it instead of going on as if the accent had been set.
     */
    fun applySeed(context: Context, seed: Int) {
        val cr = context.contentResolver
        val json =
            try {
                val existing = Settings.Secure.getString(cr, SETTING)
                if (existing.isNullOrBlank()) JSONObject() else JSONObject(existing)
            } catch (e: JSONException) {
                Log.w(TAG, "the stored theme settings are not valid JSON; replacing them", e)
                JSONObject()
            }
        val colour = hex(seed)
        json.put(KEY_TIMESTAMP, System.currentTimeMillis())
        json.put(KEY_STYLE, STYLE)
        json.put(KEY_COLOR_SOURCE, SOURCE_PRESET)
        json.put(KEY_SEED_LIST, JSONArray(listOf(colour, colour)))
        json.put(KEY_SYSTEM_PALETTE, colour)
        json.put(KEY_ACCENT_COLOR, colour)
        if (!Settings.Secure.putString(cr, SETTING, json.toString())) {
            throw IllegalStateException("the theme settings were refused by the provider")
        }
    }

    /** A colour as the platform writes it: eight hex digits, no '#', upper case. */
    private fun hex(color: Int): String = Integer.toHexString(color).uppercase()
}
