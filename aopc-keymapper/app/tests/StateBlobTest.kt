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

class StateBlobTest {

    /**
     * The golden vector: the bytes of the packed state.
     *
     * <p>The engine writes these bytes and the engine's own test checks them against the
     * same vector, so a change to the layout on either side moves a field and breaks the
     * other side's test.
     *
     * <p>The values are chosen so that no two of them can be swapped: the two counters
     * differ, the two look offsets differ, the two controls differ.
     */
    private val GOLDEN: ByteArray = byteArrayOf(
        0x01,                                            // the version
        0x07,                                            // armed, enabled, the look is in force
        0x0a, 0x00, 0x00, 0x00,                          // injected
        0x00, 0x00, 0x00, 0x00,                          // dropped
        0x64, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,  // lastMs, 100
        0x00, 0x00, 0x80.toByte(), 0x3e,                 // lookX, 0.25f
        0x00, 0x00, 0x00, 0xbf.toByte(),                 // lookY, -0.5f
        0x00, 0x00, 0x70, 0x42,                          // fps, 60.0f
        0x10,                                            // the package name's length
    ) + "com.example.game".toByteArray(Charsets.UTF_8) + byteArrayOf(
        0x02, 0x00,                                      // two controls
        0x01, 0x00, 0x00, 0x00, 0x00,                    // control 1: id 1, idle
        0x02, 0x00, 0x00, 0x00, 0x02,                    // control 2: id 2, held
    )

    @Test
    fun theGoldenVectorIsReadInOnePass() {
        val state = StateBlob.parse(GOLDEN)
        assertEquals(StateBlob.Status.OK, state.status)
        assertTrue(state.armed)
        assertTrue(state.enabled)
        assertTrue(state.look)
        assertEquals("com.example.game", state.pkg)
        assertEquals(10, state.injected)
        assertEquals(0, state.dropped)
        assertEquals(100, state.lastMs)
        assertEquals(0.25f, state.lookX, 0.0001f)
        assertEquals(-0.5f, state.lookY, 0.0001f)
        assertEquals(60f, state.fps, 0.01f)
        assertEquals(0, state.controlState(1))
        assertEquals(2, state.controlState(2))
        assertEquals(0, state.controlState(99))
    }

    /**
     * The hotkey: the player asked for the mapper.
     *
     * <p>It is a bit in the flags byte, so the blob's layout does not move: a reader that
     * does not know the bit reads the same bytes and sees no hotkey.
     */
    @Test
    fun theHotkeyIsReadOutOfTheFlags() {
        val bytes = GOLDEN.copyOf()
        assertFalse(StateBlob.parse(bytes).hotkey)
        bytes[1] = (bytes[1].toInt() or 0x08).toByte()
        assertTrue(StateBlob.parse(bytes).hotkey)
    }

    /**
     * One press is one request.
     *
     * <p>The engine's flag is a level and the app turns it into an edge: a request that
     * was answered is not answered again, and a request that was not answered yet is.
     */
    @Test
    fun theRequestIsAnsweredOnce() {
        assertTrue(StateBlob.isNewHotkeyRequest(hotkey = true, answered = false))
        assertFalse(StateBlob.isNewHotkeyRequest(hotkey = true, answered = true))
        assertFalse(StateBlob.isNewHotkeyRequest(hotkey = false, answered = false))
        assertFalse(StateBlob.isNewHotkeyRequest(hotkey = false, answered = true))
    }

    @Test
    fun aVersionTheAppDoesNotKnowIsRefused() {
        val bytes = GOLDEN.copyOf()
        bytes[0] = 9
        assertEquals(StateBlob.Status.BAD_VERSION, StateBlob.parse(bytes).status)
    }

    @Test
    fun aTruncatedBlobIsRefused() {
        val cut = ByteArray(GOLDEN.size - 4)
        System.arraycopy(GOLDEN, 0, cut, 0, cut.size)
        assertEquals(StateBlob.Status.TRUNCATED, StateBlob.parse(cut).status)
    }

    @Test
    fun anEmptyBlobIsRefused() {
        assertEquals(StateBlob.Status.EMPTY, StateBlob.parse(ByteArray(0)).status)
        assertEquals(StateBlob.Status.EMPTY, StateBlob.parse(null).status)
    }

    @Test
    fun aControlThatIsNotThereIsIdle() {
        val state = StateBlob.parse(GOLDEN)
        assertEquals(0, state.controlState(99))
        assertEquals(2, state.controlState(2))
    }

    /**
     * The counters are u32 in the blob and long in the reader.
     *
     * <p>A signed read turns a count above {@code Integer.MAX_VALUE} into a negative
     * number, so the bar would show fewer injections than the engine made -- and a
     * counter that went past the signed range would read as "the engine lost track".
     */
    @Test
    fun aCounterAboveTheSignedRangeStaysPositive() {
        val bytes = GOLDEN.copyOf()
        bytes[2] = 0xff.toByte()      // the injected counter
        bytes[3] = 0xff.toByte()
        bytes[4] = 0xff.toByte()
        bytes[5] = 0xff.toByte()
        bytes[9] = 0x80.toByte()      // the dropped counter
        val state = StateBlob.parse(bytes)
        assertEquals(StateBlob.Status.OK, state.status)
        assertEquals(0xffffffffL, state.injected)
        assertEquals(0x80000000L, state.dropped)
    }

    /** A delivery that is newer than the one on screen is applied. */
    @Test
    fun aNewerDeliveryIsApplied() {
        assertTrue(StateBlob.isNewerDelivery(7L, 6L))
    }

    /** A delivery that overtook a newer one is dropped: the newer one is already on screen. */
    @Test
    fun anOlderDeliveryIsDropped() {
        assertFalse(StateBlob.isNewerDelivery(6L, 7L))
        assertFalse(StateBlob.isNewerDelivery(7L, 7L))
    }
}
