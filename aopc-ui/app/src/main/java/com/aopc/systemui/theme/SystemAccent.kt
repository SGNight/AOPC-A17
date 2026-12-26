package com.aopc.systemui.theme

import android.content.ContentResolver
import android.content.Context
import android.database.ContentObserver
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * The Material You accent the port wears, and the platform machinery behind it.
 *
 * **The colour is the platform's, not the shell's.** Android 17 ships a *Theme Service*
 * (`com.android.server.theming`) that owns the Material You palette: it takes a seed
 * colour and a palette style, runs Google's own Monet engine over them, and applies the
 * result as a runtime resource overlay on the framework. The palette therefore lands on
 * the framework's `system_*` colour resources -- which is exactly where Compose's
 * `dynamicLightColorScheme()` / `dynamicDarkColorScheme()` read it from. The shell wears
 * Material You because it asks the platform for the palette, not because it computes one.
 *
 * **How the shell talks to it.** The service keeps the user's theme settings as a JSON
 * blob in `Settings.Secure.THEME_CUSTOMIZATION_OVERLAY_PACKAGES`, and it watches that
 * setting: a write is picked up, the palette is regenerated and the overlay is re-applied.
 * The shell writes that setting (SystemUI holds `WRITE_SECURE_SETTINGS`) and observes it
 * back, so the accent follows the wallpaper as well as the user.
 *
 * The JSON keys are the platform's own -- `ThemeSettingsManager.toJson()` writes exactly
 * these -- and they are written the same way the platform writes them, including the two
 * legacy keys: the platform's parser gives `system_palette` precedence over the first
 * entry of `seed_color_list`, so a write that updates one and not the other would be
 * silently overridden. The one thing the shell does *not* do is compute the palette: the
 * seed colours go in, the platform's Monet engine does the rest.
 */
object SystemAccent {

    private const val TAG = "SystemAccent"

    /** The secure setting the theme service reads and writes. */
    const val SETTING = "theme_customization_overlay_packages"

    // The platform's own JSON keys. See ThemeSettingsManager in frameworks/base.
    private const val KEY_TIMESTAMP = "_applied_timestamp"
    private const val KEY_STYLE = "android.theme.customization.theme_style"
    private const val KEY_COLOR_SOURCE = "android.theme.customization.color_source"
    private const val KEY_SEED_LIST = "android.theme.customization.seed_color_list"
    private const val KEY_SYSTEM_PALETTE = "android.theme.customization.system_palette"
    private const val KEY_ACCENT_COLOR = "android.theme.customization.accent_color"

    /** The colour source that follows the home wallpaper. */
    private const val SOURCE_WALLPAPER = "home_wallpaper"

    /** The colour source that uses the seed colours the user picked. */
    private const val SOURCE_PRESET = "preset"

    private val _state = MutableStateFlow(AccentState())
    private val _themeMode = MutableStateFlow(ThemeMode.SYSTEM)

    /**
     * The accent in force: the style, the preset the user picked (null when the wallpaper
     * is followed) and the seed colour the palette is actually built from.
     */
    val state: StateFlow<AccentState> = _state.asStateFlow()

    /** The shell's light/dark choice. See [ThemeMode]. */
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()

    /**
     * The palette the framework has applied, as a fingerprint of the applied colours.
     *
     * **The shell wears the platform's palette, not one of its own.** The colours come from
     * the framework's own system colour resources, and the platform's theme service re-applies
     * them when the accent changes -- so the shell has to notice when that has happened.
     *
     * It used to watch the wrong thing. The shell's own write to the theme setting is what
     * woke it up, and the theme service applies the new palette *after* that: the shell read
     * the framework's old colours, cached them, and never read them again, because nothing it
     * watched had changed. So the accent either did not apply at all or applied one boot late.
     * The fingerprint is what the platform applied, not what the shell asked for.
     */
    private val _applied = MutableStateFlow(0L)

    /** The fingerprint of the palette the framework has applied. */
    val applied: StateFlow<Long> = _applied.asStateFlow()

    private var started = false
    private var resolver: ContentResolver? = null

