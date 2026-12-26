/*
 * Copyright (C) 2026 The Android Open-Portable Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.aopc.keymapper

/**
 * The control sheet's own numbers: how many positions each of its sliders has, what one
 * position means, and the names of a stick's four directions.
 *
 * <p>It was the service's arithmetic, in the service's companion, and the sheet is not the
 * service's any more -- the sheet's rows are Compose, and the Compose half has to read the
 * same numbers the service did. So the numbers live here, where both halves read them, and
 * the service keeps the windows, the pickers and the document.
 *
 * <p>The arithmetic itself is the model's: the sensitivity, the interval and the pan area
 * are the native library's, and this file only says which position means what.
 */
internal object SheetModel {

    /**
     * How many positions the pan area's sliders have.
     *
     * <p>The area runs from a tenth of the screen to the whole of it, in steps of a
     * twentieth: nineteen positions, which is enough to aim with and few enough that a
     * drag lands on one.
     *
     * <p>The number is read out of the library and not written down here: the library
     * owns the grid, and a copy of a step count is a copy that drifts -- the slider would
     * keep eighteen positions while the library's own grid moved.
     */
    val PAN_STEPS: Int = NativeModel.panSteps()

    /** The steps of the key size slider: one per dp between the limits. */
    val SIZE_STEPS: Int = (MapDocument.MAX_KEY_DP - MapDocument.MIN_KEY_DP).toInt()

    /**
     * The interval's limits, in milliseconds.
     *
     * <p>The top is Panda's own: its Interval slider runs from 2 to 500. The bottom is
     * the engine's: it raises any interval below its 16 ms tick to 16, so offering
     * less would be a number the engine ignores.
     */
    val INTERVAL_STEPS: Int = NativeModel.intervalSteps()

    /**
     * The Multiply's count slider: one step per tap.
     *
     * <p>The count is a number of taps, and the slider runs from two to fifty -- the
     * library's own range -- one step per tap.
     */
    val MULTIPLY_COUNT_STEPS: Int =
            MapDocument.MULTIPLY_COUNT_MAX - MapDocument.MULTIPLY_COUNT_MIN

    /**
     * The Multiply's interval starts at the tap's own length.
     *
     * <p>Two taps cannot overlap: the engine turns a second finger down onto a live
     * finger into a move and not into a press, so two taps that overlap are one tap and a
     * drag. The row therefore starts at the tap's own length and not at the engine's 16 ms
     * tick, and the positions below it are the ones it drops -- which is why the
     * interval's own steps lose them.
     */
    val MULTIPLY_INTERVAL_OFFSET: Int =
            MapDocument.TAP_MS_DEFAULT - NativeModel.intervalMin()

    /** The Multiply's interval slider's steps: the interval's own, less the dropped ones. */
    val MULTIPLY_INTERVAL_STEPS: Int = NativeModel.intervalSteps() - MULTIPLY_INTERVAL_OFFSET

    /**
     * The Order's delay slider: one step per ten milliseconds.
     *
     * <p>The delay is a wait and not a length, and ten milliseconds is fine enough for a
     * wait -- the floor is the tap's own 40 ms and the ceiling is Panda's own second.
     */
    val ORDER_DELAY_STEPS: Int =
            (MapDocument.ORDER_INTERVAL_MAX - MapDocument.ORDER_INTERVAL_MIN) / 10

    /** The delay before a point fires, as the slider's position. */
    fun orderDelayPosition(ms: Int): Int {
        return ((ms - MapDocument.ORDER_INTERVAL_MIN) / 10).coerceIn(0, ORDER_DELAY_STEPS)
    }

    /** The delay before a point fires, as the number the slider writes. */
    fun orderDelayValue(position: Int): Int {
        return MapDocument.ORDER_INTERVAL_MIN + position * 10
    }

    /**
     * The four ways a movement control pushes the finger, and the names they carry.
     *
     * <p>A movement control is four keys that share one pointer, and each of the four pushes
     * the pointer one way. The order is the same in both arrays on purpose: the key that
     * pushes up is the first of both.
     */
    val STICK_DIRECTIONS: Array<FloatArray> = arrayOf(
            floatArrayOf(0f, -1f), floatArrayOf(0f, 1f),
            floatArrayOf(-1f, 0f), floatArrayOf(1f, 0f),
    )

