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
 * Java's {@code String.split}: the trailing empty strings are dropped, and a string the
 * pattern does not match is one piece.
 *
 * <p>Kotlin's split keeps the trailing empty strings, so the two are not the same call,
 * and the difference shows in a test that counts the pieces of a record.
 */
private fun javaSplit(text: String, pattern: String): List<String> {
    val parts = Regex(pattern).split(text)
    if (parts.size == 1 && parts[0].isEmpty()) {
        return listOf("")     // the empty string has no match, so it is one empty piece
    }
    return parts.dropLastWhile { it.isEmpty() }
}

/**
 * The layout format, which is the contract with the native engine.
 *
 * <p>The engine reads the layout as a flat list of numbers and rejects the whole layout if
 * anything about it is off. These tests are the app's side of that contract: the count, the
 * field order, and the type numbers.
 */
class MapDocumentTest {

    /** A binding on W, at the middle of the screen. */
    private fun binding(code: Int, type: String, x: Float, y: Float): MapDocument.Binding {
        val b = MapDocument.Binding()
        b.key = "KEYCODE_W"
        b.code = code
        b.type = type
        b.x = x
        b.y = y
        return b
    }

    /** A binding on a named key, with the code the engine uses for it. */
    private fun binding(key: String, code: Int, type: String): MapDocument.Binding {
        val b = MapDocument.Binding()
        b.key = key
        b.code = code
        b.type = type
        return b
    }

    /**
     * A control with no name takes the name of its kind.
     *
     * <p>A layout that came from a converter carries no names at all, and the board then
     * showed the key where the control is: "MOUSE_RIGHT" and "MOUSE_LEFT" side by side, with
     * nothing to say which is the aim and which is the shoot.
     */
    @Test
    fun aControlWithNoNameTakesTheNameOfItsKind() {
        val json = "{\"bindings\":[" +
            "{\"key\":\"MOUSE_RIGHT\",\"type\":\"aim\"}," +
            "{\"key\":\"MOUSE_LEFT\",\"type\":\"shoot\"}," +
            "{\"key\":\"MOUSE_MOVE\",\"type\":\"pov\"}," +
            "{\"key\":\"KEYCODE_W\",\"type\":\"joystick\"}]}"

        val document = MapDocument.parse(json)
        assertEquals("Aim", document.bindings[0].name)
        assertEquals("Shoot", document.bindings[1].name)
        assertEquals("POV", document.bindings[2].name)
        assertEquals("Move", document.bindings[3].name)
    }

    /**
     * A name that is one of the palette's kind names follows the kind.
     *
     * <p>The control was made from the Shoot tile and then turned into a POV, and the board
     * said "Shoot" over the POV -- so the player had no POV on the board and no way to tell
     * which control was the look.
     */
    @Test
    fun aKindNameFollowsTheKind() {
        val json = "{\"bindings\":[" +
            "{\"key\":\"KEYCODE_LEFT_BRACKET\",\"name\":\"Shoot\",\"type\":\"pov\"}," +
            "{\"key\":\"KEYCODE_RIGHT_BRACKET\",\"name\":\"Aim\",\"type\":\"aim\"}]}"

        val document = MapDocument.parse(json)
        assertEquals("POV", document.bindings[0].name)
        assertEquals("Aim", document.bindings[1].name)
    }

    /**
     * A name that is not one of the palette's kind names is the player's own, and it is
     * left alone.
     */
    @Test
    fun aNameThatIsNotAKindNameIsLeftAlone() {
        val json = "{\"bindings\":[" +
            "{\"key\":\"KEYCODE_S\",\"name\":\"Shop\",\"type\":\"joystick\"}]}"

        val document = MapDocument.parse(json)
        assertEquals("Shop", document.bindings[0].name)
    }

    /**
     * The name follows the kind when the player picks a new kind.
     *
     * <p>The same rule at the moment it happens, so the board says what the control is now
     * and not what it was.
     */
    @Test
    fun theNameFollowsTheKindWhenTheKindChanges() {
        val b = MapDocument.Binding()
        b.key = "KEYCODE_LEFT_BRACKET"
        b.code = KeyCatalog.codeOf("KEYCODE_LEFT_BRACKET")
        b.type = "shoot"
        b.name = "Shoot"
        b.type = "pov"
        assertEquals("POV", b.name)
    }

    /**
     * A swipe with no direction in the file gets the default direction.
     *
     * <p>The palette's own tiles and the editor's type picker both give a swipe its
     * direction, and a file that carries none would otherwise come back as a tap: the
     * control does something else entirely when the layout is loaded.
     */
    @Test
    fun aSwipeWithNoDirectionGetsTheDefault() {
        val json = "{\"bindings\":[" +
            "{\"key\":\"KEYCODE_DPAD_UP\",\"name\":\"Swipe up\",\"type\":\"swipe\"}]}"

        val document = MapDocument.parse(json)
        assertEquals(MapDocument.DEFAULT_SWIPE_DY, document.bindings[0].dy)
    }

    /**
     * A swipe that carries its own direction keeps it.
     */
    @Test
    fun aSwipeWithItsOwnDirectionKeepsIt() {
        val json = "{\"bindings\":[" +
            "{\"key\":\"KEYCODE_DPAD_UP\",\"name\":\"Swipe up\",\"type\":\"swipe\"," +
            "\"dy\":-0.3}]}"

        val document = MapDocument.parse(json)
        assertEquals(-0.3f, document.bindings[0].dy)
    }

    /**
     * The count has to be the number of records that follow it.
     *
     * <p>This is the bug that made the mapper look broken: a binding the engine does not
     * know was skipped when the records were written, but it was still counted, so the
     * engine read one record too few and refused the whole layout.
     */
    @Test
    fun theCountIsTheNumberOfRecordsThatFollow() {
        val document = MapDocument()
        document.bindings.add(binding(51, "tap", 0.5f, 0.5f))
        val unknown = binding(0, "tap", 0.5f, 0.5f)
        unknown.key = "NOT_A_KEY"
        document.bindings.add(unknown)
        document.bindings.add(binding(52, "tap", 0.5f, 0.5f))

        val spec = document.toSpec()
        val lines = javaSplit(spec, "\n")
        assertEquals("AOPCKEYMAP6 2 0", lines[0])
        assertEquals(3, lines.size) // the header and two records
    }

    /**
     * A stick's keys are in one place.
     *
     * <p>The four keys of a stick are one control: the overlay draws the stick as one disc,
     * at the place of the first of its keys, and the engine puts the finger at the middle of
     * them. A stick whose keys are in two places is drawn in one place and injected in
     * another -- and the player aims at a disc that is not where the finger goes.
     *
     * <p>An older build of the editor moved one key of a stick and not the others, and the
     * map it wrote down has been like that ever since.
     */
    @Test
    fun aSticksKeysArePutInOnePlace() {
        val json = "{\"bindings\":[" +
            "{\"key\":\"KEYCODE_W\",\"type\":\"joystick\",\"stick\":0," +
            "\"x\":0.134,\"y\":0.78}," +
            "{\"key\":\"KEYCODE_S\",\"type\":\"joystick\",\"stick\":0," +
            "\"x\":0.111,\"y\":0.964}," +
            "{\"key\":\"KEYCODE_A\",\"type\":\"joystick\",\"stick\":0," +
            "\"x\":0.111,\"y\":0.964}]}"

        val document = MapDocument.parse(json)
        assertEquals(3, document.bindings.size)
        // The disc does not move: the keys go where the first of them is.
        assertEquals(0.134f, document.bindings[0].x, 0.0001f)
        assertEquals(0.78f, document.bindings[0].y, 0.0001f)
        assertEquals(0.134f, document.bindings[1].x, 0.0001f)
        assertEquals(0.78f, document.bindings[1].y, 0.0001f)
        assertEquals(0.134f, document.bindings[2].x, 0.0001f)
        assertEquals(0.78f, document.bindings[2].y, 0.0001f)
    }

    /** A stick that is already in one place is not touched. */
    @Test
    fun aStickThatIsInOnePlaceStaysThere() {
        val json = "{\"bindings\":[" +
            "{\"key\":\"KEYCODE_W\",\"type\":\"joystick\",\"stick\":0," +
            "\"x\":0.108,\"y\":0.796}," +
            "{\"key\":\"KEYCODE_S\",\"type\":\"joystick\",\"stick\":0," +
            "\"x\":0.108,\"y\":0.796}]}"

        val document = MapDocument.parse(json)
        assertEquals(0.108f, document.bindings[1].x, 0.0001f)
        assertEquals(0.796f, document.bindings[1].y, 0.0001f)
    }

    /**
     * A stick's keys are one size as well as one place.
     *
     * <p>The engine takes the stick's throw from one of its keys, so a key that was resized
     * on its own -- or that never carried a size of its own, and so followed the layout's --
     * gave the stick a touch that reached a different distance for each of its four
     * directions. A touch that lands outside the game's own widget is a direction the game
     * never sees, and a direction the game never sees is a stick that stays where it was.
     */
    @Test
    fun aSticksKeysAreSizedTogether() {
        val json = "{\"keySize\":100,\"bindings\":[" +
            "{\"key\":\"KEYCODE_W\",\"type\":\"joystick\",\"stick\":0,\"size\":192," +
            "\"x\":0.108,\"y\":0.796}," +
            "{\"key\":\"KEYCODE_S\",\"type\":\"joystick\",\"stick\":0,\"size\":192," +
            "\"x\":0.108,\"y\":0.796}," +
            "{\"key\":\"KEYCODE_A\",\"type\":\"joystick\",\"stick\":0,\"size\":192," +
            "\"x\":0.108,\"y\":0.796}," +
            "{\"key\":\"KEYCODE_D\",\"type\":\"joystick\",\"stick\":0," +
            "\"x\":0.108,\"y\":0.796}]}"

        val document = MapDocument.parse(json)
        assertEquals(4, document.bindings.size)
        // The odd one out follows the stick and not the layout.
        assertEquals(192f, document.bindings[3].sizeDp, 0.0001f)
        assertEquals(
                document.sizeFor(document.bindings[0]),
                document.sizeFor(document.bindings[3]),
                0.0001f)
    }

    /**
     * The head of a stick carries the stick's size as well.
     *
     * <p>The head is the key the stick is drawn as and the key the engine takes the throw
     * from, so its size is the stick's size. It used to be left out of the alignment, and
     * the four keys drifted apart the moment the layout's size changed: the head followed
     * the slider and the other three kept the number they were written with.
     */
    @Test
    fun aSticksHeadCarriesTheSticksSize() {
        val json = "{\"keySize\":100,\"bindings\":[" +
            "{\"key\":\"KEYCODE_W\",\"type\":\"joystick\",\"stick\":0,\"x\":0.108,\"y\":0.796}," +
            "{\"key\":\"KEYCODE_S\",\"type\":\"joystick\",\"stick\":0,\"size\":192," +
            "\"x\":0.108,\"y\":0.796}," +
            "{\"key\":\"KEYCODE_A\",\"type\":\"joystick\",\"stick\":0,\"size\":192," +
            "\"x\":0.108,\"y\":0.796}," +
            "{\"key\":\"KEYCODE_D\",\"type\":\"joystick\",\"stick\":0,\"size\":192," +
            "\"x\":0.108,\"y\":0.796}]}"

        val document = MapDocument.parse(json)
        assertEquals(4, document.bindings.size)
        // The head's size is the stick's size, and the head had none of its own: it is the
        // layout's size, and every one of the four keys carries that number now.
        for (b in document.bindings) {
            assertEquals(100f, b.sizeDp, 0.0001f)
        }
    }

    /**
     * The layout's size slider does not move a stick.
     *
     * <p>The slider is the size of a key, and a stick's throw is not a key's size: the
     * stick keeps the radius it is drawn and injected at, and its four keys keep the one
     * number they were written with.
     */
    @Test
    fun theLayoutsSizeDoesNotMoveTheStick() {
        val json = "{\"keySize\":100,\"bindings\":[" +
            "{\"key\":\"KEYCODE_W\",\"type\":\"joystick\",\"stick\":0,\"x\":0.108,\"y\":0.796}," +
            "{\"key\":\"KEYCODE_S\",\"type\":\"joystick\",\"stick\":0,\"x\":0.108,\"y\":0.796}," +
            "{\"key\":\"KEYCODE_A\",\"type\":\"joystick\",\"stick\":0,\"x\":0.108,\"y\":0.796}," +
            "{\"key\":\"KEYCODE_D\",\"type\":\"joystick\",\"stick\":0,\"x\":0.108,\"y\":0.796}]}"

        val document = MapDocument.parse(json)
        document.keySizeDp = 140f
        for (b in document.bindings) {
            assertEquals(100f, document.sizeFor(b), 0.0001f)
        }

        // And it is still one number after a save and a load.
        val read = MapDocument.parse(document.toJson())
        for (b in read.bindings) {
            assertEquals(100f, b.sizeDp, 0.0001f)
        }
    }

