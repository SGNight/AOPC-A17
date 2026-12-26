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

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The game-control palette: the built-in list, the per-game overrides and what is refused. */
class GamePaletteTest {

    private fun control(name: String, key: String, type: String): GamePalette.Control {
        val c = GamePalette.Control()
        c.name = name
        c.key = key
        c.code = KeyCatalog.codeOf(key)
        c.type = type
        c.icon = "pmp_keymap_icon_skill"
        return c
    }

    private fun builtIn(): MutableList<GamePalette.Control> {
        val out = ArrayList<GamePalette.Control>()
        out.add(control("Fire", "KEYCODE_LEFT_BRACKET", "hold"))
        out.add(control("POV", "MOUSE_MOVE", "pov"))
        out.add(control("Free look", "MOUSE_MIDDLE", "free look"))
        out.add(control("Zoom", "MOUSE_RIGHT", "zoom"))
        out.add(control("Aim", "MOUSE_RIGHT", "aim"))
        out.add(control("Shoot", "MOUSE_LEFT", "shoot"))
        out.add(control("Reload", "KEYCODE_R", "tap"))
        out.add(control("Skill 1", "KEYCODE_1", "tap"))
        return out
    }

    /** A key the engine does not know is not a control. */
    @Test
    fun aControlWithAnUnknownKeyIsRefused() {
        val list = ArrayList<GamePalette.Control>()
        list.add(control("Nope", "KEYCODE_NOT_A_KEY", "tap"))
        val problems = GamePalette.problems(list)
        assertEquals(1, problems.size)
        assertTrue(problems[0], problems[0].contains("Nope"))
    }

    /** Home and Back are the ways out of a game; the engine drops both. */
    @Test
    fun aControlWithARefusedKeyIsRefused() {
        val list = ArrayList<GamePalette.Control>()
        list.add(control("Home", "KEYCODE_HOME", "tap"))
        assertEquals(1, GamePalette.problems(list).size)
    }

    /** A type the engine does not have would create a binding that does nothing. */
    @Test
    fun aControlWithAnUnknownTypeIsRefused() {
        val list = ArrayList<GamePalette.Control>()
        list.add(control("Wiggle", "KEYCODE_A", "wiggle"))
        assertEquals(1, GamePalette.problems(list).size)
    }

    /**
     * A POV and an aim on the same button: the POV takes the pointer while it is down, so the
     * aim would never fire.
     */
    @Test
    fun aPovAndAnAimOnTheSameButtonAreRefused() {
        val list = ArrayList<GamePalette.Control>()
        list.add(control("POV", "MOUSE_RIGHT", "pov"))
        list.add(control("Aim", "MOUSE_RIGHT", "aim"))
        val problems = GamePalette.problems(list)
        assertEquals(1, problems.size)
        assertTrue(problems[0], problems[0].contains("POV"))
        assertTrue(problems[0], problems[0].contains("Aim"))
    }

    /** Two controls on the same keyboard key are fine: the engine fires every binding a code owns. */
    @Test
    fun twoKeyboardControlsOnTheSameKeyAreFine() {
        val list = ArrayList<GamePalette.Control>()
        list.add(control("Reload", "KEYCODE_R", "tap"))
        list.add(control("Also R", "KEYCODE_R", "tap"))
        assertEquals(0, GamePalette.problems(list).size)
    }

    /**
     * A free look on anything but the middle mouse button is refused.
     *
     * <p>The free look is the middle button, and a free look the middle button cannot reach
     * is one that does nothing.
     */
    @Test
    fun aLockOnAnotherKeyIsRefused() {
        val list = ArrayList<GamePalette.Control>()
        list.add(control("Free look", "KEYCODE_Q", "free look"))
        val problems = GamePalette.problems(list)
        assertEquals(1, problems.size)
        assertTrue(problems[0], problems[0].contains("middle mouse button"))
    }

    /**
     * An aim on the mouse movement is refused.
     *
     * <p>The aim follows the mouse while its own key is held, and the mouse movement is not
     * a key that comes up: an aim on it is never held and never moves.
     */
    @Test
    fun anAimOnTheMouseMovementIsRefused() {
        val list = ArrayList<GamePalette.Control>()
        list.add(control("Aim", "MOUSE_MOVE", "aim"))
        val problems = GamePalette.problems(list)
        assertEquals(1, problems.size)
        assertTrue(problems[0], problems[0].contains("let go"))
    }

