package com.aopc.keymapper

/*
 * Copyright (C) 2026 The Android-Portable Project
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

import java.nio.charset.StandardCharsets

/**
 * The control daemon's wire format.
 *
 * <p>The format is the daemon's (`aopc_control.c`): a request is a verb line, a length
 * line and the body; a reply is `OK`, a length line and the body -- or `ERR <reason>` and
 * nothing else. The length line is always there, even for an empty body, so the reader
 * never has to guess.
 *
 * <p>This file is the format and not the socket. The socket is the framework's, and it
 * cannot be made into a test; the format is plain text and plain numbers, and the one
 * place that reads a number out of a reply is here, where it can be checked.
 *
 * <p>It is a separate file for the same reason the model is: the part that has to be
 * checked is free of the framework.
 */
internal object ControlWire {

    /** The biggest body the daemon accepts, as a guard against a runaway length. */
    // A shift is an infix function in Kotlin, and a function call is not a
    // compile-time constant: the number is written out.
    const val MAX_BODY = 1_048_576

    /**
     * A request's bytes: the verb, the length of the body and the body itself.
     *
     * @param header the verb.
     * @param body the body; it may be empty, and then its length is zero.
     */
    fun request(header: String, body: ByteArray): ByteArray {
        val head = (header + "\n" + body.size + "\n").toByteArray(StandardCharsets.UTF_8)
        val out = ByteArray(head.size + body.size)
        System.arraycopy(head, 0, out, 0, head.size)
        System.arraycopy(body, 0, out, head.size, body.size)
        return out
    }

    /**
     * Whether the daemon's status line says the request was carried out.
     *
     * @param status the status line, or null when the daemon said nothing at all.
     */
    fun isOk(status: String?): Boolean {
        return status != null && status.startsWith("OK")
    }

    /**
     * The reason a refusal carries.
     *
     * <p>The daemon answers "ERR <reason>" and nothing else, and the reason is what
     * the page shows: "the table is not inside the app's own directory" says more
     * to the player than "the daemon said no".
     *
     * @param status the status line.
     */
    fun reason(status: String?): String {
        if (status == null || !status.startsWith("ERR")) {
            return ""
        }
        return status.substring(3).trim()
    }

    /**
     * The length of the reply's body, or -1 when the line does not carry one.
     *
     * <p>A length that is not a number is not a length: the daemon is not supposed to
     * answer with one, and the reader that took it at face value threw a
     * NumberFormatException out of its worker thread -- which the app's crash handler
     * logged as a crash of the app, for a fault that was the daemon's.
     *
     * @param line the length line, or null when the daemon said nothing at all.
     */
    fun bodyLength(line: String?): Int {
        if (line == null) {
            return -1
        }
        val n = try {
            Integer.parseInt(line.trim())
        } catch (e: NumberFormatException) {
            return -1
        }
        if (n < 0 || n > MAX_BODY) {
            return -1
        }
        return n
    }
}

/**
 * What the daemon answered.
 *
 * <p>A reply is either the daemon's "OK" and its body, or its "ERR" and the reason
 * it refused: the page shows the reason, so a refusal is a message and not a
 * failure without one.
 */
internal data class ControlReply(val ok: Boolean, val message: String)
