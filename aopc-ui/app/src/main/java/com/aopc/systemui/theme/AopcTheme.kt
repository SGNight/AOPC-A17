// Copyright (C) 2026 The BoringDroid Project
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//      http://www.apache.org/licenses/LICENSE-2.0
package com.aopc.systemui.theme

import android.content.Context
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.ShapeDefaults
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

/**
 * The AOPC shell's Material 3 theme.
 *
 * **The tokens are Material's own.** The tree ships `androidx.compose.material3` **1.5.0-alpha16**,
 * and this theme takes that version's baseline type scale, shape scale and motion scheme rather
 * than a hand-rolled copy of another design bundle. The port's own history had it the other way
 * round -- a Boringdroid token table copied out of a `tokens.css` -- and `docs/27-the-compose-surface.md`
 * argued for keeping it. The owner decided otherwise: the shell should wear Material 3's own
 * tokens, so this file now holds Material's, and that page has been corrected to match.
 *
 * **The colours are Material You.** The scheme is derived from the user's wallpaper when the
 * platform can do it (API 31+), and falls back to Material's baseline palette -- seed
 * `#6750A4` -- everywhere else. The two baseline schemes below are Material's own light and dark
 * palettes, value for value, which is also what the dynamic scheme falls back to.
 *
 * Keep this file the single source of truth across the shell's surfaces (taskbar, start menu,
 * action center, calendar panel, battery panel, lock screen, window caption), so a token tweak in one
 * place lands everywhere.
 */
object AopcTheme {

    /**
     * Material 3's baseline light palette (seed `#6750A4`).
     *
     * These are Material's own values. They are written out rather than derived because the
     * library exposes no public constructor for the baseline palette -- `expressiveLightColorScheme()`
     * is expressive-only and light-only.
     */
    val LightColors: ColorScheme =
        lightColorScheme(
            primary = Color(0xFF6750A4),
            onPrimary = Color(0xFFFFFFFF),
            primaryContainer = Color(0xFFEADDFF),
            onPrimaryContainer = Color(0xFF21005D),
            inversePrimary = Color(0xFFD0BCFF),
            secondary = Color(0xFF625B71),
            onSecondary = Color(0xFFFFFFFF),
            secondaryContainer = Color(0xFFE8DEF8),
            onSecondaryContainer = Color(0xFF1D192B),
            tertiary = Color(0xFF7D5260),
            onTertiary = Color(0xFFFFFFFF),
            tertiaryContainer = Color(0xFFFFD8E4),
            onTertiaryContainer = Color(0xFF31111D),
            background = Color(0xFFFEF7FF),
            onBackground = Color(0xFF1D1B20),
            surface = Color(0xFFFEF7FF),
            onSurface = Color(0xFF1D1B20),
            surfaceVariant = Color(0xFFE7E0EC),
            onSurfaceVariant = Color(0xFF49454F),
            surfaceTint = Color(0xFF6750A4),
            inverseSurface = Color(0xFF322F35),
            inverseOnSurface = Color(0xFFF5EFF7),
            error = Color(0xFFB3261E),
            onError = Color(0xFFFFFFFF),
            errorContainer = Color(0xFFF9DEDC),
            onErrorContainer = Color(0xFF410E0B),
            outline = Color(0xFF79747E),
            outlineVariant = Color(0xFFCAC4D0),
            scrim = Color(0xFF000000),
            surfaceBright = Color(0xFFFEF7FF),
            surfaceDim = Color(0xFFDED8E1),
            surfaceContainerLowest = Color(0xFFFFFFFF),
            surfaceContainerLow = Color(0xFFF7F2FA),
            surfaceContainer = Color(0xFFF3EDF7),
            surfaceContainerHigh = Color(0xFFECE6F0),
            surfaceContainerHighest = Color(0xFFE6E0E9),
        )

    /**
     * Material 3's baseline dark palette (seed `#6750A4`).
     */
    val DarkColors: ColorScheme =
        darkColorScheme(
            primary = Color(0xFFD0BCFF),
            onPrimary = Color(0xFF381E72),
            primaryContainer = Color(0xFF4F378B),
            onPrimaryContainer = Color(0xFFEADDFF),
            inversePrimary = Color(0xFF6750A4),
            secondary = Color(0xFFCCC2DC),
            onSecondary = Color(0xFF332D41),
            secondaryContainer = Color(0xFF4A4458),
            onSecondaryContainer = Color(0xFFE8DEF8),
            tertiary = Color(0xFFEFB8C8),
            onTertiary = Color(0xFF492532),
            tertiaryContainer = Color(0xFF633B48),
            onTertiaryContainer = Color(0xFFFFD8E4),
            background = Color(0xFF141218),
            onBackground = Color(0xFFE6E0E9),
            surface = Color(0xFF141218),
            onSurface = Color(0xFFE6E0E9),
            surfaceVariant = Color(0xFF49454F),
            onSurfaceVariant = Color(0xFFCAC4D0),
            surfaceTint = Color(0xFFD0BCFF),
            inverseSurface = Color(0xFFE6E0E9),
            inverseOnSurface = Color(0xFF322F35),
            error = Color(0xFFF2B8B5),
            onError = Color(0xFF601410),
            errorContainer = Color(0xFF8C1D18),
            onErrorContainer = Color(0xFFF9DEDC),
            outline = Color(0xFF938F99),
            outlineVariant = Color(0xFF49454F),
            scrim = Color(0xFF000000),
            surfaceBright = Color(0xFF3B383E),
            surfaceDim = Color(0xFF141218),
            surfaceContainerLowest = Color(0xFF0F0D13),
            surfaceContainerLow = Color(0xFF1D1B20),
            surfaceContainer = Color(0xFF211F26),
            surfaceContainerHigh = Color(0xFF2B2930),
            surfaceContainerHighest = Color(0xFF36343B),
        )

