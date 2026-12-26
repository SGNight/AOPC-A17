package com.aopc.keymapper

import org.json.JSONArray
import org.json.JSONObject

/**
 * The game controls: the templates the picker offers instead of a wall of keycodes.
 *
 * <p>A game control is a template. It names a key, the binding type it creates and where it
 * lands on the board, so "Fire" is one tap and not a hunt through a list of keycodes.
 *
 * <p>This class is deliberately free of {@code R} and of {@code Context}: the app's test
 * harness carries no resources, and the palette is the part of the picker worth testing.
 * The icons are therefore carried as names ("pmp_keymap_icon_fire"), and the caller resolves
 * them.
 *
 * <p>An icon is **not** what makes a control usable. The tile shows the control's picture
 * when it has one, and its **name** when it has not: a control nobody gave a picture to is
 * still a control, and a word in a rectangle is better than a control that is not there.
 */
class GamePalette private constructor() {

    /** One game control: the template a tile creates. */
    class Control {

        internal var name: String = ""
        internal var key: String = ""
        internal var code: Int = 0
        internal var type: String = "tap"

        /**
         * The icon this control names, for the screens outside this package.
         *
         * <p>The field itself is package-private, because the palette is the model and the
         * model has no resources; the name is resolved where the resources are.
         */
        internal var icon: String = ""

        /**
         * The end of a swipe, as a fraction of the screen away from the control's own place.
         *
         * <p>Only a swipe reads it: the finger goes down on the control and comes up at the
         * end of the swipe. A swipe without a direction is a tap, so the four swipes carry
         * one and the rest of the controls carry none.
         */
        internal var dx: Float = 0f
        internal var dy: Float = 0f

        /**
         * The size the control is drawn at, in dp. Zero means "follow the layout".
         *
         * <p>A control that is added from the catalog comes in at the size it is for: the fire
         * is big, a skill is small, and a skill that covers the game is a skill the player
         * cannot see past.
         */
        internal var sizeDp: Float = 0f

        /**
         * The second axis of an analog stick: the name of the axis.
         *
         * <p>The first axis is the control's own key, the way every other control's key
         * is its own key, and the second one is here because an analog stick needs a
         * pair.
         */
        internal var axisY: String = ""

        /** The code the engine uses for {@link #axisY}. Zero means there is none. */
        internal var axisYCode: Int = 0

        /** The dead zone around the centre: how far the axes have to leave it. */
        internal var deadzone: Float = 0f
    }

