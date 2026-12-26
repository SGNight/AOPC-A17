package com.aopc.systemui.theme

import android.app.WallpaperManager
import android.content.Context
import android.content.theming.ThemeStyle
import com.android.systemui.monet.ColorScheme
import com.google.ux.material.libmonet.dynamiccolor.ColorSpec.SpecVersion
import com.google.ux.material.libmonet.dynamiccolor.DynamicScheme
import com.google.ux.material.libmonet.dynamiccolor.MaterialDynamicColors

/**
 * The palette a seed produces, computed by the platform's own engine.
 *
 * **This is not a second implementation.** The platform's Theme Service
 * (`com.android.server.theming`) builds the applied palette with Monet -- the very
 * library this one calls, `//frameworks/libs/systemui/monet`, which SystemUI already
 * links and which the service itself imports. So the swatch in the Appearance panel can
 * show what an accent will look like by asking the *same* engine the platform asks, with
 * the *same* arguments.
 *
 * The call mirrors `ThemeManagerImpl.generateDynamicColorOverlay`:
 *
 *     new ColorScheme(seeds, isDark, style, contrast, specVersion, platform)
 *
 * with the seed list the shell writes, the user's contrast (the default, zero), the
 * 2026 spec version and the default platform. The colour that comes back is the
 * scheme's **primary**, which is what the platform writes into
 * `android.R.color.system_primary_light` / `_dark` -- the resource Compose's
 * `dynamicLightColorScheme()` reads for `colorScheme.primary`. So the swatch is not
 * an approximation of the result: it is the result.
 */
internal object AccentPalette {

    /**
     * The primary the platform's engine makes from a seed.
     *
     * The seed list is the one the shell writes for a preset: the seed twice, because
     * the platform's parser gives the first entry of `seed_color_list` the precedence
     * and the second one is the accent.
     */
    fun primaryForSeed(seed: Int, dark: Boolean, style: AccentStyle): Int =
        primary(
            ColorScheme(
                listOf(seed, seed),
                dark,
                style.themeStyle,
                0.0,
                SpecVersion.SPEC_2026,
                DynamicScheme.DEFAULT_PLATFORM,
            )
        )

    /**
     * The primary the platform's engine makes from the wallpaper's own colours.
     *
     * The platform extracts the wallpaper's seeds with its own code
     * (`ThemeWallpaperManager.getSeedColors` -> `ColorScheme.getSeedColors`), and this
     * asks the same library for the same thing, so the preview is the wallpaper's palette
     * and not a guess at one. Null when the wallpaper cannot be read.
     */
    fun primaryForWallpaper(context: Context, dark: Boolean, style: AccentStyle): Int? {
        // FLAG_SYSTEM is the home wallpaper -- the one the platform extracts its seeds
        // from (ThemeWallpaperManager.getSeedColors).
        val colors =
            WallpaperManager.getInstance(context).getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
                ?: return null
        return primary(ColorScheme(colors, dark, style.themeStyle))
    }

    /** The scheme's primary, as the platform's own overlay carries it. */
    private fun primary(scheme: ColorScheme): Int =
        MaterialDynamicColors().primary().getArgb(scheme.materialScheme)
}

/**
 * The platform's style constant for a style.
 *
 * The names are the platform's names -- the shell writes the same string into the
 * settings blob -- and the numbers are the platform's, read from
 * `android.content.theming.ThemeStyle`. They are the same list the platform's own
 * `ThemeStyle.valueOf` parses, so a style the shell offers is a style the platform
 * accepts.
 */
private val AccentStyle.themeStyle: Int
    get() =
        when (this) {
            AccentStyle.TONAL_SPOT -> ThemeStyle.TONAL_SPOT
            AccentStyle.VIBRANT -> ThemeStyle.VIBRANT
            AccentStyle.EXPRESSIVE -> ThemeStyle.EXPRESSIVE
            AccentStyle.RAINBOW -> ThemeStyle.RAINBOW
            AccentStyle.FRUIT_SALAD -> ThemeStyle.FRUIT_SALAD
            AccentStyle.MONOCHROMATIC -> ThemeStyle.MONOCHROMATIC
        }
