package com.aopc.setupwizard.ui

import android.os.Build
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp

/**
 * The wizard's colours are the device's own, the way the port's other apps
 * are: the Material You palette the wallpaper makes, in the light or dark
 * half of it.
 *
 * The half is the one the user picked on the third screen, not the system's:
 * the screen the person is looking at changes with the choice, which is the
 * only honest way to show what "dark" means on this device. The device
 * itself gets the theme when "Get started" is pressed.
 */
@Composable
fun WizardTheme(dark: Boolean, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val colors = when {
        Build.VERSION.SDK_INT >= 31 ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(
        colorScheme = colors,
        typography = wizardTypography(),
        content = content,
    )
}

/**
 * The wizard's type, at the size this screen wants.
 *
 * The port's screen is 1920 wide and 1200 high at 160dpi, so a dp is a
 * pixel and the phone's type scale is a phone's type scale stretched across
 * a desktop: the wizard's first version drew a 28sp title in the corner of
 * a 1920-wide screen and read as a phone's screen. The wizard's own scale is
 * the port's scale -- a 44sp title, a 22sp body -- and every screen in the
 * wizard uses it.
 */
private fun wizardTypography(): Typography {
    val base = Typography()
    return Typography(
        displayLarge = base.displayLarge.copy(fontSize = 64.sp, lineHeight = 72.sp),
        displayMedium = base.displayMedium.copy(fontSize = 54.sp, lineHeight = 64.sp),
        displaySmall = base.displaySmall.copy(fontSize = 46.sp, lineHeight = 56.sp),
        headlineLarge = base.headlineLarge.copy(fontSize = 44.sp, lineHeight = 52.sp),
        headlineMedium = base.headlineMedium.copy(fontSize = 38.sp, lineHeight = 46.sp),
        headlineSmall = base.headlineSmall.copy(fontSize = 32.sp, lineHeight = 40.sp),
        titleLarge = base.titleLarge.copy(fontSize = 28.sp, lineHeight = 36.sp),
        titleMedium = base.titleMedium.copy(fontSize = 22.sp, lineHeight = 28.sp),
        titleSmall = base.titleSmall.copy(fontSize = 18.sp, lineHeight = 24.sp),
        bodyLarge = base.bodyLarge.copy(fontSize = 22.sp, lineHeight = 30.sp),
        bodyMedium = base.bodyMedium.copy(fontSize = 18.sp, lineHeight = 26.sp),
        bodySmall = base.bodySmall.copy(fontSize = 16.sp, lineHeight = 22.sp),
        labelLarge = base.labelLarge.copy(fontSize = 20.sp, lineHeight = 26.sp),
        labelMedium = base.labelMedium.copy(fontSize = 18.sp, lineHeight = 22.sp),
        labelSmall = base.labelSmall.copy(fontSize = 16.sp, lineHeight = 20.sp),
    )
}