    /**
     * A stick the player resized keeps its own size.
     *
     * <p>The head is the key the stick is drawn as, so a size on the head is the stick's
     * size, and the other three keys follow it.
     */
    @Test
    fun aResizedStickKeepsItsOwnSize() {
        val json = "{\"keySize\":100,\"bindings\":[" +
            "{\"key\":\"KEYCODE_W\",\"type\":\"joystick\",\"stick\":0,\"size\":192," +
            "\"x\":0.108,\"y\":0.796}," +
            "{\"key\":\"KEYCODE_S\",\"type\":\"joystick\",\"stick\":0,\"x\":0.108,\"y\":0.796}," +
            "{\"key\":\"KEYCODE_A\",\"type\":\"joystick\",\"stick\":0,\"x\":0.108,\"y\":0.796}," +
            "{\"key\":\"KEYCODE_D\",\"type\":\"joystick\",\"stick\":0,\"x\":0.108,\"y\":0.796}]}"

        val document = MapDocument.parse(json)
        for (b in document.bindings) {
            assertEquals(192f, b.sizeDp, 0.0001f)
        }
    }

    /**
     * A new Tap takes a key nothing else in the layout uses.
     *
     * <p>The engine fires every binding a keycode owns, so a Tap that took a key another
     * control already has would answer to the same press as that control.
     */
    @Test
    fun aNewTapTakesAKeyNothingElseUses() {
        val document = MapDocument()
        assertEquals(MapDocument.TAP_KEY_CANDIDATES[0], MapDocument.freeTapKey(document))

        // A control already on the first candidate: the next one is taken.
        val taken = MapDocument.Binding()
        taken.key = MapDocument.TAP_KEY_CANDIDATES[0]
        document.bindings.add(taken)
        assertEquals(MapDocument.TAP_KEY_CANDIDATES[1], MapDocument.freeTapKey(document))
    }

    /** Every record has nineteen numbers in the order the engine reads them. */
    @Test
    fun everyRecordHasNineteenNumbers() {
        val document = MapDocument()
        document.bindings.add(binding(51, "joystick", 0.25f, 0.75f))
        val lines = javaSplit(document.toSpec(), "\n")
        assertEquals(2, lines.size)
        val fields = javaSplit(lines[1], " ")
        assertEquals(19, fields.size)
        assertEquals("51", fields[0]) // the code
        assertEquals("4", fields[1]) // joystick
        assertEquals("0.25", fields[2]) // x
        assertEquals("0.75", fields[3]) // y
        assertEquals("0", fields[11]) // no modifier
        assertEquals("0", fields[12]) // no script: the macro engine does not exist yet
        assertEquals("0", fields[13]) // no parameter block
        assertEquals("1", fields[14]) // the control id
        // And the pan area's four edges: the anchor at 0.25 plus or minus 0.2 across, and
        // 0.75 plus or minus 0.4 up.
        assertEquals("0.05", fields[15]) // the area's left edge
        assertEquals("0.35", fields[16]) // the area's top edge
        assertEquals("0.45", fields[17]) // the area's right edge
        assertEquals("1", fields[18]) // the area's bottom edge, on the screen
    }

    /**
     * The recoil is a type of its own, and its rate is the binding's own number.
     *
     * <p>The recoil is Panda's own: while the key is held, the view is pulled down, and
     * the rate says how fast. The rate rides in the binding's own dx field, which is the
     * field that already says what a control does for the stick and the swipe, and it
     * belongs to the recoil alone.
     */
    @Test
    fun theRecoilIsATypeAndItsRateIsItsOwnNumber() {
        assertEquals(13, MapDocument.typeCode(MapDocument.TYPE_RECOIL))

        val b = binding("MOUSE_LEFT", KeyCatalog.codeOf("MOUSE_LEFT"), MapDocument.TYPE_RECOIL)
        b.dx = 0.12f
        assertEquals(0.12f, MapDocument.recoilRate(b), 0.0001f)

        // And the rate belongs to the recoil alone: a tap has no rate.
        b.type = "tap"
        assertEquals(0f, MapDocument.recoilRate(b), 0.0001f)
    }

    /**
     * The rate reaches the engine and survives the file.
     *
     * <p>A rate the sheet writes and the record does not carry is a setting that does
     * nothing, and a rate the record carries and the file does not is a setting that
     * works until the layout is saved.
     */
    @Test
    fun theRecoilsRateIsInTheRecordAndInTheFile() {
        val document = MapDocument()
        val b = binding("MOUSE_LEFT", KeyCatalog.codeOf("MOUSE_LEFT"), MapDocument.TYPE_RECOIL)
        b.dx = 0.12f
        document.bindings.add(b)

        val specLines = javaSplit(document.toSpec(), "\n")
        assertEquals(2, specLines.size)
        val fields = javaSplit(specLines[1], " ")
        assertEquals("13", fields[1]) // the recoil's own type number
        assertEquals("0.12", fields[5]) // and its rate, in the record's own dx slot

        val read = MapDocument.parse(document.toJson())
        assertEquals(1, read.bindings.size)
        assertEquals(MapDocument.TYPE_RECOIL, read.bindings[0].type)
        assertEquals(0.12f, read.bindings[0].dx, 0.0001f)
    }

    /**
     * A control that becomes a recoil does not keep the swipe's own travel.
     *
     * <p>The rate and the travel live in the same field, and they are different numbers:
     * a swipe's travel is a fraction of the screen and a recoil's rate is a fraction of the
     * screen a second. A swipe that became a recoil and kept its travel would pull the
     * view at the swipe's own direction, and a pull of that size is a flick, not a recoil.
     */
    @Test
    fun aControlThatBecomesARecoilGetsTheDefaultRate() {
        val b = binding(51, "swipe", 0.5f, 0.5f)
        b.dx = 0f
        b.dy = MapDocument.DEFAULT_SWIPE_DY // the swipe's travel

        b.type = MapDocument.TYPE_RECOIL
        assertEquals(MapDocument.DEFAULT_RECOIL_RATE, b.dx, 0.0001f)
        assertEquals(0f, b.dy, 0.0001f)

        // And a control that stops being a recoil does not keep the rate: the rate was
        // never a direction.
        b.type = "tap"
        assertEquals(0f, b.dx, 0.0001f)
    }

    /**
     * A recoil in a file with no rate of its own gets the default rate.
     *
     * <p>A file that says nothing about the rate leaves it at zero, and a recoil that
     * pulls at zero does nothing at all -- a control the player made and the game never
     * feels.
     */
    @Test
    fun aRecoilInTheFileWithNoRateGetsTheDefaultRate() {
        val json = "{\"bindings\":[" +
            "{\"key\":\"MOUSE_LEFT\",\"type\":\"recoil\",\"x\":0.5,\"y\":0.5}]}"

        val document = MapDocument.parse(json)
        assertEquals(1, document.bindings.size)
        assertEquals(MapDocument.TYPE_RECOIL, document.bindings[0].type)
        assertEquals(MapDocument.DEFAULT_RECOIL_RATE, document.bindings[0].dx, 0.0001f)
    }

    /**
     * Picking the type a control already has keeps the control as it was.
     *
     * <p>The editor's type picker assigns the type it is given, so a player who opens the
     * sheet and picks the type the control already has has changed nothing. An Order that
     * lost its points, a Multiply that lost its count and a control that lost its interval
     * would all be a change the player never asked for.
     */
    @Test
    fun pickingTheSameTypeAgainKeepsTheControlAsItWas() {
        val b = MapDocument.Binding()
        b.type = "order"
        b.points = listOf(MapDocument.OrderPoint(0.1f, 0.2f, 500))
        b.ms = 250
        b.count = 7

        b.type = "order"
        assertEquals(1, b.points.size)
        assertEquals(500, b.points[0].ms)
        assertEquals(250, b.ms)
        assertEquals(7, b.count)
    }

    /**
     * A control that becomes a precise aim has no numbers of its own.
     *
     * <p>Half speed is the whole of what a precise aim does: it has no throw and no
     * travel, so a swipe that becomes one does not carry the swipe's travel into it.
     */
    @Test
    fun aControlThatBecomesAPreciseAimHasNoNumbers() {
        val b = binding(51, "swipe", 0.5f, 0.5f)
        b.dx = 0f
        b.dy = MapDocument.DEFAULT_SWIPE_DY // the swipe's travel

        b.type = MapDocument.TYPE_PRECISION
        assertEquals(0f, b.dx, 0.0001f)
        assertEquals(0f, b.dy, 0.0001f)
    }

    /**
     * A precise aim in a file carries no numbers either.
     *
     * <p>The file's dx is the stick's throw and the swipe's travel, and it is not one
     * here: a file that carries one for a precise aim carries a number the control
     * does not read.
     */
    @Test
    fun aPreciseAimInTheFileHasNoNumbers() {
        val json = "{\"bindings\":[" +
            "{\"key\":\"MOUSE_MIDDLE\",\"type\":\"precision\",\"x\":0.5,\"y\":0.5," +
            "\"dx\":0.5,\"dy\":-1}]}"

        val document = MapDocument.parse(json)
        assertEquals(1, document.bindings.size)
        assertEquals(MapDocument.TYPE_PRECISION, document.bindings[0].type)
        assertEquals(0f, document.bindings[0].dx, 0.0001f)
        assertEquals(0f, document.bindings[0].dy, 0.0001f)
    }

    /**
     * A recoil keeps the rate the player set when the type is picked again.
     *
     * <p>Picking the same type is not a change of kind, so the rate the player typed is
     * still the rate the control has.
     */
    @Test
    fun aRecoilKeepsItsRateWhenTheTypeIsPickedAgain() {
        val b = binding(51, MapDocument.TYPE_RECOIL, 0.5f, 0.5f)
        b.dx = 0.2f

        b.type = MapDocument.TYPE_RECOIL
        assertEquals(0.2f, b.dx, 0.0001f)
    }

    /**
     * The interval reaches the record.
     *
     * <p>The control's sheet writes the interval on the binding, and the engine reads it as
     * the eighth number of the record: the gap between a rapid repeat, or the length of a
     * swipe. A number the sheet writes and the record does not carry is a setting that
     * does nothing, and this is where that would be caught.
     */
    @Test
    fun theIntervalIsInTheRecord() {
        val document = MapDocument()
        val b = binding(51, "rapid", 0.5f, 0.5f)
        b.ms = 250
        document.bindings.add(b)
        val lines = javaSplit(document.toSpec(), "\n")
        assertEquals(2, lines.size)
        val fields = javaSplit(lines[1], " ")
        assertEquals(19, fields.size)
        assertEquals("250", fields[8]) // the interval
    }

    /**
     * The default interval is the engine's own, and the file does not carry it.
     *
     * <p>The engine's default is 60 ms, so a layout that says nothing says 60: the number
     * is only in the **file** when the player changed it, and a file that carried 60 in
     * every binding would be a file that changed every time it was written.
     */
    @Test
    fun theDefaultIntervalIsTheEnginesOwn() {
        val document = MapDocument()
        document.bindings.add(binding(51, "rapid", 0.5f, 0.5f))
        val lines = javaSplit(document.toSpec(), "\n")
        val fields = javaSplit(lines[1], " ")
        assertEquals("60", fields[8]) // the default, which is the engine's own
        assertFalse(document.toJson().contains("\"ms\"")) // and the file does not say it
    }

    /**
     * A tap's length is the engine's own tap length, and it is in the record.
     *
     * <p>The engine used a fixed 40 ms and the record has carried the interval for every
     * binding since the start; the tap reads it now. A tap that says nothing says 40, and
     * a file that carried "40" in every tap would be a file that changed every time it was
     * written.
     */
    @Test
    fun aTapsLengthIsItsOwn() {
        val document = MapDocument()
        document.bindings.add(binding(51, "tap", 0.5f, 0.5f))
        val lines = javaSplit(document.toSpec(), "\n")
        val fields = javaSplit(lines[1], " ")
        assertEquals("40", fields[8]) // the tap's own length
        assertFalse(document.toJson().contains("\"ms\"")) // and the file does not say it
    }

