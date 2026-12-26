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

/**
 * The overlay's three rules that are worth a test of their own: which readouts the HUD
 * shows, which rows the control sheet shows, and which controls are drawn over the game.
 *
 * <p>They used to live inside `if` chains in a four-thousand-line service, where they are
 * readable and untestable. They are plain Kotlin here on purpose. The HUD and the sheet are
 * Compose, and this port has no Compose UI test harness -- the device harness is an app and
 * not an instrumentation -- so a rule that lives in a composition is a rule nobody can
 * check. The rule lives here; the composition draws what this says.
 *
 * <p>The labels are the caller's. A model that read the resources would need `R`, and `R`
 * does not exist on a host JVM; so the service hands the names over and this file stays
 * plain.
 */
object OverlayModels {

    // -------------------------------------------------------------------------------------
    // The HUD's readouts
    // -------------------------------------------------------------------------------------

    /**
     * The HUD: the game's frame rate and the network's rate.
     *
     * <p>Two readouts, and not five. The clock, the battery and the layout that is live were
     * there until 2026-11-17, and the owner took them off: the panel sits over a game, and
     * the clock and the battery are the *device's* state and not the game's -- they are
     * noise where the frame rate and the network's rate are the numbers a player wants.
     *
     * <p>The order is the panel's own and not the set's. A player who turns the network rate
     * off does not get the rows shuffled, and the row that is off is not there at all -- the
     * same rule the panel has always followed, said in a place a test can reach.
     */
    object HudRows {

        /** One readout: what it is, what it is called, and what it says now. */
        data class Row(val item: String, val label: String, val value: String)

        /** The frame rate. */
        const val ITEM_FPS = "fps"

        /** The network rate. */
        const val ITEM_NETWORK = "network"

        /** What a readout says before it has anything to say. */
        const val DASH = "--"

        /** The order the panel shows the readouts in. */
        val ORDER: List<String> = listOf(ITEM_FPS, ITEM_NETWORK)

        /** Every readout the panel has. */
        val ALL: Set<String> = ORDER.toSet()

        /** What the readouts say now. */
        data class Values(
            /** The frame rate, as the engine reports it. Zero means it has not reported one. */
            val fps: Float = 0f,
            /** The network rate. */
            val network: String = "",
        )

        /**
         * The rows the panel shows: the readouts the player asked for, in the panel's own
         * order, each with its name and what it says now.
         *
         * @param shown the readouts the player asked for.
         * @param labels the name of each readout, by its item.
         */
        fun of(shown: Set<String>, labels: Map<String, String>, values: Values): List<Row> {
            return ORDER
                .filter { shown.contains(it) }
                .map { item -> Row(item, labels[item].orEmpty(), value(item, values)) }
        }

        /** What one readout says. */
        private fun value(item: String, values: Values): String = when (item) {
            ITEM_FPS ->
                // Math.round is the same number as "%.0f" without the formatter, and the
                // formatter is asked for on every push of the HUD.
                if (values.fps > 0f) Math.round(values.fps).toString() else DASH

            ITEM_NETWORK -> values.network.ifEmpty { DASH }
            else -> DASH
        }
    }

    // -------------------------------------------------------------------------------------
    // The on-screen keys: are they on the screen at all
    // -------------------------------------------------------------------------------------

    /**
     * Whether the on-screen keys belong on the screen right now.
     *
     * <p>The rule was the service's own, and the service is two thousand lines of Android:
     * a rule nobody can check is a rule that drifts. It is here, beside the HUD's rows and
     * the sheet's rows, so that a test can say what the keys do when the mapping is off.
     *
     * <p>Each of the facts is a fact and not a switch: the game is gone or it is not, the
     * player hid the keys or did not, the editor is open or it is not, the mapping is on
     * or it is not, the player asked for the keys to hide while aiming or did not, and the
     * look is in force or it is not.
     */
    object Controls {

        /** The facts the rule reads. */
        data class Facts(
            /** The game is gone and the mapper is closing with it. */
            val gameGone: Boolean = false,
            /** The player hid the keys with the bar's own button. */
            val hiddenByPlayer: Boolean = false,
            /** The editor is open: the keys are where they are being edited. */
            val editorOpen: Boolean = false,
            /** The engine says the mapping is off, so nothing is being injected. */
            val mappingEnabled: Boolean = true,
            /** The player asked for the keys to hide while the look is in force. */
            val hideWhileAiming: Boolean = false,
            /** The engine says the look is in force. */
            val lookInForce: Boolean = false,
        )