    /**
     * Start watching the platform's theme setting.
     *
     * Idempotent, and safe to call from a composable: the first caller wins and the rest
     * are a single boolean check. The observer lives for as long as SystemUI does, which is
     * as long as the shell does.
     */
    @Synchronized
    fun ensureStarted(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        val cr = app.contentResolver
        resolver = cr
        cr.registerContentObserver(
            Settings.Secure.getUriFor(SETTING),
            false,
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    publish(cr)
                }
            },
        )
        cr.registerContentObserver(
            Settings.Secure.getUriFor(Settings.Secure.UI_NIGHT_MODE),
            false,
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    publish(cr)
                }
            },
        )
        publish(cr)
        startAppliedPoll(app)
    }

    /**
     * Watch the palette the framework has applied.
     *
     * The theme service applies its overlay asynchronously: the shell writes the setting, the
     * service notices, regenerates the palette and re-applies it. Nothing tells the shell when
     * that has happened -- the setting the shell wrote has not changed since -- so the shell
     * looks. The poll is ten resource reads every half second, and it is what lets the shell
     * tell "the user picked a colour" from "the platform has the colour now".
     */
    private fun startAppliedPoll(app: Context) {
        val handler = Handler(Looper.getMainLooper())
        val task =
            object : Runnable {
                override fun run() {
                    val fingerprint = appliedFingerprint(app)
                    if (fingerprint != _applied.value) {
                        _applied.value = fingerprint
                    }
                    handler.postDelayed(this, POLL_MS)
                }
            }
        handler.post(task)
    }

    /**
     * The fingerprint of the palette the framework has applied.
     *
     * Ten framework resources: the three accents and the two neutrals at tone 500, in
     * the light and the dark variant. They are the same ten the platform's own
     * ThemeOverlayHelper compares against the palette it generated, so a new seed, a new style
     * and a new wallpaper all move them -- and a palette that has not been applied yet does not.
     */
    private fun appliedFingerprint(app: Context): Long {
        var hash = 0L
        for (id in APPLIED_COLOURS) {
            val colour =
                try {
                    app.getColor(id)
                } catch (e: IllegalArgumentException) {
                    0
                }
            hash = 31 * hash + colour
        }
        return hash
    }

    /** Re-read the platform's settings and publish them. */
    private fun publish(cr: ContentResolver) {
        _state.value = readState(cr)
        _themeMode.value = readThemeMode(cr)
    }

    /**
     * Put a preset accent in force.
     *
     * The write goes to the platform's own setting, so the *whole system* follows: the
     * launcher, the Settings app, the dialogs and the shell all move to the new palette,
     * because they all read the same overlay.
     */
    fun applyPreset(context: Context, preset: AccentPreset, style: AccentStyle) {
        write(
            context,
            style = style,
            source = SOURCE_PRESET,
            seeds = listOf(preset.seed, preset.seed),
        )
    }

    /**
     * Go back to the wallpaper's colours.
     *
     * The seed list that goes with it is only a placeholder: when the colour source is
     * the wallpaper, the platform uses *its own* extraction of the wallpaper's colours
     * (`ThemeManagerImpl.getEffectiveSeedColors`) and keeps the stored seeds only as a
     * fallback for a wallpaper it cannot read. So the palette that lands is the platform's
     * Material You, not a seed the shell guessed.
     */
    fun applyWallpaper(context: Context, style: AccentStyle) {
        val cr = context.contentResolver
        val current = readState(cr)
        val seed = current.seed.takeIf { it != 0 } ?: DEFAULT_SEED
        write(context, style = style, source = SOURCE_WALLPAPER, seeds = listOf(seed, seed))
    }

    /**
     * Set the shell's light/dark choice.
     *
     * This writes the *system's* dark-mode setting (`Settings.Secure.UI_NIGHT_MODE`), so
     * the choice is the whole system's, not the shell's alone: a shell that is dark on a
     * light system, or the other way round, reads as a bug.
     */
    fun setThemeMode(context: Context, mode: ThemeMode) {
        val cr = context.contentResolver
        val ok = Settings.Secure.putInt(cr, Settings.Secure.UI_NIGHT_MODE, mode.nightModeValue)
        if (!ok) {
            Log.w(TAG, "could not write the night mode")
        }
        publish(cr)
    }

    /**
     * Write the theme settings.
     *
     * The platform's own writer *merges* into the existing JSON so that fields it does not
     * know about survive, and this does the same: the blob is read, the known keys are
     * replaced and the rest is left alone.
     */
    private fun write(context: Context, style: AccentStyle, source: String, seeds: List<Int>) {
        val cr = context.contentResolver
        val json =
            try {
                val existing = Settings.Secure.getString(cr, SETTING)
                if (existing.isNullOrBlank()) JSONObject() else JSONObject(existing)
            } catch (e: JSONException) {
                Log.w(TAG, "the stored theme settings are not valid JSON; replacing them", e)
                JSONObject()
            }
        json.put(KEY_TIMESTAMP, System.currentTimeMillis())
        json.put(KEY_STYLE, style.wireName)
        json.put(KEY_COLOR_SOURCE, source)
        json.put(KEY_SEED_LIST, JSONArray(seeds.map { hex(it) }))
        // The two legacy keys are written the way the platform writes them: the primary is
        // the first seed, and the accent is the second one when there is one.
        json.put(KEY_SYSTEM_PALETTE, hex(seeds.first()))
        json.put(KEY_ACCENT_COLOR, hex(seeds.getOrElse(1) { seeds.first() }))
        val ok = Settings.Secure.putString(cr, SETTING, json.toString())
        if (!ok) {
            Log.w(TAG, "the theme settings were refused by the provider")
            return
        }
        publish(cr)
    }

    /** Read the platform's settings back into the shell's own model. */
    private fun readState(cr: ContentResolver): AccentState {
        val raw = Settings.Secure.getString(cr, SETTING)
        if (raw.isNullOrBlank()) return AccentState()
        val json =
            try {
                JSONObject(raw)
            } catch (e: JSONException) {
                Log.w(TAG, "the stored theme settings are not valid JSON", e)
                return AccentState()
            }
        val style = AccentStyle.fromWire(json.optString(KEY_STYLE))
        val source = json.optString(KEY_COLOR_SOURCE, SOURCE_WALLPAPER)
        val seed = parseColor(json.optJSONArray(KEY_SEED_LIST)?.optString(0))
        return AccentState(
            style = style,
            preset = if (source == SOURCE_PRESET) AccentPreset.bySeed(seed) else null,
            seed = seed,
            fromWallpaper = source != SOURCE_PRESET,
        )
    }

    private fun readThemeMode(cr: ContentResolver): ThemeMode =
        ThemeMode.fromNightMode(
            Settings.Secure.getInt(
                cr,
                Settings.Secure.UI_NIGHT_MODE,
                ThemeMode.SYSTEM.nightModeValue,
            )
        )

    /** A colour as the platform writes it: eight hex digits, no '#', upper case. */
    private fun hex(color: Int): String = Integer.toHexString(color).uppercase()

    /** Parse a colour the platform wrote. */
    private fun parseColor(text: String?): Int {
        if (text.isNullOrBlank()) return 0
        return try {
            Color.parseColor("#" + text.trim().removePrefix("#"))
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "could not parse the stored colour")
            0
        }
    }

    /** The seed used when nothing has been read yet. Material's own baseline purple. */
    private const val DEFAULT_SEED = 0xFF6750A4.toInt()

    /** How often the applied palette is looked at. */
    private const val POLL_MS = 500L

    /**
     * The colours the fingerprint is made of.
     *
     * Framework resources, so the shell can read what the theme service applied without
     * asking the theme service anything. The theme service's own overlay writes these ten --
     * the tone-500 colour of the three accents and of the two neutrals, in the light and the
     * dark variant -- and the platform's ThemeOverlayHelper compares the same ten against
     * the palette it generated.
     *
     * They are private platform resources, so they are read through the internal R and not
     * through `android.R`: the public API has the plain tones, not their light and dark
     * variants.
     */
    private val APPLIED_COLOURS =
        intArrayOf(
            com.android.internal.R.color.system_accent1_500_light,
            com.android.internal.R.color.system_accent1_500_dark,
            com.android.internal.R.color.system_accent2_500_light,
            com.android.internal.R.color.system_accent2_500_dark,
            com.android.internal.R.color.system_accent3_500_light,
            com.android.internal.R.color.system_accent3_500_dark,
            com.android.internal.R.color.system_neutral1_500_light,
            com.android.internal.R.color.system_neutral1_500_dark,
            com.android.internal.R.color.system_neutral2_500_light,
            com.android.internal.R.color.system_neutral2_500_dark,
        )
}

