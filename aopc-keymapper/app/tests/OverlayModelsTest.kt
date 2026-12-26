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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The overlay's two rules: which readouts the HUD shows, and which rows the control sheet
 * shows.
 *
 * <p>Both were `if` chains inside the service, where they are readable and untestable. The
 * HUD and the sheet are Compose now, and this port has no Compose UI test harness, so a rule
 * that lives in a composition is a rule nobody can check. These are the rules, moved to
 * where a test can reach them.
 */
class OverlayModelsTest {

    /** The names the panel gives the readouts. The service reads them from the resources. */
    private val labels = mapOf(
        OverlayModels.HudRows.ITEM_FPS to "FPS",
        OverlayModels.HudRows.ITEM_NETWORK to "NET (device)",
    )

    private fun rows(
        shown: Set<String>,
        values: OverlayModels.HudRows.Values = OverlayModels.HudRows.Values(),
    ): List<OverlayModels.HudRows.Row> =
        OverlayModels.HudRows.of(shown, labels, values)

    // -------------------------------------------------------------------------------------
    // The HUD
    // -------------------------------------------------------------------------------------

    @Test
    fun theHudShowsTheFrameRateAndTheNetworkRateAndNothingElse() {
        // The clock, the battery and the layout that is live were taken off on 2026-11-17:
        // the panel sits over a game, and those three are the device's state and not the
        // game's. They are not shown, and they are not offered.
        assertEquals(
            listOf(OverlayModels.HudRows.ITEM_FPS, OverlayModels.HudRows.ITEM_NETWORK),
            OverlayModels.HudRows.ORDER,
        )
        assertEquals(2, OverlayModels.HudRows.ALL.size)
    }

    @Test
    fun theHudShowsEveryReadoutInItsOwnOrder() {
        // The set is built in a different order on purpose: the panel's order is the panel's
        // and not the set's, so a set that arrives in another order must not shuffle the rows.
        val shown = linkedSetOf(
            OverlayModels.HudRows.ITEM_NETWORK,
            OverlayModels.HudRows.ITEM_FPS,
        )
        val items = rows(shown).map { it.item }
        assertEquals(
            listOf(
                OverlayModels.HudRows.ITEM_FPS,
                OverlayModels.HudRows.ITEM_NETWORK,
            ),
            items,
        )
    }

    @Test
    fun theHudLeavesOutTheReadoutThePlayerTurnedOff() {
        val shown = OverlayModels.HudRows.ALL - OverlayModels.HudRows.ITEM_FPS
        val items = rows(shown).map { it.item }
        assertEquals(1, items.size)
        assertFalse(items.contains(OverlayModels.HudRows.ITEM_FPS))
        assertEquals(OverlayModels.HudRows.ITEM_NETWORK, items.first())
    }

    @Test
    fun aReadoutWithNothingToSayShowsADash() {
        val values = OverlayModels.HudRows.Values()
        val byItem = rows(OverlayModels.HudRows.ALL, values).associate { it.item to it.value }
        assertEquals("--", byItem[OverlayModels.HudRows.ITEM_FPS])
        assertEquals("--", byItem[OverlayModels.HudRows.ITEM_NETWORK])
    }

    @Test
    fun theHudShowsTheNumbersItIsGiven() {
        val values = OverlayModels.HudRows.Values(
            fps = 59.7f,
            network = "1 KB/s",
        )
        val byItem = rows(OverlayModels.HudRows.ALL, values).associate { it.item to it.value }
        // The frame rate is a whole number: a counter with a decimal in it is noise.
        assertEquals("60", byItem[OverlayModels.HudRows.ITEM_FPS])
        assertEquals("1 KB/s", byItem[OverlayModels.HudRows.ITEM_NETWORK])
    }

    @Test
    fun theHudNamesEveryRowTheWayTheCallerNamedIt() {
        val byItem = rows(OverlayModels.HudRows.ALL).associate { it.item to it.label }
        assertEquals("FPS", byItem[OverlayModels.HudRows.ITEM_FPS])
        assertEquals("NET (device)", byItem[OverlayModels.HudRows.ITEM_NETWORK])
    }

    // -------------------------------------------------------------------------------------
    // The sheet
    // -------------------------------------------------------------------------------------

    private fun plan(type: String): List<OverlayModels.SheetPlan.Row> =
        OverlayModels.SheetPlan.of(type)

    @Test
    fun aTapHasItsKeyItsTypeItsSizeAndItsInterval() {
        val rows = plan("tap")
        assertEquals(
            listOf(
                OverlayModels.SheetPlan.Row.KEY,
                OverlayModels.SheetPlan.Row.TYPE,
                OverlayModels.SheetPlan.Row.MODIFIER,
                OverlayModels.SheetPlan.Row.SIZE,
                OverlayModels.SheetPlan.Row.INTERVAL,
                OverlayModels.SheetPlan.Row.ANOTHER_PLACE,
                OverlayModels.SheetPlan.Row.DELETE,
            ),
            rows,
        )
    }

