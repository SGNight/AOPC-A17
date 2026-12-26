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
 * The editor's cards: which of them are open.
 *
 * <p>Several cards can be open at once, exactly as in XtMapper: opening the settings does not
 * close the game controls, and tapping an open button closes its own card.
 *
 * <p>The mask is a number the caller owns and these functions read and change, so a test
 * carries the number around the way the panel does.
 */
class EditorCardsTest {

    @Test
    fun nothingIsOpenToBeginWith() {
        val mask = 0
        for (i in 0 until EditorCards.COUNT) {
            assertFalse(EditorCards.isOpen(mask, i))
        }
    }

    @Test
    fun tappingAButtonOpensItsCard() {
        val mask = EditorCards.toggle(0, EditorCards.GEAR)
        assertTrue(EditorCards.isOpen(mask, EditorCards.GEAR))
        assertFalse(EditorCards.isOpen(mask, EditorCards.CATALOG))
    }

    @Test
    fun aSecondCardOpensBesideTheFirst() {
        var mask = EditorCards.toggle(0, EditorCards.GEAR)
        mask = EditorCards.toggle(mask, EditorCards.CATALOG)
        assertTrue(EditorCards.isOpen(mask, EditorCards.GEAR))
        assertTrue(EditorCards.isOpen(mask, EditorCards.CATALOG))
    }

    @Test
    fun tappingAnOpenButtonClosesItsOwnCard() {
        val mask = EditorCards.toggle(0, EditorCards.GEAR)
        assertFalse(EditorCards.isOpen(EditorCards.toggle(mask, EditorCards.GEAR), EditorCards.GEAR))
    }

    @Test
    fun closingOneCardLeavesTheOthersOpen() {
        var mask = EditorCards.toggle(0, EditorCards.GEAR)
        mask = EditorCards.toggle(mask, EditorCards.CATALOG)
        mask = EditorCards.toggle(mask, EditorCards.GEAR)
        assertTrue(EditorCards.isOpen(mask, EditorCards.CATALOG))
        assertFalse(EditorCards.isOpen(mask, EditorCards.GEAR))
    }

    @Test
    fun openingACardThatIsOpenLeavesItOpen() {
        val mask = EditorCards.open(0, EditorCards.GEAR)
        assertEquals(mask, EditorCards.open(mask, EditorCards.GEAR))
        assertTrue(EditorCards.isOpen(mask, EditorCards.GEAR))
    }
}
