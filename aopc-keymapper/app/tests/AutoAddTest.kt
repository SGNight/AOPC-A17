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

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The auto-add: a game that is launched gets a layout of its own.
 *
 * <p>A layout is a file, and the file is what makes a game mapped. So the auto-add is the
 * writing of a game's layout file -- and the file holds **the document the game already
 * had**, so writing it down does not shadow the catalogue's preset with an empty one. The
 * game that has a layout already keeps it.
 */
class AutoAddTest {

    @Test
    fun aGameWithNoLayoutIsGivenOne() {
        val dir = Files.createTempDirectory("aopc-autoadd").toFile()
        val file = File(dir, "desktop.json")
        try {
            assertTrue(writeLayoutIfUnmapped(file, MapDocument().toJson()))
            assertTrue(file.isFile)
            assertEquals(0, MapDocument.parse(file.readText()).bindings.size)
        } finally {
            file.delete()
            dir.delete()
        }
    }

    @Test
    fun theLayoutHoldsTheDocumentTheGameAlreadyHad() {
        val dir = Files.createTempDirectory("aopc-autoadd").toFile()
        val file = File(dir, "desktop.json")
        try {
            // What the catalogue's default looks like: a document with a binding in it.
            val content = "{\"bindings\":[{\"key\":\"KEYCODE_W\",\"type\":\"tap\"}],\"keySize\":48}"
            assertTrue(writeLayoutIfUnmapped(file, content))
            assertEquals("the content written is not the content given", content, file.readText())
            assertEquals(1, MapDocument.parse(file.readText()).bindings.size)
        } finally {
            file.delete()
            dir.delete()
        }
    }

    @Test
    fun aGameThatHasALayoutIsLeftAlone() {
        val dir = Files.createTempDirectory("aopc-autoadd").toFile()
        val file = File(dir, "desktop.json")
        try {
            val mine = "{\"bindings\":[{\"key\":\"KEYCODE_Q\",\"type\":\"tap\"}],\"keySize\":48}"
            file.writeText(mine)
            assertFalse(writeLayoutIfUnmapped(file, MapDocument().toJson()))
            assertEquals("the player's own layout was touched", mine, file.readText())
        } finally {
            file.delete()
            dir.delete()
        }
    }

    @Test
    fun theEmptyLayoutIsTheHeaderTheWriterProduces() {
        // This is the app's own writer, not the engine's reader: the engine's acceptance
        // of a layout with no records is a read-check against GameKeyMapper.cpp.
        assertEquals("AOPCKEYMAP6 0 0", MapDocument().toSpec().trim())
    }
}