    companion object {

        /**
         * The names of the built-in controls.
         *
         * <p>They mirror {@code res/raw/gamepalette.json}. A per-game override may leave the icon
         * out, because it inherits the built-in control's icon, so the icon is only carried for
         * a name the built-ins do not have -- and the class carries no resources, so the names
         * have to be here rather than read from the file.
         *
         * <p>The set is <b>Panda Mouse Pro's own stock keymapper captions</b>: the names that app
         * ships, so a player finds the control by the word it is called. Its identity table holds
         * forty-eight entries -- forty-seven ids and the accelerate constant -- and the port
         * carries all forty-seven of the ids. The port's own mouse controls sit in front of them,
         * because they are the port's mouse model rather than Panda's captions:
         *
         * <ul>
         *   <li>The <b>Shoot</b> is the left mouse button: the bullets.
         *   <li>The <b>POV</b> is the mouse movement: the view follows it while the free look is on.
         *   <li>The <b>free look</b> is the middle mouse button, and it is a toggle: one press
         *       brings the look on and the next gives it back.
         *   <li>The <b>Aim</b> is the right mouse button: the right click that aims the weapon.
         *   <li>The <b>Zoom</b> is the right mouse button as well: it taps the zoom control that is
         *       placed on the board.
         *   <li>The <b>Fire</b> is the left bracket, held: it is off the left mouse button, which
         *       is the shoot's own, so the two are not under the same finger.
         * </ul>
         *
         * <p>Two of the captions carry a type of their own, so the name is true when it is read:
         *
         * <ul>
         *   <li>The <b>Aim</b> is the engine's aim: a small circle the mouse pushes the touch
         *       around in, while the aim's own key is held.
         *   <li>The <b>Shoot</b> is the engine's shoot: the finger on the fire, held down. It is
         *       the hold type under the name the player writes on the key.
         * </ul>
         *
         * <p>There is no Dash: the sprint is the dash, and two names for one gesture is how a
         * player ends up with a control that does nothing.
         */
        internal val BUILT_IN_NAMES = arrayOf(
            "Fire", "POV", "Free look", "Zoom",
            "Aim", "Reload", "Weapon", "Grenade", "Jump", "Crouch", "Sprint", "Interact",
            "Attack", "Skill", "Ultimate", "Heal", "Backpack", "Pass", "Nitro",
            "Secondary weapon", "Prone", "Peek", "Mark", "Recall", "Shop", "Lock target",
            "Switch target", "Map", "Summon", "Shoot", "Tackle", "Switch player",
            "Skill move", "Brake", "Turn left", "Turn right", "Drift", "Pick up", "Item",
            "Pause", "Confirm", "Cancel", "Rotate",
            "Swipe up", "Swipe down", "Swipe left", "Swipe right", "Combo", "Drag",
            "Analog stick",
        )

        /**
         * The types that take the mouse pointer while they are down.
         *
         * <p>Two controls on the same button are legal in general -- the engine keeps every binding
         * a code owns and fires all of them -- and a control that is not a look does not take the
         * pointer: a tap, a hold and the zoom are touches at a place, and a look's pointer is a
         * pointer of its own.
         *
         * <p>The zoom is the case this table was wrong about. The zoom only answers while the
         * look is in force, and outside the look the right mouse button belongs to the player
         * again, so a zoom and something else on the right button do not fight -- and the code
         * said they did, because it refused a pair when EITHER of them was a look. The Aim is on
         * the right button now (it is the right click that aims the weapon) and the Zoom is
         * there too, so the rule has to be the one the comment above it always said.
         *
         * <p>Two LOOKS on one button are the real collision: the pointer follows one of them
         * and the other would sit still.
         */
        private val CLAIMS_THE_MOUSE = HashSet(
            listOf("aim", MapDocument.TYPE_POV, MapDocument.TYPE_FREE_LOOK),
        )

        /**
         * A control out of a palette entry.
         *
         * <p>The shipped file, an override and the override's own check all read a palette
         * entry the same way, and a field that one of them reads and the others do not is
         * a control that is half-read.
         */
        private fun readControl(o: JSONObject): Control {
            val c = Control()
            c.name = o.optString("name", "")
            c.key = o.optString("key", "")
            c.code = KeyCatalog.codeOf(c.key)
            c.type = o.optString("type", "tap")
            c.icon = o.optString("icon", "")
            c.dx = o.optDouble("dx", 0.0).toFloat()
            c.dy = o.optDouble("dy", 0.0).toFloat()
            c.sizeDp = size(o.optDouble("size", 0.0).toFloat())
            // The analog stick's second axis and its dead zone. The first axis is the
            // control's own key, and the code comes from the name, the way every other
            // key's code does.
            c.axisY = o.optString("axisY", "")
            c.axisYCode = KeyCatalog.codeOf(c.axisY)
            c.deadzone = o.optDouble("deadzone", 0.18).toFloat()
            return c
        }

        /** Reads the built-in list out of the shipped JSON. */
        internal fun parse(json: String): MutableList<Control> {
            val out = ArrayList<Control>()
            val array = JSONObject(json).optJSONArray("controls")
            if (array == null) {
                return out
            }
            for (i in 0 until array.length()) {
                val o = array.optJSONObject(i)
                if (o == null) {
                    continue
                }
                out.add(readControl(o))
            }
            return out
        }

        /**
         * The per-game overrides over the built-in list.
         *
         * <p>An override whose name matches a built-in control replaces it; a name nobody knows
         * adds a control. An override that names no icon inherits the built-in's, and a new
         * control with no icon is offered by its **name**: the tile shows the picture when
         * there is one, and the word when there is not.
         */
        internal fun merge(builtIn: List<Control>, overrides: JSONArray?): MutableList<Control> {
            val out = ArrayList<Control>()
            for (c in builtIn) {
                out.add(c)
            }
            if (overrides == null) {
                return out
            }
            for (i in 0 until overrides.length()) {
                val o = overrides.optJSONObject(i)
                if (o == null) {
                    continue
                }
                val name = o.optString("name", "")
                if (name.isEmpty()) {
                    continue
                }
                val existing = find(out, name)
                val c = readControl(o)
                // The key and the type are the override's own: a control that leaves
                // them out is a control with no key, and a control with no type is
                // a tap.  That is the rule the validator reads them by --
                // overrideProblems() and tools/check-keymaps.py both say so -- and
                // inheriting the built-in's type here made a palette validate as one
                // thing and apply as another: a "Fire" that left its type out was
                // checked as a tap and applied as the built-in's hold.
                //
                // The icon is the one field that may be left out: there is no other
                // place for it, and a control that names a built-in wears its icon.
                c.icon = o.optString("icon", existing?.icon ?: "")
                c.dx = o.optDouble("dx", existing?.dx?.toDouble() ?: 0.0).toFloat()
                c.dy = o.optDouble("dy", existing?.dy?.toDouble() ?: 0.0).toFloat()
                c.sizeDp = size(o.optDouble("size", existing?.sizeDp?.toDouble() ?: 0.0).toFloat())
                // The analog stick's second axis and its dead zone follow the icon:
                // an override that leaves them out is the built-in control with a new
                // place and a new size, and not a different stick.
                if (!o.has("axisY")) {
                    c.axisY = existing?.axisY ?: ""
                    c.axisYCode = existing?.axisYCode ?: 0
                }
                if (!o.has("deadzone")) {
                    c.deadzone = existing?.deadzone ?: 0.18f
                }
                if (existing == null) {
                    out.add(c)
                } else {
                    out[out.indexOf(existing)] = c
                }
            }
            return out
        }

        /**
         * The controls that cannot be offered, and why.
         *
         * <p>Empty when every control is usable. Each message names the control, so the app can
         * say which entry of a fetched catalog it refused.
         */
        internal fun problems(controls: List<Control>): MutableList<String> {
            val out = ArrayList<String>()
            for (c in controls) {
                val problem = problem(c)
                if (problem != null) {
                    out.add(problem)
                }
            }
            out.addAll(collisions(controls))
            return out
        }

        /**
         * The problems with a per-game override list, on its own terms.
         *
         * <p>A fetched catalog's palette is a trust boundary, and it is checked on its own terms
         * rather than over the built-ins. Everything has to stand on its own -- a key the engine
         * does not know, a key it refuses, a type it has no meaning for, and two entries that
         * want the same mouse button.
         */
        internal fun overrideProblems(overrides: JSONArray?): MutableList<String> {
            val controls = ArrayList<Control>()
            if (overrides != null) {
                for (i in 0 until overrides.length()) {
                    val o = overrides.optJSONObject(i)
                    if (o == null) {
                        continue
                    }
                    controls.add(readControl(o))
                }
            }
            val out = ArrayList<String>()
            for (c in controls) {
                val problem = problem(c)
                if (problem != null) {
                    out.add(problem)
                }
            }
            out.addAll(collisions(controls))
            return out
        }

        /** The controls with no problem. */
        internal fun accept(controls: List<Control>): MutableList<Control> {
            val out = ArrayList<Control>()
            for (c in controls) {
                val one = ArrayList<Control>()
                one.add(c)
                if (problems(one).isEmpty()) {
                    out.add(c)
                }
            }
            return out
        }

        /**
         * The controls in the order the catalogue shows them: by the key they bind.
         *
         * <p>The catalogue is a list of the keys the player presses, so it is in the
         * alphabet: the tile that binds "A" is the first one, and a player looking for a key
         * finds it without reading every tile. The sort is on the key and not on the name,
         * because the key is what the tile shows under the name.
         *
         * <p>The sort is stable, so two controls on the same key keep the order they came in.
         */
        internal fun sortedByKey(controls: List<Control>): List<Control> {
            return controls.sortedWith { a, b -> KeyCatalog.compareKeys(a.key, b.key) }
        }

        /**
         * The controls in the order the catalogue shows them: by the name they carry.
         *
         * <p>The catalogue is a list of the game's own controls -- "Aim", "Fire", "Jump" -- and
         * a player looking for the "Reload" reads the names, not the keycodes underneath them.
         * So the card is in the alphabet by the name, and the key stays on the tile where it
         * was always: the thing the tile is looked up by is its name, and the thing it is
         * *for* is its key.
         *
         * <p>The sort ignores the case, so "aim" and "Aim" are neighbours and not a page
         * apart, and it is stable, so two controls that carry the same name keep the order
         * they came in.
         */
        internal fun sortedByName(controls: List<Control>): List<Control> {
            return controls.sortedWith { a, b -> a.name.compareTo(b.name, ignoreCase = true) }
        }

        /**
         * Whether a catalogue tile is what the player typed.
         *
         * <p>The name is what a player reads and the key is what they press, so both are
         * searched: "fire" finds the Fire, and so does "mouse left" for a control bound to
         * the left mouse button. The match is on a part of the text and not on the whole of
         * it, so "re" finds the Reload and the Recoil.
         *
         * <p>An empty query matches everything, so the card shows the whole catalogue until
         * the player types something.
         */
        internal fun matches(label: String, key: String?, query: String): Boolean {
            val needle = query.trim()
            if (needle.isEmpty()) {
                return true
            }
            val lower = needle.lowercase()
            if (label.lowercase().contains(lower)) {
                return true
            }
            if (key.isNullOrEmpty()) {
                return false
            }
            return KeyCatalog.display(key).lowercase().contains(lower)
        }

        /**
         * One control's own problem, or null when it is usable.
         *
         * <p>There is no icon to check: a control with no picture is offered by its name, so
         * a control is usable when its name, its key and its type are.
         */
        private fun problem(c: Control): String? {
            if (c.name.isEmpty()) {
                return "a control with no name"
            }
            if (c.key.isEmpty() || c.code == 0) {
                return c.name + ": " + c.key + " is not a key the engine knows"
            }
            if (KeyCatalog.isRefused(c.key)) {
                return c.name + ": " + c.key + " is refused by the engine"
            }
            if (!isType(c.type)) {
                return c.name + ": '" + c.type + "' is not a binding type"
            }
            if (c.type == MapDocument.TYPE_FREE_LOOK && c.key != "MOUSE_MIDDLE") {
                // The free look is the middle mouse button: a free look on another key is one the
                // middle button cannot reach.
                return c.name + ": the free look is the middle mouse button, not " + c.key
            }
            if (c.type == "aim" && c.key == "MOUSE_MOVE") {
                // The aim follows the mouse while its own key is held. The mouse movement is not
                // a key that comes up, so an aim on it is never held and never moves.
                return c.name + ": the aim needs a key that can be let go, and the mouse " +
                    "movement never comes up"
            }
            return null
        }

        /** The pairs of controls that want the same mouse button. */
        private fun collisions(controls: List<Control>): MutableList<String> {
            val out = ArrayList<String>()
            for (i in controls.indices) {
                val a = controls[i]
                for (j in i + 1 until controls.size) {
                    val b = controls[j]
                    if (a.key.isEmpty() || a.key != b.key) {
                        continue
                    }
                    // Only two looks collide: the pointer follows one of them and the other
                    // would never move. A look and a tap (or a hold, or the zoom) both
                    // fire -- they are a pointer and a touch, and they do not fight.
                    if (!CLAIMS_THE_MOUSE.contains(a.type) || !CLAIMS_THE_MOUSE.contains(b.type)) {
                        continue
                    }
                    out.add(
                        a.name + " and " + b.name + " both use " + a.key +
                            "; the pointer follows one look at a time, so one of them would never move",
                    )
                }
            }
            return out
        }

        private fun find(controls: List<Control>, name: String): Control? {
            for (c in controls) {
                if (c.name == name) {
                    return c
                }
            }
            return null
        }

        private fun isType(type: String): Boolean {
            for (t in MapDocument.TYPES) {
                if (t == type) {
                    return true
                }
            }
            return false
        }

        /**
         * The size a control is drawn at, in dp, inside the limits.
         *
         * <p>A fetched catalogue is a trust boundary: a size outside the limits is a size the
         * app clamps when it draws the key anyway, and one that would be written into the
         * player's own file unchanged.
         */
        private fun size(dp: Float): Float {
            return if (dp < 0f) 0f else minOf(dp, MapDocument.MAX_KEY_DP)
        }
    }