    /** A tap with a length of its own says it, in the file and in the record. */
    @Test
    fun aTapWithItsOwnLengthSaysIt() {
        val document = MapDocument()
        val b = binding(51, "tap", 0.5f, 0.5f)
        b.ms = 120
        document.bindings.add(b)
        assertTrue(document.toJson().contains("\"ms\":120"))

        val lines = javaSplit(document.toSpec(), "\n")
        val fields = javaSplit(lines[1], " ")
        assertEquals("120", fields[8]) // and the record carries it
    }

    /**
     * A control that changes its kind gets the default of the kind it now is.
     *
     * <p>A tap's length and a rapid's gap are the same field with two meanings, and their
     * defaults are different.
     */
    @Test
    fun aControlThatChangesItsKindGetsItsOwnDefault() {
        val document = MapDocument()
        val b = binding(51, "rapid", 0.5f, 0.5f)
        assertEquals(60, b.ms) // a rapid's gap
        b.type = "tap"
        assertEquals(40, b.ms) // a tap's length
        b.type = "hold"
        assertEquals(60, b.ms) // and a hold has no length of its own
        b.type = "multiply"
        assertEquals(60, b.ms) // and a multiply repeats every 60 ms
        assertEquals(3, b.count) // and it taps three times
    }

    /**
     * The type numbers are the engine's, in the engine's order.     *
     * <p>{@code BindingType} in GameKeyMapper.cpp is tap, hold, toggle, rapid, joystick,
     * aim, swipe, pov, shoot, lock, zoom -- and the ninth is the free look, which the
     * engine still calls the lock. The Multiply is the eleventh, after the zoom, the
     * Order is the twelfth, the recoil is the thirteenth -- the type that pulls the
     * view down while its key is held -- and the precise aim is the fourteenth, the
     * newest one, the type that halves the look while its key is held. If the two
     * orders drift apart, every binding becomes the wrong action.
     */
    @Test
    fun theTypeNumbersAreTheEnginesOrder() {
        val expected = arrayOf(
            "tap", "hold", "toggle", "rapid", "joystick", "aim", "swipe", "pov", "shoot",
            "free look", "zoom", "multiply", "order", "recoil", "precision",
            "analog stick",
        )
        assertEquals(expected.size, MapDocument.TYPES.size)
        for (i in expected.indices) {
            assertEquals(expected[i], MapDocument.TYPES[i])
        }
    }

    /**
     * A gamepad axis has no keycode, and the engine packs it into a number of its own.
     *
     * <p>Without the packing the whole gamepad profile is dead: every axis binding would be
     * read as "no key" and dropped.
     */
    @Test
    fun aGamepadAxisKeepsItsNumber() {
        assertEquals(-1000, KeyCatalog.codeOf("AXIS_X+"))
        assertEquals(-1001, KeyCatalog.codeOf("AXIS_X-"))
        assertEquals(-1002, KeyCatalog.codeOf("AXIS_Y+"))
        assertEquals(-1036, KeyCatalog.codeOf("AXIS_RTRIGGER+"))
    }

    /** A modifier is written as the keycode of the modifier key. */
    @Test
    fun aModifierIsWrittenAsItsKeycode() {
        val document = MapDocument()
        val b = binding(51, "tap", 0.5f, 0.5f)
        b.modifier = "KEYCODE_SHIFT_LEFT"
        document.bindings.add(b)
        val fields = javaSplit(javaSplit(document.toSpec(), "\n")[1], " ")
        assertEquals("59", fields[11]) // KEYCODE_SHIFT_LEFT
    }

    /**
     * A modifier the engine cannot gate is written as no modifier at all.
     *
     * <p>The engine reads the modifier as a meta-state bit, and only shift, ctrl, alt and
     * meta have one. A modifier it does not name is treated as "no modifier", so writing it
     * would turn "caps lock + X" into "X" and the binding would fire whatever was held.
     */
    @Test
    fun aModifierTheEngineCannotGateIsWrittenAsNone() {
        val document = MapDocument()
        val b = binding(51, "tap", 0.5f, 0.5f)
        b.modifier = "KEYCODE_CAPS_LOCK"
        document.bindings.add(b)
        val fields = javaSplit(javaSplit(document.toSpec(), "\n")[1], " ")
        assertEquals("0", fields[11])
    }

    /** The keys that can be a modifier are the eight the engine can gate. */
    @Test
    fun onlyTheGateableModifiersAreOffered() {
        val modifiers = KeyCatalog.modifiers()
        assertEquals(8, modifiers.size)
        assertTrue(modifiers.contains("KEYCODE_CTRL_LEFT"))
        assertFalse(modifiers.contains("KEYCODE_CAPS_LOCK"))
    }

    /**
     * HOME and BACK are dropped when the document is read.
     *
     * <p>They are the only ways out of a game, and the engine's parser drops both, so a
     * binding on one of them would be a button on the screen that does nothing.
     */
    @Test
    fun theWayOutOfTheGameIsDropped() {
        val document = MapDocument.parse(
            "{\"bindings\":[{\"key\":\"KEYCODE_HOME\",\"x\":0.5,\"y\":0.5}," +
                "{\"key\":\"KEYCODE_BACK\",\"x\":0.5,\"y\":0.5}]}")
        assertTrue(document.bindings.isEmpty())
    }

    /**
     * A key in two places is two records with the same code.
     *
     * <p>The engine keeps every binding a code owns and fires all of them, so one press puts a
     * finger on both places. That is how "add another position" works.
     */
    @Test
    fun theSameKeyInTwoPlacesIsTwoRecords() {
        val document = MapDocument()
        document.bindings.add(binding(51, "tap", 0.5f, 0.5f))
        document.bindings.add(binding(51, "tap", 0.6f, 0.6f))
        val lines = javaSplit(document.toSpec(), "\n")
        assertEquals("AOPCKEYMAP6 2 0", lines[0])
        assertEquals(3, lines.size)
        assertTrue(lines[1].startsWith("51 "))
        assertTrue(lines[2].startsWith("51 "))
    }

    /** A key the engine does not know is dropped when the document is read. */
    @Test
    fun anUnknownKeyIsDropped() {
        val document = MapDocument.parse(
            "{\"bindings\":[{\"key\":\"NOT_A_KEY\",\"x\":0.5,\"y\":0.5}]}")
        assertTrue(document.bindings.isEmpty())
    }

    /** A known key is kept, with the code the engine uses for it. */
    @Test
    fun aKnownKeyKeepsItsCode() {
        val document = MapDocument.parse(
            "{\"bindings\":[{\"key\":\"KEYCODE_W\",\"x\":0.5,\"y\":0.5}]}")
        assertEquals(1, document.bindings.size)
        assertEquals(51, document.bindings[0].code) // KEYCODE_W
    }

    /** The document still round-trips through JSON, which is what the files on disk hold. */
    @Test
    fun theDocumentRoundTripsThroughJson() {
        val document = MapDocument()
        document.bindings.add(binding(51, "tap", 0.25f, 0.75f))
        val again = MapDocument.parse(document.toJson())
        assertEquals(1, again.bindings.size)
        assertEquals(51, again.bindings[0].code)
        assertEquals(0.25f, again.bindings[0].x, 0.001f)
    }

    /** An empty layout is a valid layout, not an error. */
    @Test
    fun anEmptyLayoutIsValid() {
        val document = MapDocument()
        assertEquals("AOPCKEYMAP6 0 0", document.toSpec().trim())
        assertFalse(document.toJson().isEmpty())
    }

    /**
     * The sensitivity follows the engine's own precedence: a POV, else a free look, else an
     * aim.
     *
     * <p>The free look is a look of its own, so a layout with only a free look still looks
     * around.
     */
    @Test
    fun theSensitivityFollowsPovThenLockThenAim() {
        val document = MapDocument()
        document.bindings.add(binding(-6, "aim", 0.5f, 0.5f))
        assertEquals(1, document.sensitivityTargets().size)

        val lock = binding(-5, "free look", 0.5f, 0.5f)
        document.bindings.add(lock)
        assertEquals(1, document.sensitivityTargets().size)
        assertEquals("free look", document.sensitivityTargets()[0].type)

        val pov = binding(-4, "pov", 0.5f, 0.5f)
        document.bindings.add(pov)
        assertEquals(1, document.sensitivityTargets().size)
        assertEquals("pov", document.sensitivityTargets()[0].type)
    }

    /** A layout with no mouse binding has no sensitivity target -- and the panel says so. */
    @Test
    fun aLayoutWithNoMouseBindingHasNoSensitivityTarget() {
        val document = MapDocument()
        document.bindings.add(binding(51, "tap", 0.5f, 0.5f))
        assertEquals(0, document.sensitivityTargets().size)
    }

    /**
     * The system sensitivity is one multiplier over both axes, and it is folded into the
     * record at write time, so the two axis values stay as the user set them.
     */
    @Test
    fun theSystemSensitivityIsFoldedIntoTheRecord() {
        val document = MapDocument()
        val pov = binding(-4, "pov", 0.5f, 0.5f)
        pov.sensX = 2f
        pov.sensY = 3f
        pov.sensSystem = 0.5f
        document.bindings.add(pov)
        val fields = javaSplit(javaSplit(document.toSpec(), "\n")[1], " ")
        assertEquals("1", fields[7])   // sensX, 2 * 0.5
        assertEquals("1.5", fields[10]) // sensY, 3 * 0.5
    }

    // -------------------------------------------------------------------------------------
    // The mouse model: the look, the lock and the zoom
    // -------------------------------------------------------------------------------------

    /**
     * The free look is the middle mouse button, whatever the layout said.
     *
     * <p>A free look on any other key is one the middle button cannot reach, and the middle
     * button is the free look.
     */
    @Test
    fun theLockIsTheMiddleMouseButton() {
        // The file says "lock": that is the name the type had when the free look was a
        // toggle, and it is read as the free look it is now.
        val document = MapDocument.parse(
            "{\"bindings\":[{\"key\":\"KEYCODE_Q\",\"type\":\"lock\",\"x\":0.5,\"y\":0.5}]}")
        assertEquals(1, document.bindings.size)
        assertEquals("free look", document.bindings[0].type)
        assertEquals("MOUSE_MIDDLE", document.bindings[0].key)
        assertEquals(-5, document.bindings[0].code)
        assertTrue(javaSplit(document.toSpec(), "\n")[1].startsWith("-5 9 "))
    }

    /**
     * A layout with a POV gets the free look, whether the player put one on the board or not.
     *
     * <p>The free look is the POV's own property: a layout that made the player add a control
     * first was how the look went missing in the first place.
     */
    @Test
    fun theLookBringsTheLockWithIt() {
        val document = MapDocument.parse(
            "{\"bindings\":[{\"key\":\"MOUSE_MOVE\",\"type\":\"pov\",\"x\":0.5,\"y\":0.5}]}")
        val lines = javaSplit(document.toSpec(), "\n")
        assertEquals("AOPCKEYMAP6 2 0", lines[0])
        assertTrue(lines[2].startsWith("-5 9 ")) // the lock, on the middle button
    }

    /**
     * The free look the document adds carries the look's own sensitivity.
     *
     * <p>The engine says the free look's "own anchor and its own sensitivity are the ones
     * the mouse drives". The free look the document adds is not on the board, so the sliders
     * edit the POV — and a free look with a sensitivity of one is a pan the player cannot
     * tune.
     */
    @Test
    fun theAddedFreeLookCarriesTheLookSensitivity() {
        val document = MapDocument.parse(
            "{\"bindings\":[{\"key\":\"MOUSE_MOVE\",\"type\":\"pov\",\"x\":0.5,\"y\":0.5," +
                "\"sensitivity\":2,\"sensitivityY\":3}]}")
        val lines = javaSplit(document.toSpec(), "\n")
        assertEquals("AOPCKEYMAP6 2 0", lines[0])
        // The free look's record: the code, the type (9), the place, the radius, the
        // direction, and then the sensitivity on each axis.
        val fields = javaSplit(lines[2], " ")
        assertEquals("-5", fields[0])
        assertEquals("9", fields[1])
        assertEquals("2", fields[7])
        assertEquals("3", fields[10])
    }

    /**
     * A layout with only an aim gets the free look too.
     *
     * <p>The engine says so itself: its free look "works in a layout that has no POV: the free
     * look's own anchor and its own sensitivity are the ones the mouse drives". So an aim on
     * its own is still a look, and the middle button still brings it on.
     */
    @Test
    fun theAimBringsTheLockWithIt() {
        val document = MapDocument.parse(
            "{\"bindings\":[{\"key\":\"MOUSE_MOVE\",\"type\":\"aim\",\"x\":0.5,\"y\":0.5}]}")
        val lines = javaSplit(document.toSpec(), "\n")
        assertEquals("AOPCKEYMAP6 2 0", lines[0])
        assertTrue(lines[2].startsWith("-5 9 ")) // the lock, on the middle button
    }