    /** The names of the four directions, in the same order as [STICK_DIRECTIONS]. */
    val STICK_DIRECTION_NAMES: Array<String> = arrayOf("up", "down", "left", "right")

    /**
     * The direction a binding pushes the finger in, or -1 when it is not one of the four.
     *
     * <p>A swipe's direction is not one of the four -- a swipe is a flick, not a way -- so it
     * has no direction here.
     */
    fun directionIndex(b: MapDocument.Binding): Int {
        for (i in STICK_DIRECTIONS.indices) {
            if (STICK_DIRECTIONS[i][0] == b.dx && STICK_DIRECTIONS[i][1] == b.dy) {
                return i
            }
        }
        return -1
    }

    /** The direction a movement control pushes the finger in. */
    fun directionName(b: MapDocument.Binding): String {
        val i = directionIndex(b)
        return if (i >= 0) STICK_DIRECTION_NAMES[i] else "up"
    }

    /**
     * The key size, as a position on the sheet's slider.
     *
     * <p>It is the size the key is **drawn at**, not the size it was last set to: a key that
     * has never been resized follows the layout's slider, and the sheet has to say so.
     */
    fun sizePosition(document: MapDocument, b: MapDocument.Binding): Int {
        val span = (MapDocument.MAX_KEY_DP - MapDocument.MIN_KEY_DP).toInt()
        val dp = document.sizeFor(b)
        return Math.max(0, Math.min(SIZE_STEPS,
                Math.round((dp - MapDocument.MIN_KEY_DP) / span * SIZE_STEPS)))
    }

    /** The key size, as the number the slider writes. */
    fun sizeValue(position: Int): Int {
        val span = (MapDocument.MAX_KEY_DP - MapDocument.MIN_KEY_DP).toInt()
        return Math.round(MapDocument.MIN_KEY_DP + span * position / SIZE_STEPS.toFloat())
    }

    /** The interval, as the slider's position. */
    fun intervalPosition(b: MapDocument.Binding): Int = NativeModel.intervalPosition(b.ms)

    /** The interval, as the number the slider writes. */
    fun intervalValue(position: Int): Int = NativeModel.intervalValue(position)

    /** The Multiply's count, as the slider's position. */
    fun multiplyCountPosition(b: MapDocument.Binding): Int {
        return (b.count - MapDocument.MULTIPLY_COUNT_MIN).coerceIn(0, MULTIPLY_COUNT_STEPS)
    }

    /** The Multiply's count, as the number the slider writes. */
    fun multiplyCountValue(position: Int): Int = position + MapDocument.MULTIPLY_COUNT_MIN

    /**
     * The Multiply's interval, as the slider's position.
     *
     * <p>A file can carry an interval as low as the engine's own 16 ms tick, and that is
     * below the Multiply's floor -- so the position is clamped into the row's own range.
     */
    fun multiplyIntervalPosition(b: MapDocument.Binding): Int {
        return (NativeModel.intervalPosition(b.ms) - MULTIPLY_INTERVAL_OFFSET)
                .coerceIn(0, MULTIPLY_INTERVAL_STEPS)
    }

    /** The Multiply's interval, as the number the slider writes. */
    fun multiplyIntervalValue(position: Int): Int {
        return NativeModel.intervalValue(position + MULTIPLY_INTERVAL_OFFSET)
    }

    /** The pan area's width, as the slider's position. */
    fun panWidthPosition(b: MapDocument.Binding): Int {
        return NativeModel.panWPosition(b.panW.toDouble())
    }

    /** The pan area's width, as the number the slider writes. */
    fun panWidthValue(position: Int): Float {
        return NativeModel.panWValue(position).toFloat()
    }

    /** The pan area's height, as the slider's position. */
    fun panHeightPosition(b: MapDocument.Binding): Int {
        return NativeModel.panHPosition(b.panH.toDouble())
    }

    /** The pan area's height, as the number the slider writes. */
    fun panHeightValue(position: Int): Float {
        return NativeModel.panHValue(position).toFloat()
    }

    /**
     * The pan area's number, as the slider shows it.
     *
     * <p>A percentage of the screen, and not a fraction: the slider is a percentage
     * everywhere else, and "0.4" on its own does not say how much of the screen it is.
     */
    fun panAreaText(value: Float): String {
        return "${Math.round(value * 100f)}%"
    }
}