/**
 * The Material You palette styles the platform's theme service understands.
 *
 * The names are the platform's own wire names: `ThemeSettingsManager` parses the style
 * with `ThemeStyle.valueOf()`, and a name it does not know makes the *whole* settings
 * blob unreadable -- so only the styles the platform accepts are offered.
 *
 * `SPRITZ`, `CONTENT`, `CLOCK` and `CMF` are deliberately absent: the first two are
 * not in the platform's valid list for the style field, and the last two are not palettes
 * a person would choose for a desktop.
 */
enum class AccentStyle(val wireName: String, val label: String) {
    TONAL_SPOT("TONAL_SPOT", "Tonal spot"),
    VIBRANT("VIBRANT", "Vibrant"),
    EXPRESSIVE("EXPRESSIVE", "Expressive"),
    RAINBOW("RAINBOW", "Rainbow"),
    FRUIT_SALAD("FRUIT_SALAD", "Fruit salad"),
    MONOCHROMATIC("MONOCHROMATIC", "Monochrome");

    companion object {
        /** The style for a wire name, or [TONAL_SPOT] for one the platform does not know. */
        fun fromWire(name: String?): AccentStyle =
            entries.firstOrNull { it.wireName == name } ?: TONAL_SPOT
    }
}

/**
 * The accent colours a user can pick.
 *
 * Each one is a *seed*: the platform's Monet engine builds the whole palette from it, the
 * way Material You builds one from a wallpaper.
 *
 * The seeds are the **Material 3 dynamic accents** -- the tone 80 of each hue's tonal
 * palette, which is the tone the dark scheme's own primary sits in. They were the
 * tone 40 before (the dark half of the palette), and they read as drab next to the
 * wallpaper; the light half is what a person recognises as the colour. The teal, the
 * orange and the pink are the same tone of their own hues.
 *
 * The tone decides the swatch the person picks, not the scheme: the platform's
 * Monet engine builds the scheme from the seed's hue, so the tone 40 and the tone 80
 * of one hue give the same scheme.
 */
