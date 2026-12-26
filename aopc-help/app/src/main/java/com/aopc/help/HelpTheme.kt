package com.aopc.help

/*
 * The app's theme.
 *
 * The colours are the platform's own role colours -- the same values the desktop shell
 * and the Games Manager read -- so the Help app is a window of the same system and not
 * a foreign app on it. Both sets are aliased: the app follows the system theme, because
 * a guide read at night should not be a white page.
 *
 * Dynamic colour is not adopted. The port has no wallpaper-derived palette, and a
 * palette that changed with the wallpaper would make this the only screen on the
 * desktop that does not belong to it.
 *
 * The motion scheme is Material's own expressive one, the same one the other two apps
 * in this port take.
 */

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun AopcHelpTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val scheme = remember(context, dark) { scheme(context, dark) }
    MaterialTheme(
        colorScheme = scheme,
        motionScheme = MotionScheme.expressive(),
        typography = typography,
        shapes = shapes,
        content = content,
    )
}

/**
 * The shapes.
 *
 * Material Expressive rounds its corners more than the plain Material does: 8, 12, 20,
 * 28 and 36 for the five roles. The screens name their own radii where they want a
 * specific one, and these are the ones every Material component falls back to.
 */
private val shapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(36.dp),
)


/**
 * The type scale, one step up from Material's own.
 *
 * Material's scale is a phone's scale. This app is read on a monitor, at arm's
 * length, and the default body text of 14sp is small on a screen that is 1600
 * pixels wide. Every role is one step bigger, and the line heights go with it:
 * the line height is what makes a bigger font readable rather than cramped.
 */
private val typography: Typography = Typography().let { base ->
    base.copy(
        headlineMedium = base.headlineMedium.copy(fontSize = 32.sp, lineHeight = 40.sp),
        headlineSmall = base.headlineSmall.copy(fontSize = 26.sp, lineHeight = 34.sp),
        titleLarge = base.titleLarge.copy(fontSize = 24.sp, lineHeight = 32.sp),
        titleMedium = base.titleMedium.copy(fontSize = 18.sp, lineHeight = 26.sp),
        titleSmall = base.titleSmall.copy(fontSize = 16.sp, lineHeight = 24.sp),
        bodyLarge = base.bodyLarge.copy(fontSize = 18.sp, lineHeight = 28.sp),
        bodyMedium = base.bodyMedium.copy(fontSize = 16.sp, lineHeight = 24.sp),
        bodySmall = base.bodySmall.copy(fontSize = 14.sp, lineHeight = 20.sp),
        labelLarge = base.labelLarge.copy(fontSize = 15.sp, lineHeight = 20.sp),
        labelMedium = base.labelMedium.copy(fontSize = 13.sp, lineHeight = 16.sp),
        labelSmall = base.labelSmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
    )
}

/** One role colour. */
private fun role(context: Context, id: Int): Color = Color(context.getColor(id))

private fun scheme(context: Context, dark: Boolean): ColorScheme = if (dark) {
    darkColorScheme(
        primary = role(context, R.color.md3_primary_dark),
        onPrimary = role(context, R.color.md3_on_primary_dark),
        primaryContainer = role(context, R.color.md3_primary_container_dark),
        onPrimaryContainer = role(context, R.color.md3_on_primary_container_dark),
        secondary = role(context, R.color.md3_secondary_dark),
        onSecondary = role(context, R.color.md3_on_secondary_dark),
        secondaryContainer = role(context, R.color.md3_secondary_container_dark),
        onSecondaryContainer = role(context, R.color.md3_on_secondary_container_dark),
        tertiary = role(context, R.color.md3_tertiary_dark),
        onTertiary = role(context, R.color.md3_on_tertiary_dark),
        tertiaryContainer = role(context, R.color.md3_tertiary_container_dark),
        onTertiaryContainer = role(context, R.color.md3_on_tertiary_container_dark),
        background = role(context, R.color.md3_background_dark),
        onBackground = role(context, R.color.md3_on_background_dark),
        surface = role(context, R.color.md3_surface_dark),
        onSurface = role(context, R.color.md3_on_surface_dark),
        surfaceVariant = role(context, R.color.md3_surface_variant_dark),
        onSurfaceVariant = role(context, R.color.md3_on_surface_variant_dark),
        surfaceContainer = role(context, R.color.md3_surface_container_dark),
        surfaceContainerLow = role(context, R.color.md3_surface_container_low_dark),
        surfaceContainerHigh = role(context, R.color.md3_surface_container_high_dark),
        surfaceContainerHighest = role(context, R.color.md3_surface_container_highest_dark),
        outline = role(context, R.color.md3_outline_dark),
        outlineVariant = role(context, R.color.md3_outline_variant_dark),
        error = role(context, R.color.md3_error_dark),
        onError = role(context, R.color.md3_on_error_dark),
        errorContainer = role(context, R.color.md3_error_container_dark),
        onErrorContainer = role(context, R.color.md3_on_error_container_dark),
        scrim = role(context, R.color.md3_scrim_dark),
    )
} else {
    lightColorScheme(
        primary = role(context, R.color.md3_primary_light),
        onPrimary = role(context, R.color.md3_on_primary_light),
        primaryContainer = role(context, R.color.md3_primary_container_light),
        onPrimaryContainer = role(context, R.color.md3_on_primary_container_light),
        secondary = role(context, R.color.md3_secondary_light),
        onSecondary = role(context, R.color.md3_on_secondary_light),
        secondaryContainer = role(context, R.color.md3_secondary_container_light),
        onSecondaryContainer = role(context, R.color.md3_on_secondary_container_light),
        tertiary = role(context, R.color.md3_tertiary_light),
        onTertiary = role(context, R.color.md3_on_tertiary_light),
        tertiaryContainer = role(context, R.color.md3_tertiary_container_light),
        onTertiaryContainer = role(context, R.color.md3_on_tertiary_container_light),
        background = role(context, R.color.md3_background_light),
        onBackground = role(context, R.color.md3_on_background_light),
        surface = role(context, R.color.md3_surface_light),
        onSurface = role(context, R.color.md3_on_surface_light),
        surfaceVariant = role(context, R.color.md3_surface_variant_light),
        onSurfaceVariant = role(context, R.color.md3_on_surface_variant_light),
        surfaceContainer = role(context, R.color.md3_surface_container_light),
        surfaceContainerLow = role(context, R.color.md3_surface_container_low_light),
        surfaceContainerHigh = role(context, R.color.md3_surface_container_high_light),
        surfaceContainerHighest = role(context, R.color.md3_surface_container_highest_light),
        outline = role(context, R.color.md3_outline_light),
        outlineVariant = role(context, R.color.md3_outline_variant_light),
        error = role(context, R.color.md3_error_light),
        onError = role(context, R.color.md3_on_error_light),
        errorContainer = role(context, R.color.md3_error_container_light),
        onErrorContainer = role(context, R.color.md3_on_error_container_light),
        scrim = role(context, R.color.md3_scrim_light),
    )
}
