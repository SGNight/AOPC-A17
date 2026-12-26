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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The control sheet's numbers: which position a slider holds, and what that position means.
 *
 * <p>They were the service's arithmetic, in the service's companion, and the sheet is Compose
 * now. The arithmetic is the one thing about the sheet that can be wrong in a way a
 * screenshot cannot show: a slider whose ends are not reachable is a number the player cannot
 * set, and a row that shows a number the engine ignores is a number that lies.
 *
 * <p>The model under test is the app's own native library, so these tests run against the
 * real arithmetic and not against a stand-in.
 */
class SheetModelTest {

    private fun binding(): MapDocument.Binding = MapDocument.Binding()

    // -------------------------------------------------------------------------------------
    // The key's size
    // -------------------------------------------------------------------------------------

    @Test
    fun theSizeSliderReachesBothEnds() {
        val doc = MapDocument()
        val b = binding()
        b.sizeDp = MapDocument.MIN_KEY_DP
        assertEquals(0, SheetModel.sizePosition(doc, b))
        assertEquals(MapDocument.MIN_KEY_DP.toInt(),
                SheetModel.sizeValue(0))

        b.sizeDp = MapDocument.MAX_KEY_DP
        assertEquals(SheetModel.SIZE_STEPS, SheetModel.sizePosition(doc, b))
        assertEquals(MapDocument.MAX_KEY_DP.toInt(),
                SheetModel.sizeValue(SheetModel.SIZE_STEPS))
    }

    @Test
    fun theSizeTheKeyIsDrawnAtIsTheOneTheSheetShows() {
        // A key that has never been resized follows the layout's own size, and the sheet
        // has to say so: it shows the size the key is drawn at and not the size it was
        // last set to.
        val doc = MapDocument()
        val b = binding()
        b.sizeDp = 0f
        assertEquals(doc.keySizeDp, doc.sizeFor(b), 0.01f)
        val position = SheetModel.sizePosition(doc, b)
        assertEquals(Math.round(doc.sizeFor(b)), SheetModel.sizeValue(position))
    }

    @Test
    fun everyPositionOfTheSizeSliderIsAWholeDp() {
        // The slider is continuous and the app rounds the thumb's value, so every position
        // is a whole dp and no dp between the limits is unreachable.
        val seen = HashSet<Int>()
        for (position in 0..SheetModel.SIZE_STEPS) {
            seen.add(SheetModel.sizeValue(position))
        }
        assertEquals(SheetModel.SIZE_STEPS + 1, seen.size)
    }

    // -------------------------------------------------------------------------------------
    // The Multiply
    // -------------------------------------------------------------------------------------

    @Test
    fun theMultiplyCountRunsFromTheLibrarysOwnMinimum() {
        val b = binding()
        b.count = MapDocument.MULTIPLY_COUNT_MIN
        assertEquals(0, SheetModel.multiplyCountPosition(b))
        assertEquals(MapDocument.MULTIPLY_COUNT_MIN,
                SheetModel.multiplyCountValue(SheetModel.multiplyCountPosition(b)))

        b.count = MapDocument.MULTIPLY_COUNT_MAX
        assertEquals(SheetModel.MULTIPLY_COUNT_STEPS, SheetModel.multiplyCountPosition(b))
        assertEquals(MapDocument.MULTIPLY_COUNT_MAX,
                SheetModel.multiplyCountValue(SheetModel.multiplyCountPosition(b)))
    }

    @Test
    fun theMultiplyGapStartsAtTheTapsOwnLength() {
        // The engine's own shortest interval is below the Multiply's floor: two taps that
        // overlap are one tap and a drag. So a file that carries the engine's own tick sits
        // at the bottom of the row, and the row says the floor and not the file's number.
        val b = binding()
        b.ms = NativeModel.intervalMin()
        assertEquals(0, SheetModel.multiplyIntervalPosition(b))
        val shown = SheetModel.multiplyIntervalValue(
                SheetModel.multiplyIntervalPosition(b))
        assertEquals(MapDocument.TAP_MS_DEFAULT, shown)
        assertTrue(shown > b.ms)
    }

    // -------------------------------------------------------------------------------------
    // The Order's delay
    // -------------------------------------------------------------------------------------

    @Test
    fun theOrderDelayRunsFromTheTapsOwnLengthToAPandaSecond() {
        assertEquals(0, SheetModel.orderDelayPosition(MapDocument.ORDER_INTERVAL_MIN))
        assertEquals(MapDocument.ORDER_INTERVAL_MIN,
                SheetModel.orderDelayValue(SheetModel.orderDelayPosition(
                        MapDocument.ORDER_INTERVAL_MIN)))
        assertEquals(SheetModel.ORDER_DELAY_STEPS,
                SheetModel.orderDelayPosition(MapDocument.ORDER_INTERVAL_MAX))
        assertEquals(MapDocument.ORDER_INTERVAL_MAX,
                SheetModel.orderDelayValue(SheetModel.orderDelayPosition(
                        MapDocument.ORDER_INTERVAL_MAX)))
    }

    @Test
    fun theOrderDelayKeepsTheDefaultReachable() {
        // The default has to be on the slider: a delay the slider cannot show is a delay
        // the player cannot get back to.
        val position = SheetModel.orderDelayPosition(MapDocument.ORDER_INTERVAL_DEFAULT)
        assertEquals(MapDocument.ORDER_INTERVAL_DEFAULT, SheetModel.orderDelayValue(position))
    }

    // -------------------------------------------------------------------------------------
    // The stick's four directions
    // -------------------------------------------------------------------------------------
    @Test
    fun theStickHasFourDirectionsAndTheyAreNamed() {
        val up = binding()
        up.dx = 0f
        up.dy = -1f
        val down = binding()
        down.dx = 0f
        down.dy = 1f
        val left = binding()
        left.dx = -1f
        left.dy = 0f
        val right = binding()
        right.dx = 1f
        right.dy = 0f

        assertEquals("up", SheetModel.directionName(up))
        assertEquals("down", SheetModel.directionName(down))
        assertEquals("left", SheetModel.directionName(left))
        assertEquals("right", SheetModel.directionName(right))
    }

    @Test
    fun aDirectionThatIsNotOneOfTheFourHasNoNameOfItsOwn() {
        // A swipe is a flick and not a way, so it is not one of the four.
        val swipe = binding()
        swipe.dx = 0.3f
        swipe.dy = -0.9f
        assertEquals(-1, SheetModel.directionIndex(swipe))
    }
}