    /**
     * Material 3's own type scale, from the shipped library.
     *
     * This version of the library carries the 2025 scale: the fifteen base styles plus their
     * *emphasized* twins (`bodyLargeEmphasized` and friends), which is what Material's own
     * components use for their selected and active states.
     *
     * The typeface is the platform default. Compose's `FontFamilyResolver` runs inside the
     * SystemUI host process using the plugin's Resources, and bundling a variable TTF in the
     * plugin APK crashes SystemUI with `IllegalStateException: Could not load font` on the first
     * Text measure -- so the shell does not ship a font of its own.
     */
    val Typography: Typography = Typography()

    /**
     * Material 3's own shape scale, from the shipped library.
     *
     * This is the 2025 scale, not the 2023 one: the five base steps (4, 8, 12, 16, 28dp) plus
     * the *increased* variants and the 36dp `extraExtraLarge`. The steps the shell used to carry
     * by hand are all here now, so `MaterialTheme.shapes.medium` replaces the old `BdShape.md`.
     */
    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    val Shapes: Shapes =
        Shapes(
            extraSmall = ShapeDefaults.ExtraSmall,
            small = ShapeDefaults.Small,
            medium = ShapeDefaults.Medium,
            large = ShapeDefaults.Large,
            extraLarge = ShapeDefaults.ExtraLarge,
            largeIncreased = ShapeDefaults.LargeIncreased,
            extraLargeIncreased = ShapeDefaults.ExtraLargeIncreased,
            extraExtraLarge = ShapeDefaults.ExtraExtraLarge,
        )

    /**
     * Material's standard motion scheme.
     *
     * Material ships two: `standard()` and `expressive()`. The standard one is the baseline for
     * utilitarian UI and recurring interactions, which is what the shell's surfaces are -- a taskbar
     * that opens and closes, a drawer that filters, a slider that tracks a finger.
     */
    val Motion: MotionScheme = MotionScheme.standard()
}

/**
 * The shape steps Material's `Shapes` does not carry.
 *
 * The M3 shape scale stops at "fully rounded" in the shape slots the library exposes, so the
 * pill shape the search field and the taskbar's rounded mask use lives here.
 */
object AopcShape {
    /** Fully rounded. Material calls this "full"; the library does not expose it as a slot. */
    val pill = RoundedCornerShape(percent = 50)
}

/**
 * Non-composable scheme resolver -- extracted so it's unit-testable without the Compose UI test
 * harness (we don't depend on androidx.compose.ui_ui-test).
 */
internal fun resolveColorScheme(
    context: Context,
    darkTheme: Boolean,
    dynamicColor: Boolean,
): ColorScheme = when {
    dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
        if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    darkTheme -> AopcTheme.DarkColors
    else -> AopcTheme.LightColors
}

/**
 * Apply the Material 3 theme to a subtree.
 *
 * By default the colour scheme is wallpaper-derived on API 31+ (Material You) and falls back to
 * Material's baseline palette below that. Pass `dynamicColor = false` to force the baseline
 * palette regardless of API level, or `darkTheme` to pin light/dark mode (defaults to the system
 * setting).
 *
 * **The scheme follows the platform's accent.** The colours come from the framework's own
 * `android.R.color.system_*` resources, which the platform's Theme Service re-applies when the
 * accent changes -- so the scheme is read again whenever the accent moves (see [SystemAccent]).
 * The scheme is therefore *remembered* against the accent, not read once: a shell that kept the
 * palette it was built with would still be wearing yesterday's accent after the user picked a
 * new one. The observer that notices the change is started once, by the overlay's startup, and
 * not from a composition: registering it here would be a side effect in a composition body.
 *
 * **The light/dark choice is the shell's, and it wins over the caller's.** The caller's
 * `darkTheme` is the *system's* answer (the drawer pushes the configuration's night bit); the
 * user can override it from the Appearance panel, and a shell that is dark on a light system
 * reads as a bug.
 */
@Composable
fun AopcMaterialTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val mode by SystemAccent.themeMode.collectAsState()
    val accent by SystemAccent.state.collectAsState()
    // What the platform has actually applied, as opposed to what the shell asked for. The
    // theme service applies the new palette after the shell has answered the tap, so the
    // request alone is not a signal: the scheme has to be read again when the *platform's*
    // palette moves, or the shell keeps the colours it read too early.
    val applied by SystemAccent.applied.collectAsState()
    val dark =
        when (mode) {
            ThemeMode.SYSTEM -> darkTheme
            ThemeMode.LIGHT -> false
            ThemeMode.DARK -> true
        }
    MaterialTheme(
        // Keyed on the accent AND on the palette the platform has applied, so that a new
        // palette is read, not the cached one. The resources are the platform's; this only says
        // when to look at them again. The applied fingerprint is the one that matters: it
        // moves when the theme service has re-applied the overlay, which is the moment the
        // resources hold the new palette.
        colorScheme =
            remember(accent, applied, dark, dynamicColor) {
                resolveColorScheme(context, dark, dynamicColor)
            },
        motionScheme = AopcTheme.Motion,
        typography = AopcTheme.Typography,
        shapes = AopcTheme.Shapes,
        content = content,
    )
}
