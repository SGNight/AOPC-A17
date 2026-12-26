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
 * The driver's own conf: the per-package file that carries the GPU's three strings.
 *
 * <p>The rule is one line: the identity's three strings replace the ones that are
 * there, and everything else in the file -- the player's own tuning -- stays.  A
 * revert that wrote the table back and left the conf alone would leave the game
 * reading the other identity's renderer, and that is the disagreement these files
 * exist to remove.
 */
class IdentityDricTest {

    /** The port's own three: the Galaxy Tab S9 Ultra's GPU. */
    private val portVendor = "Qualcomm"
    private val portRenderer = "Adreno (TM) 740"
    private val portSuffix = "V@0610.0 (GIT@5e2a3c1)"

    /** The other identity's three: the OnePlus 15's GPU. */
    private val otherVendor = "Qualcomm"
    private val otherRenderer = "Adreno (TM) 840"
    private val otherSuffix = "V@0842.46 (GIT@bd918c8d8b, Id7378d798a, 1781154747) (Date:06/11/26)"

    /** The player's own tuning, in a conf of their own. */
    private val playerConf = """<?xml version="1.0" encoding="UTF-8"?>
<driconf>
  <device>
    <application name="com.activision.callofduty.shooter" executable="com.activision.callofduty.shooter">
      <option name="force_gl_vendor" value="$otherVendor" />
      <option name="force_gl_renderer" value="$otherRenderer" />
      <option name="force_gl_version_suffix" value="$otherSuffix" />
      <option name="gl_disable" value="GL_EXT_disjoint_timer_query" />
      <option name="allow_gl_game" value="true" />
    </application>
  </device>
</driconf>
"""

    @Test
    fun theIdentitysThreeStringsAreWritten() {
        val conf = IdentityDric.build(
            "com.activision.callofduty.shooter",
            portVendor,
            portRenderer,
            portSuffix,
            null,
        )
        assertTrue("the vendor is missing", conf.contains("value=\"$portVendor\""))
        assertTrue("the renderer is missing", conf.contains("value=\"$portRenderer\""))
        assertTrue("the version's tail is missing", conf.contains("value=\"$portSuffix\""))
        assertTrue("the package is missing", conf.contains("name=\"com.activision.callofduty.shooter\""))
    }

    @Test
    fun thePlayersOwnOptionsSurvive() {
        val conf = IdentityDric.build(
            "com.activision.callofduty.shooter",
            portVendor,
            portRenderer,
            portSuffix,
            playerConf,
        )
        assertTrue(
            "the player's own option was dropped",
            conf.contains("gl_disable"),
        )
        assertTrue(
            "the player's own option was dropped",
            conf.contains("allow_gl_game"),
        )
    }

    @Test
    fun theOtherIdentitysStringsAreReplaced() {
        // This is the revert: the port's own three go into the file that carries
        // the other identity's three, and the other's are gone.
        val conf = IdentityDric.build(
            "com.activision.callofduty.shooter",
            portVendor,
            portRenderer,
            portSuffix,
            playerConf,
        )
        assertTrue(
            "the other identity's renderer is still there",
            !conf.contains(otherRenderer),
        )
        assertTrue(
            "the other identity's version tail is still there",
            !conf.contains(otherSuffix),
        )
        assertEquals(
            "the vendor is written twice",
            1,
            conf.split("force_gl_vendor").size - 1,
        )
        assertEquals(
            "the renderer is written twice",
            1,
            conf.split("force_gl_renderer").size - 1,
        )
    }

    @Test
    fun anEmptyVersionTailIsNotWritten() {
        val conf = IdentityDric.build(
            "com.activision.callofduty.shooter",
            portVendor,
            portRenderer,
            "",
            null,
        )
        assertTrue(
            "the version's tail was written without one",
            !conf.contains(IdentityDric.VERSION_SUFFIX),
        )
    }

    @Test
    fun theXmlsOwnRulesAreHonoured() {
        assertEquals("&amp;", IdentityDric.escapeXml("&"))
        assertEquals("&lt;", IdentityDric.escapeXml("<"))
        assertEquals("&gt;", IdentityDric.escapeXml(">"))
        assertEquals("&quot;", IdentityDric.escapeXml("\""))
    }
}
