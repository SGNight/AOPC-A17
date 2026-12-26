package com.aopc.systemui.theme

import android.content.Context
import android.content.res.Configuration
import android.provider.Settings
import android.util.Log
import android.view.PointerIcon
import com.aopc.systemui.isNight

/**
 * The mouse cursor follows the shell's theme.
 *
 * The cursor is not the shell's to draw: it is the platform's own pointer icon, rendered
 * by SurfaceFlinger onto the DRM hardware cursor plane (the port's screencap never
 * contains it -- see docs/13-troubleshooting.md). The shell can choose its COLOURS, and
 * the platform already has the mechanism for that: the vector pointer icons are painted
 * from theme attributes, and two settings pick them --
 *
 *  - `Settings.System.POINTER_FILL_STYLE` -- the body of the arrow,
 *  - `Settings.System.POINTER_STROKE_STYLE` -- its outline.
 *
 * The input service watches both and reloads the icons when either changes, so writing
 * them is the whole of it: nothing to draw, nothing to hook, and the reload is the
 * platform's own.
 *
 * A dark desktop wants a white arrow with a black outline; a light one wants the
 * platform's own black arrow with a white outline.
 *
 * The platform's fill palette had no white in it -- every device it shipped on has a
 * light pointer, so the colour was never needed -- and the white is the port's own
 * addition to it. See the aopc-the-cursor-palette-gets-a-white-fill patch.
 */
class CursorStyle(private val context: Context) {

    /**
     * The theme the cursor was last set for.
     *
     * A configuration change that does not touch the theme must not write the settings
     * again: every write reloads the pointer icons, and the configuration changes all
     * the time (density, locale, the taskbar's own scale).
     */
    private var appliedNight: Boolean? = null

    /**
     * Set the cursor's colours for the theme in [config].
     */
    fun apply(config: Configuration) {
        val night = config.isNight()
        if (appliedNight == night) return
        appliedNight = night
        val fill =
            if (night) {
                POINTER_FILL_STYLE_WHITE
            } else {
                PointerIcon.POINTER_ICON_VECTOR_STYLE_FILL_BLACK
            }
        val stroke =
            if (night) {
                PointerIcon.POINTER_ICON_VECTOR_STYLE_STROKE_BLACK
            } else {
                PointerIcon.POINTER_ICON_VECTOR_STYLE_STROKE_WHITE
            }
        try {
            Settings.System.putInt(context.contentResolver, Settings.System.POINTER_FILL_STYLE, fill)
            Settings.System.putInt(
                context.contentResolver,
                Settings.System.POINTER_STROKE_STYLE,
                stroke,
            )
            Log.i(TAG, "cursor is ${if (night) "light" else "dark"} (fill=$fill stroke=$stroke)")
        } catch (e: RuntimeException) {
            // A cursor's colour is not worth taking SystemUI down for.
            Log.w(TAG, "could not set the cursor style", e)
        }
    }

    companion object {
        private const val TAG = "AOPCUICursor"

        /**
         * The platform's white fill for the vector pointer icons.
         *
         * It is `PointerIcon.POINTER_ICON_VECTOR_STYLE_FILL_WHITE`, a constant the port's own
         * aopc-the-cursor-palette-gets-a-white-fill patch adds to the platform. The number is
         * spelled out here because this module is compiled against the last build's framework
         * jar, and that jar predates the patch -- the patch is what pins the number.
         */
        private const val POINTER_FILL_STYLE_WHITE = 6
    }
}