    /**
     * The drawer's first row: the tiles that are always under the thumb.
     *
     * <p>The drawer is a grid of five columns, and a player opens it to add a control and
     * not to read it. So the row it opens on is the row of the controls a game is played
     * with: the stick, the look, the trigger, a plain key and the scope. The rest of the
     * grid is the alphabet, and the player scrolls for it.
     *
     * <p>The row is the app's own Move and Tap and the palette's POV, Shoot and Zoom, and
     * the palette's controls are found by their names: the tile that stands in the row is
     * the tile that is there, with its own picture and its own key, and not a copy of it.
     *
     * <p>The rule is here and not in the composition that draws the card, for the reason
     * the HUD's rows and the sheet's rows are: a rule that lives in a composition is a
     * rule nobody can check.
     */
    object FrontRow {

        /** One tile of the row. */
        enum class Slot {
            /** The stick: the app's own tile, the WASD. */
            MOVE,

            /** The look: the palette's POV. */
            POV,

            /** The trigger: the palette's Shoot. */
            SHOOT,

            /** A plain key: the app's own tile. */
            TAP,

            /** The scope: the palette's Zoom. */
            ZOOM,
        }

        /** The row, in the order the tiles stand in it. */
        val ORDER: List<Slot> = listOf(
            Slot.MOVE,
            Slot.POV,
            Slot.SHOOT,
            Slot.TAP,
            Slot.ZOOM,
        )

        /**
         * The palette's name for the slots the palette fills.
         *
         * <p>The names are the ones the port's own palette carries, and the lookup ignores
         * the case, so a game's own "pov" is the same tile as the built-in's "POV".
         */
        private val NAMES: Map<Slot, String> = mapOf(
            Slot.POV to "POV",
            Slot.SHOOT to "Shoot",
            Slot.ZOOM to "Zoom",
        )

        /** Whether the slot is the app's own tile and not the palette's. */
        fun isOwn(slot: Slot): Boolean = !NAMES.containsKey(slot)

        /**
         * The palette's control for the slot, or null when the palette has no such control.
         *
         * <p>Null and not a blank tile: a game whose palette carries no Zoom gets a row
         * with four tiles in it, and a tile with no name in it would be a lie.
         */
        fun control(controls: List<Control>, slot: Slot): Control? {
            val name = NAMES[slot] ?: return null
            return controls.firstOrNull { it.name.equals(name, ignoreCase = true) }
        }
    }
}
