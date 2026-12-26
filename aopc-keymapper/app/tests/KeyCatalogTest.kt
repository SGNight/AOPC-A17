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

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The key table, which is the other half of the contract with the engine.
 *
 * <p>The engine's pseudo codes for the mouse and the wheel are written down in C++, and
 * the app has to use the same numbers: the layout is pushed as numbers, so a mismatch
 * here binds the wrong thing without any error anywhere.
 */
class KeyCatalogTest {

    /** The mouse and the wheel are not keycodes, so the engine gives them codes of its own. */
    @Test
    fun theMouseCodesAreTheEnginesNumbers() {
        assertEquals(-1, KeyCatalog.codeOf("WHEEL_UP"))
        assertEquals(-2, KeyCatalog.codeOf("WHEEL_DOWN"))
        assertEquals(-3, KeyCatalog.codeOf("MOUSE_LEFT"))
        assertEquals(-4, KeyCatalog.codeOf("MOUSE_RIGHT"))
        assertEquals(-5, KeyCatalog.codeOf("MOUSE_MIDDLE"))
        assertEquals(-6, KeyCatalog.codeOf("MOUSE_MOVE"))
    }

    /** A real key keeps the platform's own keycode. */
    @Test
    fun aRealKeyKeepsThePlatformsCode() {
        assertEquals(KeyEvent.KEYCODE_W, KeyCatalog.codeOf("KEYCODE_W"))
        assertEquals(KeyEvent.KEYCODE_SPACE, KeyCatalog.codeOf("KEYCODE_SPACE"))
        assertEquals(KeyEvent.KEYCODE_DPAD_UP, KeyCatalog.codeOf("KEYCODE_DPAD_UP"))
    }

    /** A key the platform does not know cannot be bound. */
    @Test
    fun anUnknownKeyCannotBeBound() {
        assertEquals(0, KeyCatalog.codeOf("NOT_A_KEY"))
        assertEquals(0, KeyCatalog.codeOf(""))
        assertEquals(0, KeyCatalog.codeOf(null))
    }

    /**
     * HOME and BACK are not offered.
     *
     * <p>They are the way out of the game, and the engine refuses them: a map that could
     * swallow HOME would keep the mapping alive after the player left.
     */
    @Test
    fun theWayOutOfTheGameIsNotOffered() {
        for (keys in KeyCatalog.groups().values) {
            assertFalse("HOME is offered", keys.contains("KEYCODE_HOME"))
            assertFalse("BACK is offered", keys.contains("KEYCODE_BACK"))
        }
    }

    /** The picker offers the mouse with the rest, and every key has a readable name. */
    @Test
    fun everyKeyHasAReadableName() {
        assertTrue(KeyCatalog.groups()["mouse"]!!.contains("MOUSE_LEFT"))
        for (keys in KeyCatalog.groups().values) {
            for (key in keys) {
                assertFalse(key, KeyCatalog.display(key).isEmpty())
            }
        }
    }

    /**
     * The letters come first, and in order.
     *
     * <p>The catalogue is a list of the keys the player presses, so a player looking for the
     * key "A" wants it in the first tile and not in the middle of the grid.
     */
    @Test
    fun theLettersComeFirstAndInOrder() {
        assertTrue(KeyCatalog.compareKeys("KEYCODE_A", "KEYCODE_B") < 0)
        assertTrue(KeyCatalog.compareKeys("KEYCODE_B", "KEYCODE_C") < 0)
        assertTrue(KeyCatalog.compareKeys("KEYCODE_C", "KEYCODE_A") > 0)
        // A letter comes before a key with a name of its own, even one that starts with
        // the same letter.
        assertTrue(KeyCatalog.compareKeys("KEYCODE_A", "KEYCODE_ALT_LEFT") < 0)
    }

    /** The digits come after the letters, and in order. */
    @Test
    fun theDigitsComeAfterTheLetters() {
        assertTrue(KeyCatalog.compareKeys("KEYCODE_Z", "KEYCODE_1") < 0)
        assertTrue(KeyCatalog.compareKeys("KEYCODE_1", "KEYCODE_2") < 0)
        assertTrue(KeyCatalog.compareKeys("KEYCODE_9", "KEYCODE_1") > 0)
        // And before a key with a name of its own.
        assertTrue(KeyCatalog.compareKeys("KEYCODE_1", "KEYCODE_ALT_LEFT") < 0)
    }

    /**
     * A key with a name of its own comes last, and by that name.
     *
     * <p>"MOUSE LEFT" and "RIGHT BRACKET" are names and not letters, and a player hunting
     * for the letter "A" is not looking for them.
     */
    @Test
    fun theNamedKeysComeLastAndByTheirName() {
        assertTrue(KeyCatalog.compareKeys("KEYCODE_ALT_LEFT", "KEYCODE_MOUSE_LEFT") < 0)
        assertTrue(KeyCatalog.compareKeys("KEYCODE_MOUSE_LEFT", "KEYCODE_SPACE") < 0)
        assertTrue(KeyCatalog.compareKeys("KEYCODE_SPACE", "KEYCODE_ALT_LEFT") > 0)
        // The mouse's own keys are names as well.
        assertTrue(KeyCatalog.compareKeys("KEYCODE_Z", "MOUSE_LEFT") < 0)
    }

    /** A control with no key of its own goes last: there is nothing to look for. */
    @Test
    fun aControlWithNoKeyGoesLast() {
        assertTrue(KeyCatalog.compareKeys("", "KEYCODE_A") > 0)
        assertTrue(KeyCatalog.compareKeys(null, "KEYCODE_A") > 0)
        assertTrue(KeyCatalog.compareKeys(null, "") == 0)
    }

    /** Two controls on the same key are equal, so the sort keeps the order they came in. */
    @Test
    fun twoControlsOnTheSameKeyAreEqual() {
        assertTrue(KeyCatalog.compareKeys("KEYCODE_A", "KEYCODE_A") == 0)
        assertTrue(KeyCatalog.compareKeys("KEYCODE_A", "A") == 0)
    }
}