    @Test
    fun aMultiplyHasACountAndAGapAndNotAnInterval() {
        val rows = plan("multiply")
        assertTrue(rows.contains(OverlayModels.SheetPlan.Row.MULTIPLY_COUNT))
        assertTrue(rows.contains(OverlayModels.SheetPlan.Row.MULTIPLY_INTERVAL))
        // A Multiply's is a gap and not a length, so it does not get the plain interval.
        assertFalse(rows.contains(OverlayModels.SheetPlan.Row.INTERVAL))
        assertTrue(rows.indexOf(OverlayModels.SheetPlan.Row.MULTIPLY_COUNT) <
            rows.indexOf(OverlayModels.SheetPlan.Row.MULTIPLY_INTERVAL))
    }

    @Test
    fun aHoldHasNoIntervalAtAll() {
        val rows = plan("hold")
        assertFalse(rows.contains(OverlayModels.SheetPlan.Row.INTERVAL))
        assertFalse(rows.contains(OverlayModels.SheetPlan.Row.MULTIPLY_COUNT))
        assertFalse(rows.contains(OverlayModels.SheetPlan.Row.MULTIPLY_INTERVAL))
    }

    /**
     * An Order's sheet carries its points.
     *
     * <p>One row for the whole list: the points are the Order's own and they are told
     * apart by their number. The sheet does not carry the places themselves -- a point is
     * a place on the screen, and the board is where places are.
     */
    @Test
    fun anOrderHasItsPointsAndNotThePlainInterval() {
        val rows = plan("order")
        assertTrue(rows.contains(OverlayModels.SheetPlan.Row.ORDER_POINTS))
        // The delay before a point is a wait and not a length, so the plain interval row
        // is not the one that says it.
        assertFalse(rows.contains(OverlayModels.SheetPlan.Row.INTERVAL))
        // And no other kind of control has the row.
        assertFalse(plan("tap").contains(OverlayModels.SheetPlan.Row.ORDER_POINTS))
        assertFalse(plan("multiply").contains(OverlayModels.SheetPlan.Row.ORDER_POINTS))
    }

    @Test
    fun aSwipeHasADirectionAndAnInterval() {
        val rows = plan("swipe")
        assertTrue(rows.contains(OverlayModels.SheetPlan.Row.DIRECTION))
        assertTrue(rows.contains(OverlayModels.SheetPlan.Row.INTERVAL))
        // A swipe is not a look, so it carries none of the mouse's numbers.
        assertFalse(rows.contains(OverlayModels.SheetPlan.Row.LOOK_X))
    }

    @Test
    fun aRecoilHasItsRateAndNothingElseOfItsOwn() {
        val rows = plan(MapDocument.TYPE_RECOIL)
        assertTrue(rows.contains(OverlayModels.SheetPlan.Row.RECOIL))
        // The recoil is not a look and not a swipe: it has no direction and it carries
        // none of the mouse's numbers.
        assertFalse(rows.contains(OverlayModels.SheetPlan.Row.DIRECTION))
        assertFalse(rows.contains(OverlayModels.SheetPlan.Row.LOOK_X))
        // And no other kind of control offers the rate.
        assertFalse(plan("tap").contains(OverlayModels.SheetPlan.Row.RECOIL))
        assertFalse(plan("swipe").contains(OverlayModels.SheetPlan.Row.RECOIL))
    }

    /**
     * A precise aim has nothing of its own to set.
     *
     * <p>Half speed is the whole of it: there is no number to type and no direction to
     * point. It is a control like any other, though -- it has a key and a size.
     */
    @Test
    fun aPreciseAimHasNothingOfItsOwnToSet() {
        val rows = plan(MapDocument.TYPE_PRECISION)
        assertFalse(rows.contains(OverlayModels.SheetPlan.Row.RECOIL))
        assertFalse(rows.contains(OverlayModels.SheetPlan.Row.DIRECTION))
        assertFalse(rows.contains(OverlayModels.SheetPlan.Row.LOOK_X))
        assertTrue(rows.contains(OverlayModels.SheetPlan.Row.KEY))
    }

    @Test
    fun aStickHasNoSecondPlace() {
        val rows = plan("joystick")
        // A stick is one control: a copy of one of its directions would be a second
        // direction on the same stick.
        assertFalse(rows.contains(OverlayModels.SheetPlan.Row.ANOTHER_PLACE))
        assertTrue(rows.contains(OverlayModels.SheetPlan.Row.KEY))
    }

    @Test
    fun aLookCarriesTheMouseNumbersAndTheBoxItMayPanInside() {
        val rows = plan("pov")
        assertTrue(rows.contains(OverlayModels.SheetPlan.Row.LOOK_X))
        assertTrue(rows.contains(OverlayModels.SheetPlan.Row.LOOK_Y))
        assertTrue(rows.contains(OverlayModels.SheetPlan.Row.LOOK_SYSTEM))
        assertTrue(rows.contains(OverlayModels.SheetPlan.Row.PAN_WIDTH))
        assertTrue(rows.contains(OverlayModels.SheetPlan.Row.PAN_HEIGHT))
        assertTrue(rows.contains(OverlayModels.SheetPlan.Row.DPI))
        assertTrue(rows.contains(OverlayModels.SheetPlan.Row.MATCH))
        assertTrue(rows.contains(OverlayModels.SheetPlan.Row.NOTE_MOUSE_LOCK))
    }

