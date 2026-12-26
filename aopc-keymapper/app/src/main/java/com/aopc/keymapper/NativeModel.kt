package com.aopc.keymapper

/**
 * The mapper's model, in the app's own native library.
 *
 * <p>The layout model and the arithmetic that goes with it -- the wire format the engine
 * reads, the sensitivity model, the geometry the overlay and the look share -- live in
 * `libaopc_keymapper.so`, inside the APK. That is the whole point: a change to any of it
 * costs an `adb install -r` and not an Android build and a reboot.
 *
 * <p>The library is plain C with no Android in it, and `tools/test-keymapper-native.sh`
 * builds and runs it on the host, so the numbers it computes are checked without a build.
 *
 * <p>The model crosses the boundary as text: one record per line, the fields in the order
 * the model has. A text record can be read in a logcat line, and it cannot be a layout of
 * bytes that two languages disagree about.
 */
internal class NativeModel private constructor() {

    companion object {
        init {
            // The library is inside the APK, so this is the app's own copy of it. A missing
            // library is a loud failure here, not a silent one later.
            System.loadLibrary("aopc_keymapper")
        }

        /**
         * The wire format the engine reads: the header and the records.
         *
         * <p>The model is one record per line, and the fields are the model's own: the code,
         * the type, the place, the size, the stick's direction, the two sensitivities, the
         * duration, the stick, the system sensitivity, the modifier, the reserved macro pair
         * and the control id.
         */
        @JvmStatic external fun spec(model: String): String

        /** The sensitivity a slider position means. */
        @JvmStatic external fun sensitivityValue(position: Int): Double

        /** The slider position for a sensitivity. */
        @JvmStatic external fun sensitivityPosition(value: Double): Int

        /** The system sensitivity a slider position means. */
        @JvmStatic external fun systemValue(position: Int): Double

        /** The slider position for a system sensitivity. */
        @JvmStatic external fun systemPosition(value: Double): Int

        /** How many positions the system sensitivity's slider has. */
        @JvmStatic external fun systemSteps(): Int

        /**
         * Panda's pointer-speed offset, as the multiplier it means.
         *
         * <p>Panda's third number is the system's pointer speed and not a multiplier, and
         * Panda converts it with its own curve before it sends it. A layout written before
         * the port's multiplier grid carries that offset, and reading it as a multiplier
         * turns a slow look into an inverted one.
         */
        @JvmStatic external fun pandaSystemMultiplier(offset: Double): Double

        /**
         * The interval's slider: the position for an interval in milliseconds, and the
         * interval a position means.
         *
         * <p>The limits are the model's: 16 ms, which is the engine's tick and the shortest
         * interval it will honour, and 500 ms, which is Panda Mouse Pro's own top.
         */
        @JvmStatic external fun intervalPosition(ms: Int): Int

        @JvmStatic external fun intervalValue(position: Int): Int

        /** The shortest interval the engine will honour, and the slider's own steps. */
        @JvmStatic external fun intervalMin(): Int

        @JvmStatic external fun intervalSteps(): Int

        /**
         * The ranges the library owns: the sensitivity's own, the system multiplier's, and
         * the pan area's.
         *
         * <p>The app reads them here and keeps no copy of its own, so the slider's ends
         * are the model's ends.
         */
        @JvmStatic external fun sensMin(): Double

        @JvmStatic external fun sensMax(): Double

        @JvmStatic external fun systemMin(): Double

        @JvmStatic external fun systemMax(): Double

        @JvmStatic external fun panMin(): Double

        @JvmStatic external fun panMax(): Double

        /** The pan area's own grid: how many positions the slider has. */
        @JvmStatic external fun panSteps(): Int

        /** The sensitivity that makes the touch travel the same physical distance as the mouse. */
        @JvmStatic external fun physicalSensitivity(screenDpi: Double, mouseDpi: Int): Double

        /** A number inside a range. */
        @JvmStatic external fun clamp(value: Double, low: Double, high: Double): Double

        /**
         * The room the look has across, with the player's own area.
         *
         * <p>The area is the player's, so the room is the area's half and the automatic
         * room, whichever is smaller. The automatic room is the engine's own limit
         * (`GameKeyMapper.cpp`, `movePovLocked`): the largest box around the anchor that
         * still fits on the screen.
         *
         * <p>It is the same number the engine works out from the four edges it reads, so
         * the readout and the engine cannot disagree.
         */
        @JvmStatic external fun panRoomXArea(x: Double, w: Double): Double

        /** The room the look has up, with the player's own area. */
        @JvmStatic external fun panRoomYArea(y: Double, h: Double): Double

        /** The slider position for the area's width, and the width a position means. */
        @JvmStatic external fun panWPosition(w: Double): Int

        @JvmStatic external fun panWValue(position: Int): Double

        /** The slider position for the area's height, and the height a position means. */
        @JvmStatic external fun panHPosition(h: Double): Int

        @JvmStatic external fun panHValue(position: Int): Double

        /**
         * The radius a binding is drawn and injected at.
         *
         * <p>The radius is a fraction of the screen's short side, so the size in dp has to be
         * turned back into one.
         */
        @JvmStatic external fun radiusFor(sizeDp: Double, density: Double, screenSpan: Double): Double
    }
}