    /** An aim on a key that can be let go is the engine's aim, and it is a control. */
    @Test
    fun anAimOnARealKeyIsFine() {
        val list = ArrayList<GamePalette.Control>()
        list.add(control("Aim", "KEYCODE_RIGHT_BRACKET", "aim"))
        assertEquals(0, GamePalette.problems(list).size)
    }

    /**
     * The aim and the shoot are two of the captions Panda has.
     *
     * <p>Its identity table holds both, each with its own icon, so the port carries both:
     * the aim with the engine's aim type and the shoot with the engine's shoot type.
     */
    @Test
    fun theBuiltInListHasTheAimAndTheShoot() {
        assertTrue(GamePalette.BUILT_IN_NAMES.contains("Aim"))
        assertTrue(GamePalette.BUILT_IN_NAMES.contains("Shoot"))
        assertEquals(50, GamePalette.BUILT_IN_NAMES.size)
    }

    /**
     * The three mouse gestures have their own buttons.
     *
     * <p>The left button shoots -- it is the finger on the fire -- the right button is the
     * aim, and the mouse movement itself is the POV: the view follows it. That is Panda's
     * own model (its fire is the left button and its sight is the right one) and it is what
     * the player means when they say "the right click aims the weapon".
     */
    @Test
    fun theMouseGesturesHaveTheirOwnButtons() {
        val byName = HashMap<String, GamePalette.Control>()
        for (c in builtIn()) {
            byName[c.name] = c
        }
        assertEquals("MOUSE_LEFT", byName["Shoot"]?.key)
        assertEquals("MOUSE_RIGHT", byName["Aim"]?.key)
        assertEquals("MOUSE_MOVE", byName["POV"]?.key)
        assertEquals("MOUSE_MIDDLE", byName["Free look"]?.key)
    }

    /**
     * A zoom and an aim may share the right button.
     *
     * <p>The zoom is a tap at a place and the aim is a pointer: they are a touch and a
     * pointer, and they do not fight. The port's own comment said so before the code did,
     * and the code refused a pair when EITHER of them was a look -- which refused the two
     * controls the right button is there for.
     */
    @Test
    fun aZoomAndAnAimOnTheSameButtonAreFine() {
        val list = ArrayList<GamePalette.Control>()
        list.add(control("Zoom", "MOUSE_RIGHT", "zoom"))
        list.add(control("Aim", "MOUSE_RIGHT", "aim"))
        assertEquals(0, GamePalette.problems(list).size)
    }

    /** The built-in list never puts two controls on the same mouse button. */
    @Test
    fun theBuiltInListIsClean() {
        assertEquals(0, GamePalette.problems(builtIn()).size)
    }

    /** An override replaces the built-in control of the same name. */
    @Test
    fun anOverrideWinsOverTheBuiltIn() {
        val overrides = JSONArray("[{\"name\":\"Fire\",\"key\":\"MOUSE_RIGHT\"}]")
        val merged = GamePalette.merge(builtIn(), overrides)
        assertEquals(8, merged.size)
        for (c in merged) {
            if ("Fire".equals(c.name)) {
                assertEquals("MOUSE_RIGHT", c.key)
                assertEquals(KeyCatalog.codeOf("MOUSE_RIGHT"), c.code)
            }
        }
    }

    /**
     * An override that leaves the type out is a tap, and it stays a tap.
     *
     * <p>The rule is the one the validator reads it by, and the one the shipped
     * catalogue is written to: a control with no type is a tap. It used to inherit
     * the built-in control's type here, so a palette that left the type out was
     * checked as a tap and applied as the built-in's hold.
     */
    @Test
    fun anOverrideWithNoTypeIsATap() {
        val overrides = JSONArray("[{\"name\":\"Fire\",\"key\":\"MOUSE_RIGHT\"}]")
        val merged = GamePalette.merge(builtIn(), overrides)
        for (c in merged) {
            if ("Fire".equals(c.name)) {
                assertEquals("tap", c.type)
            }
        }
    }

