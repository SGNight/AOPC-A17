package com.aopc.keymapper

import java.util.Locale

/**
 * The mouse sensitivity, and the arithmetic that makes a number mean something.
 *
 * <p>A sensitivity is the number of screen pixels the touch moves for every mouse pixel the
 * mouse moves: 1.0 tracks the mouse one to one in pixels, 0.5 is half as fast. The vertical is
 * a number of its own because a 16:9 desktop is not square -- the same mouse movement covers
 * more of the screen vertically than horizontally, so one value cannot serve both.
 *
 * <p>The arithmetic lives in the app's own native library ({@link NativeModel}), and this is
 * the face of it: the slider's range and the handful of numbers the panel shows. The library
 * is plain C++ and is checked on the host by {@code tools/test-keymapper-native.sh}, so a
 * number that moves fails there first.
 */
internal class Sensitivity private constructor() {

    companion object {

        /**
         * The slider's range, read out of the library.
         *
         * <p>The library owns the numbers and the app asks for them, the same way it asks
         * for the sensitivity a position means: two copies of a range are two ranges that
         * drift, and a drifted end is a slider whose ends are not the model's ends.
         */
        val MIN: Float = NativeModel.sensMin().toFloat()
        val MAX: Float = NativeModel.sensMax().toFloat()
        const val STEP = 0.05f

        /** The steps of the slider: one per 0.05 of the range. */
        val STEPS: Int = Math.round((MAX - MIN) / STEP)

        /**
         * The system sensitivity's own slider: how many positions it has.
         *
         * <p>It is read out of the library and not written down here: the slider's length
         * is the model's, and a copy of it in the app is a copy that drifts.
         */
        val SYSTEM_STEPS: Int = NativeModel.systemSteps()

        /** The system sensitivity's lowest value, read out of the library. */
        val SYSTEM_MIN: Float = NativeModel.systemMin().toFloat()

        /** The system sensitivity's highest value, read out of the library. */
        val SYSTEM_MAX: Float = NativeModel.systemMax().toFloat()

        /** The mouse's dots per inch, when nobody says otherwise. */
        const val DEFAULT_MOUSE_DPI = 800

        /** The slider position for a sensitivity. */
        fun position(value: Float): Int = NativeModel.sensitivityPosition(value.toDouble())

        /** The sensitivity a slider position means. */
        fun value(position: Int): Float = NativeModel.sensitivityValue(position).toFloat()

        /**
         * The system sensitivity: one multiplier over both axes.
         *
         * <p>It is a multiplier, not an offset: 1 leaves the look as it is, 0.5 halves it.
         *
         * <p>The slider is a grid of multipliers: -1 to 3 in steps of 0.05, with 1.0 exactly
         * in the middle of it. It used to be Panda's own grid -- the offset from -10 to +5 in
         * steps of 0.15, which is the shape of the system's pointer speed and not the shape
         * of a multiplier -- and 1.0 was not on it: the nearest points were 0.95 and 1.10, so
         * the panel said 0.95 while the engine ran 1.00, and the middle of the slider was
         * -2.5, which is an inverted look at two and a half times the speed.
         *
         * <p>The value is a multiplier and it stays one: a layout that was written under
         * the old grid keeps its meaning, because the number in the file was always the
         * multiplier.
         */
        fun systemValue(position: Int): Float = NativeModel.systemValue(position).toFloat()

        /** The slider position for a system sensitivity. */
        fun systemPosition(value: Float): Int = NativeModel.systemPosition(value.toDouble())

        /**
         * The multiplier a legacy layout's system number means.
         *
         * <p>Before the grid became a multiplier's grid, the number in the file was Panda's
         * own pointer-speed offset -- and Panda converts that offset with its own curve
         * before it sends it. Reading the offset as a multiplier is what inverted the look:
         * an offset of -8.8 is a slow pointer speed, and as a multiplier it is a look that
         * runs backwards at nine times the speed.
         *
         * <p>The arithmetic is in the app's own library, so the conversion is checked on the
         * host by the native test.
         */
        fun legacySystemMultiplier(offset: Float): Float =
            NativeModel.pandaSystemMultiplier(offset.toDouble()).toFloat()

        /**
         * The sensitivity that makes the touch travel the same physical distance as the mouse.
         *
         * <p>The display's density is the stock one: Android reports it per axis as the display's
         * xdpi and ydpi, and the accessibility service uses it for exactly this kind of distance.
         * The mouse's own density is the one number the framework does not know, so the user says
         * it.
         */
        fun physical(screenDpi: Float, mouseDpi: Int): Float =
            NativeModel.physicalSensitivity(screenDpi.toDouble(), mouseDpi).toFloat()

        /**
         * A sensitivity as the slider shows it: two decimals, because 0.05 is a real step.
         *
         * <p>It is here and not in the service because both halves show it: the service's own
         * panel and the overlay's panel, and a number that is written twice is a number that
         * can disagree.
         */
        fun format(value: Float): String = String.format(Locale.US, "×%.2f", value)
    }
}