    /**
     * The free look is in the spec once.
     *
     * <p>A layout that carries a free look -- an old one, whose type was called "lock" --
     * must not get a second record for it: the engine fires every binding a code owns, and
     * two free looks on the middle button are two toggles of the same view, and two toggles
     * cancel each other out.
     */
    @Test
    fun theFreeLookIsInTheSpecOnce() {
        val document = MapDocument.parse(
            "{\"bindings\":[{\"key\":\"MOUSE_MOVE\",\"type\":\"pov\",\"x\":0.5,\"y\":0.5}," +
                "{\"key\":\"KEYCODE_Q\",\"type\":\"lock\",\"x\":0.5,\"y\":0.5}]}")
        val lines = javaSplit(document.toSpec(), "\n")
        assertEquals("AOPCKEYMAP6 2 0", lines[0])
        var freeLooks = 0
        for (line in lines) {
            if (line.startsWith("-5 9 ")) {
                freeLooks++
            }
        }
        assertEquals(1, freeLooks)
    }

    /** A layout with no POV has no free look: there is nothing to look around with. */
    @Test
    fun aLayoutWithNoLookHasNoLock() {
        val document = MapDocument.parse(
            "{\"bindings\":[{\"key\":\"KEYCODE_F\",\"type\":\"tap\",\"x\":0.5,\"y\":0.5}]}")
        assertEquals("AOPCKEYMAP6 1 0", javaSplit(document.toSpec(), "\n")[0])
    }

    /**
     * The mouse is in the layout the engine gets.
     *
     * <p>The editor used to push a layout without the mouse bindings, so the player could
     * drag the board. It does not any more: outside the look the mouse belongs to the
     * player, so the map the engine gets is the map on the board.
     */
    @Test
    fun theMouseIsInTheSpec() {
        val document = MapDocument.parse(
            "{\"bindings\":[{\"key\":\"MOUSE_LEFT\",\"type\":\"hold\",\"x\":0.9,\"y\":0.6}]}")
        val lines = javaSplit(document.toSpec(), "\n")
        assertEquals("AOPCKEYMAP6 1 0", lines[0])
        assertTrue(lines[1].startsWith("-3 1 "))
    }

    /**
     * The old Aim on the right button is the Zoom now: the same button, the same place.
     *
     * <p>Without this the right button stays the map's and the Zoom can never own it.
     */
    @Test
    fun theOldRightButtonAimIsTheZoom() {
        val document = MapDocument.parse(
            "{\"bindings\":[{\"key\":\"MOUSE_RIGHT\",\"name\":\"Aim\",\"type\":\"hold\"," +
                "\"x\":0.8,\"y\":0.63}]}")
        assertEquals(1, document.bindings.size)
        assertEquals("zoom", document.bindings[0].type)
        assertTrue(javaSplit(document.toSpec(), "\n")[1].startsWith("-4 10 "))
    }

    /**
     * A corrupt file cannot put a number the engine cannot use into the layout.
     *
     * <p>The file can be a fetched catalog, and a catalog can carry anything. A sensitivity of
     * 1e60 is an infinity, and an infinite sensitivity is a look that moves a million pixels
     * for every mouse pixel the mouse moves. A duration of a hundred thousand milliseconds is
     * a swipe the engine would try to play in six thousand steps, and the largest an int can
     * hold is a hundred and thirty-four million of them.
     *
     * <p>So the number is kept only if it is a number, and it is kept inside the range the
     * app's own controls produce -- which is the range the sliders would show anyway.
     */
    @Test
    fun theNumbersOfACorruptFileAreClamped() {
        val document = MapDocument.parse(
            "{\"bindings\":[{\"key\":\"MOUSE_MOVE\",\"type\":\"pov\",\"x\":0.5,\"y\":0.5," +
                "\"sensitivity\":1e60,\"sensitivityY\":\"NaN\",\"sensSystem\":1e40," +
                "\"dx\":5,\"dy\":-5,\"ms\":100000}]}")
        assertEquals(1, document.bindings.size)
        val b = document.bindings[0]
        assertEquals(Sensitivity.MAX, b.sensX, 0.0001f)
        // A value that is not a number at all is the default, not a number near it.
        assertEquals(1f, b.sensY, 0.0001f)
        assertEquals(Sensitivity.SYSTEM_MAX, b.sensSystem, 0.0001f)
        assertEquals(1f, b.dx, 0.0001f)
        assertEquals(-1f, b.dy, 0.0001f)
        assertEquals(MapDocument.INTERVAL_MAX, b.ms)
    }

    /**
     * The layout's own key size is a number from the file too.
     *
     * <p>It went through a different path from every other number — a clamp that does not
     * catch a value that is not a number — so a file saying `"keySize": "NaN"` left the
     * layout with a size that is not a number: the overlay drew a radius of nothing and
     * the engine was sent a radius of zero.
     */
    @Test
    fun theKeySizeOfACorruptFileIsClamped() {
        val document = MapDocument.parse("{\"keySize\":\"NaN\",\"bindings\":[]}")
        assertEquals(MapDocument.DEFAULT_KEY_DP, document.keySizeDp, 0.0001f)
        val big = MapDocument.parse("{\"keySize\":1e60,\"bindings\":[]}")
        assertEquals(MapDocument.MAX_KEY_DP, big.keySizeDp, 0.0001f)
    }

    /**
     * A control id beyond the sane range cannot take the id counter with it.
     *
     * <p>The counter moves past the ids a file carries, so a deleted control's id is not
     * handed out again. An id of Int.MAX_VALUE overflowed that arithmetic to the smallest
     * int there is, the counter went back to one, and a control that shared an id with
     * another one was neither drawn nor given a control of its own.
     */
    @Test
    fun aCorruptControlIdDoesNotTakeTheCounterWithIt() {
        val document = MapDocument.parse(
            "{\"bindings\":[{\"key\":\"KEYCODE_SPACE\",\"type\":\"tap\",\"x\":0.5,\"y\":0.5," +
                "\"control\":2147483647}," +
                "{\"key\":\"KEYCODE_A\",\"type\":\"tap\",\"x\":0.5,\"y\":0.5}," +
                "{\"key\":\"KEYCODE_B\",\"type\":\"tap\",\"x\":0.5,\"y\":0.5," +
                "\"control\":1}]}")
        assertEquals(3, document.bindings.size)
        val ids = HashSet<Int>()
        for (b in document.bindings) {
            ids.add(b.controlId)
        }
        assertEquals(3, ids.size)
        // And the controls are three, not two.
        assertEquals(3, document.controls().size)
    }

    /**
     * An aim is an aim: the type is never rewritten on the way in.
     *
     * <p>The engine has a live "aim" -- a small anchored circle the mouse pushes around -- as
     * well as a live "pov", and the picker offers both. This used to turn every "aim" into a
     * "pov" as the file was read, so a control the player had deliberately set up changed
     * what it did after the next launch, and nothing on screen said so: the file on disk and
     * the board disagreed about what the control was.
     */
    @Test
    fun theOldAimKeepsItsType() {
        val document = MapDocument.parse(
            "{\"bindings\":[{\"key\":\"MOUSE_MOVE\",\"name\":\"Aim\",\"type\":\"aim\"," +
                "\"x\":0.5,\"y\":0.5}]}")
        assertEquals("aim", document.bindings[0].type)
        assertEquals("Aim", document.bindings[0].name)
    }

    /**
     * A layout saved under the names the palette used before Panda's key set is renamed.
     *
     * <p>The tile on the board carries the name the picker gave it, so a board that still
     * says "Look" is a board that lies about where the control came from.
     */
    @Test
    fun theOldNamesAreRenamed() {
        val document = MapDocument.parse(
            "{\"bindings\":[" +
                "{\"key\":\"MOUSE_MOVE\",\"name\":\"Look\",\"type\":\"pov\"," +
                "\"x\":0.5,\"y\":0.5}," +
                "{\"key\":\"KEYCODE_F\",\"name\":\"Melee\",\"type\":\"tap\"," +
                "\"x\":0.2,\"y\":0.5}," +
                "{\"key\":\"KEYCODE_E\",\"name\":\"Use\",\"type\":\"tap\"," +
                "\"x\":0.3,\"y\":0.5}]}")
        assertEquals("POV", document.bindings[0].name)
        assertEquals("Attack", document.bindings[1].name)
        assertEquals("Interact", document.bindings[2].name)
    }

    /** A lock the player put down is called the free look. */
    @Test
    fun theOldFreeLookNameIsRenamed() {
        val document = MapDocument.parse(
            "{\"bindings\":[{\"key\":\"MOUSE_MIDDLE\",\"name\":\"Look lock\"," +
                "\"type\":\"lock\",\"x\":0.5,\"y\":0.5}]}")
        assertEquals("Free look", document.bindings[0].name)
    }

    /** A POV on the right button moves to the mouse movement and keeps its place. */
    @Test
    fun aLookOnTheRightButtonMovesToTheMovement() {
        val document = MapDocument.parse(
            "{\"bindings\":[{\"key\":\"MOUSE_RIGHT\",\"type\":\"pov\",\"x\":0.62,\"y\":0.62}]}")
        assertEquals("MOUSE_MOVE", document.bindings[0].key)
        assertEquals(-6, document.bindings[0].code)
        assertEquals(0.62f, document.bindings[0].x, 0.001f)
    }

    /**
     * The key size is one number for the whole layout, and the stick is drawn at it too.
     *
     * <p>The stick's radius is the radius of the circle it is drawn as: the touch it
     * injects lands on the edge of that circle, so a stick that was drawn small must not
     * push its touch outside itself.
     */
    @Test
    fun theKeySizeIsOneNumberForTheLayout() {
        val document = MapDocument()
        document.screenSpan = 1080f
        document.density = 1f
        document.keySizeDp = 96f
        val key = binding(-4, "zoom", 0.9f, 0.5f)
        document.bindings.add(key)
        // 96 dp across a 1080 short side: the radius is a 96/2160 fraction of the screen.
        assertEquals(0.044f, document.radiusFor(key), 0.001f)

        val stick = binding(51, "joystick", 0.1f, 0.8f)
        document.bindings.add(stick)
        // The stick follows the layout's size like every other control: 96 dp across a
        // 1080 short side is the same radius a key of that size has.
        assertEquals(0.044f, document.radiusFor(stick), 0.001f)
    }

    /**
     * A key is a hundred dots by default.
     *
     * <p>Eighty was a phone's key, and this is a desktop.
     */
    @Test
    fun theDefaultKeySizeIsAHundredDp() {
        assertEquals(100f, MapDocument.DEFAULT_KEY_DP, 0.001f)
        val document = MapDocument()
        assertEquals(100f, document.keySizeDp, 0.001f)
        // A layout that says nothing about the size gets the default.
        assertEquals(100f, MapDocument.parse("{\"bindings\":[]}").keySizeDp, 0.001f)
    }

    /** The key size stays inside its limits, whatever the file says. */
    @Test
    fun theKeySizeIsClamped() {
        assertEquals(MapDocument.MAX_KEY_DP,
            MapDocument.parse("{\"keySize\":500,\"bindings\":[]}").keySizeDp, 0.001f)
        assertEquals(MapDocument.MIN_KEY_DP,
            MapDocument.parse("{\"keySize\":1,\"bindings\":[]}").keySizeDp, 0.001f)
    }

    /** The key size survives the round trip through the file. */
    @Test
    fun theKeySizeRoundTrips() {
        val document = MapDocument()
        document.keySizeDp = 96f
        document.bindings.add(binding(-4, "zoom", 0.9f, 0.5f))
        assertEquals(96f, MapDocument.parse(document.toJson()).keySizeDp, 0.001f)
    }

    /** A key that was never resized follows the layout's size. */
    @Test
    fun anUnsizedKeyFollowsTheLayout() {
        val document = MapDocument()
        document.keySizeDp = 96f
        val b = binding(51, "tap", 0.5f, 0.5f)
        document.bindings.add(b)
        assertEquals(96f, document.sizeFor(b), 0.01f)
    }

