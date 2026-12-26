package com.aopc.keymapper

/**
 * The HUD's own arithmetic, away from the service.
 *
 * <p>A position is always inside the screen. It is float maths with an easy
 * off-by-a-bit, so it lives here where a test can reach it -- and, since this round, in
 * the app's own native library ({@link NativeModel}), which is checked on the host without
 * an Android build.
 */
internal class HudGeometry private constructor() {

    companion object {

        /** A number inside a range. */
        fun clamp(value: Float, low: Float, high: Float): Float =
            NativeModel.clamp(value.toDouble(), low.toDouble(), high.toDouble()).toFloat()
    }
}
