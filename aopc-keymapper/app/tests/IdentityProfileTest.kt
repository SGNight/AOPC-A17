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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * The identity's ten rows, and the builder that renders them.
 *
 * <p>A profile is the port's own table with one device's values in it, so the rules
 * under test are the rules of that shape: the nine names that move, the tenth that
 * is derived from three of them, the hygiene that stays whole, and the table the
 * builder hands to the daemon.
 *
 * <p>The builder is also checked against the profile that is checked in: the Kotlin
 * builder and the Python generator that made it are one rule in two languages, and
 * they have to agree about every device name.
 */
class IdentityProfileTest {

    /** The OnePlus profile's own facts: the built-in profile carries them. */
    private val oneplus = IdentityFacts(
        brand = "OnePlus",
        manufacturer = "OnePlus",
        model = "CPH2747",
        device = "OP611FL1",
        product = "CPH2747",
        board = "canoe",
        platform = "canoe",
        hardware = "qcom",
        socManufacturer = "QTI",
        socModel = "SM8850",
        gpu = "adreno",
        gpuModel = "Adreno 840",
        displaySeries = "OnePlus 15",
        android = "17",
        sdk = "37",
        buildId = "UKQ1.260605.004",
        incremental = "2606050004",
        buildHost = "oneplus-build-08",
        securityPatch = "2026-06-05",
        characteristics = "default",
        buildDate = "Fri Jun 05 00:00:00 UTC 2026",
        buildDateUtc = "1780617600",
    )

    /** The port's own guest cpuinfo names this SoC. */
    private val portHardware = "Qualcomm Technologies, Inc SM8550"

    @Test
    fun theTwelveRowsAreInTheOrderThePageShowsThem() {
        val rows = profile().rows()
        assertEquals(12, rows.size)
        assertEquals(
            listOf(
                "brand", "manufacturer", "model", "device", "product",
                "board", "platform", "soc", "chip", "gpu", "name", "fingerprint",
            ),
            rows.map { it.label },
        )
        assertEquals("ro.product.brand", rows[0].property)
        assertEquals("ro.product.manufacturer", rows[1].property)
        assertEquals("ro.product.model", rows[2].property)
        assertEquals("ro.product.device", rows[3].property)
        assertEquals("ro.product.name", rows[4].property)
        assertEquals("ro.product.board", rows[5].property)
        assertEquals("ro.board.platform", rows[6].property)
        assertEquals("ro.soc.model", rows[7].property)
        assertEquals("ro.chipname", rows[8].property)
        assertEquals("ro.hardware.egl", rows[9].property)
        assertEquals("ro.display.series", rows[10].property)
        assertEquals("ro.build.fingerprint", rows[11].property)
    }

    @Test
    fun theFingerprintIsDerivedAndTheOtherElevenMove() {
        val rows = profile().rows()
        assertFalse("the fingerprint is a function of the other names", rows[11].editable)
        for (row in rows.take(11)) {
            assertTrue(row.label, row.editable)
        }
    }

    @Test
    fun theFingerprintIsDerivedFromTheNamesItIsMadeOf() {
        // The fingerprint is the brand, the product and the device: the three names a
        // phone's fingerprint is made of.  A typed one would be a way to make the two
        // disagree.
        assertEquals(
            "OnePlus/CPH2747/OP611FL1:17/UKQ1.260605.004/2606050004:user/release-keys",
            profile().fingerprint(),
        )
        val changed = profile().withFact("ro.product.device", "LE2111")
        assertEquals(
            "OnePlus/CPH2747/LE2111:17/UKQ1.260605.004/2606050004:user/release-keys",
            changed.fingerprint(),
        )
    }

    @Test
    fun theBuiltTableKeepsThePortsOwnHygiene() {
        val base = portTable()
        val built = profile().buildTable(base)
        val hides = absentNames(base)
        assertTrue("the port's own table hides nothing", hides.isNotEmpty())
        assertEquals(hides, absentNames(built))
    }

    @Test
    fun theBuiltTableChangesNothingButTheDevicesNames() {
        val base = portTable()
        val builtTable = table(profile().buildTable(base))
        val baseTable = table(base)
        for (name in baseTable.keys) {
            if (name in IdentityProfile.DEVICE_NAMES) {
                continue
            }
            assertEquals(
                "the port's own name moved: " + name,
                baseTable[name],
                builtTable[name],
            )
        }
    }