    /** A resized key keeps its own size, whatever the layout's size is. */
    @Test
    fun aResizedKeyKeepsItsOwnSize() {
        val document = MapDocument()
        document.keySizeDp = 96f
        val b = binding(51, "tap", 0.5f, 0.5f)
        b.sizeDp = 120f
        document.bindings.add(b)
        assertEquals(120f, document.sizeFor(b), 0.01f)
    }

    /** The size is clamped to the limits. */
    @Test
    fun theSizeIsClamped() {
        val document = MapDocument()
        val small = binding(51, "tap", 0.5f, 0.5f)
        small.sizeDp = 4f
        val big = binding(52, "tap", 0.5f, 0.5f)
        big.sizeDp = 400f
        document.bindings.add(small)
        document.bindings.add(big)
        assertEquals(MapDocument.MIN_KEY_DP, document.sizeFor(small), 0.01f)
        assertEquals(MapDocument.MAX_KEY_DP, document.sizeFor(big), 0.01f)
    }

    /** The size is written to the file and read back. */
    @Test
    fun theSizeIsPersisted() {
        val document = MapDocument()
        val b = binding(51, "tap", 0.5f, 0.5f)
        b.sizeDp = 32f
        document.bindings.add(b)
        val read = MapDocument.parse(document.toJson()).bindings[0]
        assertEquals(32f, read.sizeDp, 0.01f)
    }

    /** A key that was never resized is written out without a size, and reads back as none. */
    @Test
    fun anUnsizedKeyIsWrittenWithoutASize() {
        val document = MapDocument()
        document.bindings.add(binding(51, "tap", 0.5f, 0.5f))
        val read = MapDocument.parse(document.toJson()).bindings[0]
        assertEquals(0f, read.sizeDp, 0.01f)
    }

    /**
     * The stick's touch stays inside the stick.
     *
     * <p>The touch it injects is the radius of the circle the stick is drawn as, so it
     * lands on the edge of the control the player can see and not outside it, where it
     * would land on whatever the player put next to the stick.
     */
    @Test
    fun theSticksTouchStaysInsideIt() {
        val document = MapDocument()
        document.screenSpan = 1080f
        document.density = 1f
        document.keySizeDp = 96f
        val stick = binding(51, "joystick", 0.1f, 0.8f)
        document.bindings.add(stick)
        assertEquals(0.044f, document.radiusFor(stick), 0.001f)

        // A stick of its own size keeps it: 192 dp is the stick's size, and its radius is
        // that circle's.
        stick.sizeDp = 192f
        assertEquals(0.089f, document.radiusFor(stick), 0.001f)
    }

    /** The four keys of a stick are one control and share one size. */
    @Test
    fun aStickHasOneSize() {
        val document = MapDocument()
        for (i in 0 until 4) {
            val b = binding(51 + i, "joystick", 0.1f, 0.8f)
            b.stick = 0
            b.dx = if (i % 2 == 0) 0f else 1f
            b.dy = if (i < 2) 1f else 0f
            document.bindings.add(b)
        }
        document.setStickSize(0, 120)
        for (b in document.bindings) {
            assertEquals(120f, b.sizeDp, 0.01f)
        }
    }

    /** Two sticks are two controls, and one does not resize the other. */
    @Test
    fun twoSticksAreTwoControls() {
        val document = MapDocument()
        val a = binding(51, "joystick", 0.1f, 0.8f)
        a.stick = 0
        val b = binding(61, "joystick", 0.8f, 0.8f)
        b.stick = 1
        document.bindings.add(a)
        document.bindings.add(b)
        document.setStickSize(0, 120)
        assertEquals(120f, a.sizeDp, 0.01f)
        assertEquals(0f, b.sizeDp, 0.01f)
    }

    /** The stick's four keys are found by their stick index, and a tap is not one of them. */
    @Test
    fun theSticksKeysAreTheSticks() {
        val document = MapDocument()
        val stick = binding(51, "joystick", 0.1f, 0.8f)
        stick.stick = 0
        val tap = binding(61, "tap", 0.5f, 0.5f)
        document.bindings.add(stick)
        document.bindings.add(tap)
        assertEquals(1, document.stickBindings(0).size)
        assertEquals(0, document.stickBindings(1).size)
    }

    // -------------------------------------------------------------------------------------
    // The control id: the layout says which bindings are one control
    // -------------------------------------------------------------------------------------

    /**
     * The layout the engine gets is the v6 format, with nineteen fields per record.
     *
     * <p>The script and the parameter block a macro would use are reserved -- there is no
     * macro engine yet -- and then the id of the control the binding belongs to. The last
     * four are the look's pan area: the four edges of the box the look may pan inside.
     *
     * <p>The header carries two counts: the bindings and the timelines that follow them.
     */
    @Test
    fun theSpecIsTheV6FormatWithNineteenFields() {
        val document = MapDocument()
        val b = MapDocument.Binding()
        b.key = "KEYCODE_W"
        b.code = 51
        b.type = "tap"
        document.bindings.add(b)

        val spec = document.toSpec()
        assertTrue(spec.startsWith("AOPCKEYMAP6 "))
        val lines = javaSplit(spec.trim(), "\n")
        assertEquals(2, lines.size)
        assertEquals(19, javaSplit(lines[1], " ").size)
    }

    /**
     * The four keys of a stick are one control, so they carry one id.
     *
     * <p>Four ids would be four controls to the engine, and four discs on the board where
     * the player sees one stick.
     */
    @Test
    fun theFourKeysOfAStickAreOneControl() {
        val document = MapDocument()
        for (i in 0 until 4) {
            val b = MapDocument.Binding()
            b.key = "KEYCODE_W" + i
            b.code = 51 + i
            b.type = "joystick"
            b.stick = 0
            document.bindings.add(b)
        }

        assertEquals(1, document.controls().size)
        // And the four records carry the same id.
        val spec = document.toSpec()
        val lines = javaSplit(spec.trim(), "\n")
        val id = javaSplit(lines[1], " ")[14]
        assertEquals(id, javaSplit(lines[2], " ")[14])
        assertEquals(id, javaSplit(lines[3], " ")[14])
        assertEquals(id, javaSplit(lines[4], " ")[14])
    }

    /** Two bindings are two controls: every binding but a stick's is a control of its own. */
    @Test
    fun twoBindingsAreTwoControls() {
        val document = MapDocument()
        document.bindings.add(binding("KEYCODE_W", 51, "tap"))
        document.bindings.add(binding("KEYCODE_A", 29, "hold"))

        assertEquals(2, document.controls().size)
    }

    /**
     * The id is stored, so it survives the file the layout lives in.
     *
     * <p>An id that was derived from the position would change when another control is
     * deleted, and the engine would then report a state against the wrong control.
     *
     * <p>The deletion is the point of the test: the highest control is removed and a new
     * one is added in the editor, so the new one has no id yet and the counter has a gap
     * where the deleted control was. A file that forgot the ids would come back with the
     * new control numbered from scratch -- 3, not 4 -- and the engine would be holding a
     * different control from the one the app draws.
     */
    @Test
    fun theControlIdSurvivesTheJson() {
        val document = MapDocument()
        document.bindings.add(binding("KEYCODE_W", 51, "tap"))
        document.bindings.add(binding("KEYCODE_A", 29, "tap"))
        document.bindings.add(binding("KEYCODE_S", 47, "tap"))
        document.controls()                 // the ids are handed out: 1, 2 and 3

        document.bindings.removeAt(2)         // the highest control is deleted
        document.bindings.add(binding("KEYCODE_D", 32, "tap"))   // and a new one has no id

        val json = document.toJson()
        assertTrue("the file carries the id of the new control", json.contains("\"control\":4"))

        val again = MapDocument.parse(json)
        assertEquals(3, again.controls().size)
        assertEquals(1, again.controls()[0].controlId)
        assertEquals(2, again.controls()[1].controlId)
        assertEquals(4, again.controls()[2].controlId)
        // And the spec the engine gets says the same thing.
        assertEquals("4", javaSplit(javaSplit(again.toSpec().trim(), "\n")[3], " ")[14])
    }

    /**
     * An id that came off disk is the id that binding has.
     *
     * <p>This is the one that cannot pass by both sides allocating from scratch: 7 is
     * not an id any allocation hands out, so it can only be here because the file said
     * so and the reader kept it.
     */
    @Test
    fun aStoredControlIdIsNotRenumbered() {
        val json = "{\"bindings\":[{\"key\":\"KEYCODE_W\",\"type\":\"tap\"," +
            "\"x\":0.2,\"y\":0.3,\"r\":0.07,\"control\":7}]}"

        val document = MapDocument.parse(json)
        assertEquals(1, document.controls().size)
        assertEquals(7, document.controls()[0].controlId)
        // And the spec carries it to the engine.
        assertEquals("7", javaSplit(javaSplit(document.toSpec().trim(), "\n")[1], " ")[14])
    }

    /** A type the engine does not know is not a type: it has no number at all. */
    @Test
    fun aTypeTheEngineDoesNotKnowIsNotAType() {
        assertEquals(-1, MapDocument.typeCode("charge"))
        assertEquals(0, MapDocument.typeCode("tap"))
        assertEquals(10, MapDocument.typeCode("zoom"))
    }

    /**
     * The picker offers the shoot, and not the hold.
     *
     * <p>The engine's "shoot" type IS the "hold" type -- one case under two names -- so a
     * picker that offered both would offer two names for one behaviour, the way the Dash
     * and the Sprint were two names for one gesture. The catalogue's Shoot tile carries
     * the "shoot" type, so that is the name the player picks.
     *
     * <p>Every other type is still there, in the engine's order -- and the Multiply is
     * one of them: the engine knows the type now, so a control the player made a
     * Multiply no longer takes the rest of the layout down with it.
     *
     * <p>The last one the picker offers is the precise aim, which is the newest type
     * the engine has: it is the one that halves the look while the key is held.
     */
    @Test
    fun thePickerOffersTheShootAndNotTheHold() {
        val offered = MapDocument.pickerTypes()
        assertTrue(offered.contains("shoot"))
        assertFalse(offered.contains("hold"))
        assertEquals(MapDocument.TYPES.size - 1, offered.size)
        assertEquals("tap", offered[0])
        assertEquals("analog stick", offered[offered.size - 1])
    }

    /**
     * The picker offers the Multiply.
     *
     * <p>The engine refuses a layout that carries a type it does not know, and it refuses
     * the whole layout with it -- so the picker left the Multiply out while the engine
     * did not know the type. The engine knows it now, and the picker offers it again.
     */
    @Test
    fun thePickerOffersAMultiply() {
        assertTrue(MapDocument.pickerTypes().contains("multiply"))
    }

    /**
     * The parser still knows the hold.
     *
     * <p>The array's index IS the engine's type number, so the type cannot leave the
     * array: a layout written before the picker changed says "hold", and it has to keep
     * working.
     */
    @Test
    fun theParserStillKnowsTheHold() {
        assertEquals("hold", MapDocument.TYPES[1])
        assertEquals(1, MapDocument.typeCode("hold"))
        assertEquals(8, MapDocument.typeCode("shoot"))
    }

    @Test
    fun aBindingWithATypeTheEngineDoesNotKnowIsDropped() {
        // The layout the engine would run a "charge" as, because its number zero is
        // "tap". The binding is dropped instead, the way an unknown key is.
        val document = MapDocument.parse(
            "{\"bindings\":[{\"key\":\"KEYCODE_SPACE\",\"type\":\"charge\"}]}")
        assertEquals(0, document.controls().size)
    }

    @Test
    fun aStickIndexTheEngineWouldClampIsClamped() {
        val document = MapDocument.parse(
            "{\"bindings\":[{\"key\":\"KEYCODE_DPAD_UP\",\"type\":\"joystick\",\"stick\":2}]}")
        assertEquals(1, document.controls().size)
        assertEquals(0, document.controls()[0].stick)
    }

    /**
     * The overlay draws the controls the engine has, and the board draws all of them.
     *
     * <p>The engine drops a binding it cannot use -- one with no key code, one whose key
     * the port refuses, one whose type it does not know -- so it is never in the state
     * blob. A view for one would ask for a state that can never arrive, and the ring would
     * stay grey for as long as the key is held. The board is where the player sees and
     * fixes a control that has no key yet, so it keeps drawing those.
     */
    @Test
    fun theOverlayDrawsTheControlsTheEngineHas() {
        val document = MapDocument()
        document.bindings.add(binding(51, "tap", 0.5f, 0.5f))
        document.bindings.add(binding(0, "tap", 0.4f, 0.4f))

        assertEquals(2, document.controls().size)
        assertEquals(1, document.engineControls().size)
        assertEquals(51, document.engineControls()[0].code)
    }

