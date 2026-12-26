package com.aopc.keymapper

import android.view.KeyEvent

/**
 * Every key the mapper can bind, grouped so the picker is usable.
 *
 * <p>The list is built from {@link KeyEvent} at run time rather than written out by hand: the
 * platform owns the keycodes and their names, and a table here would drift from it forever. The
 * picker used to offer 31 keys; this offers every keycode the platform knows, in categories.
 *
 * <p>Two keycodes are deliberately missing. HOME and BACK are the only ways out of a game, and
 * the framework's mapper refuses them (GameKeyMapper.parse drops both), so offering them would
 * be a promise the engine cannot keep.
 *
 * <p>The mouse buttons and the wheel are not keycodes at all. The engine understands them as
 * pseudo keys, and they are grouped with the rest as "Mouse".
 */
internal class KeyCatalog private constructor() {

    companion object {

        /** The engine's pseudo keys: mouse buttons, the pointer itself and the wheel. */
        val PSEUDO = arrayOf(
            "MOUSE_LEFT", "MOUSE_RIGHT", "MOUSE_MIDDLE", "MOUSE_BACK", "MOUSE_FORWARD",
            "MOUSE_MOVE", "WHEEL_UP", "WHEEL_DOWN",
        )

        /**
         * The pointer itself, as the engine's pseudo key.
         *
         * <p>It is the mouse's movement and not a button, and the catalogue does not offer a
         * tile that makes one: the mouse belongs to the player until the look is in force.
         * The key is still bindable and a layout that carries one still works -- this is
         * the name the filter is written against.
         */
        const val MOUSE_MOVE_KEY = "MOUSE_MOVE"

        /**
         * The codes the native engine uses for the pseudo keys. They are negative so they cannot
         * collide with a real keycode, and they are the same numbers the engine uses: the layout is
         * pushed as numbers, not as names, so the engine never has to parse a name.
         */
        private val PSEUDO_CODES = LinkedHashMap<String, Int>()

        init {
            PSEUDO_CODES["WHEEL_UP"] = -1
            PSEUDO_CODES["WHEEL_DOWN"] = -2
            PSEUDO_CODES["MOUSE_LEFT"] = -3
            PSEUDO_CODES["MOUSE_RIGHT"] = -4
            PSEUDO_CODES["MOUSE_MIDDLE"] = -5
            PSEUDO_CODES["MOUSE_MOVE"] = -6
            // The side buttons. The framework reads BTN_SIDE and BTN_BACK as one button and
            // BTN_FORWARD and BTN_EXTRA as the other, so these two cover a mouse's four side
            // buttons. The engine used to know the three main buttons only, so a layout bound to
            // button four or five could never fire.
            PSEUDO_CODES["MOUSE_BACK"] = -7
            PSEUDO_CODES["MOUSE_FORWARD"] = -8
        }

        /**
         * The base of the gamepad axis codes: an axis is packed into a number of its
         * own, and every one of them is at or below this.
         *
         * <p>It is the engine's own base, and the app has to know it because an axis
         * is not a key: a control that names one as its first axis is reading a stick,
         * and a control that names a key there is a control the engine drops.
         */
        const val AXIS_BASE = -1000

        /**
         * The codes the native engine uses for the gamepad axes.
         *
         * <p>An axis is not a key, so it has no keycode. The engine packs it into a number instead:
         * the base is -1000, the axis is the number of half-steps above it, and the direction is the
         * even or the odd step. So "AXIS_X+" is -1000, "AXIS_X-" is -1001, "AXIS_Y+" is -1002, and
         * the trigger at axis 18 is -1036.
         *
         * <p>The axis numbers are the platform's own: X is 0, Y is 1, the standard right
         * stick is Z and RZ (11 and 14), the hat is 15 and 16, and the triggers are 17 and 18.
         */
        private val AXIS_CODES = LinkedHashMap<String, Int>()

        init {
            AXIS_CODES["AXIS_X+"] = -1000
            AXIS_CODES["AXIS_X-"] = -1001
            AXIS_CODES["AXIS_Y+"] = -1002
            AXIS_CODES["AXIS_Y-"] = -1003
            AXIS_CODES["AXIS_RX+"] = -1024
            AXIS_CODES["AXIS_RX-"] = -1025
            AXIS_CODES["AXIS_RY+"] = -1026
            AXIS_CODES["AXIS_RY-"] = -1027
            AXIS_CODES["AXIS_LTRIGGER+"] = -1034
            AXIS_CODES["AXIS_LTRIGGER-"] = -1035
            AXIS_CODES["AXIS_RTRIGGER+"] = -1036
            AXIS_CODES["AXIS_RTRIGGER-"] = -1037
            // The standard right stick: Z and RZ. A pad that reports its right stick
            // the Xbox way reports RX and RY instead, and the two are both here so
            // that either pad can be bound.
            AXIS_CODES["AXIS_Z+"] = -1022
            AXIS_CODES["AXIS_Z-"] = -1023
            AXIS_CODES["AXIS_RZ+"] = -1028
            AXIS_CODES["AXIS_RZ-"] = -1029
            // The hat: the little cross most pads carry above the face buttons. It is
            // two axes and not a key, and it is the dpad on a pad that has no dpad
            // buttons of its own.
            AXIS_CODES["AXIS_HAT_X+"] = -1030
            AXIS_CODES["AXIS_HAT_X-"] = -1031
            AXIS_CODES["AXIS_HAT_Y+"] = -1032
            AXIS_CODES["AXIS_HAT_Y-"] = -1033
        }

        /** Category ids, in the order the picker lists them. */
        val CATEGORIES = arrayOf(
            "letters", "digits", "function", "navigation", "modifiers", "numpad",
            "punctuation", "gamepad", "media", "other", "mouse",
        )

        /** The keys the engine refuses, because they are the user's way out of the game. */
        private val REFUSED = HashSet(
            listOf(
                "KEYCODE_HOME", "KEYCODE_BACK",
            ),
        )

        private val MODIFIERS = HashSet(
            listOf(
                "SHIFT_LEFT", "SHIFT_RIGHT", "CTRL_LEFT", "CTRL_RIGHT", "ALT_LEFT", "ALT_RIGHT",
                "META_LEFT", "META_RIGHT", "CAPS_LOCK", "NUM_LOCK", "SCROLL_LOCK", "SYSRQ",
                "LANGUAGE_SWITCH", "FN", "ALT_GRAPH",
            ),
        )

        /**
         * The modifiers the engine can actually gate.
         *
         * <p>Only shift, ctrl, alt and meta have a meta-state bit to read. The rest are in the
         * "modifiers" category for the picker, but they cannot gate a binding.
         */
        private val GATEABLE = HashSet(
            listOf(
                "KEYCODE_SHIFT_LEFT", "KEYCODE_SHIFT_RIGHT", "KEYCODE_CTRL_LEFT", "KEYCODE_CTRL_RIGHT",
                "KEYCODE_ALT_LEFT", "KEYCODE_ALT_RIGHT", "KEYCODE_META_LEFT", "KEYCODE_META_RIGHT",
            ),
        )

        private val NAVIGATION = HashSet(
            listOf(
                "DPAD_UP", "DPAD_DOWN", "DPAD_LEFT", "DPAD_RIGHT", "DPAD_CENTER",
                "MOVE_HOME", "MOVE_END", "PAGE_UP", "PAGE_DOWN", "INSERT", "DEL", "FORWARD_DEL",
                "ESCAPE", "ENTER", "TAB", "SPACE", "BACKSPACE", "BREAK", "PRINT_SCREEN", "PAUSE",
                "SLEEP", "WAKEUP", "SOFT_SLEEP", "MENU", "APP_SWITCH", "NOTIFICATION", "SEARCH",
                "EXPLORER", "HELP", "FORWARD", "BOOKMARK", "SYSTEM_NAVIGATION",
            ),
        )

        private val PUNCTUATION = HashSet(
            listOf(
                "COMMA", "PERIOD", "MINUS", "PLUS", "EQUALS", "LEFT_BRACKET", "RIGHT_BRACKET",
                "BACKSLASH", "SEMICOLON", "APOSTROPHE", "SLASH", "GRAVE", "AT", "NUMBER_SIGN",
                "AMPERSAND", "ASTERISK", "LEFT_PARENTHESIS", "RIGHT_PARENTHESIS", "DOUBLE_QUOTE",
                "EXCLAMATION_MARK", "QUESTION_MARK", "POUND", "DOLLAR", "PERCENT", "PIPE",
            ),
        )

        private var sGroups: MutableMap<String, MutableList<String>>? = null

        /** The grouped keys, built once and kept. */
        @Synchronized
        fun groups(): MutableMap<String, MutableList<String>> {
            var groups = sGroups
            if (groups == null) {
                groups = build()
                sGroups = groups
            }
            return groups
        }

        private fun build(): MutableMap<String, MutableList<String>> {
            val groups = LinkedHashMap<String, MutableList<String>>()
            for (id in CATEGORIES) {
                groups[id] = ArrayList()
            }
            val max = KeyEvent.getMaxKeyCode()
            for (code in 0..max) {
                val name = KeyEvent.keyCodeToString(code) ?: ""
                if (name.isEmpty() || REFUSED.contains(name)) {
                    continue
                }
                if (name == "KEYCODE_UNKNOWN") {
                    continue
                }
                groups[categoryOf(name)]!!.add(name)
            }
            groups["mouse"]!!.addAll(PSEUDO.toList())
            // The gamepad's axes are not keycodes, so the loop above never reaches them. They are
            // keys the engine understands, so they belong in the picker with the rest of the pad.
            groups["gamepad"]!!.addAll(AXIS_CODES.keys)
            return groups
        }

        /** Which category a keycode belongs to, by the name the platform gave it. */
        private fun categoryOf(name: String): String {
            val id = if (name.startsWith("KEYCODE_")) name.substring("KEYCODE_".length) else name
            if (id.length == 1 && id[0] >= 'A' && id[0] <= 'Z') {
                return "letters"
            }
            if (id.length == 1 && id[0] >= '0' && id[0] <= '9') {
                return "digits"
            }
            if (id.length > 1 && id[0] == 'F' && isDigits(id.substring(1))) {
                return "function"
            }
            if (id.startsWith("NUMPAD_")) {
                return "numpad"
            }
            if (id.startsWith("BUTTON_")) {
                return "gamepad"
            }
            if (id.startsWith("MEDIA_") || id.startsWith("VOLUME_")) {
                return "media"
            }
            if (MODIFIERS.contains(id)) {
                return "modifiers"
            }
            if (NAVIGATION.contains(id)) {
                return "navigation"
            }
            if (PUNCTUATION.contains(id)) {
                return "punctuation"
            }
            return "other"
        }

        private fun isDigits(s: String): Boolean {
            for (i in s.indices) {
                if (s[i] < '0' || s[i] > '9') {
                    return false
                }
            }
            return s.isNotEmpty()
        }

        /**
         * The name shown in the picker: "KEYCODE_DPAD_UP" reads as "DPAD UP", and a single letter
         * stays a single letter.
         */
        fun display(key: String): String {
            val id = if (key.startsWith("KEYCODE_")) key.substring("KEYCODE_".length) else key
            return id.replace('_', ' ')
        }

        /**
         * The order the catalogue's keys are in.
         *
         * <p>The catalogue is a list of the keys the player presses, and a player looking for
         * the key "A" wants it in the first tile and not in the middle of the grid. So the
         * letters come first and in order, the digits next, and a key with a name of its own
         * ("MOUSE LEFT", "RIGHT BRACKET") after them: a name is a name, and it is not a letter
         * the player is hunting for.
         *
         * <p>Two controls on the same key keep the order they came in, because the sort is
         * stable: the palette's own order still decides between them.
         *
         * @param a the first key, as the palette writes it
         * @param b the second key
         * @return which of the two comes first
         */
        fun compareKeys(a: String?, b: String?): Int {
            return sortKey(a).compareTo(sortKey(b))
        }

        /**
         * The string the keys are compared by: the group first, then the name.
         *
         * <p>The group is one character, so one comparison sorts the whole list: "0A" and "0B"
         * are the letters, "10" and "11" the digits, and "2MOUSE LEFT" the rest.
         */
        private fun sortKey(key: String?): String {
            val name = display(key ?: "").trim()
            if (name.isEmpty()) {
                // A control with no key of its own goes last: there is nothing to look for.
                return "3"
            }
            val first = name[0]
            if (name.length == 1 && first >= 'A' && first <= 'Z') {
                return "0" + name
            }
            if (name.length == 1 && first >= '0' && first <= '9') {
                return "1" + name
            }
            return "2" + name.uppercase()
        }

        /**
         * The code the engine uses for a key: the platform's keycode for a real key, and the
         * engine's own number for the mouse. Zero means the key cannot be bound.
         */
        fun codeOf(key: String?): Int {
            if (key == null || key.isEmpty()) {
                return 0
            }
            val pseudo = PSEUDO_CODES[key]
            if (pseudo != null) {
                return pseudo
            }
            val axis = AXIS_CODES[key]
            if (axis != null) {
                return axis
            }
            return try {
                KeyEvent.keyCodeFromString(key)
            } catch (e: IllegalArgumentException) {
                // A name the platform does not know: the key cannot be bound.
                0
            }
        }

        /**
         * Whether a code is one of the engine's axis codes.
         *
         * <p>An axis is not a key: the engine packs it into a number of its own, below
         * the base, and a control that reads its first axis from there is reading a
         * stick.
         */
        fun isAxisCode(code: Int): Boolean {
            return code <= AXIS_BASE
        }

        /**
         * The gamepad's axes, by name.
         *
         * <p>An axis is not a key: the engine packs it into a number of its own, below the
         * base. So the pickers that ask for an axis ask for these and for nothing else --
         * a pad's buttons are keys, and a button in an axis's place is a control the
         * engine drops.
         */
        fun axisNames(): List<String> {
            return AXIS_CODES.keys.toList()
        }

        /**
         * Whether the engine refuses this key outright.
         *
         * <p>HOME and BACK are the only ways out of a game, and the engine's parser drops both, so
         * a binding on one of them would sit on the board doing nothing.
         */
        fun isRefused(key: String?): Boolean {
            return key != null && REFUSED.contains(key)
        }

        /**
         * The keys that can be a modifier: shift, ctrl, alt, meta and their sides.
         *
         * <p>A binding is a (key, modifier) pair, and the engine reads the modifier as a meta-state
         * bit. Only those eight have a bit: any other key -- caps lock, num lock, the function key,
         * alt-graph -- has none, and the engine treats a modifier it does not know as "no
         * modifier", so the binding would fire whatever the player held.
         */
        fun modifiers(): MutableList<String> {
            val keys = groups()["modifiers"]
            val out = ArrayList<String>()
            if (keys == null) {
                return out
            }
            for (key in keys) {
                if (GATEABLE.contains(key)) {
                    out.add(key)
                }
            }
            return out
        }

        /**
         * The code of a modifier, or zero when the engine cannot gate it.
         *
         * <p>Zero means "no modifier", so a key the engine does not name does not turn a binding
         * into one that always fires.
         */
        fun modifierCode(key: String?): Int {
            if (key == null || key.isEmpty() || !GATEABLE.contains(key)) {
                return 0
            }
            return codeOf(key)
        }
    }
}