        /**
         * Whether the keys belong on the screen.
         *
         * <p>A mapping that is off is one of the reasons. The keys are the mapping's own
         * face, so they come down with it: a circle drawn over a game that is not being
         * mapped says something untrue, because the player turned the mapping off and the
         * keys stayed on the glass as if they still did something.
         */
        fun visible(facts: Facts): Boolean {
            return !facts.gameGone
                && !facts.hiddenByPlayer
                && !facts.editorOpen
                && facts.mappingEnabled
                && !(facts.hideWhileAiming && facts.lookInForce)
        }

        /**
         * The types that are the **sight** and not a key the player presses.
         *
         * <p>The POV and the free look. The aim is not one of them: it is a circle the
         * player pushes the touch around in, and it is a real control.
         */
        private val SIGHTS = setOf(MapDocument.TYPE_POV, MapDocument.TYPE_FREE_LOOK)

        /**
         * Whether a control of this kind is drawn over the game.
         *
         * <p>The **sights** are not drawn: the POV and the free look. A POV's key is the
         * mouse's **movement** and a free look's is the middle mouse button's look, and
         * neither of them is a key the player presses -- so there is nothing on the glass
         * that says "press here", and a round circle sitting in the middle of a game's art
         * says the opposite of what it is: it looks like a button, and the player tries to
         * press it.
         *
         * <p>They are the **sight** instead: the place the view is centred on, the way the
         * middle of the screen is where a gun's own sight is. So they are in the middle of
         * the screen by default, the player moves them if they want them elsewhere, and
         * they are drawn in the editor and nowhere else.
         *
         * <p>Every other control is a key the player presses, and a key is drawn -- the aim
         * among them.
         */
        fun drawn(type: String): Boolean {
            return !SIGHTS.contains(type)
        }
    }

    // -------------------------------------------------------------------------------------
    // The control sheet's rows
    // -------------------------------------------------------------------------------------

    /**
     * The sheet for one control: which rows it shows, and in which order.
     *
     * <p>The sheet is the mapper's window onto a control, and it says different things about
     * different controls. A tap has the length of its tap; a Multiply has a count and a gap
     * instead; a hold has neither; a swipe has a direction; a stick is four directions of one
     * control and so it has no "another place".
     *
     * <p>Those rules were an `if` chain in the service's `openControlSheet()`. They are here
     * now, so the chain that decides what a player sees is a thing a test can check.
     */
    object SheetPlan {

        /** One row of the sheet. */
        enum class Row {
            /** The control's key, or one row per direction for a stick. */
            KEY,

            /** The control's type. */
            TYPE,

            /** The direction of a swipe. */
            DIRECTION,

            /** The recoil's rate: how fast the view is pulled down while the key is held. */
            RECOIL,

            /** The free look is the middle mouse button, so it has no key of its own. */
            NOTE_FREE_LOOK_KEY,

            /** The middle mouse button locks the view, for the controls the mouse drives. */
            NOTE_MOUSE_LOCK,

            /** The horizontal sensitivity. */
            LOOK_X,

            /** The vertical sensitivity. */
            LOOK_Y,

            /** The system sensitivity: one multiplier over both axes. */
            LOOK_SYSTEM,

            /** The width of the area the look may pan inside. */
            PAN_WIDTH,

            /** The height of the area the look may pan inside. */
            PAN_HEIGHT,

            /** The mouse's own density. */
            DPI,

            /** The button that matches the sensitivity to the mouse. */
            MATCH,

            /** The button that writes the mouse's numbers down and is done. */
            SAVE,

            /** The control's modifier. */
            MODIFIER,

            /** The size of the key on the screen. */
            SIZE,

            /** The interval: a tap's length, a rapid repeat's gap, a swipe's length. */
            INTERVAL,

            /** How many times a Multiply taps. */
            MULTIPLY_COUNT,

            /** How long a Multiply waits between its taps. */
            MULTIPLY_INTERVAL,

