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

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Resources
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The auto-add's guard, against the app's own Profiles and the app's own catalogue.
 *
 * <p>This is the one decision in the app that cannot be read and believed. The auto-add
 * writes a layout file for a game that has none, and `Profiles.document()` prefers the
 * player's own file over the catalogue's -- so a file written over a good preset replaces
 * it. The shipped catalogue's `default` entry has eight working controls that stand in for
 * every game without an entry of its own, and writing an **empty** file over them takes
 * those eight controls away from the player and leaves the tile claiming the game is
 * key-mapped.
 *
 * <p>That is not a mock: this drives the shipping `Profiles` and the shipping `Catalog`,
 * with the platform stubbed and the app's own `res/raw/keymaps.json` read as the catalogue.
 * The plan called this "not reachable from the host JVM"; it is, and the harness carries the
 * stand-ins that make it so.
 *
 * <p>It runs on the host only. The device harness is a different package with no resources
 * of its own, so it cannot carry `Catalog.kt` at all.
 */
class ProfilesGuardTest {

    /** A package the shipped catalogue has an entry for. */
    private val withOwnEntry = "com.nekki.shadowfight"

    /** A package the shipped catalogue has nothing for. */
    private val withoutOwnEntry = "com.example.nothing.of.its.own"

    /**
     * The catalogue the app ships. The harness hands the path over, so the test does not
     * have to guess the working directory.
     */
    private fun catalogue(): File {
        val path = System.getProperty("aopc.catalogue")
        assertTrue("the harness must say where the catalogue is", path != null)
        val file = File(path!!)
        assertTrue("the catalogue is not there: " + file, file.isFile)
        return file
    }

    /**
     * The app's own Profiles, over a directory of its own, with the app's own catalogue.
     *
     * @param files where the app's files go.
     * @param installed the packages the platform says are installed.
     */
    private fun profiles(files: File, installed: List<String>): Profiles {
        val context = Context(
            files,
            Resources(catalogue()),
            PackageManager(installed),
        )
        return Profiles(context)
    }

    @Test
    fun theAutoAddKeepsTheControlsTheGameAlreadyHad() {
        val dir = Files.createTempDirectory("aopc-guard").toFile()
        try {
            val profiles = profiles(dir, listOf(withoutOwnEntry))
            // What the game gets today: the catalogue's default, because the game has no
            // entry of its own. The catalogue's default is not nothing -- it is the eight
            // controls the player has been using.
            val before = MapDocument.parse(profiles.document(withoutOwnEntry, Profiles.DESKTOP))
            assertTrue("the catalogue's default has to be there to be kept", before.bindings.isNotEmpty())

            assertTrue(profiles.ensureLayout(withoutOwnEntry, Profiles.DESKTOP))

            val file = profiles.documentFile(withoutOwnEntry, Profiles.DESKTOP)
            assertTrue("the auto-add has to leave a file behind", file.isFile)
            val after = MapDocument.parse(profiles.document(withoutOwnEntry, Profiles.DESKTOP))
            // The invariant: the document the game gets after the auto-add must be the
            // document it got before it.
            assertEquals(
                "the auto-add took the game's controls away",
                before.bindings.size,
                after.bindings.size,
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aGameWithAnEntryOfItsOwnIsLeftAlone() {
        val dir = Files.createTempDirectory("aopc-guard").toFile()
        try {
            val profiles = profiles(dir, listOf(withOwnEntry))
            assertFalse(profiles.ensureLayout(withOwnEntry, Profiles.DESKTOP))
            assertFalse(
                "the catalogue's own entry is not the auto-add's to copy",
                profiles.documentFile(withOwnEntry, Profiles.DESKTOP).isFile,
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aGameThatAlreadyHasALayoutIsLeftAlone() {
        val dir = Files.createTempDirectory("aopc-guard").toFile()
        try {
            val profiles = profiles(dir, listOf(withoutOwnEntry))
            val file = profiles.documentFile(withoutOwnEntry, Profiles.DESKTOP)
            file.parentFile?.mkdirs()
            val mine = "{\"bindings\":[{\"key\":\"KEYCODE_Q\",\"type\":\"tap\"}],\"keySize\":48}"
            file.writeText(mine)

            assertFalse(profiles.ensureLayout(withoutOwnEntry, Profiles.DESKTOP))
            assertEquals("the player's own layout was touched", mine, file.readText())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun theGamepadSlotGetsTheCataloguesOwnGamepadPreset() {
        val dir = Files.createTempDirectory("aopc-guard").toFile()
        try {
            val profiles = profiles(dir, listOf(withoutOwnEntry))
            // The catalogue's default carries a gamepad slot of its own, so the
            // gamepad slot is not the case where the player has to map everything
            // themselves: it is the case where the pad works out of the box.
            assertTrue(profiles.ensureLayout(withoutOwnEntry, Profiles.GAMEPAD))
            val file = profiles.documentFile(withoutOwnEntry, Profiles.GAMEPAD)
            assertTrue(file.isFile)
            val bindings = MapDocument.parse(file.readText()).bindings
            assertTrue(
                "the gamepad preset is empty",
                bindings.size > 0,
            )
            // And it is the preset and not something else: the catalog's own gamepad
            // slot, read back through the app's own reader.
            val preset = MapDocument.parse(
                profiles.document(withoutOwnEntry, Profiles.GAMEPAD),
            ).bindings
            assertEquals(preset.size, bindings.size)
            assertEquals(preset[0].key, bindings[0].key)
            assertEquals(preset[0].type, bindings[0].type)
        } finally {
            dir.deleteRecursively()
        }
    }
}