    @Test
    fun everyValueInTheBuiltTableIsOneThePropertyLayerCanHold() {
        val built = profile().buildTable(portTable())
        for ((name, value) in table(built)) {
            if (value == null) {
                continue
            }
            assertTrue(
                name + " is " + value.length + " bytes",
                value.length < IdentityProfile.VALUE_MAX,
            )
        }
    }

    @Test
    fun theBuiltTableLeaksNothing() {
        val built = profile().buildTable(portTable())
        assertFalse(built.contains("ro.build.version.all_codenames"))
        assertFalse(built.contains("ro.product.locale"))
        assertEquals("OnePlus", table(built)["ro.product.brand"])
    }

    @Test
    fun theBuilderAgreesWithTheProfileThatIsCheckedIn() {
        // The Kotlin builder and the Python generator that made the checked-in
        // profile are one rule in two languages: they have to agree about every
        // device name, or one of them is a lie.
        val assetTable = table(asset("oneplus-15.env"))
        val builtTable = table(profile().buildTable(portTable()))
        for (name in IdentityProfile.DEVICE_NAMES) {
            // Both sides have to agree about whether the name is there at all: a name
            // the generator left out and the builder wrote is a disagreement too.
            assertEquals(
                "the builder and the generator disagree about " + name,
                assetTable.containsKey(name),
                builtTable.containsKey(name),
            )
            if (!assetTable.containsKey(name)) {
                continue
            }
            assertEquals(
                "the builder and the generator disagree about " + name,
                assetTable[name],
                builtTable[name],
            )
        }
    }

    @Test
    fun theBuilderProducesTheVeryTableTheGeneratorProduced() {
        // The whole table, not only the device names: the Kotlin builder and the
        // Python generator are one rule in two languages, and a table that agrees
        // about the names can still disagree about everything else.  The profiles
        // that ship are the ones the generator wrote, so they are the reference.
        val base = portTable()
        // Only the ones that ship: the port's own tablet is in the catalogue and it
        // is not a shipped profile -- it is the identity the port already claims.
        val shipped = DeviceCatalog.entries()
            .filter { File(assetDirectory(), it.name + ".env").isFile }
        assumeTrue("no profile ships", shipped.isNotEmpty())
        for (entry in shipped) {
            val profile = IdentityProfile.fromFacts(
                entry.name,
                entry.title,
                "the test",
                "none",
                entry.facts,
            )
            assertEquals(
                "the builder and the generator disagree about " + entry.name,
                table(File(assetDirectory(), entry.name + ".env").readText()),
                table(profile.buildTable(base)),
            )
        }
    }

    @Test
    fun aFactThatIsEmptyLeavesThePortsOwnValueAlone() {
        // A capture that could not read a phone's hardware writes nothing, and the
        // port's own hardware stays: an empty "ro.hardware" is a tell of its own.
        val base = portTable()
        val profile = IdentityProfile.fromFacts(
            "oneplus-15",
            "OnePlus 15",
            "the test",
            "none",
            oneplus.copy(hardware = ""),
        )
        val built = table(profile.buildTable(base))
        assertEquals("qcom", built["ro.hardware"])
        assertEquals("qcom", built["ro.boot.hardware"])
    }

    @Test
    fun theDocumentIsTheProfileHeaderAndItsTable() {
        // A profile the app writes and a profile that ships read the same way: the
        // header says what the profile is, and the table under it is the port's own
        // table with this device's names in it.
        val base = portTable()
        val profile = profile()
        val built = profile.buildTable(base)
        val document = profile.document(built)
        val parsed = IdentityProfile.parse(document)
        assertTrue("the document does not parse", parsed != null)
        assertEquals(profile.name, parsed!!.name)
        assertEquals(profile.title, parsed.title)
        assertEquals(profile.facts.model, parsed.facts.model)
        assertEquals(profile.facts.brand, parsed.facts.brand)
        assertEquals(profile.fingerprint(), parsed.fingerprint())
        // and the table under the header is the table that was built
        assertEquals(table(built).keys, table(document).keys)
    }