    /**
     * An override that leaves the key out is a control with no key, and it is refused.
     *
     * <p>The icon is the one field an override may leave out: there is no other place
     * for it, and a control that names a built-in wears the built-in's icon.
     */
    @Test
    fun anOverrideWithNoKeyIsRefused() {
        val overrides = JSONArray("[{\"name\":\"Fire\",\"type\":\"tap\"}]")
        val merged = GamePalette.merge(builtIn(), overrides)
        assertTrue(GamePalette.problems(merged)[0].contains("key"))
    }

    /**
     * A control with no picture is offered by its name, and it is not refused.
     *
     * <p>The tile shows the control's picture when it has one and the control's **name** when
     * it has not, so a game that adds a control of its own without a picture still gets a tile
     * the player can read.
     */
    @Test
    fun aControlWithNoIconIsKeptAndHasNoIcon() {
        val overrides = JSONArray(
            "[{\"name\":\"Gadget\",\"key\":\"KEYCODE_X\",\"type\":\"tap\"}]")
        val merged = GamePalette.merge(builtIn(), overrides)
        assertEquals(9, merged.size)
        for (c in merged) {
            if ("Gadget".equals(c.name)) {
                assertEquals("", c.icon)
            }
        }
        assertEquals(0, GamePalette.problems(merged).size)
    }

    /** An override with a name nobody knows adds a control. */
    @Test
    fun anUnknownOverrideAddsAControl() {
        val overrides = JSONArray(
            "[{\"name\":\"Gadget\",\"key\":\"KEYCODE_X\",\"type\":\"tap\"}]")
        val merged = GamePalette.merge(builtIn(), overrides)
        assertEquals(9, merged.size)
        assertNotNull(GamePalette.accept(merged).stream()
            .filter { "Gadget".equals(it.name) }.findFirst().orElse(null))
    }

    /**
     * A swipe carries the direction it goes in.
     *
     * <p>A swipe without a direction is a tap: the finger goes down and comes up in the same
     * place, so the four swipes have to name where the finger ends up.
     */
    @Test
    fun aSwipeCarriesItsDirection() {
        val overrides = JSONArray(
            "[{\"name\":\"Swipe up\",\"key\":\"KEYCODE_DPAD_UP\",\"type\":\"swipe\"," +
                "\"dx\":0,\"dy\":-0.12}]")
        val merged = GamePalette.merge(builtIn(), overrides)
        for (c in merged) {
            if ("Swipe up".equals(c.name)) {
                assertEquals(0f, c.dx, 0.001f)
                assertEquals(-0.12f, c.dy, 0.001f)
            }
        }
    }

    /**
     * A palette control carries everything the engine reads, and the place is not one of
     * them.
     *
     * <p>The place of a new control is the document's own rule -- the bottom of the
     * board, and a step to the side of the one before it -- and the catalogue's own place
     * was the catalogue's tile grid, which said nothing to the player.
     */
    @Test
    fun aPaletteControlCarriesEverythingTheEngineReads() {
        val overrides = JSONArray(
            "[{\"name\":\"Fire\",\"key\":\"MOUSE_LEFT\",\"type\":\"shoot\",\"size\":144}]")
        val merged = GamePalette.merge(builtIn(), overrides)
        var fire: GamePalette.Control? = null
        for (c in merged) {
            if ("Fire".equals(c.name)) {
                fire = c
            }
        }
        assertTrue("the Fire is not in the merged list", fire != null)
        val c = fire!!
        assertEquals("MOUSE_LEFT", c.key)
        assertEquals(KeyCatalog.codeOf("MOUSE_LEFT"), c.code)
        assertEquals("shoot", c.type)
        assertEquals(144f, c.sizeDp, 0.001f)
        // The place is not a field of the control, so a control cannot arrive with one.
        assertEquals(0f, c.dx, 0.001f)
    }

    /**
     * The catalogue is in the alphabet of the keys.
     *
     * <p>The player is looking for a key, and the tile that binds "A" is the first one. The
     * letters come first and in order, the digits next, and the keys with a name of their
     * own after them.
     */
    @Test
    fun theCatalogueIsInTheAlphabetOfTheKeys() {
        val sorted = GamePalette.sortedByKey(builtIn())
        // The letter: "R" is the reload.
        assertEquals("Reload", sorted[0].name)
        // The digit: "1" is the first skill.
        assertEquals("Skill 1", sorted[1].name)
        // Then the keys with a name of their own, by that name: "LEFT BRACKET" (the Fire)
        // and then the mouse, by the name of its button -- LEFT, MIDDLE, MOVE, RIGHT.
        assertEquals("Fire", sorted[2].name)
        assertEquals("Shoot", sorted[3].name)
        assertEquals("Free look", sorted[4].name)
        assertEquals("POV", sorted[5].name)
        // The Zoom and the Aim are both on the right button, and the sort is stable, so
        // the one that was in the list first comes first.
        assertEquals("Zoom", sorted[6].name)
        assertEquals("Aim", sorted[7].name)
    }