    // -------------------------------------------------------------------------------------
    // The Multiply: a control that taps its point while its key is held
    // -------------------------------------------------------------------------------------

    /**
     * The Multiply is the engine's eleventh type.
     *
     * <p>The type's number is the wire's number, so the table's order is the engine's
     * order: a type that landed anywhere else would run as whatever that number means.
     */
    @Test
    fun multiplyIsTheEleventhType() {
        assertEquals(11, MapDocument.typeCode("multiply"))
        assertEquals("multiply", MapDocument.TYPES[11])
    }

    /**
     * The Order is the engine's twelfth type, after the Multiply.
     *
     * <p>The type's number is the wire's number, so the table's order is the engine's
     * order: a type that landed anywhere else would run as whatever that number means.
     */
    @Test
    fun orderIsTheTwelfthType() {
        assertEquals(12, MapDocument.typeCode("order"))
        assertEquals("order", MapDocument.TYPES[12])
    }

    /**
     * A control that becomes an Order gets the two points a new Order has.
     *
     * <p>The points are the Order's own, and no other kind of control has any: a control
     * that stops being an Order does not carry its points into the kind it is now.
     */
    @Test
    fun anOrderStartsWithTwoPointsAndLosesThemWhenItStopsBeingOne() {
        val b = MapDocument.Binding()
        b.type = "order"
        assertEquals(2, b.points.size)
        assertEquals(MapDocument.ORDER_INTERVAL_DEFAULT, b.points[0].ms)
        b.type = "tap"
        assertTrue("a tap has no points", b.points.isEmpty())
    }

    /**
     * The points of a new Order are apart, and not all in the same place.
     *
     * <p>Ten circles in the same place are one circle, so the player has to be able to
     * tell them apart and drag each of them where it belongs.
     */
    @Test
    fun thePointsOfANewOrderAreApart() {
        val points = MapDocument.fanPoints(4)
        assertEquals(4, points.size)
        val places = points.map { it.x.toString() + "," + it.y.toString() }.toSet()
        assertEquals("every point is in its own place", 4, places.size)
    }

    /**
     * The points travel in the file and come back.
     *
     * <p>The points are the Order's own, and they are the places it taps: a file that
     * carries them reads back the same places and the same delays.
     */
    @Test
    fun thePointsOfAnOrderTravelInTheFile() {
        val document = MapDocument.parse(
            "{\"bindings\":[{\"key\":\"KEYCODE_W\",\"type\":\"order\",\"points\":[" +
                "{\"x\":0.25,\"y\":0.75,\"ms\":150},{\"x\":0.5,\"y\":0.5,\"ms\":300}]}]}")
        assertEquals(2, document.bindings[0].points.size)
        assertEquals(0.25f, document.bindings[0].points[0].x, 0.001f)
        assertEquals(0.75f, document.bindings[0].points[0].y, 0.001f)
        assertEquals(150, document.bindings[0].points[0].ms)
        assertEquals(300, document.bindings[0].points[1].ms)
        val json = document.toJson()
        assertTrue("the points are written", json.contains("\"points\""))
        assertTrue("the delay is written", json.contains("\"ms\":150"))
    }

    /**
     * An Order with no points in the file gets the default of two.
     *
     * <p>A document written before the Order existed is not an error: an Order with no
     * points gets the two points a new Order has.
     */
    @Test
    fun anOrderWithNoPointsInTheFileGetsTheDefault() {
        val document = MapDocument.parse(
            "{\"bindings\":[{\"key\":\"KEYCODE_W\",\"type\":\"order\"}]}")
        assertEquals(2, document.bindings[0].points.size)
    }

    /**
     * The copy of a control carries the points.
     *
     * <p>The sheet's "the same key somewhere else on the screen" copies the binding, and
     * a copy that forgot the points would be an Order that taps one point where it was
     * asked to tap three.
     */
    @Test
    fun theCopyOfAnOrderCarriesItsPoints() {
        val b = binding("KEYCODE_W", 51, "order")
        b.points = listOf(
            MapDocument.OrderPoint(0.2f, 0.3f, 120),
            MapDocument.OrderPoint(0.6f, 0.7f, 240),
        )
        val copy = b.copyOf()
        assertEquals(2, copy.points.size)
        assertEquals(0.2f, copy.points[0].x, 0.001f)
        assertEquals(120, copy.points[0].ms)
        assertEquals(240, copy.points[1].ms)
    }

    /**
     * The Order's points reach the wire.
     *
     * <p>{@code toSpec()} returns the WIRE: the header, then one line per binding,
     * nineteen fields each, and the timelines behind them. The Kotlin writes the number of
     * points into the MODEL's 15th number and the points themselves after the eighteen
     * numbers, and the C library reads them from there and writes the timeline they
     * expand into.
     *
     * <p>So the wire carries the count in its 14th field ({@code fields[13]}), the way the
     * Multiply's does, and the points themselves are the timeline's steps: a press at the
     * point and a lift 40 ms later, the first point after its own delay and every one
     * after that after the previous one's lift.
     */
    @Test
    fun theOrderCarriesItsPointsIntoTheWire() {
        val b = binding("KEYCODE_W", 51, "order")
        b.points = listOf(
            MapDocument.OrderPoint(0.2f, 0.3f, 120),
            MapDocument.OrderPoint(0.6f, 0.7f, 240),
        )
        val document = MapDocument()
        document.bindings.add(b)
        val spec = document.toSpec()
        // The header carries the bindings and the timelines: one of each, because the
        // layout holds one Order.
        assertEquals("AOPCKEYMAP6 1 1", javaSplit(spec.trim(), "\n")[0])
        val fields = javaSplit(javaSplit(spec, "\n")[1], " ")
        assertEquals("12", fields[1])
        assertEquals("2", fields[13])
        // And the timeline behind it: the two points, in order, each a press and a lift.
        val lines = javaSplit(spec, "\n")
        assertEquals("1 4 0", lines[2])
        assertEquals("120 0 0.2 0.3 0", lines[3])
        assertEquals("160 1 0.2 0.3 0", lines[4])
        assertEquals("400 0 0.6 0.7 0", lines[5])
        assertEquals("440 1 0.6 0.7 0", lines[6])
    }

    /**
     * The analog stick carries its pair of axes and its dead zone into the record.
     *
     * <p>The first axis is the binding's own key and the second one is the record's own
     * field, and the two are the last two numbers of the record: the engine reads them
     * as a pair, because the dead zone around the centre is a radius and a radius needs
     * both of them.
     *
     * <p>And the wire is the new version: a record with those two fields is a record the
     * old engine would refuse, so a layout that holds one says so in its header.
     */
    @Test
    fun theAnalogStickCarriesItsAxesAndItsDeadZone() {
        val document = MapDocument()
        val b = binding("AXIS_X+", KeyCatalog.codeOf("AXIS_X+"), "analog stick")
        b.axisY = "AXIS_Y+"
        b.axisYCode = KeyCatalog.codeOf("AXIS_Y+")
        b.deadzone = 0.25f
        document.bindings.add(b)

        val lines = javaSplit(document.toSpec(), "\n")
        assertEquals("AOPCKEYMAP7 1 0", lines[0])
        val fields = javaSplit(lines[1], " ")
        assertEquals(21, fields.size)
        assertEquals("-1000", fields[0])   // the first axis, packed
        assertEquals("15", fields[1])      // the analog stick's type
        assertEquals("-1002", fields[19])  // the second axis, packed
        assertEquals("0.25", fields[20])  // the dead zone
    }

    /**
     * A layout without an analog stick stays in the version the engine already reads.
     *
     * <p>The two halves of the mapper are pushed together, but the app is also built and
     * installed on its own, and a layout the engine refuses is a mapping that has stopped
     * working. So the version in the header is the one the layout needs and not the
     * newest one.
     */
    @Test
    fun aLayoutWithoutAnAnalogStickStaysInTheOldVersion() {
        val document = MapDocument()
        document.bindings.add(binding(51, "tap", 0.5f, 0.5f))

        val lines = javaSplit(document.toSpec(), "\n")
        assertEquals("AOPCKEYMAP6 1 0", lines[0])
        assertEquals(19, javaSplit(lines[1], " ").size)
    }

    /**
     * An analog stick with one axis is a key and not a stick.
     *
     * <p>The two axes are read together, so a stick with one of them can only go one way.
     * The engine drops such a binding, and so does the app: a control that is in the
     * layout and does nothing is worse than no control at all.
     */
    @Test
    fun anAnalogStickWithOneAxisIsNotUsable() {
        val b = binding("AXIS_X+", KeyCatalog.codeOf("AXIS_X+"), "analog stick")
        assertFalse(MapDocument.isUsable(b))
        b.axisY = "AXIS_Y+"
        b.axisYCode = KeyCatalog.codeOf("AXIS_Y+")
        assertTrue(MapDocument.isUsable(b))
    }

    /**
     * An analog stick whose first axis is a key is not usable either.
     *
     * <p>The engine reads the first axis as an axis and drops a binding whose code is not
     * one, so a control that names a key there is a tile on the board that does nothing.
     */
    @Test
    fun anAnalogStickWhoseFirstAxisIsAKeyIsNotUsable() {
        val b = binding("KEYCODE_W", 51, "analog stick")
        b.axisY = "AXIS_Y+"
        b.axisYCode = KeyCatalog.codeOf("AXIS_Y+")
        assertFalse(MapDocument.isUsable(b))
    }

    /**
     * A control that changes its kind does not carry the analog stick's axes into it.
     *
     * <p>The pair of axes and the dead zone belong to the analog stick alone: a swipe that
     * becomes one does not keep the swipe's travel as its throw, and a control that stops
     * being one does not keep the axes it had.
     */
    @Test
    fun theAnalogStickFieldsAreItsOwn() {
        val b = binding("AXIS_X+", KeyCatalog.codeOf("AXIS_X+"), "analog stick")
        b.axisY = "AXIS_Y+"
        b.axisYCode = KeyCatalog.codeOf("AXIS_Y+")
        b.deadzone = 0.3f
        b.dx = 0.5f

        b.type = "tap"
        assertEquals("", b.axisY)
        assertEquals(0, b.axisYCode)

        b.type = "analog stick"
        assertEquals("", b.axisY)
        assertEquals(MapDocument.DEFAULT_DEADZONE, b.deadzone, 0.0001f)
        assertEquals(0f, b.dx, 0.0001f)
    }

    /**
     * The dead zone is kept inside its own range when it comes from a file.
     *
     * <p>A file can carry anything, and a dead zone of one is a stick that never moves and
     * a dead zone of minus one is a radius that does not exist.
     */
    @Test
    fun theDeadZoneIsClampedWhenItComesFromAFile() {
        val json = "{\"bindings\":[" +
            "{\"key\":\"AXIS_X+\",\"type\":\"analog stick\",\"axisY\":\"AXIS_Y+\",\"deadzone\":2.0}]}"

        val document = MapDocument.parse(json)
        assertEquals(MapDocument.DEADZONE_MAX, document.bindings[0].deadzone, 0.0001f)
    }

    /**
     * The catalogue's axes include the ones a pad's right stick and its hat report.
     *
     * <p>They were reachable but not offered: the picker listed six axes and a pad has
     * more than that, and the two that were missing are the right stick and the little
     * cross above the face buttons.
     */
    @Test
    fun theCatalogueOffersTheHatAndTheRightStick() {
        val axes = KeyCatalog.groups()["gamepad"]
        assertTrue(axes != null)
        assertTrue(axes!!.contains("AXIS_Z+"))
        assertTrue(axes!!.contains("AXIS_RZ+"))
        assertTrue(axes!!.contains("AXIS_HAT_X+"))
        assertTrue(axes!!.contains("AXIS_HAT_Y+"))
    }
    /**
     * A Multiply counts three times unless the document says otherwise.
     *
     * <p>The count is a number of taps, and a control that changes its kind gets the
     * default of the kind it now is -- the way its interval does.
     */
    @Test
    fun aMultiplyCountsThreeUnlessTheDocumentSaysOtherwise() {
        val b = MapDocument.Binding()
        b.type = "multiply"
        assertEquals(3, b.count)
        b.count = 7
        assertEquals(7, b.count)
    }

    /**
     * A count of zero in a file is the default, and not a count of nothing.
     *
     * <p>A control that swallows the key and taps nothing is worse than no control at all,
     * so a file saying zero means what a file saying nothing means: three taps.
     */
    @Test
    fun aCountOfZeroInAFileIsTheDefault() {
        val document = MapDocument.parse(
            "{\"bindings\":[{\"key\":\"KEYCODE_W\",\"type\":\"multiply\",\"count\":0}]}")
        assertEquals(3, document.bindings[0].count)
    }