    @Test
    fun theImportCheckTakesWhatThePortWouldTake() {
        val base = portTable()
        val good = profile().buildTable(base)
        assertEquals(emptyList<String>(), IdentityProfile.validate(good, base))

        // A name that is there twice: the reader takes the last one.
        assertTrue(
            IdentityProfile.validate(good + "\nro.product.model=Twice\n", base).isNotEmpty(),
        )
        // A value the property layer would cut.
        assertTrue(
            IdentityProfile.validate(
                good + "\nro.product.long=" + "x".repeat(92) + "\n",
                base,
            ).isNotEmpty(),
        )
        // The platform's codename list.
        assertTrue(
            IdentityProfile.validate(
                good + "\nro.build.version.all_codenames=REL\n",
                base,
            ).isNotEmpty(),
        )
        // Another Android version: the framework does not let the table write it.
        assertTrue(
            IdentityProfile.validate(
                good.replace("ro.build.version.release=17", "ro.build.version.release=14"),
                base,
            ).isNotEmpty(),
        )
        // A hide that is not there: the port's hides are not the player's to drop.
        assertTrue(
            IdentityProfile.validate(good.replace("absent.ro.arch\n", ""), base).isNotEmpty(),
        )
    }

    @Test
    fun theImportCheckRefusesAnEmptyValue() {
        // An empty value is not a name: the table keeps the port's own value for
        // one, so the page would show a name that is not the name that gets
        // installed.
        val base = portTable()
        val good = profile().buildTable(base)
        assertTrue(
            IdentityProfile.validate(good + "\nro.product.board=\n", base).isNotEmpty(),
        )
    }

    @Test
    fun theFingerprintRowIsNeverAMalformedFingerprint() {
        // A name that is empty leaves the port's own fingerprint in the table, and
        // a fingerprint with a hole in it ("/CPH2747/OP611FL1:17/...") is
        // not a fingerprint: the row shows nothing rather than that.
        val empty = IdentityProfile.fromFacts(
            "oneplus-15",
            "OnePlus 15",
            "the test",
            "none",
            oneplus.copy(brand = ""),
        )
        val row = empty.rows().first { it.property == "ro.build.fingerprint" }
        assertEquals("", row.value)
    }

    @Test
    fun aDocumentThatIsNotAProfileIsRefused() {
        assertNull(IdentityProfile.parse("this is not a property"))
        assertNull(IdentityProfile.parse("ro.product.model"))
    }

    @Test
    fun aProfileNameIsASafeFileName() {
        // The name becomes a file name under the app's own directory and a file name
        // under the player's own storage, and the daemon refuses a path it cannot
        // write.
        assertTrue(IdentityProfile.safeName("oneplus-15"))
        assertFalse(IdentityProfile.safeName("oneplus/9-pro"))
        assertFalse(IdentityProfile.safeName("oneplus.9-pro"))
        assertFalse(IdentityProfile.safeName("oneplus 9-pro"))
        assertFalse(IdentityProfile.safeName("OnePlus-9-Pro"))
        assertFalse(IdentityProfile.safeName(""))
    }

    @Test
    fun thePortsOwnTableIsTheDefault() {
        // The default is the port's own table, read through the daemon: it is not a
        // file in the app's own directory, and the page lists it first.
        val entry = DeviceCatalog.defaultEntry()
        val base = portTable()
        val profile = IdentityProfile.fromTable(
            entry.name,
            entry.title,
            IdentityProfile.SOURCE_DEFAULT,
            base,
            entry.facts.gpuModel,
        )
        assertNotNull("the port's own table did not parse", profile)
        val facts = profile!!.facts
        assertEquals("SM-X910", facts.model)
        // The device and the product are Samsung's own codenames and not the model
        // code: that is what a real SM-X910 answers.
        assertEquals("gts9uwifi", facts.device)
        assertEquals("gts9uwifixx", facts.product)
        assertEquals("kalama", facts.platform)
        assertEquals("SM8550-AC", facts.socModel)
        assertEquals("adreno", facts.gpu)
        // The build id is the table's own, and the fingerprint is made of the three
        // names and the build layer.
        assertEquals("CP2A.260605.016", facts.buildId)
        assertEquals("X910XXU6FZK2", facts.incremental)
        assertEquals("2026-11-05", facts.securityPatch)
        assertEquals(
            "samsung/gts9uwifixx/gts9uwifi:17/CP2A.260605.016/X910XXU6FZK2:user/release-keys",
            profile.fingerprint(),
        )
        // And the table it builds is the port's own table.
        val built = table(profile.buildTable(base))
        assertEquals(table(base)["ro.product.model"], built["ro.product.model"])
        assertEquals("CP2A.260605.016", built["ro.build.id"])
    }

