package com.aopc.keymapper

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * The engine's live state, as the engine packs it.
 *
 * <p>The blob is binary, versioned and whole-state: the first byte is the version, and a
 * version the app does not know is refused rather than guessed at. The app parses it in
 * one pass and holds no opinion of its own -- the blob is the only answer to "is the fire
 * held".
 *
 * <p>The layout is the engine's, in
 * {@code frameworks/native/services/inputflinger/dispatcher/GameKeyMapper.cpp}. The two
 * sides are pinned to the same bytes: the engine's own test writes the golden vector and
 * checks the bytes it produces against it, and this app's test reads the same vector.
 *
 * <p>The blob is **read into, not made afresh**. The engine pushes up to sixty times a
 * second, and a fresh object graph per push -- a map, a wrapper per control, a string --
 * is churn the overlay does not need. The service owns one blob and reads every push
 * into it, so a push costs a map and a string and nothing else.
 */
internal class StateBlob {

    /**
     * Why a blob was refused.
     *
     * <p>A refusal is a reason, not a boolean: the overlay freezes when the app stops
     * reading blobs, and a reason is the difference between a frozen HUD with a trace in
     * the log and a frozen HUD with nothing.
     */
    enum class Status {
        /** The blob was read. */
        OK,

        /** There was nothing to read: no bytes, or too few for a version and a flag. */
        EMPTY,

        /** The version is not the one this app reads. */
        BAD_VERSION,

        /** The blob ran out before it was finished. */
        TRUNCATED
    }

    companion object {

        /** The version this app reads. */
        private const val VERSION = 1

        /** The flag bits in the flags byte. */
        private const val FLAG_ARMED = 0x01
        private const val FLAG_ENABLED = 0x02
        private const val FLAG_LOOK = 0x04
        /**
         * The player has asked for the mapper: the hotkey was pressed over the game.
         *
         * <p>It is up until the app has answered, and the answer is the layout the app
         * pushes: the push is what clears it.
         */
        private const val FLAG_HOTKEY = 0x08

        /**
         * The bytes the header takes after the version and the flags: the two counters, the
         * last injection's age, the two look offsets, the frame rate and the package name's
         * length.
         */
        private const val HEADER_BYTES = 4 + 4 + 8 + 4 + 4 + 4 + 1

        /** The bytes the control count takes. */
        private const val COUNT_BYTES = 2

        /** The bytes one control takes: its id and its state. */
        private const val CONTROL_ENTRY_BYTES = 4 + 1

        /**
         * Whether the state's hotkey is a request that has not been answered.
         *
         * <p>The engine's flag is a level: it is up until the app answers it, and the
         * answer is the layout the app pushes. The app turns the level into an edge, so
         * one press is one request even when the answer never reached the engine.
         *
         * @param hotkey whether the engine's flag is up
         * @param answered whether the app has already answered a request
         */
        fun isNewHotkeyRequest(hotkey: Boolean, answered: Boolean): Boolean =
            hotkey && !answered

        /**
         * Whether a delivery is newer than the one already applied.
         *
         * <p>The observer's call is oneway, so the app's binder threads may run two
         * deliveries at once, and the older one may finish last. The delivery carries a
         * number for exactly this: only a delivery that is newer than the one already on
         * screen is applied.
         *
         * @param seq the number of the delivery that arrived
         * @param lastApplied the number of the delivery already applied, or 0 when none has
         *        been applied yet
         */
        fun isNewerDelivery(seq: Long, lastApplied: Long): Boolean {
            return seq > lastApplied
        }

        /**
         * Reads a blob into a blob that is already there.
         *
         * <p>The read is **all or nothing**. The blob is whole-state: it is either the
         * engine's answer or it is nothing, and a blob that runs out half way through is
         * not half an answer. So the bytes are read into locals, and the blob is written
         * only when the whole of it was read. A blob that was refused leaves the last good
         * state exactly where it was, and the overlay keeps showing what the engine said
         * last.
         *
         * <p>The controls are read into a scratch map that the blob owns, so the map is
         * not rebuilt for every push: it is cleared and filled, and the live map takes
         * over when the read is done.
         *
         * @param blob the blob to read into. It keeps its last good state when the read
         *        fails.
         * @param bytes the bytes the engine pushed, or null when there were none.
         * @return why the blob was refused, or {@link Status#OK}.
         */
        fun readInto(blob: StateBlob, bytes: ByteArray?): Status {
            if (bytes == null || bytes.size < 2) {
                blob.status = Status.EMPTY
                return Status.EMPTY
            }
            val input = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            if ((input.get().toInt() and 0xff) != VERSION) {
                blob.status = Status.BAD_VERSION
                return Status.BAD_VERSION
            }
            val flags = input.get().toInt() and 0xff
            val armed = (flags and FLAG_ARMED) != 0
            val enabled = (flags and FLAG_ENABLED) != 0
            val look = (flags and FLAG_LOOK) != 0
            val hotkey = (flags and FLAG_HOTKEY) != 0
            if (input.remaining() < HEADER_BYTES) {
                blob.status = Status.TRUNCATED
                return Status.TRUNCATED
            }
            val injected = input.int.toLong() and 0xffffffffL
            val dropped = input.int.toLong() and 0xffffffffL
            val lastMs = input.long
            val lookX = input.float
            val lookY = input.float
            val fps = input.float
            val pkgLen = input.get().toInt() and 0xff
            if (input.remaining() < pkgLen + COUNT_BYTES) {
                blob.status = Status.TRUNCATED
                return Status.TRUNCATED
            }
            val name = ByteArray(pkgLen)
            input.get(name)
            val pkg = String(name, StandardCharsets.UTF_8)
            val count = input.short.toInt() and 0xffff
            if (input.remaining() < count * CONTROL_ENTRY_BYTES) {
                blob.status = Status.TRUNCATED
                return Status.TRUNCATED
            }
            // The controls go into the scratch map first: the live map is only replaced
            // when the whole blob was read.
            val states = blob.scratch
            states.clear()
            for (i in 0 until count) {
                val id = input.int
                val state = input.get().toInt() and 0xff
                states[id] = state
            }
            // The commit: the blob's own fields, all of them at once.
            blob.armed = armed
            blob.enabled = enabled
            blob.look = look
            blob.hotkey = hotkey
            blob.injected = injected
            blob.dropped = dropped
            blob.lastMs = lastMs
            blob.lookX = lookX
            blob.lookY = lookY
            blob.fps = fps
            blob.pkg = pkg
            blob.byId.clear()
            blob.byId.putAll(states)
            states.clear()
            blob.status = Status.OK
            return Status.OK
        }

        /**
         * Reads a blob into a blob of its own.
         *
         * <p>It is the wrapper the tests use, and the app's own code reads into the blob
         * it already has. The two are the same read.
         *
         * @param bytes the bytes the engine pushed, or null when there were none.
         * @return the blob, with its status saying whether it was read.
         */
        fun parse(bytes: ByteArray?): StateBlob {
            val out = StateBlob()
            readInto(out, bytes)
            return out
        }
    }