            /**
             * The points of an Order, and the delay before each one.
             *
             * <p>One row for the whole list: the points are the Order's own and they are
             * told apart by their number.
             */
            ORDER_POINTS,

            /** The same key in another place on the screen. */
            ANOTHER_PLACE,

            /**
             * The second axis of an analog stick.
             *
             * <p>The first axis is the control's own key, the way every other
             * control's key is its own key, and this one is a row of its own because
             * an analog stick reads the two together.
             */
            AXIS_Y,

            /** The dead zone around the centre of an analog stick. */
            DEADZONE,

            /** The control's removal. */
            DELETE,
        }

        /** The types the mouse drives, and so the ones that carry the look's numbers. */
        private val LOOK_TYPES = setOf("aim", MapDocument.TYPE_POV, MapDocument.TYPE_FREE_LOOK)

        /** The types that pan inside a box, and so carry the box's width and height. */
        private val PAN_TYPES = setOf(MapDocument.TYPE_POV, MapDocument.TYPE_FREE_LOOK)

        /** The types the engine reads an interval on. */
        private val INTERVAL_TYPES = setOf("tap", "rapid", "swipe")

        /**
         * The rows the sheet shows for a control of this type, in the order it shows them.
         *
         * <p>The key row is one row per direction for a stick, because a stick is four
         * directions and each of them has a key of its own. The plan says *what kind* of row
         * that is; how many there are is the document's business.
         */
        fun of(type: String): List<Row> {
            val rows = ArrayList<Row>()

            // The free look is the middle mouse button, and a free look on another key is one
            // the middle button cannot reach: the sheet says so rather than offering a row
            // that would do nothing the player could not predict.
            if (MapDocument.TYPE_FREE_LOOK.equals(type)) {
                rows.add(Row.NOTE_FREE_LOOK_KEY)
            } else {
                rows.add(Row.KEY)
            }

            rows.add(Row.TYPE)

            // One flick, one way: a swipe has a direction and the others do not.
            if ("swipe".equals(type)) {
                rows.add(Row.DIRECTION)
            }

            // The recoil has one number of its own: how fast it pulls the view down.
            if (MapDocument.TYPE_RECOIL == type) {
                rows.add(Row.RECOIL)
            }

            // The analog stick's own two rows: the second axis and the dead zone
            // around the centre. The first axis is the key row above.
            if (MapDocument.TYPE_ANALOG_STICK == type) {
                rows.add(Row.AXIS_Y)
                rows.add(Row.DEADZONE)
            }

            // The numbers the mouse drives, and the note that says the middle button locks
            // the view.
            if (LOOK_TYPES.contains(type)) {
                rows.add(Row.NOTE_MOUSE_LOCK)
                rows.add(Row.LOOK_X)
                rows.add(Row.LOOK_Y)
                rows.add(Row.LOOK_SYSTEM)
                if (PAN_TYPES.contains(type)) {
                    rows.add(Row.PAN_WIDTH)
                    rows.add(Row.PAN_HEIGHT)
                }
                rows.add(Row.DPI)
                rows.add(Row.MATCH)
                rows.add(Row.SAVE)
            }

            rows.add(Row.MODIFIER)
            rows.add(Row.SIZE)

            // The interval, for the controls the engine reads it on. A Multiply's is a gap and
            // not a length -- two taps that overlap are one tap and a drag -- so it has a
            // count and a gap of its own.
            if ("multiply".equals(type)) {
                rows.add(Row.MULTIPLY_COUNT)
                rows.add(Row.MULTIPLY_INTERVAL)
            } else if (INTERVAL_TYPES.contains(type)) {
                rows.add(Row.INTERVAL)
            }

            // An Order's points: the list of them and the delay before each. The points
            // themselves are places on the screen, and the board is where places are, so
            // the sheet says the delays and the board says where.
            if ("order".equals(type)) {
                rows.add(Row.ORDER_POINTS)
            }

            // A movement control is one control, so it has no second place: a copy of one of
            // its directions would be a second direction on the same stick. The analog
            // stick is one control in the same way.
            if (!"joystick".equals(type) && MapDocument.TYPE_ANALOG_STICK != type) {
                rows.add(Row.ANOTHER_PLACE)
            }

            rows.add(Row.DELETE)
            return rows
        }
    }
}
