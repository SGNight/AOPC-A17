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

import java.nio.charset.StandardCharsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The control daemon's wire format.
 *
 * <p>The format is plain text and plain numbers, and it is checked here because the one
 * place that reads a number out of a reply is the one place where a bad number used to
 * become a crash.
 */
class ControlWireTest {

    /** A request is the verb, the length of the body and the body. */
    @Test
    fun aRequestIsTheVerbTheLengthAndTheBody() {
        val bytes = ControlWire.request("SET", "hello".toByteArray(StandardCharsets.UTF_8))
        assertEquals("SET\n5\nhello", String(bytes, StandardCharsets.UTF_8))
    }

    /**
     * A request with no body still carries its length.
     *
     * <p>The length line is always there, even for an empty body, so the reader never has
     * to guess.
     */
    @Test
    fun aRequestWithNoBodyCarriesItsLength() {
        val bytes = ControlWire.request("LIST", ByteArray(0))
        assertEquals("LIST\n0\n", String(bytes, StandardCharsets.UTF_8))
    }

    /** The daemon's own answer is the one that carries a body. */
    @Test
    fun theOkIsTheOnlyAnswerThatCarriesABody() {
        assertTrue(ControlWire.isOk("OK"))
        assertFalse(ControlWire.isOk("ERR no such file"))
        assertFalse(ControlWire.isOk(null))
    }

    /** A number is the length of the body. */
    @Test
    fun aNumberIsTheLengthOfTheBody() {
        assertEquals(12, ControlWire.bodyLength("12"))
        assertEquals(12, ControlWire.bodyLength(" 12 "))
        assertEquals(0, ControlWire.bodyLength("0"))
    }

    /**
     * A refusal says why, and the reason is what the page shows.
     *
     * <p>The daemon answers "ERR <reason>" and nothing else, so the reason is the
     * only thing there is to show: "the table is not inside the app's own directory"
     * says more to the player than "the daemon said no".
     */
    @Test
    fun aRefusalCarriesItsReason() {
        assertEquals("no such file", ControlWire.reason("ERR no such file"))
        assertEquals("the table is not a property", ControlWire.reason("ERR the table is not a property"))
        assertEquals("", ControlWire.reason("OK"))
        assertEquals("", ControlWire.reason(null))
    }

    /** A reply is the daemon's answer: the outcome and the message. */
    @Test
    fun aReplyCarriesItsOutcomeAndItsMessage() {
        val reply = ControlReply(true, "applied")
        assertTrue(reply.ok)
        assertEquals("applied", reply.message)
        assertFalse(ControlReply(false, "no").ok)
    }

    /**
     * A length that is not a number is not a length.
     *
     * <p>The daemon is not supposed to answer with one, and the reader that took it at
     * face value threw a NumberFormatException out of its worker thread: the app's crash
     * handler logged a crash of the app, for a fault that was the daemon's.
     *
     * <p>A number that is too big is refused as well, and so is one that is not a number
     * at all: the body is read into a buffer of that size, and a length of a billion is
     * not a length.
     */
    @Test
    fun aLengthThatIsNotANumberIsRefused() {
        assertEquals(-1, ControlWire.bodyLength("twelve"))
        assertEquals(-1, ControlWire.bodyLength(""))
        assertEquals(-1, ControlWire.bodyLength(null))
        assertEquals(-1, ControlWire.bodyLength("-1"))
        assertEquals(-1, ControlWire.bodyLength("99999999999"))
        assertEquals(-1, ControlWire.bodyLength("1048577"))
    }
}