    /**
     * Why the blob was refused, or {@link Status#OK}.
     *
     * <p>It says what the **last read** was. The fields below are the last state that was
     * read whole, so a blob that was refused keeps the state it had and says why the read
     * failed.
     */
    internal var status: Status = Status.EMPTY
    internal var armed: Boolean = false
    internal var enabled: Boolean = false
    internal var look: Boolean = false

    /**
     * Whether the player has asked for the mapper.
     *
     * <p>The engine caught the hotkey over the game and put it in the state. The app
     * answers it by pushing the layout, and the push clears the flag.
     */
    internal var hotkey: Boolean = false

    /**
     * The injected counter.
     *
     * <p>It is 32 bits on the wire and wraps at 2^32: the engine packs it as a u32 on
     * purpose, and the reader widens it so that a count above the signed range does not
     * read as a negative one. A long session can see the counter wrap back to zero, and
     * the app cannot tell that from a fresh counter.
     */
    internal var injected: Long = 0

    /**
     * The dropped counter. It is 32 bits on the wire and wraps at 2^32, like
     * {@link #injected}.
     */
    internal var dropped: Long = 0
    internal var lastMs: Long = -1
    internal var lookX: Float = 0f
    internal var lookY: Float = 0f
    internal var fps: Float = 0f
    internal var pkg: String = ""

    /** The controls by id, so a lookup is a map read and not a scan. */
    private val byId = HashMap<Int, Int>()

    /** The map the controls are read into, before the read is known to be whole. */
    private val scratch = HashMap<Int, Int>()

    /**
     * The state of one control: 0 idle, 1 pressed, 2 held.
     *
     * <p>A control the engine did not report is idle. That is the honest answer: the
     * engine dropped the layout, or the control is one the engine has no use for.
     */
    internal fun controlState(id: Int): Int {
        return byId[id] ?: 0
    }
}