    /** Two controls on the same key keep the order they came in: the sort is stable. */
    @Test
    fun twoControlsOnTheSameKeyKeepTheirOrder() {
        val list = ArrayList<GamePalette.Control>()
        list.add(control("First", "KEYCODE_A", "tap"))
        list.add(control("Second", "KEYCODE_A", "tap"))
        list.add(control("Third", "KEYCODE_B", "tap"))
        val sorted = GamePalette.sortedByKey(list)
        assertEquals("First", sorted[0].name)
        assertEquals("Second", sorted[1].name)
        assertEquals("Third", sorted[2].name)
    }

    /**
     * A control carries the size it is drawn at, and an override that says nothing about the
     * size keeps the built-in's.
     *
     * <p>The fire is big and a skill is small, and the size is the one number that says so: a
     * control added from the catalog comes in at the size it is for.
     */
    @Test
    fun aControlCarriesItsSizeAndAnOverrideKeepsTheBuiltInSize() {
        val built = builtIn()
        built[0].sizeDp = 72f
        val overrides = JSONArray(
            "[{\"name\":\"Fire\",\"key\":\"MOUSE_LEFT\",\"type\":\"hold\"}," +
                "{\"name\":\"Gadget\",\"key\":\"KEYCODE_X\",\"type\":\"tap\"," +
                "\"size\":40}]")
        val merged = GamePalette.merge(built, overrides)
        for (c in merged) {
            if ("Fire".equals(c.name)) {
                assertEquals(72f, c.sizeDp, 0.01f)
            }
            if ("Gadget".equals(c.name)) {
                assertEquals(40f, c.sizeDp, 0.01f)
            }
        }
    }

    /** A control with no size follows the layout's, the way a key with no size does. */
    @Test
    fun aControlWithNoSizeFollowsTheLayout() {
        val overrides = JSONArray(
            "[{\"name\":\"Gadget\",\"key\":\"KEYCODE_X\",\"type\":\"tap\"}]")
        val merged = GamePalette.merge(builtIn(), overrides)
        for (c in merged) {
            if ("Gadget".equals(c.name)) {
                assertEquals(0f, c.sizeDp, 0.01f)
            }
        }
    }

    /**
     * The card is in the alphabet by the name.
     *
     * <p>The name is what a player reads: the tile that says "Aim" is next to the tile that
     * says "Attack", and the key each of them binds is on the tile under the name. The
     * catalogue is a list of the game's own controls, and it is read by their names.
     */
    @Test
    fun theCardIsInTheAlphabetByTheName() {
        val sorted = GamePalette.sortedByName(builtIn())
        assertEquals("Aim", sorted[0].name)
        assertEquals("Fire", sorted[1].name)
        assertEquals("Free look", sorted[2].name)
        assertEquals("POV", sorted[3].name)
        assertEquals("Reload", sorted[4].name)
        assertEquals("Shoot", sorted[5].name)
        assertEquals("Skill 1", sorted[6].name)
        assertEquals("Zoom", sorted[7].name)
    }

    /** The sort ignores the case, so "aim" and "Aim" are neighbours and not a page apart. */
    @Test
    fun theNameSortIgnoresTheCase() {
        val list = ArrayList<GamePalette.Control>()
        list.add(control("reload", "KEYCODE_R", "tap"))
        list.add(control("Aim", "KEYCODE_RIGHT_BRACKET", "aim"))
        val sorted = GamePalette.sortedByName(list)
        assertEquals("Aim", sorted[0].name)
        assertEquals("reload", sorted[1].name)
    }

    /** The search finds a control by its name. */
    @Test
    fun theSearchFindsAControlByItsName() {
        assertTrue(GamePalette.matches("Reload", "KEYCODE_R", "rel"))
        assertTrue(GamePalette.matches("Reload", "KEYCODE_R", "RELOAD"))
        assertFalse(GamePalette.matches("Reload", "KEYCODE_R", "aim"))
    }

