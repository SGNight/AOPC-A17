package com.aopc.keymapper

/*
 * The screens live in ui/ but keep the app's own package on purpose.
 *
 * The engine, the wire format, the palette and the overlay are package-private Java, and
 * the screens read all of them. Making five classes public to satisfy a directory name
 * would be the worse trade; the package is what Java's access rules follow, not the folder.
 */

import android.content.Context
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp

/**
 * The one place the app's design system is said out loud.
 *
 * <p>The **colours are the device's**: the theme reads the platform's own Material You
 * palette -- the one the wallpaper makes -- and the light or dark half of it follows the
 * device's night mode, so the Game Manager is the same colour as the desktop it floats on
 * and it changes with the wallpaper the way the rest of the system does.
 *
 * <p>Before this the app carried a hard-coded dark scheme, and it said in a comment that
 * the port had no wallpaper-derived palette to adopt. That was wrong: the device carries
 * one. `cmd overlay list` shows `android:dynamic_0` enabled, and
 * `android:color/system_accent1_500` answers `#ff7d7199` -- a colour that came out of
 * the wallpaper, not out of a table in this file.
 *
 * <p>The fallback for a device without a dynamic palette is the platform's own role
 * colours, read out of `res/values/colors.xml`, which alias the framework's
 * `system_*_light` and `system_*_dark` roles. Those are the same values the platform
 * draws its own windows with, so the app and the system cannot drift apart.
 *
 * <p>The shapes are Material's own, and the type scale is Material's roles a step above
 * Material's numbers: the port's screen is wide and 14 sp of body text is a thin line on
 * a panel that size. The four roles the canvas half uses are `titleLarge`, `bodyMedium`,
 * `bodySmall` and `labelLarge`, and [TypeScale] carries their numbers so the two halves
 * cannot drift apart: the Compose screens read them from `MaterialTheme.typography` and the
 * canvas views read them from the same file.
 *
 * <p>The motion scheme is Material's own expressive one, and this app takes it because this app
 * *is* Material's: the colours are Material's roles, the type scale is Material's and the shapes
 * are Material's. The four-argument [MaterialTheme] cannot carry a motion scheme at all -- it
 * forwards the one it inherits, which at the root is the standard scheme -- so the theme that
 * says this app's design out loud would have said it with the standard motion and no expressive
 * motion at all. The five-argument overload takes one. [MotionScheme] is not an experimental API
 * in this version, so this needs no opt-in.
 */
@Composable
fun AopcTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    // The device's night mode, not this app's opinion about it: the overlay's windows and
    // the activities are one app, and they all follow the system setting.
    val dark = isSystemInDarkTheme()
    val scheme = remember(context, dark) { scheme(context, dark) }
    MaterialTheme(
        colorScheme = scheme,
        motionScheme = MotionScheme.expressive(),
        typography = typography,
        shapes = Shapes(),
        content = content,
    )
}

/**
 * The scheme the device asks for.
 *
 * <p>The dynamic palette is the device's own: [dynamicDarkColorScheme] and
 * [dynamicLightColorScheme] read the platform's `system_accent1_*` and `system_neutral1_*`
 * tones, which the dynamic overlay rewrites when the wallpaper changes. There is nothing to
 * keep in step with them -- that is the whole point of asking the platform.
 */
private fun scheme(context: Context, dark: Boolean): ColorScheme {
    if (Build.VERSION.SDK_INT >= 31) {
        return if (dark) {
            dynamicDarkColorScheme(context)
        } else {
            dynamicLightColorScheme(context)
        }
    }
    // Below Android 12 there is no dynamic palette to ask for, and the platform's own role
    // colours are the closest thing to one.
    return if (dark) darkRoles(context) else lightRoles(context)
}

/**
 * The app's type scale: Material's roles, a step above Material's numbers.
 *
 * <p>The port's screen is 1920 pixels across, and Material's 14 sp of body text is a thin
 * line on a panel that size, so every role the app uses is a little larger than Material's
 * default. The step is the same in the overlay: the canvas reads the four shared roles out
 * of [TypeScale], so the text over a game is the same size as the text on a screen.
 *
 * <p>The four roles the framework half shares are pinned to [TypeScale]: the overlay reads
 * the numbers out of that file, and a Material that changed a default would move the
 * Compose half out from under it. Pinning them is what makes "one type scale, read by both
 * halves" true by construction rather than by coincidence.
 *
 * <p>The other roles are the Compose half's own, and no view in the overlay reads them.
 */