    /**
     * The count is in the file only when it is not the default.
     *
     * <p>A file that says "3" on every Multiply says nothing, and a file that says nothing
     * reads back as the default -- so a document written before the Multiply existed is
     * not an error.
     */
    @Test
    fun aCountIsReadWithItsDefaultAndWrittenOnlyWhenItIsNot() {
        val document = MapDocument.parse(
            "{\"bindings\":[{\"key\":\"KEYCODE_W\",\"type\":\"multiply\"}]}")
        assertEquals(3, document.bindings[0].count)
        assertFalse("the default is not written", document.toJson().contains("\"count\""))
        document.bindings[0].count = 5
        assertTrue("a count that is not the default is written",
            document.toJson().contains("\"count\":5"))
    }

    /**
     * The Multiply's count reaches the wire.
     *
     * <p>Two different texts, two different numbers, and this test reads the second one.
     *
     * <p>{@code toSpec()} returns the WIRE: the header, then one line per binding,
     * nineteen fields each. The C library is what translates, and for a Multiply it puts
     * the timeline's id in the wire's 13th field and the count in the wire's 14th -- so
     * the count is {@code fields[13]} here.
     *
     * <p>The Kotlin writes the count into the MODEL's 15th number (the {@code param_id}
     * slot, which the C library reads as {@code f[14]}); the wire's 14th field is that
     * number, moved along by the library. Reading {@code fields[14]} would read the
     * control id and say nothing about the count.
     */
    @Test
    fun theMultiplyCarriesItsCountIntoTheWire() {
        val b = binding("KEYCODE_W", 51, "multiply")
        b.count = 4
        val document = MapDocument()
        document.bindings.add(b)
        val spec = document.toSpec()
        // The header carries the bindings and the timelines: one of each, because the
        // layout holds one Multiply.
        assertEquals("AOPCKEYMAP6 1 1", javaSplit(spec.trim(), "\n")[0])
        val fields = javaSplit(javaSplit(spec, "\n")[1], " ")
        assertEquals("1", fields[12])
        assertEquals("4", fields[13])
    }

    /**
     * A count outside the library's range never reaches the library.
     *
     * <p>The C library refuses a count above its bound, and a refused count leaves no
     * timeline: a binding whose timeline is empty is one the engine drops, so the control
     * would disappear instead of tapping. The field keeps the number inside the range, so
     * the count that reaches the library is one the library will play.
     *
     * <p>A count of zero or less is the default, the way a file that says nothing is: a
     * control that swallows the key and taps nothing is worse than no control at all.
     */
    @Test
    fun aCountOutsideTheRangeIsClamped() {
        val b = MapDocument.Binding()
        b.type = "multiply"
        b.count = 5000
        assertEquals(MapDocument.MULTIPLY_COUNT_MAX, b.count)
        b.count = 1
        assertEquals(MapDocument.MULTIPLY_COUNT_MIN, b.count)
        b.count = 0
        assertEquals(MapDocument.MULTIPLY_COUNT_DEFAULT, b.count)
    }

    /**
     * A control that stops being a Multiply does not carry the count it had.
     *
     * <p>The count is the Multiply's own number: a tap that says "7" says nothing, and
     * the file would carry a number the engine does not read.
     */
    @Test
    fun aControlThatStopsBeingAMultiplyDropsItsCount() {
        val b = MapDocument.Binding()
        b.type = "multiply"
        b.count = 7
        b.type = "tap"
        assertEquals(MapDocument.MULTIPLY_COUNT_DEFAULT, b.count)
        val document = MapDocument()
        document.bindings.add(b)
        assertFalse("a tap carries no count", document.toJson().contains("\"count\""))
    }

    /**
     * A copy carries every field of the binding it was made from.
     *
     * <p>The sheet's "more positions" makes the same control in another place, and the two
     * are supposed to behave the same way. The copy that dropped the count made the first
     * position tap seven times and the second three, because the copy was made field by
     * field and the count was not one of the fields it copied -- and the type's setter, which
     * ran on the way, put the count back to the default.
     *
     * <p>The order the fields are set in is the point: the type's setter resets the interval
     * and the count, so the type is written first and the two numbers after it. A copy that
     * got the order wrong would lose the count again, which is the defect itself.
     *
     * <p>The control id is the one field that is not carried over: the copy is a control of
     * its own on the board, and the document hands it an id of its own.
     */
    @Test
    fun aCopyCarriesEveryFieldOfTheBindingItWasMadeFrom() {
        val b = MapDocument.Binding()
        b.key = "KEYCODE_W"
        b.code = 51
        b.type = "multiply"
        b.name = "Multiply"
        b.x = 0.25f
        b.y = 0.75f
        b.sizeDp = 120f
        b.dx = 3f
        b.dy = -4f
        b.sensX = 1.5f
        b.sensY = 2.5f
        b.sensSystem = 0.5f
        b.modifier = "KEYCODE_SHIFT_LEFT"
        b.ms = 90
        b.stick = 1
        b.count = 7
        b.controlId = 42
        b.panW = 0.5f
        b.panH = 0.6f

        val copy = b.copyOf()

        assertEquals(b.key, copy.key)
        assertEquals(b.code, copy.code)
        assertEquals(b.type, copy.type)
        assertEquals(b.name, copy.name)
        assertEquals(b.x, copy.x, 0.0001f)
        assertEquals(b.y, copy.y, 0.0001f)
        assertEquals(b.sizeDp, copy.sizeDp, 0.0001f)
        assertEquals(b.dx, copy.dx, 0.0001f)
        assertEquals(b.dy, copy.dy, 0.0001f)
        assertEquals(b.sensX, copy.sensX, 0.0001f)
        assertEquals(b.sensY, copy.sensY, 0.0001f)
        assertEquals(b.sensSystem, copy.sensSystem, 0.0001f)
        assertEquals(b.modifier, copy.modifier)
        assertEquals(b.ms, copy.ms)
        assertEquals(b.stick, copy.stick)
        assertEquals(b.count, copy.count)
        assertEquals(b.panW, copy.panW, 0.0001f)
        assertEquals(b.panH, copy.panH, 0.0001f)

        // The copy is a binding of its own: it gets an id of its own, and changing it
        // does not change the one it was made from.
        assertEquals("the copy is a control of its own", 0, copy.controlId)
        copy.count = 9
        copy.x = 0.1f
        assertEquals(7, b.count)
        assertEquals(0.25f, b.x, 0.0001f)
    }

    /**
     * A swipe the palette offers keeps the direction the palette gave it.
     *
     * <p>The engine's end point is the start point plus the direction, so a swipe that
     * arrives without one puts the finger down and takes it straight back up: it is a
     * tap that never moved. The palette ships four swipes and a drag, and every one of
     * them carries a direction.
     */
    @Test
    fun aPaletteSwipeKeepsItsDirection() {
        val control = GamePalette.Control()
        control.name = "Swipe up"
        control.key = "KEYCODE_DPAD_UP"
        control.code = KeyCatalog.codeOf("KEYCODE_DPAD_UP")
        control.type = "swipe"
        control.dy = -0.12f

        val b = MapDocument.bindingFromPalette(control)

        assertEquals(-0.12f, b.dy, 0.0001f)
        assertEquals(0f, b.dx, 0.0001f)
        assertEquals("Swipe up", b.name)
        assertEquals("swipe", b.type)
    }

    /**
     * A swipe with no direction at all is given one.
     *
     * <p>The palette's own swipes all carry a direction, but a control a game brought
     * with it may not, and a swipe that goes nowhere is a tap the player did not ask
     * for.
     */
    @Test
    fun aPaletteSwipeWithNoDirectionGetsOne() {
        val control = GamePalette.Control()
        control.name = "Swipe"
        control.key = "KEYCODE_DPAD_UP"
        control.code = KeyCatalog.codeOf("KEYCODE_DPAD_UP")
        control.type = "swipe"

        val b = MapDocument.bindingFromPalette(control)

        assertEquals(MapDocument.DEFAULT_SWIPE_DY, b.dy, 0.0001f)
        assertEquals(0f, b.dx, 0.0001f)
    }

    /**
     * A stick's key turned into a swipe does not keep the stick's throw.
     *
     * <p>The engine's end point of a swipe is the start point plus the direction, and the
     * stick's throw is a direction of one screen: a key that was a stick's "up" became a
     * swipe that travelled a whole screen, and the player asked for a flick.
     */
    @Test
    fun aSticksKeyTurnedIntoASwipeDoesNotKeepTheThrow() {
        val b = MapDocument.Binding()
        b.key = "KEYCODE_W"
        b.code = KeyCatalog.codeOf("KEYCODE_W")
        b.type = "joystick"
        // The stick's throw: up.
        b.dx = 0f
        b.dy = -1f

        b.type = "swipe"

        assertEquals(MapDocument.DEFAULT_SWIPE_DY, b.dy, 0.0001f)
        assertEquals(0f, b.dx, 0.0001f)
    }

    /**
     * A control that becomes a swipe gets a direction.
     *
     * <p>A swipe with no direction is a tap: the finger goes down and comes straight back
     * up, and the control the player chose as a swipe does nothing a tap does not.
     */
    @Test
    fun aControlThatBecomesASwipeGetsADirection() {
        val b = MapDocument.Binding()
        b.type = "swipe"
        assertEquals(MapDocument.DEFAULT_SWIPE_DY, b.dy, 0.0001f)
        assertEquals(0f, b.dx, 0.0001f)
    }

    /**
     * A stick's key turned into something else does not keep the throw either.
     */
    @Test
    fun aSticksKeyTurnedIntoATapDoesNotKeepTheThrow() {
        val b = MapDocument.Binding()
        b.key = "KEYCODE_W"
        b.code = KeyCatalog.codeOf("KEYCODE_W")
        b.type = "joystick"
        b.dx = 0f
        b.dy = -1f

        b.type = "tap"

        assertEquals(0f, b.dx, 0.0001f)
        assertEquals(0f, b.dy, 0.0001f)
    }

    /**
     * An analog stick needs two axes, and both of them have to be axes.
     *
     * <p>A pad's button is a key and not an axis. The engine packs it into a number of
     * its own all the same, and the stick's vertical axis is then an axis no pad reports
     * -- while the board draws the stick as one disc, so nothing on screen says why.
     */
    @Test
    fun anAnalogStickWhoseSecondAxisIsAButtonIsNotUsable() {
        val b = MapDocument.Binding()
        b.key = "AXIS_X+"
        b.code = KeyCatalog.codeOf("AXIS_X+")
        b.type = MapDocument.TYPE_ANALOG_STICK
        b.axisY = "AXIS_Y+"
        b.axisYCode = KeyCatalog.codeOf("AXIS_Y+")
        assertTrue(MapDocument.isUsable(b))

        b.axisY = "KEYCODE_BUTTON_A"
        b.axisYCode = KeyCatalog.codeOf("KEYCODE_BUTTON_A")
        assertFalse(MapDocument.isUsable(b))
    }

    /**
     * The layout's own rule: what may be pushed to the engine.
     *
     * <p>A document that does not exist is refused -- there is nothing to push, and
     * "Mapping on" over no map would be a lie. A document that exists but maps nothing is
     * pushed: the player launched a game that has no keys yet, and the mapper is armed
     * over an empty map.
     */
    @Test
    fun aLayoutThatIsNotThereMayNotBePushed() {
        assertFalse(layoutIsPushable(""))
        assertTrue(layoutIsPushable("1 0 0 0 0 0"))
    }

    // -------------------------------------------------------------------------------------
    // Where a new control goes
    // -------------------------------------------------------------------------------------

    /** A document on a 1600 x 1000 screen, which is the shape the port's own screens are. */
    private fun board(): MapDocument {
        val document = MapDocument()
        document.applyScreen(1600f, 1000f, 1f)
        return document
    }

    /** A control of the layout's own size, at a place of its own. */
    private fun control(document: MapDocument, x: Float, y: Float,
                        sizeDp: Float = 100f): MapDocument.Binding {
        val b = MapDocument.Binding()
        b.sizeDp = sizeDp
        b.x = x
        b.y = y
        document.bindings.add(b)
        return b
    }

