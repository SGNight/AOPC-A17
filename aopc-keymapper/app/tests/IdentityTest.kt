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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The identity: the list of packages that carry it, and the identity itself.
 *
 * <p>The list is the contract between the player and the framework: the player writes
 * it, and the framework reads it at every fork. So the format is the thing under
 * test -- one package name per line, and nothing else.
 *
 * <p>The round trip matters most: the app writes the list back when the player flips
 * the switch, and the framework reads that file again at the next launch of the game.
 * So the list the app writes has to carry every other game, and not only the game
 * that was changed.
 */
class IdentityTest {

    /*
     * The fixture identity is deliberately NOT the port's shipping tablet.
     *
     * The suite tests the mechanism -- the table carries an identity, and the list the
     * app writes does not touch it -- not the device the port happens to claim today.
     * A fixture that names the real one makes the suite fail on the day the port's
     * identity changes, which is exactly the day the suite should keep passing.
     */
    private val fixtureModel = "Fixture-01"
    private val fixtureBrand = "fixture"

    /** The port's half: the property table, with the identity in it. The app only reads it. */
    private val props = """
        # the port's identity
        ro.product.brand=$fixtureBrand
        ro.product.model=$fixtureModel
        absent.ro.enable.native.bridge.exec
    """.trimIndent()

    /** The player's half: the packages that carry the identity. */
    private val list = """
        # the packages that carry the identity
        com.dts.freefiremax
        com.gamedevltd.modernstrike
    """.trimIndent()

    @Test
    fun aGameOnTheListCarriesTheIdentity() {
        val identity = Identity.parse(list, props)
        assertNotNull(identity)
        assertTrue(identity!!.enabled("com.dts.freefiremax"))
        assertTrue(identity.enabled("com.gamedevltd.modernstrike"))
    }

    @Test
    fun aGameThatIsNotOnTheListCarriesNothing() {
        // An app the list does not name gets no hook and no changed behaviour of any
        // kind, so this is the answer that matters.
        val identity = Identity.parse(list, props)!!
        assertFalse(identity.enabled("com.example.game"))
    }

    @Test
    fun turningTheSwitchOnAddsTheGame() {
        val identity = Identity.parse(list, props)!!
        val updated = identity.withEnabled("com.example.game", true)
        assertTrue(updated.enabled("com.example.game"))
        assertTrue(updated.text().contains("com.example.game"))
    }

    @Test
    fun turningTheSwitchOffRemovesTheGame() {
        val identity = Identity.parse(list, props)!!
        val updated = identity.withEnabled("com.dts.freefiremax", false)
        assertFalse(updated.enabled("com.dts.freefiremax"))
        assertFalse(updated.text().contains("com.dts.freefiremax"))
    }

    @Test
    fun theOtherGamesKeepTheirPlace() {
        // The list is the port's own: a switch that dropped the other games would take
        // their identity away with it.
        val identity = Identity.parse(list, props)!!
        val updated = identity.withEnabled("com.example.game", true)
        assertTrue(updated.enabled("com.dts.freefiremax"))
        assertTrue(updated.enabled("com.gamedevltd.modernstrike"))
        val off = updated.withEnabled("com.dts.freefiremax", false)
        assertFalse(off.enabled("com.dts.freefiremax"))
        assertTrue(off.enabled("com.gamedevltd.modernstrike"))
        assertTrue(off.enabled("com.example.game"))
    }

    @Test
    fun theWriteCarriesNoPropertyTable() {
        // The app writes the list and not the port's half: a write that carried a copy
        // of the property table would put a stale one on the device.
        val identity = Identity.parse(list, props)!!
        val written = identity.withEnabled("com.example.game", true).text()
        assertFalse(written.contains(fixtureModel))
        assertFalse(written.contains("ro.product.brand"))
    }

    @Test
    fun theWriteIsAListOfNames() {
        val identity = Identity.parse(list, props)!!
        val lines = identity.text().trim().split('\n')
        assertEquals(Identity.HEADER, lines[0])
        assertEquals("com.dts.freefiremax", lines[1])
        assertEquals("com.gamedevltd.modernstrike", lines[2])
    }

    @Test
    fun theWriteLeavesTheListItWasMadeFromAlone() {
        // A write that failed must not have changed what the page shows.
        val identity = Identity.parse(list, props)!!
        identity.withEnabled("com.example.game", true)
        assertFalse(identity.enabled("com.example.game"))
    }

    @Test
    fun aDocumentThatIsNotAListIsRefused() {
        // The old document was a JSON object with an "apps" section: that is not a list
        // of package names, and a file the framework cannot read is refused here rather
        // than written back.
        assertNull(Identity.parse("{\"version\":1,\"apps\":{}}"))
        assertNull(Identity.parse("com.example.game and a note"))
        assertNull(Identity.parse("com.example.game; rm -rf /"))
    }

    @Test
    fun anEmptyListIsAList() {
        // An empty file is a list with nothing in it: no game carries the identity.
        val identity = Identity.parse("")
        assertNotNull(identity)
        assertFalse(identity!!.enabled("com.example.game"))
        assertEquals(Identity.HEADER, identity.text().trim())
    }

    @Test
    fun aCommentAndABlankLineAreNotPackages() {
        val identity = Identity.parse("# a comment\n\ncom.example.game\n\n# another\n", props)
        assertNotNull(identity)
        assertTrue(identity!!.enabled("com.example.game"))
        assertEquals(1, identity.text().trim().split('\n').size - 1)
    }

    @Test
    fun aGameThatIsListedTwiceIsListedOnce() {
        val identity = Identity.parse("com.example.game\ncom.example.game\n", props)!!
        assertEquals(1, identity.text().trim().split('\n').size - 1)
    }

    @Test
    fun theIdentityLineNamesTheBrandAndTheModel() {
        val identity = Identity.parse(list, props)!!
        assertEquals("$fixtureBrand $fixtureModel", identity.identity())
    }

    @Test
    fun theIdentityIsEmptyWhenThePortHalfIsNotThere() {
        // The app does not have to have read the port's half: the page then shows the
        // switch and says nothing about the identity.
        val identity = Identity.parse(list)!!
        assertEquals("", identity.identity())
    }

    @Test
    fun anAbsentBrandIsNotAnEmptyOne() {
        // The table's own format: "absent.name" is a property that does not exist, which
        // is not the same answer as a name with no value. So a brand that is absent is
        // left out of the line, and not printed as a gap.
        val identity = Identity.parse(list, "absent.ro.product.brand\nro.product.model=$fixtureModel")!!
        assertEquals(fixtureModel, identity.identity())
    }

    /**
     * The list carries every package, in the file's order.
     *
     * <p>The home page marks every app that carries the identity, and the mark is the
     * whole list: a half list would mark half the apps and say nothing about the rest.
     */
    @Test
    fun theListCarriesEveryPackageInTheFilesOrder() {
        val identity = Identity.parse(list, props)!!
        assertEquals(
            listOf("com.dts.freefiremax", "com.gamedevltd.modernstrike"),
            identity.packages(),
        )
    }

    @Test
    fun aPackageNameIsAPackageName() {
        assertTrue(Identity.isPackageName("com.example.game"))
        assertTrue(Identity.isPackageName("com.example_game2"))
        assertFalse(Identity.isPackageName(""))
        assertFalse(Identity.isPackageName("com.example.game/../data"))
        assertFalse(Identity.isPackageName("com.example.game; rm -rf /"))
        assertFalse(Identity.isPackageName("com.example game"))
    }
}
