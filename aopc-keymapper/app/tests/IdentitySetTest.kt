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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The whole set of identities, as one document.
 *
 * <p>The import and the export are the whole set and not one identity, so the rules
 * under test are the rules of a file with many identities in it: every one of them
 * comes back, the cpuinfo goes with the identity that needs it, and a file that is
 * broken is refused rather than half-read.
 */
class IdentitySetTest {

    /** The port's own table: what every identity is built on. */
    private val base = "" +
        "ro.product.model=SM-X910\n" +
        "ro.product.brand=samsung\n" +
        "ro.soc.model=SM8550-AC\n" +
        "ro.build.fingerprint=samsung/x/x:17/A/B/C:user/release-keys\n"

    /** One identity: the OnePlus the port ships with. */
    private fun oneplus(): IdentityProfile = IdentityProfile.fromFacts(
        "oneplus-hd1907",
        "OnePlus HD1907",
        "the shipped capture",
        "none",
        IdentityFacts(
            brand = "oneplus",
            manufacturer = "OnePlus",
            model = "HD1907",
            device = "HD1907",
            product = "HD1907",
            board = "HD1907",
            platform = "msm8550",
            hardware = "qcom",
            socManufacturer = "QTI",
            socModel = "SM8550",
            displaySeries = "OnePlus HD1907",
            android = "17",
            sdk = "37",
            buildId = "BP1A.260605.005",
            incremental = "4f1c8e2a70",
            buildHost = "oneplus-build-12",
            securityPatch = "2026-06-05",
            characteristics = "default",
            buildDate = "Sat Jun  6 05:00:00 UTC 2026",
            buildDateUtc = "Sat Jun  6 05:00:00 UTC 2026",
            officialRelease = true,
        ),
    )

    /** The other identity: the Samsung, which needs a cpuinfo of its own. */
    private fun samsung(): IdentityProfile = IdentityProfile.fromFacts(
        "samsung-s22-ultra",
        "Samsung Galaxy S22 Ultra",
        "the shipped capture",
        "cpuinfo",
        IdentityFacts(
            brand = "samsung",
            manufacturer = "Samsung",
            model = "SM-S908B",
            device = "b0qksx",
            product = "b0qksx",
            board = "b0qksx",
            platform = "sdm8450",
            hardware = "qcom",
            socManufacturer = "QTI",
            socModel = "SM8450",
            displaySeries = "SM-S908B",
            android = "17",
            sdk = "37",
            buildId = "CP2A.260605.016",
            incremental = "7e5b0c9d14",
            buildHost = "samsung-build-3",
            securityPatch = "2026-06-05",
            characteristics = "default",
            buildDate = "Sat Jun  6 05:00:00 UTC 2026",
            buildDateUtc = "Sat Jun  6 05:00:00 UTC 2026",
            officialRelease = true,
        ),
    )

    /** The guest cpuinfo an identity carries with it. */
    private val cpuinfo = "Hardware : Qualcomm Technologies, Inc SM8450\n"

    @Test
    fun theWholeSetComesBackFromItsOwnDocument() {
        val profiles = listOf(oneplus(), samsung())
        val text = IdentitySet.document(
            profiles,
            base,
            mapOf("samsung-s22-ultra" to cpuinfo),
        )

        val set = IdentitySet.parse(text)
        assertNotNull("the document the app wrote has to read back", set)
        val identities = set!!.identities
        assertEquals(2, identities.size)
        assertEquals("oneplus-hd1907", identities[0].profile.name)
        assertEquals("samsung-s22-ultra", identities[1].profile.name)
        assertEquals("OnePlus HD1907", identities[0].profile.title)
        assertEquals("SM-S908B", identities[1].profile.facts.model)
        assertEquals("SM8450", identities[1].profile.facts.socModel)
        assertEquals("cpuinfo", identities[1].profile.needs)
    }

    @Test
    fun theCpuinfoGoesWithTheIdentityThatNeedsIt() {
        val text = IdentitySet.document(
            listOf(oneplus(), samsung()),
            base,
            mapOf("samsung-s22-ultra" to cpuinfo),
        )

        val set = IdentitySet.parse(text)
        assertNotNull(set)
        val identities = set!!.identities
        assertEquals(cpuinfo, identities[1].cpuinfo)
        assertNull("the identity with no cpuinfo of its own carries none", identities[0].cpuinfo)
    }

    @Test
    fun aFileWithoutAMarkerIsOneIdentity() {
        // The way the app wrote one identity before the set existed: the file IS the
        // profile, and it still reads.
        val text = oneplus().document(oneplus().buildTable(base))
        assertTrue("the old way of writing has no marker in it", !text.contains("@identity "))

        val set = IdentitySet.parse(text)
        assertNotNull("the old export is a library of one", set)
        assertEquals(1, set!!.identities.size)
        assertEquals("oneplus-hd1907", set.identities[0].profile.name)
    }

    @Test
    fun aBlockThatIsNotAProfileIsRefused() {
        val text = "" +
            "# aopc identity library: 1\n" +
            "# identities: 1\n" +
            "@identity broken\n" +
            "this is not a property table\n"

        assertNull("a block that is not a profile is a broken file", IdentitySet.parse(text))
    }

    @Test
    fun aMarkerThatNamesAnotherIdentityIsRefused() {
        val profile = oneplus()
        val text = "" +
            "# aopc identity library: 1\n" +
            "# identities: 1\n" +
            "@identity somebody-else\n" +
            profile.document(profile.buildTable(base))

        assertNull(
            "a file that says one thing and means another is a broken file",
            IdentitySet.parse(text),
        )
    }

    @Test
    fun theDocumentSaysWhatItIs() {
        val text = IdentitySet.document(listOf(oneplus(), samsung()), base, emptyMap())
        assertTrue("the head says the format", text.startsWith("# " + IdentitySet.FORMAT))
        assertTrue("the head says how many", text.contains("# identities: 2"))
    }
}