private val typography: Typography = Typography().let { base ->
    base.copy(
        headlineSmall = base.headlineSmall.copy(fontSize = 26.sp),
        titleLarge = base.titleLarge.copy(fontSize = TypeScale.TITLE_LARGE_SP.sp),
        titleMedium = base.titleMedium.copy(fontSize = 18.sp),
        titleSmall = base.titleSmall.copy(fontSize = 15.sp),
        bodyLarge = base.bodyLarge.copy(fontSize = 18.sp),
        bodyMedium = base.bodyMedium.copy(fontSize = TypeScale.BODY_MEDIUM_SP.sp),
        bodySmall = base.bodySmall.copy(fontSize = TypeScale.BODY_SMALL_SP.sp),
        labelLarge = base.labelLarge.copy(fontSize = TypeScale.LABEL_LARGE_SP.sp),
        labelMedium = base.labelMedium.copy(fontSize = 14.sp),
        labelSmall = base.labelSmall.copy(fontSize = 13.sp),
    )
}

/** The platform's dark roles, read once. */
private fun darkRoles(context: Context) = darkColorScheme(
    primary = role(context, R.color.md3_primary),
    onPrimary = role(context, R.color.md3_on_primary),
    primaryContainer = role(context, R.color.md3_primary_container),
    onPrimaryContainer = role(context, R.color.md3_on_primary_container),
    secondary = role(context, R.color.md3_secondary),
    onSecondary = role(context, R.color.md3_on_secondary),
    secondaryContainer = role(context, R.color.md3_secondary_container),
    onSecondaryContainer = role(context, R.color.md3_on_secondary_container),
    tertiary = role(context, R.color.md3_tertiary),
    onTertiary = role(context, R.color.md3_on_tertiary),
    background = role(context, R.color.md3_surface),
    onBackground = role(context, R.color.md3_on_surface),
    surface = role(context, R.color.md3_surface),
    onSurface = role(context, R.color.md3_on_surface),
    surfaceVariant = role(context, R.color.md3_surface_variant),
    onSurfaceVariant = role(context, R.color.md3_on_surface_variant),
    surfaceContainer = role(context, R.color.md3_surface_container),
    surfaceContainerLow = role(context, R.color.md3_surface_container_low),
    surfaceContainerHigh = role(context, R.color.md3_surface_container_high),
    surfaceContainerHighest = role(context, R.color.md3_surface_container_highest),
    outline = role(context, R.color.md3_outline),
    outlineVariant = role(context, R.color.md3_outline_variant),
    error = role(context, R.color.md3_error),
    onError = role(context, R.color.md3_on_error),
    errorContainer = role(context, R.color.md3_error_container),
    onErrorContainer = role(context, R.color.md3_on_error_container),
    scrim = role(context, R.color.md3_scrim),
)

/** The platform's light roles, read once. */
private fun lightRoles(context: Context) = lightColorScheme(
    primary = role(context, R.color.md3_primary),
    onPrimary = role(context, R.color.md3_on_primary),
    primaryContainer = role(context, R.color.md3_primary_container),
    onPrimaryContainer = role(context, R.color.md3_on_primary_container),
    secondary = role(context, R.color.md3_secondary),
    onSecondary = role(context, R.color.md3_on_secondary),
    secondaryContainer = role(context, R.color.md3_secondary_container),
    onSecondaryContainer = role(context, R.color.md3_on_secondary_container),
    tertiary = role(context, R.color.md3_tertiary),
    onTertiary = role(context, R.color.md3_on_tertiary),
    background = role(context, R.color.md3_surface),
    onBackground = role(context, R.color.md3_on_surface),
    surface = role(context, R.color.md3_surface),
    onSurface = role(context, R.color.md3_on_surface),
    surfaceVariant = role(context, R.color.md3_surface_variant),
    onSurfaceVariant = role(context, R.color.md3_on_surface_variant),
    surfaceContainer = role(context, R.color.md3_surface_container),
    surfaceContainerLow = role(context, R.color.md3_surface_container_low),
    surfaceContainerHigh = role(context, R.color.md3_surface_container_high),
    surfaceContainerHighest = role(context, R.color.md3_surface_container_highest),
    outline = role(context, R.color.md3_outline),
    outlineVariant = role(context, R.color.md3_outline_variant),
    error = role(context, R.color.md3_error),
    onError = role(context, R.color.md3_on_error),
    errorContainer = role(context, R.color.md3_error_container),
    onErrorContainer = role(context, R.color.md3_on_error_container),
    scrim = role(context, R.color.md3_scrim),
)

/** One role colour. */
private fun role(context: Context, id: Int): Color = Color(context.getColor(id))