    /**
     * A new control goes to the bottom middle of the screen.
     *
     * <p>It is the one place the thumb rests, and it is the same place every time: a
     * control that lands somewhere else is a control the player has to hunt for.
     */
    @Test
    fun aNewControlGoesToTheBottomMiddle() {
        val document = board()
        val spot = document.newControlSpot(100f)
        assertEquals(0.5f, spot.x, 0.0001f)
        assertEquals(MapDocument.NEW_CONTROL_Y, spot.y, 0.0001f)
    }

    /**
     * A new POV lands in the middle of the screen.
     *
     * <p>It is the sight: the place the view is centred on, the way the middle of a
     * screen is where a gun's own sight is. Every other control goes to the bottom,
     * where the thumb rests, and the sight is not pressed at all.
     */
    @Test
    fun aNewPovLandsInTheMiddleOfTheScreen() {
        val document = board()
        val b = MapDocument.Binding()
        b.type = MapDocument.TYPE_POV
        val spot = document.newControlSpot(b)
        assertEquals(MapDocument.LOOK_SPOT_X, spot.x, 0.0001f)
        assertEquals(MapDocument.LOOK_SPOT_Y, spot.y, 0.0001f)
    }

    /**
     * The free look lands in the middle as well.
     *
     * <p>It is the other half of the sight: the middle mouse button's look, and the
     * look the view is centred on.
     */
    @Test
    fun aNewFreeLookLandsInTheMiddleOfTheScreen() {
        val document = board()
        val b = MapDocument.Binding()
        b.type = MapDocument.TYPE_FREE_LOOK
        val spot = document.newControlSpot(b)
        assertEquals(MapDocument.LOOK_SPOT_X, spot.x, 0.0001f)
        assertEquals(MapDocument.LOOK_SPOT_Y, spot.y, 0.0001f)
    }

    /**
     * A look's place is its own, whatever else is on the board.
     *
     * <p>The sight is in the middle of the screen and not where the other controls go,
     * so a control that is already there does not push it to one side.
     */
    @Test
    fun aNewPovLandsInTheMiddleWithTheBoardFull() {
        val document = board()
        control(document, 0.5f, MapDocument.NEW_CONTROL_Y)
        val b = MapDocument.Binding()
        b.type = MapDocument.TYPE_POV
        val spot = document.newControlSpot(b)
        assertEquals(MapDocument.LOOK_SPOT_X, spot.x, 0.0001f)
        assertEquals(MapDocument.LOOK_SPOT_Y, spot.y, 0.0001f)
    }

    /**
     * A control with one key says the key on its round.
     *
     * <p>The board is where the keys are placed and the keys are read there, and the
     * player is pressing the key -- not the control's name.
     */
    @Test
    fun aControlWithOneKeySaysTheKey() {
        val b = MapDocument.Binding()
        b.key = "KEYCODE_F"
        b.name = "Fire"
        assertEquals("F", b.boardLabel())
    }

    /**
     * A mouse button says its own name.
     */
    @Test
    fun aMouseButtonSaysItsOwnName() {
        val b = MapDocument.Binding()
        b.key = "MOUSE_LEFT"
        b.name = "Fire"
        assertEquals("MOUSE_LEFT", b.boardLabel())
    }

    /**
     * A control with several keys says its name.
     *
     * <p>A stick is four keys and an analog stick is two axes, and neither of them has
     * one button to show.
     */
    @Test
    fun aControlWithSeveralKeysSaysItsName() {
        val stick = MapDocument.Binding()
        stick.key = "KEYCODE_W"
        stick.type = "joystick"
        stick.name = "Move"
        assertEquals("Move", stick.boardLabel())

        val analog = MapDocument.Binding()
        analog.key = "AXIS_X+"
        analog.type = MapDocument.TYPE_ANALOG_STICK
        analog.name = "Analog stick"
        assertEquals("Analog stick", analog.boardLabel())
    }

    /**
     * A second sight does not land on the first one.
     *
     * <p>Two rounds on one another are one round: the player sees one of them and does
     * not know the other is there. The second sight goes to the bottom, like every other
     * control, and the player drags it where it belongs.
     */
    @Test
    fun aSecondSightDoesNotLandOnTheFirst() {
        val document = board()
        val pov = MapDocument.Binding()
        pov.type = MapDocument.TYPE_POV
        pov.x = MapDocument.LOOK_SPOT_X
        pov.y = MapDocument.LOOK_SPOT_Y
        document.bindings.add(pov)
        val b = MapDocument.Binding()
        b.type = MapDocument.TYPE_FREE_LOOK
        val spot = document.newControlSpot(b)
        assertTrue(
            "the second sight is on the first one: " + spot.x + "/" + spot.y,
            Math.abs(spot.x - MapDocument.LOOK_SPOT_X) > 0.01f
                    || Math.abs(spot.y - MapDocument.LOOK_SPOT_Y) > 0.01f,
        )
        assertEquals(MapDocument.NEW_CONTROL_Y, spot.y, 0.0001f)
    }

    /**
     * The second control does not land on the first one.
     *
     * <p>Two controls in one place are one control: the player cannot tell them apart,
     * and the one behind the other cannot be hit.
     */
    @Test
    fun theNextControlDoesNotLandOnTheOneBeforeIt() {
        val document = board()
        val first = document.newControlSpot(100f)
        control(document, first.x, first.y)
        val second = document.newControlSpot(100f)
        assertTrue(
            "the second control is on the first one: " + second.x,
            Math.abs(second.x - first.x) > 0.01f,
        )
        assertEquals(MapDocument.NEW_CONTROL_Y, second.y, 0.0001f)
    }

    /**
     * A row of new controls spreads out along the bottom, and none of them is on another.
     *
     * <p>Six controls of a key's own size are six places, and the distance between any
     * two of them is the control's own width -- so a finger can tell them apart.
     */
    @Test
    fun aRowOfNewControlsDoesNotOverlap() {
        val document = board()
        val spots = ArrayList<MapDocument.Spot>()
        for (i in 0 until 6) {
            val spot = document.newControlSpot(100f)
            control(document, spot.x, spot.y)
            spots.add(spot)
        }
        for (a in spots) {
            for (b in spots) {
                if (a === b) {
                    continue
                }
                val dx = Math.abs(a.x - b.x) * 1600f
                val dy = Math.abs(a.y - b.y) * 1000f
                assertTrue(
                    "two controls are on one another: " + a.x + " and " + b.x,
                    dx >= 100f || dy >= 100f,
                )
            }
        }
    }

    /**
     * A new control does not land on a control the layout already has.
     *
     * <p>The catalogue's own layout has controls in it, and a new one that lands on one of
     * them is a control that cannot be reached.
     */
    @Test
    fun aNewControlDoesNotLandOnAnOldOne() {
        val document = board()
        val old = control(document, 0.5f, MapDocument.NEW_CONTROL_Y)
        val spot = document.newControlSpot(100f)
        val dx = Math.abs(spot.x - old.x) * 1600f
        val dy = Math.abs(spot.y - old.y) * 1000f
        assertTrue(
            "the new control is on the old one: " + spot.x,
            dx >= 100f || dy >= 100f,
        )
    }

    /**
     * A stick is three times the width of a key, and it keeps a stick's gap.
     *
     * <p>The step between two places is the control's own width, so a stick and a key do
     * not land on one another either.
     */
    @Test
    fun aBigControlKeepsItsOwnGap() {
        val document = board()
        val stick = document.newControlSpot(192f)
        control(document, stick.x, stick.y, 192f)
        val key = document.newControlSpot(100f)
        val dx = Math.abs(key.x - stick.x) * 1600f
        assertTrue("the key is on the stick: " + key.x, dx >= (192f + 100f) / 2f)
    }

    /**
     * A place the player freed is free again.
     *
     * <p>The place is worked out from the layout as it is now, so a control the player
     * dragged away leaves its place for the next one.
     */
    @Test
    fun aPlaceThePlayerFreedIsFreeAgain() {
        val document = board()
        val first = document.newControlSpot(100f)
        val b = control(document, first.x, first.y)
        document.newControlSpot(100f)
        // The player drags the first control away from the bottom.
        b.y = 0.2f
        val again = document.newControlSpot(100f)
        assertEquals(0.5f, again.x, 0.0001f)
        assertEquals(MapDocument.NEW_CONTROL_Y, again.y, 0.0001f)
    }

    /**
     * A look with no number of its own starts at the default.
     *
     * <p>The default is the speed that makes the touch travel the same physical distance as
     * the mouse, and the neutral one -- the touch moving a screen pixel for every mouse
     * pixel -- is several times too fast on a desktop, so the player reached for the slider
     * every single time.
     */
    @Test
    fun aLookWithNoNumberOfItsOwnStartsAtTheDefault() {
        val json = "{\"bindings\":[" +
            "{\"key\":\"MOUSE_MOVE\",\"type\":\"pov\"}]}"

        val document = MapDocument.parse(json)
        document.applyDefaultSensitivity(0.2f, 0.2f)

        assertEquals(0.2f, document.bindings[0].sensX, 0.0001f)
        assertEquals(0.2f, document.bindings[0].sensY, 0.0001f)
        // And the record the engine reads carries it: the eighth number is the
        // horizontal sensitivity and the eleventh the vertical one.
        val fields = javaSplit(javaSplit(document.toSpec(), "\n")[1], " ")
        assertEquals("0.2", fields[7])
        assertEquals("0.2", fields[10])
    }

    /**
     * A look whose number was given keeps it.
     *
     * <p>The default is for the looks nobody has given a number to. A number that was given
     * -- by the file, or by the player at the slider -- is the player's own.
     */
    @Test
    fun aLookWhoseNumberWasGivenKeepsIt() {
        val json = "{\"bindings\":[" +
            "{\"key\":\"MOUSE_MOVE\",\"type\":\"pov\"," +
            "\"sensitivity\":0.5,\"sensitivityY\":0.4}]}"

        val document = MapDocument.parse(json)
        document.applyDefaultSensitivity(0.2f, 0.2f)

        assertEquals(0.5f, document.bindings[0].sensX, 0.0001f)
        assertEquals(0.4f, document.bindings[0].sensY, 0.0001f)
    }

    /**
     * The default is not written into the file.
     *
     * <p>It is the machine's own number -- the speed that matches this mouse on this
     * screen -- and a file that carries it freezes it: another mouse, another screen, and
     * the number has to follow. A number the player gave is in the file.
     */
    @Test
    fun theDefaultIsNotWrittenIntoTheFile() {
        val json = "{\"bindings\":[" +
            "{\"key\":\"MOUSE_MOVE\",\"type\":\"pov\"}]}"

        val document = MapDocument.parse(json)
        document.applyDefaultSensitivity(0.2f, 0.2f)
        assertFalse(document.toJson().contains("sensitivity"))

        document.bindings[0].sensX = 0.75f
        document.bindings[0].sensXGiven = true
        assertTrue(document.toJson().contains("\"sensitivity\":0.75"))
    }

    /**
     * A number the player gave is in the file, even when it is the default.
     *
     * <p>The default is the machine's own number, and a number the player typed is the
     * player's own. On a 160 dpi display with an 800 dpi mouse the default is exactly
     * 0.20 -- which is also a step of the slider -- so a player who sets the slider to
     * the number the panel shows would have their own number dropped, and the look
     * would follow the machine again on the next mouse.
     */
    @Test
    fun aNumberThePlayerGaveIsInTheFileEvenWhenItIsTheDefault() {
        val json = "{\"bindings\":[" +
            "{\"key\":\"MOUSE_MOVE\",\"type\":\"pov\"}]}"

        val document = MapDocument.parse(json)
        document.applyDefaultSensitivity(0.2f, 0.2f)
        document.bindings[0].sensX = 0.2f
        document.bindings[0].sensXGiven = true

        assertTrue(document.toJson().contains("\"sensitivity\":0.2"))
    }

    /**
     * A file that carries the number keeps it, default or not.
     *
     * <p>The round trip is the whole point: the file is read, the number is the player's
     * own from that moment, and it is written back. A number that equals the default
     * used to be dropped on the way out, so the second read of the file had no number
     * at all and the look had gone back to following the machine.
     */
    @Test
    fun aFileThatCarriesTheNumberKeepsItThroughTheRoundTrip() {
        val json = "{\"bindings\":[" +
            "{\"key\":\"MOUSE_MOVE\",\"type\":\"pov\",\"sensitivity\":0.2}]}"

        val document = MapDocument.parse(json)
        document.applyDefaultSensitivity(0.2f, 0.2f)

        assertEquals(0.2f, document.bindings[0].sensX, 0.0001f)
        assertTrue(document.toJson().contains("\"sensitivity\":0.2"))
    }
}