    @Test
    fun applyingTheDefaultLeavesThePortsOwnTableAsItIs() {
        // The mapper's default IS the port's own table, so building it must give the
        // same table back: every name the port's table carries keeps its value, and
        // the only names the build adds are the platform's own version names -- which
        // the port answers anyway -- and the build id.
        //
        // This is the rule that keeps the mapper from overwriting the port's own
        // identity: the description, the flavor and ro.build.product are made of the
        // product name and the device codename, and the model code is not one of
        // them, so the default writes back what is already there.
        val entry = DeviceCatalog.defaultEntry()
        val base = portTable()
        val profile = IdentityProfile.fromTable(
            entry.name,
            entry.title,
            IdentityProfile.SOURCE_DEFAULT,
            base,
            entry.facts.gpuModel,
        )
        assertNotNull("the port's own table did not parse", profile)
        val baseTable = table(base)
        val built = table(profile!!.buildTable(base))
        for ((name, value) in baseTable) {
            assertTrue("the default dropped " + name, built.containsKey(name))
            assertEquals(
                "the default moved the port's own " + name,
                value,
                built[name],
            )
        }
        for (name in built.keys) {
            if (name in baseTable) {
                continue
            }
            assertTrue(
                "the default added " + name + " and it is not a device name",
                name in IdentityProfile.DEVICE_NAMES,
            )
        }
    }

    @Test
    fun aBrandNewIdentityHasAFreshBuildLayer() {
        val entry = DeviceCatalog.entries().first { it.name == "oneplus-15" }
        val fresh = IdentityProfile.fresh(entry, 1780617600L, portHardware)
        assertNotEquals("the build id is the old one", entry.facts.buildId, fresh.facts.buildId)
        assertEquals(10, fresh.facts.incremental.length)
        assertTrue(
            "the incremental is not hex: " + fresh.facts.incremental,
            fresh.facts.incremental.all { it in "0123456789abcdef" },
        )
        assertEquals("Fri Jun 05 00:00:00 UTC 2026", fresh.facts.buildDate)
        assertEquals("1780617600", fresh.facts.buildDateUtc)
        // The device's own names do not move: it is the same device, on a build
        // layer that was never on a shelf.
        assertEquals(entry.facts.model, fresh.facts.model)
        assertEquals(entry.facts.brand, fresh.facts.brand)
        assertEquals(entry.facts.device, fresh.facts.device)
    }

    @Test
    fun theCatalogueHoldsRealDevicesWithTheirOwnNames() {
        val entries = DeviceCatalog.entries()
        assertTrue("the catalogue is too small", entries.size >= 3)
        for (entry in entries) {
            assertTrue(entry.name, IdentityProfile.safeName(entry.name))
            assertTrue(entry.name, entry.title.isNotEmpty())
            assertTrue(entry.name, entry.facts.brand.isNotEmpty())
            assertTrue(entry.name, entry.facts.manufacturer.isNotEmpty())
            assertTrue(entry.name, entry.facts.model.isNotEmpty())
            assertTrue(entry.name, entry.facts.device.isNotEmpty())
            assertTrue(entry.name, entry.facts.product.isNotEmpty())
            assertTrue(entry.name, entry.facts.board.isNotEmpty())
            assertTrue(entry.name, entry.facts.platform.isNotEmpty())
            assertTrue(entry.name, entry.facts.socModel.isNotEmpty())
            assertTrue(entry.name, entry.facts.displaySeries.isNotEmpty())
            // The GPU's name is a property and the GPU's model is the identity's own
            // record: every device in the catalogue has both.
            assertTrue(entry.name, entry.facts.gpu.isNotEmpty())
            assertTrue(entry.name, entry.facts.gpuModel.isNotEmpty())
        }
        // The port's own device is the first of them: it is the default, and the
        // other four are the devices the port needs now.  Every name in it is
        // editable on the page, so another one is a row away.
        assertEquals(
            listOf(
                "samsung-sm-x910",
                "oneplus-15",
                "samsung-s22",
                "samsung-galaxy-z-fold3",
                "xiaomi-14-pro",
            ),
            entries.map { it.name },
        )
    }