    @Test
    fun anAimCarriesTheMouseNumbersAndNoBox() {
        val rows = plan("aim")
        assertTrue(rows.contains(OverlayModels.SheetPlan.Row.LOOK_X))
        assertTrue(rows.contains(OverlayModels.SheetPlan.Row.LOOK_SYSTEM))
        // An aim is a circle around its anchor, not a box it pans inside.
        assertFalse(rows.contains(OverlayModels.SheetPlan.Row.PAN_WIDTH))
        assertFalse(rows.contains(OverlayModels.SheetPlan.Row.PAN_HEIGHT))
    }

    @Test
    fun theFreeLookSaysItHasNoKeyAndCarriesTheBox() {
        val rows = plan("free look")
        // The free look is the middle mouse button, so the sheet says so instead of
        // offering a row that would do nothing.
        assertTrue(rows.contains(OverlayModels.SheetPlan.Row.NOTE_FREE_LOOK_KEY))
        assertFalse(rows.contains(OverlayModels.SheetPlan.Row.KEY))
        assertTrue(rows.contains(OverlayModels.SheetPlan.Row.PAN_WIDTH))
        assertTrue(rows.contains(OverlayModels.SheetPlan.Row.PAN_HEIGHT))
    }

    @Test
    fun everySheetEndsWithTheControlsRemoval() {
        for (type in listOf("tap", "hold", "rapid", "joystick", "aim", "swipe", "pov",
                "free look", "multiply", "zoom")) {
            val rows = plan(type)
            assertTrue(
                "the sheet for a " + type + " must end with the delete row",
                rows.last() == OverlayModels.SheetPlan.Row.DELETE,
            )
        }
    }

    // -------------------------------------------------------------------------------------
    // The on-screen keys
    // -------------------------------------------------------------------------------------

    /**
     * The keys are on the screen when nothing says otherwise.
     */
    @Test
    fun theKeysAreOnTheScreenByDefault() {
        assertTrue(OverlayModels.Controls.visible(OverlayModels.Controls.Facts()))
    }

    /**
     * A mapping that is off takes the keys down with it.
     *
     * <p>The keys are the mapping's own face: a circle drawn over a game that is not
     * being mapped says something untrue, because the player turned the mapping off and
     * the keys stayed on the glass as if they still did something.
     */
    @Test
    fun theKeysComeDownWithTheMapping() {
        val off = OverlayModels.Controls.Facts(mappingEnabled = false)
        assertFalse(OverlayModels.Controls.visible(off))
    }

    /**
     * The rest of the reasons the keys are not on the screen still hold.
     */
    @Test
    fun theOtherReasonsTheKeysAreHiddenStillHold() {
        assertFalse(OverlayModels.Controls.visible(
            OverlayModels.Controls.Facts(gameGone = true)))
        assertFalse(OverlayModels.Controls.visible(
            OverlayModels.Controls.Facts(hiddenByPlayer = true)))
        assertFalse(OverlayModels.Controls.visible(
            OverlayModels.Controls.Facts(editorOpen = true)))
        // The look in force only hides the keys when the player asked for that.
        assertFalse(OverlayModels.Controls.visible(
            OverlayModels.Controls.Facts(hideWhileAiming = true, lookInForce = true)))
        assertTrue(OverlayModels.Controls.visible(
            OverlayModels.Controls.Facts(hideWhileAiming = true, lookInForce = false)))
        assertTrue(OverlayModels.Controls.visible(
            OverlayModels.Controls.Facts(hideWhileAiming = false, lookInForce = true)))
    }

    /**
     * The sights are not drawn over the game: the POV and the free look.
     *
     * <p>A POV's key is the mouse's movement and a free look's is the middle mouse
     * button's look, and neither of them is a key the player presses -- so there is
     * nothing on the glass that says "press here", and a round circle in the middle of a
     * game's art looks like a button that is not there.
     */
    @Test
    fun thePovIsNotDrawnOverTheGame() {
        assertFalse(OverlayModels.Controls.drawn("pov"))
        assertFalse(OverlayModels.Controls.drawn("free look"))
    }

    /**
     * Every other control is drawn: they are keys the player presses.
     */
    @Test
    fun everyOtherControlIsDrawnOverTheGame() {
        for (type in listOf("tap", "hold", "rapid", "joystick", "aim", "swipe",
                "shoot", "zoom", "multiply", "order", "recoil",
                "analog stick")) {
            assertTrue(
                "the " + type + " must be drawn over the game",
                OverlayModels.Controls.drawn(type),
            )
        }
    }
}