enum class AccentPreset(val id: String, val label: String, val seed: Int) {
    BASELINE("baseline", "Purple", 0xFFCFBCFF.toInt()),
    BLUE("blue", "Blue", 0xFFB0C6FF.toInt()),
    GREEN("green", "Green", 0xFF85D98E.toInt()),
    TEAL("teal", "Teal", 0xFF84D4D3.toInt()),
    AMBER("amber", "Amber", 0xFFEDC065.toInt()),
    ORANGE("orange", "Orange", 0xFFFFB871.toInt()),
    RED("red", "Red", 0xFFFFB4AA.toInt()),
    PINK("pink", "Pink", 0xFFFFB0C9.toInt());

    companion object {
        /** The preset a seed colour belongs to, or null when it is one the shell offered. */
        fun bySeed(seed: Int): AccentPreset? =
            if (seed == 0) null else entries.firstOrNull { it.seed == seed }
    }
}

/**
 * The shell's light/dark choice.
 *
 * The values are the system's own (`Settings.Secure.UI_NIGHT_MODE`): 0 follows the
 * system's day/night schedule, 1 is light, 2 is dark.
 */
enum class ThemeMode(val label: String, val nightModeValue: Int) {
    SYSTEM("Follow the system", 0),
    LIGHT("Light", 1),
    DARK("Dark", 2);

    companion object {
        /** The mode for a stored night-mode value. */
        fun fromNightMode(value: Int): ThemeMode =
            entries.firstOrNull { it.nightModeValue == value } ?: SYSTEM
    }
}

/**
 * The accent in force.
 *
 * [preset] is null when the wallpaper is followed, and [seed] is then the wallpaper's own
 * seed colour, which the platform extracted.
 */
data class AccentState(
    val style: AccentStyle = AccentStyle.TONAL_SPOT,
    val preset: AccentPreset? = null,
    val seed: Int = 0,
    val fromWallpaper: Boolean = true,
)