    @Test
    fun aProfileThatNeedsACpuinfoOfItsOwnSaysSo() {
        val samsung = DeviceCatalog.entries().first { it.name == "samsung-s22" }
        val oneplus = DeviceCatalog.entries().first { it.name == "oneplus-15" }
        assertEquals(
            "cpuinfo",
            IdentityProfile.fresh(samsung, 1780617600L, portHardware).needs,
        )
        // The OnePlus is a Snapdragon 8 Elite Gen 5 now (SM8850), and the port's own guest
        // cpuinfo names the SM8550: so it needs a cpuinfo of its own too.
        assertEquals(
            "cpuinfo",
            IdentityProfile.fresh(oneplus, 1780617600L, portHardware).needs,
        )
    }

    @Test
    fun theGpuNameIsADeviceNameAndTheGpuModelIsNot() {
        // The GPU's NAME is the one a phone carries in a property, and it is the one
        // the game's own code reads: ro.hardware.egl.  So it is a device name, and an
        // identity may move it.
        assertTrue(
            "the GPU's name is not a device name",
            IdentityProfile.DEVICE_NAMES.contains("ro.hardware.egl"),
        )
        assertTrue(
            "the GPU's name is not a device name",
            IdentityProfile.DEVICE_NAMES.contains("ro.hardware.vulkan"),
        )
        // The GPU's MODEL -- "Adreno 730" -- is in no property at all, so the table
        // must not carry one: a property no phone has is a tell of its own.
        val built = profile().buildTable(portTable())
        assertFalse(built.contains("ro.hardware.gpu"))
    }

    @Test
    fun theGpuModelTravelsInTheHeaderAndNotInTheTable() {
        val base = portTable()
        val profile = profile()
        val document = profile.document(profile.buildTable(base))
        assertTrue("the header does not name the GPU", document.contains("# gpu: Adreno 840"))
        val parsed = IdentityProfile.parse(document)
        assertNotNull("the document does not parse", parsed)
        assertEquals("Adreno 840", parsed!!.facts.gpuModel)
        assertEquals("adreno", parsed.facts.gpu)
    }

    @Test
    fun theGpuNameIsTheOneThatMoves() {
        // The name is the property: change it and the table carries the change.
        val base = portTable()
        val changed = profile().withFact("ro.hardware.egl", "mali")
        val built = table(changed.buildTable(base))
        assertEquals("mali", built["ro.hardware.egl"])
        assertEquals("mali", built["ro.hardware.vulkan"])
    }

    /** The profile the checks are made on. */
    private fun profile(): IdentityProfile {
        return IdentityProfile.fromFacts(
            "oneplus-15",
            "OnePlus 15",
            "the test",
            "none",
            oneplus,
        )
    }

    /** A table, as a map: a null value is a property that must not exist. */
    private fun table(text: String): Map<String, String?> {
        val out = LinkedHashMap<String, String?>()
        for (raw in text.split('\n')) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) {
                continue
            }
            if (line.startsWith("absent.")) {
                out[line.substring("absent.".length)] = null
                continue
            }
            val equals = line.indexOf('=')
            if (equals <= 0) {
                continue
            }
            out[line.substring(0, equals)] = line.substring(equals + 1)
        }
        return out
    }

    /** The names a table declares absent. */
    private fun absentNames(text: String): Set<String> {
        val out = LinkedHashSet<String>()
        for ((name, value) in table(text)) {
            if (value == null) {
                out.add(name)
            }
        }
        return out
    }

    /**
     * The port's own table, or nothing.
     *
     * <p>The device harness has no copy of the tree's files, so the checks that need
     * one are skipped there and run on the host.  A skipped check says nothing, and
     * the host runner counts them.
     */
    private fun portTable(): String {
        val path = System.getProperty("aopc.identity.table")
        assumeTrue("the port's own table is not here", path != null && File(path!!).isFile)
        return File(path!!).readText()
    }

    /** One of the built-in profiles, or nothing. */
    private fun asset(name: String): String {
        val path = File(assetDirectory(), name)
        assumeTrue("the built-in profiles are not here", path.isFile)
        return path.readText()
    }

    /** Where the built-in profiles live, or nothing. */
    private fun assetDirectory(): String {
        val dir = System.getProperty("aopc.identities")
        assumeTrue("the built-in profiles are not here", dir != null)
        return dir!!
    }
}