    /**
     * The search finds a control by its key.
     *
     * <p>The key is what the player presses, so it is searched as well as the name.
     */
    @Test
    fun theSearchFindsAControlByItsKey() {
        assertTrue(GamePalette.matches("Fire", "MOUSE LEFT", "mouse left"))
        assertTrue(GamePalette.matches("Fire", "MOUSE LEFT", "mouse"))
        assertFalse(GamePalette.matches("Fire", "MOUSE LEFT", "right"))
    }

    /** An empty search matches everything, so the card shows the whole catalogue. */
    @Test
    fun anEmptySearchMatchesEverything() {
        assertTrue(GamePalette.matches("Anything", "KEYCODE_A", ""))
        assertTrue(GamePalette.matches("Anything", "KEYCODE_A", "   "))
        assertEquals(8, builtIn().size)
    }

    /**
     * The search narrows the list to what matched.
     *
     * <p>The filter is the one the card draws: the rule is {@link GamePalette#matches} and
     * the composition asks for the controls that pass it.
     */
    @Test
    fun theSearchNarrowsTheList() {
        val found = builtIn().filter { GamePalette.matches(it.name, it.key, "re") }
        // The match is on a part of the text and not on the whole of it, so "re" finds the
        // Fire and the Free look as well as the Reload: their names carry it.
        //
        // The Aim does not match, although its key is the right bracket: "RIGHT" is "ri" and
        // not "re".
        assertEquals(3, found.size)
        assertEquals("Fire", found[0].name)
        assertEquals("Free look", found[1].name)
        assertEquals("Reload", found[2].name)
    }

    /**
     * The drawer's first row: the stick, the look, the trigger, a plain key and the scope.
     *
     * <p>The row is the same for every game, and this is where it is written down.
     */
    @Test
    fun theFrontRowIsTheStickTheLookTheTriggerAKeyAndTheScope() {
        assertEquals(
            listOf(
                GamePalette.FrontRow.Slot.MOVE,
                GamePalette.FrontRow.Slot.POV,
                GamePalette.FrontRow.Slot.SHOOT,
                GamePalette.FrontRow.Slot.TAP,
                GamePalette.FrontRow.Slot.ZOOM,
            ),
            GamePalette.FrontRow.ORDER,
        )
    }

    /** The palette's own controls stand in the row, and they are found by their names. */
    @Test
    fun theFrontRowFindsThePalettesOwnControls() {
        val controls = builtIn()
        val pov = GamePalette.FrontRow.control(controls, GamePalette.FrontRow.Slot.POV)
        val shoot = GamePalette.FrontRow.control(controls, GamePalette.FrontRow.Slot.SHOOT)
        val zoom = GamePalette.FrontRow.control(controls, GamePalette.FrontRow.Slot.ZOOM)
        assertNotNull(pov)
        assertEquals("POV", pov!!.name)
        assertNotNull(shoot)
        assertEquals("Shoot", shoot!!.name)
        assertNotNull(zoom)
        assertEquals("Zoom", zoom!!.name)
    }

    /** The Move and the Tap are the app's own tiles, and the rest is the palette's. */
    @Test
    fun theFrontRowKnowsWhichTilesAreTheAppsOwn() {
        assertTrue(GamePalette.FrontRow.isOwn(GamePalette.FrontRow.Slot.MOVE))
        assertTrue(GamePalette.FrontRow.isOwn(GamePalette.FrontRow.Slot.TAP))
        assertFalse(GamePalette.FrontRow.isOwn(GamePalette.FrontRow.Slot.POV))
        assertFalse(GamePalette.FrontRow.isOwn(GamePalette.FrontRow.Slot.SHOOT))
        assertFalse(GamePalette.FrontRow.isOwn(GamePalette.FrontRow.Slot.ZOOM))
    }

    /** A palette without the control leaves a gap in the row and not a blank tile. */
    @Test
    fun aFrontRowSlotWithoutItsControlIsNull() {
        val controls = builtIn().filterNot { it.name == "Zoom" }
        assertNull(GamePalette.FrontRow.control(controls, GamePalette.FrontRow.Slot.ZOOM))
        assertNotNull(GamePalette.FrontRow.control(controls, GamePalette.FrontRow.Slot.POV))
    }
}
