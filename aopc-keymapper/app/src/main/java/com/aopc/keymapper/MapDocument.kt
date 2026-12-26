package com.aopc.keymapper

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * One game layout, in exactly the schema the framework's {@code GameKeyMapper} parses.
 *
 * <p>The editor only owns a few of these fields -- position, size, action and which key -- but a
 * document read back from the catalog may carry the rest ({@code dx/dy}, {@code sensitivity},
 * {@code ms}, {@code stick}), so every known field is kept and written out again. Dropping the
 * unknown ones would silently turn a swipe into a tap the first time the user moved a button.
 */
class MapDocument {

    /**
     * A place on the board: a fraction of the screen's width and of its height.
     */
    data class Spot(val x: Float, val y: Float)

    /**
     * One point of an Order: where it taps and how long it waits before it does.
     *
     * <p>The place is a fraction of the screen, like a binding's own x and y, and the delay
     * is in milliseconds. The point is the Order's own: the binding's x and y are the
     * control's home and the points are the taps.
     */
    data class OrderPoint(
        /** The place, a fraction of the screen's width and of its height. */
        val x: Float,
        /** The place, a fraction of the screen's width and of its height. */
        val y: Float,
        /** The wait before the point fires, in milliseconds. */
        val ms: Int,
    )

    /** One binding. Field names and defaults mirror {@code GameKeyMapper.parse()}. */
    class Binding {

        internal var key: String = ""

        /**
         * The radius this binding is drawn and injected at.
         *
         * <p>It is a fraction of the screen's short side, and it changes only when the
         * key's size or the screen does -- so it is worked out when one of those changes
         * and read from then on, instead of being asked for once per control per frame.
         * Asking for it is a call into the native library, and the control is drawn every
         * frame.
         */
        internal var radius: Float = 0f

        /** The code the engine uses for {@link #key}. Zero means the key cannot be bound. */
        internal var code: Int = 0

        /**
         * The name the tile on the board carries.
         *
         * <p>A keycode is not a name. "MOUSE_MOVE" says what the key is, not what the control
         * does, and a board full of keycodes is the list of keycodes the palette was meant to
         * replace. The name comes from the palette control the binding was made from -- "Fire",
         * "POV", "Zoom" -- and is empty when the binding was not made from one, in which case
         * the key's own label is shown.
         *
         * <p>The engine never sees it: the name is the app's own, and it rides in the layout
         * file beside the fields the engine does read.
         */
        internal var name: String = ""

        internal var type: String = "tap"
            set(value) {
                val was = field
                field = value
                // A control that changes its kind gets the defaults of the kind it now is,
                // and a control that does not change keeps what the player set: the
                // editor's type picker assigns the type it is given, and picking the type a
                // control already has is not a change. Without the guard an Order lost its
                // points, a Multiply lost its count and every control lost its interval --
                // for a pick that changed nothing.
                if (was != value) {
                    // A tap's length and a rapid's gap are different numbers with different
                    // defaults, so a control that changes its kind gets the default of the
                    // kind it now is. The player can set it again after that.
                    ms = defaultInterval(value)
                    // The count is a Multiply's number and no other kind's: a control that
                    // becomes one taps three times, and a control that stops being one does
                    // not carry the count it had into the kind it is now.
                    count = MULTIPLY_COUNT_DEFAULT
                    // The points are the Order's, and no other kind's: a control that becomes
                    // one starts with the two points a new Order has, and a control that stops
                    // being one does not carry its points into the kind it is now.
                    points = if (TYPE_ORDER == value) fanPoints(ORDER_POINTS_DEFAULT) else emptyList()
                    // The direction fields are the stick's, the swipe's and the recoil's, and
                    // each kind reads them as its own thing: a throw, a travel, a rate. A
                    // control that changes its kind does not carry the old kind's numbers into
                    // the new one -- a swipe that becomes a recoil would pull the view at the
                    // swipe's own travel.
                    if (TYPE_RECOIL == value) {
                        dx = DEFAULT_RECOIL_RATE
                        dy = 0f
                    } else if (TYPE_RECOIL == was) {
                        // The control stopped being a recoil: its rate was never a
                        // direction. A swipe that gets one gets the default direction, so
                        // it does not become a tap that never moved.
                        dx = 0f
                        dy = if (TYPE_SWIPE == value) DEFAULT_SWIPE_DY else 0f
                    } else if (TYPE_PRECISION == value) {
                        // The precise aim has no numbers of its own: half speed is the
                        // whole of what it does. A control that becomes one does not carry
                        // the swipe's travel or the stick's throw into it.
                        dx = 0f
                        dy = 0f
                    } else if (TYPE_SWIPE == value) {
                        // A swipe is a direction, not a place: the engine's end point is
                        // the start point plus the direction, so a direction of nothing
                        // puts the finger down and takes it straight back up -- a tap that
                        // never moved. A control that becomes a swipe gets the default
                        // direction, so it cannot be that by accident.
                        dx = 0f
                        dy = DEFAULT_SWIPE_DY
                    } else if ("joystick".equals(was)) {
                        // The control stopped being a movement control. Its throw was a
                        // direction -- the engine sums the directions of the keys that are
                        // down and normalises the sum -- and the kinds that read dx and dy
                        // read them as something else: a travel, a rate. A stick's key
                        // turned into a swipe would otherwise flick across a whole screen,
                        // because the throw it carries is a full screen of travel.
                        dx = 0f
                        dy = 0f
                    }
                    // The analog stick's own fields are the pair of axes and the dead
                    // zone around the centre, and they are its alone: a control that
                    // becomes one starts with the left stick's axes and no dead zone of
                    // its own, and a control that stops being one does not carry the
                    // axes it had into the kind it is now.
                    if (TYPE_ANALOG_STICK == value) {
                        axisY = ""
                        axisYCode = 0
                        deadzone = DEFAULT_DEADZONE
                        // The throw of a digital stick is its direction, and the
                        // analog stick's is its radius: the direction is not read here.
                        dx = 0f
                        dy = 0f
                    } else if (TYPE_ANALOG_STICK == was) {
                        axisY = ""
                        axisYCode = 0
                    }
                    // The name follows the kind, when the name is one of the palette's kind
                    // names: a control the player turns into a POV must not go on saying
                    // "Shoot" on the board. A name that is not one of them is the player's
                    // own and is left alone, and a kind that has no name of its own (a tap,
                    // a hold) leaves the caption where it is.
                    name = nameForKind(name, value)
                }
            }
        /**
         * Gives this control a direction, if it is a swipe that has none.
         *
         * <p>A swipe with no direction is a tap: the engine's end point is the start
         * point plus the direction, so a direction of nothing puts the finger down and
         * takes it straight back up.
         *
         * <p>The rule is here and not in the places that need it -- the palette's own
         * tiles and the file's reader -- because a rule written twice is a rule that
         * drifts, and the type's own setter already gives a swipe its direction when a
         * control changes its kind.
         */
        internal fun ensureSwipeDirection() {
            if (TYPE_SWIPE == type && dx == 0f && dy == 0f) {
                dx = 0f
                dy = DEFAULT_SWIPE_DY
            }
        }

        internal var x: Float = 0.5f
        internal var y: Float = 0.5f

        /**
         * This key's own size, in dp. Zero means the key has never been resized and
         * follows the layout's size.
         *
         * <p>A key that has been resized ignores the layout's size: the whole point of
         * sizing one key by hand is that the slider does not move it afterwards.
         */
        internal var sizeDp: Float = 0f
        internal var dx: Float = 0f
        internal var dy: Float = 0f

        /**
         * Mouse sensitivity per axis: the screen pixels the touch moves for every mouse pixel
         * the mouse moves. The vertical is its own number because a 16:9 desktop is not square.
         */
        internal var sensX: Float = 1f
        internal var sensY: Float = 1f

        /**
         * Whether the number is the player's own, per axis.
         *
         * <p>A look whose number nobody has given starts at the document's default -- the
         * speed that makes the touch travel the same physical distance as the mouse -- and a
         * look whose number was given keeps it. The flags are what tells the two apart: the
         * file's number is the player's own from the moment it is read, and the number the
         * player types is the player's own from the moment it is typed.
         */
        internal var sensXGiven = false
        internal var sensYGiven = false

        /**
         * The system sensitivity: one multiplier over both axes.
         *
         * <p>It is folded into the record at write time, so the two axis values stay as the
         * user set them and the whole look can be slowed down or sped up without touching
         * them.
         */
        internal var sensSystem: Float = 1f

        /**
         * The modifier that has to be held for this binding to fire, as a key name. Empty means
         * none. A binding is a (key, modifier) pair: "ctrl + X" is one control.
         */
        internal var modifier: String = ""
        internal var ms: Int = TAP_MS_DEFAULT
        internal var stick: Int = 0

        /**
         * How many times a Multiply taps its point.
         *
         * <p>It is the count the control's sheet sets and the document carries, and the
         * number of taps the engine plays while the key is held. Zero in a document means
         * the default of three: a control that swallows the key and taps nothing is worse
         * than no control at all, so the zero is read as the default and not as a count of
         * nothing.
         *
         * <p>The number is kept inside the library's own range, because the C library
         * refuses a count above it: a refused count leaves no timeline, and a binding with
         * no timeline is one the engine drops -- so a count that reached the library
         * unchecked would make the control disappear instead of tapping.
         */
        internal var count: Int = MULTIPLY_COUNT_DEFAULT
            set(value) {
                field = if (value <= 0) {
                    MULTIPLY_COUNT_DEFAULT
                } else {
                    value.coerceIn(MULTIPLY_COUNT_MIN, MULTIPLY_COUNT_MAX)
                }
            }

        /**
         * The points an Order taps, in the order it taps them.
         *
         * <p>They are the Order's own, and no other kind of control has any: a tap has one
         * place and the binding's x and y are it. An Order has several places, and they are
         * what the control does -- so the binding's own x and y stay the control's home and
         * the points are the taps.
         *
         * <p>The list is empty for every kind but the Order, and the type's setter is what
         * empties it: a control that stops being an Order does not carry its points into
         * the kind it is now.
         *
         * <p>Every point's delay is kept inside the library's own range, because the C
         * library clamps a delay that is outside it: a delay the library refuses is a delay
         * the player did not ask for.
         */
        internal var points: List<OrderPoint> = emptyList()
            set(value) {
                field = value.map {
                    OrderPoint(
                        it.x.coerceIn(0f, 1f),
                        it.y.coerceIn(0f, 1f),
                        it.ms.coerceIn(ORDER_INTERVAL_MIN, ORDER_INTERVAL_MAX),
                    )
                }
            }

        /**
         * The control this binding belongs to.
         *
         * <p>The four keys of a stick share one id, and every other binding has its own.
         * The id is stored rather than derived, so deleting a control does not renumber the
         * others and the engine's state cannot land on the wrong control.
         *
         * <p>Zero means the binding is in no control: the lock the document adds for the
         * engine is not drawn.
         */
        internal var controlId: Int = 0

        /**
         * The area the look may pan inside, as a fraction of the screen's width and of its
         * height.
         *
         * <p>It is the player's own, and it is Panda's own: the anchor plus or minus 0.2
         * across and 0.1 to 0.9 up. The port's automatic box -- the largest box around the
         * anchor that still fits on the screen -- is twice as wide, so a sensitivity tuned
         * in one behaves differently in the other.
         *
         * <p>It is on the binding and not on the document because the engine reads it from
         * the record of the binding that *is* the look: the POV, or the free look when the
         * layout has no POV.
         */
        internal var panW: Float = PAN_W_DEFAULT
        internal var panH: Float = PAN_H_DEFAULT

        /**
         * The second axis of an analog stick: the name of the axis, as the key picker
         * spells it.
         *
         * <p>The first axis is the binding's own key, the way every other control's key
         * is its own key, and the second one is here because an analog stick needs a
         * pair: the axes are read together, because the dead zone around the centre is
         * a radius and a radius needs both of them.
         *
         * <p>Empty means there is no second axis, and a control without one is not an
         * analog stick.
         */
        internal var axisY: String = ""

        /** The code the engine uses for {@link #axisY}. Zero means there is none. */
        internal var axisYCode: Int = 0

        /**
         * The dead zone of an analog stick: how far the axes have to leave the centre
         * before the stick moves at all.
         *
         * <p>It is the player's own, and it is Panda's own number. It is on the binding
         * and not on the document because the engine reads it from the record of the
         * binding that *is* the stick.
         */
        internal var deadzone: Float = DEFAULT_DEADZONE

        /**
         * What the tile on the board says.
         *
         * <p>The name when the binding has one, and the key's own label when it does not: a
         * binding the user made by hand has no palette name, and "SPACE" is a better answer
         * than an empty circle.
         */
        internal fun displayName(): String {
            return if (name.isEmpty()) MapDocument.label(key) else name
        }

        /**
         * What the board says on this control's round.
         *
         * <p>A control with **one** key says the key: "F", "MOUSE_LEFT". The name of a
         * control says what the control does -- "Fire" -- and the key says what the
         * player presses, and the player is the one pressing it. The board is where the
         * keys are placed and the keys are read there, so the round says the key.
         *
         * <p>A control with **several** keys says its name: a stick is four keys (W, A, S,
         * D) and an analog stick is two axes, and neither of them has one button to show.
         * The stick keeps "Move".
         */
        internal fun boardLabel(): String {
            if ("joystick".equals(type) || type == TYPE_ANALOG_STICK) {
                return displayName()
            }
            if (key.isEmpty()) {
                return displayName()
            }
            return MapDocument.label(key)
        }

        /**
         * A new binding that carries every field of this one over.
         *
         * <p>It is what the sheet's "more positions" makes: the same control in another
         * place, so the two behave the same way. A copy made field by field at the call site
         * is a list of the fields somebody remembered, and the one it forgot was the count --
         * so the first position tapped seven times and the second three.
         *
         * <p>The order the fields are written in is the point. The {@link #type} setter resets
         * the interval and the count, so the type goes first and the two numbers go after it:
         * a copy that got the order wrong would lose the count again, which is the defect
         * this method exists to end.
         *
         * <p>The control id is the one field that is not carried over. The copy is a control
         * of its own on the board -- it is drawn as its own disc and has its own sheet -- and
         * the document hands out ids to the bindings that have none.
         */
        internal fun copyOf(): Binding {
            val copy = Binding()
            copy.key = key
            copy.code = code
            // First, because the setter below resets the two numbers that follow it.
            copy.type = type
            copy.name = name
            copy.x = x
            copy.y = y
            copy.sizeDp = sizeDp
            copy.dx = dx
            copy.dy = dy
            copy.sensX = sensX
            copy.sensY = sensY
            copy.sensSystem = sensSystem
            copy.sensXGiven = sensXGiven
            copy.sensYGiven = sensYGiven
            copy.modifier = modifier
            copy.ms = ms
            copy.stick = stick
            copy.count = count
            copy.panW = panW
            copy.panH = panH
            // The analog stick's own fields go after the type, because the type's
            // setter empties them.
            copy.axisY = axisY
            copy.axisYCode = axisYCode
            copy.deadzone = deadzone
            // The points are carried over too, and they go after the type: the type's setter
            // empties them, so a copy that got the order wrong would lose the sequence and
            // the control would tap one point where it was asked to tap three.
            copy.points = points
            return copy
        }
    }

    companion object {

        /**
         * The binding types, in the order the engine numbers them. The engine reads the type as a
         * number, so this table is the one place that decides what a type number means.
         */
        val TYPES = arrayOf(
            "tap", "hold", "toggle", "rapid", "joystick", "aim", "swipe", "pov", "shoot",
            "free look", "zoom", "multiply", "order", "recoil", "precision",
            "analog stick",
        )

        /**
         * The name each of the kinds that mean one thing carries.
         *
         * <p>An aim, a shoot, a POV, a stick, the free look and the zoom are behaviours and
         * not game actions: there is one caption for each of them, and a control of that kind
         * wears it. A tap and a hold are whatever the player made them -- a reload, a crouch,
         * a jump -- so they keep the caption they came with.
         *
         * <p>The map is the palette's own names, and it is what makes a name that says
         * something else about a kind follow the kind: the board said "Shoot" over the POV,
         * because the control was made from the Shoot tile and then turned into a POV, and the
         * player then had no POV on the board and no way to tell which control was the look.
         *
         * <p>It is a map and not two lists, because the kinds and the names are one table:
         * a kind with a name of its own is a line in it, and the names that are a kind's own
         * are the values.
         */
        private val KIND_NAMES = mapOf(
            "aim" to "Aim",
            "shoot" to "Shoot",
            "pov" to "POV",
            "joystick" to "Move",
            "analog stick" to "Analog stick",
            "free look" to "Free look",
            "zoom" to "Zoom",
        )

        /**
         * The name a kind of control carries.
         *
         * <p>Empty for the kinds that have no name of their own: a tap is a reload until the
         * player says so, and the board shows the key for it.
         */
        internal fun kindName(type: String): String = KIND_NAMES[type] ?: ""

        /**
         * The name a control carries when its kind is this one.
         *
         * <p>A name that is one of the palette's kind names follows the kind: a control made
         * from the Shoot tile and then turned into a POV must not go on saying "Shoot" on
         * the board. A name that is the player's own is left alone, and a kind with no name
         * of its own leaves the caption where it is.
         */
        internal fun nameForKind(current: String, type: String): String {
            if (!KIND_NAMES.containsValue(current)) {
                return current
            }
            val name = kindName(type)
            return if (name.isNotEmpty()) name else current
        }

        /**
         * The recoil's name, as the type table spells it.
         *
         * <p>It is a constant and not a literal at every use, because the name appears in
         * the type table, in the picker and in the file's own field -- and a name spelled
         * two ways is a name that is half a type.
         */
        const val TYPE_RECOIL = "recoil"

        /**
         * The recoil's rate: how fast the view is pulled down while the key is held.
         *
         * <p>It is a fraction of the screen a second, and not a number of pixels: Panda's
         * own recoil is a few pixels every ten milliseconds, which is the same number on a
         * phone and a different one on a desktop -- so the port's number is a fraction of
         * the screen and it means the same thing on both.
         *
         * <p>The rate rides in the binding's own "dx" field, which is the field that
         * already means "what this control does" for the stick and the swipe. The engine
         * reads it as the rate for a recoil and as the direction for the other two.
         */
        const val RECOIL_RATE_MIN = 0f
        const val RECOIL_RATE_MAX = 0.5f

        /** The rate a recoil has when the player has not said otherwise. */
        const val DEFAULT_RECOIL_RATE = 0.05f

        /**
         * The precise aim's name, as the type table spells it.
         *
         * <p>It is Panda's own name for the key that slows the aim down: while it is held,
         * Panda halves the movement of the aim on both axes. It is a constant here for the
         * same reason the recoil's is -- the name appears in the type table, in the picker
         * and in the file's own field, and a name spelled two ways is half a type.
         */
        const val TYPE_PRECISION = "precision"

        /**
         * The Order's name, as the type table spells it.
         *
         * <p>It is a constant and not a literal at every use, because the name appears in
         * the type table, in the picker and in the file's own field -- and a name spelled
         * two ways is a name that is half a type.
         */
        const val TYPE_ORDER = "order"

        /**
         * The swipe's name, as the type table spells it.
         *
         * <p>A constant for the same reason the others are: the type is spelled in the
         * setter, in the palette's own tiles and in the file's reader, and a type spelled
         * three ways is a type that can be half a type.
         */
        const val TYPE_SWIPE = "swipe"

        /**
         * The analog stick's name, as the type table spells it.
         *
         * <p>It is a constant for the same reason the others are: the type is spelled in
         * the setter, in the palette's own tiles and in the file's reader, and a type
         * spelled three ways is a type that can be half a type.
         *
         * <p>It is the engine's fifteenth type, and it is the one a gamepad's axes drive.
         */
        const val TYPE_ANALOG_STICK = "analog stick"

        /**
         * The POV's name, as the type table spells it.
         *
         * <p>It is the mouse's **movement** and not a key the player presses, so it is the
         * one control that is not drawn over the game and the one whose place is the middle
         * of the screen: it is the sight, and the sight is in the middle.
         *
         * <p>A constant for the same reason the others are: the type is spelled in the
         * place rule, in the sheet's plan and in the overlay's own rule, and a type
         * spelled three ways is a type that can be half a type.
         */
        const val TYPE_POV = "pov"

        /**
         * The free look's name, as the type table spells it.
         *
         * <p>It is the middle mouse button's look, and it is a look and not a key the
         * player presses, so it is not drawn over the game either -- and it is the sight,
         * so it lands in the middle of the screen like the POV.
         *
         * <p>A constant for the same reason the others are: the type is spelled in the
         * place rule, in the sheet's plan and in the overlay's own rule, and a type
         * spelled three ways is a type that can be half a type.
         */
        const val TYPE_FREE_LOOK = "free look"

        /**
         * The dead zone of an analog stick: how far the axes have to leave the centre
         * before the stick moves at all.
         *
         * <p>It is a fraction of the axes' full travel, and it is Panda's own number.
         * A stick at rest reports a little drift on most pads, and a dead zone is what
         * stops that drift from walking the character across the screen.
         */
        const val DEADZONE_MIN = 0f
        const val DEADZONE_MAX = 0.9f
        const val DEFAULT_DEADZONE = 0.18f

        /**
         * The types the type picker offers.
         *
         * <p>The engine's "shoot" type IS the "hold" type -- one `case` under two names -- so
         * a picker that offered both would offer two names for one behaviour, which is the
         * defect the Dash and the Sprint were. The catalogue's Shoot tile carries the
         * "shoot" type, so that is the name the player picks.
         *
         * <p>The parser keeps both names, because the array's index IS the engine's type
         * number: a layout written before the picker changed says "hold", and it has to
         * keep working. What the picker offers and what the parser reads are two different
         * questions.
         *
         * <p>The Multiply is offered too. It was left out while the engine did not know
         * the type, because the engine refuses a type it does not know and refuses the
         * whole layout with it -- so a control the player made a Multiply would have taken
         * every other control down with it. The engine knows the type now, so the picker
         * offers it, and a document that carries one is read either way.
         */
        fun pickerTypes(): List<String> = TYPES.filter {
            !it.equals("hold")
        }

        /** The smallest a key may be, in dp. A key has to stay hittable with a fingertip. */
        const val MIN_KEY_DP = 80f

        /** The largest a key may be, in dp. A key bigger than this covers the game. */
        const val MAX_KEY_DP = 300f

        /**
         * The look's pan area: the smallest it may be, and the largest.
         *
         * <p>It is a fraction of the screen's width and of its height. A tenth is as small
         * as an area can be and still be a place to look around in, and the whole screen is
         * the largest.
         */
        /**
         * The pan area's range, read out of the library.
         *
         * <p>The library owns the numbers, the same way it owns the sensitivity's: a copy
         * here is a range that can drift from the one the model clamps to.
         */
        val PAN_MIN: Float = NativeModel.panMin().toFloat()
        val PAN_MAX: Float = NativeModel.panMax().toFloat()

        /**
         * The pan area a look has unless the player says otherwise.
         *
         * <p>Panda's own: the anchor plus or minus 0.2 across and 0.1 to 0.9 up. The port's
         * automatic box -- the largest box around the anchor that still fits on the screen
         * -- is twice as wide, so a sensitivity tuned in one behaves differently in the
         * other.
         */
        const val PAN_W_DEFAULT = 0.4f
        const val PAN_H_DEFAULT = 0.8f

        /**
         * The largest control id a file may carry.
         *
         * <p>A layout has at most a thousand controls, so an id beyond this is corrupt
         * data. It is kept inside the range rather than taken as it is, because the id
         * counter moves past the ids a file carries, and an id of Int.MAX_VALUE overflows
         * that counter back to one -- and two controls with one id are one control, and
         * the other one is neither drawn nor given a control of its own.
         */
        const val MAX_CONTROL_ID = 65535

        /**
         * The interval's limits, in milliseconds: the model's own.
         *
         * <p>The engine raises anything below its 16 ms tick to 16, and the app's own slider
         * stops at 500 -- Panda Mouse Pro's top. A file that carries a longer interval is a
         * file that says something the engine turns into millions of steps of a swipe.
         */
        val INTERVAL_MIN: Int = NativeModel.intervalMin()
        val INTERVAL_MAX: Int = NativeModel.intervalMin() + NativeModel.intervalSteps()

        /**
         * The length a tap has by default, in milliseconds.
         *
         * <p>It is the engine's own tap length from before the record's interval was read
         * for a tap: a finger that is down for 40 ms is a click and not a press.
         */
        const val TAP_MS_DEFAULT = 40

        /** The interval every other kind of control has by default, in milliseconds. */
        const val INTERVAL_DEFAULT = 60

        /**
         * How many times a Multiply taps its point when the document says nothing.
         *
         * <p>It is the default on both sides of the bridge: the app reads it when the file
         * carries no count, and the C library substitutes it for a count of zero, so the two
         * cannot drift apart without the wire's count changing meaning.
         */
        const val MULTIPLY_COUNT_DEFAULT = 3

        /** The fewest taps a Multiply may make: one is a tap, and not a Multiply. */
        const val MULTIPLY_COUNT_MIN = 2

        /**
         * The most taps a Multiply may make.
         *
         * <p>Fifty taps are a hundred steps of a timeline, and the library's own bound is
         * the same one: a count above it is refused, not carried.
         */
        const val MULTIPLY_COUNT_MAX = 50

        /**
         * The key a new Multiply starts on.
         *
         * <p>The Multiply is a kind of control and not a key of its own -- the player binds
         * it to one in the sheet -- so it starts on a key of its own. It is the zero key,
         * because the palette's own controls take one to nine and the stick takes WASD and
         * IJKL: the zero key is the one key none of them uses, so the control does not fight
         * a control that is already on the board.
         *
         * <p>It is here and not in the service that places the control because the tile in
         * the catalogue says the key too: the key is on the tile, so the mapping is visible
         * before the control exists.
         */
        const val MULTIPLY_KEY = "KEYCODE_0"

        /**
         * How many points an Order has when the document says nothing.
         *
         * <p>Two: a sequence of one point is a tap, and the Multiply is the control that
         * taps. It is the default on both sides of the bridge, so the app and the C
         * library cannot drift apart.
         */
        const val ORDER_POINTS_DEFAULT = 2

        /** The fewest points an Order may have: one is a tap, and not an Order. */
        const val ORDER_POINTS_MIN = 1

        /**
         * The most points an Order may have.
         *
         * <p>Ten: it is the library's own bound, and the sheet shows a row per point, and
         * the board draws a circle per point. A count above the bound is refused by the
         * library and not carried.
         */
        const val ORDER_POINTS_MAX = 10

        /**
         * The delay a point waits before it fires, when the document says nothing.
         *
         * <p>It is Panda Mouse Pro's own: its Order waits 200 ms between its points.
         */
        const val ORDER_INTERVAL_DEFAULT = 200

        /**
         * The delay's floor, in milliseconds.
         *
         * <p>It is the tap's own length, for the Multiply's reason: the engine turns a
         * press onto a live finger into a move and not into a press, so a point that fires
         * before the previous one's finger has lifted is not a tap at all.
         */
        const val ORDER_INTERVAL_MIN = 40

        /** The delay's ceiling, in milliseconds: Panda Mouse Pro's own. */
        const val ORDER_INTERVAL_MAX = 1000

        /**
         * The key a new Order starts on.
         *
         * <p>Like the Multiply, it is a kind of control and not a key of its own -- the
         * player binds it to one in the sheet -- so it starts on a key of its own.
         *
         * <p>It is the grave key, and not the zero key the Multiply takes: the palette's
         * own controls take one to nine, so the zero key was the one key none of them
         * used, and the Order needs a key of its own as well. The grave key is on every
         * keyboard, no game uses it, and the palette does not have it.
         */
        const val ORDER_KEY = "KEYCODE_GRAVE"

        /**
         * The keys a new Tap may take, in the order it takes them.
         *
         * <p>A Tap is the player's own control and not one of the palette's keys, so it needs
         * a key of its own -- and it must not take one that is already in use, or the new Tap
         * would fight the control that is already there: the engine fires every binding a
         * keycode owns, so both controls would answer to one press.
         *
         * <p>These are the punctuation keys, and they are the ones that are left: the palette
         * takes the letters, the digits and the mouse, the stick takes WASD, the Multiply
         * takes the zero key and the Order takes the grave key. The list is in the order the
         * taps take them, and the first one that is free wins.
         */
        val TAP_KEY_CANDIDATES = arrayOf(
            "KEYCODE_SEMICOLON", "KEYCODE_APOSTROPHE", "KEYCODE_SLASH", "KEYCODE_MINUS",
            "KEYCODE_EQUALS", "KEYCODE_BACKSLASH",
        )

        /**
         * The first of the candidate keys that nothing in the layout uses.
         *
         * <p>When every candidate is taken the first one wins anyway: a Tap with no key at
         * all is a control the engine drops, and a Tap on a key that is already bound is a
         * control the player can move in the sheet -- which is one tap away.
         */
        internal fun freeTapKey(document: MapDocument): String {
            val taken = HashSet<String>()
            for (b in document.bindings) {
                taken.add(b.key)
            }
            for (key in TAP_KEY_CANDIDATES) {
                if (!taken.contains(key)) {
                    return key
                }
            }
            return TAP_KEY_CANDIDATES[0]
        }

        /**
         * The points a new Order starts with: a small fan around the middle of the screen.
         *
         * <p>Ten circles in the same place are one circle, so the points are placed apart:
         * the player can tell them apart and drag each of them where it belongs.
         *
         * @param count how many points the Order has.
         */
        internal fun fanPoints(count: Int): List<OrderPoint> {
            val n = count.coerceIn(ORDER_POINTS_MIN, ORDER_POINTS_MAX)
            val radius = 0.05f
            return (0 until n).map { k ->
                val angle = 2.0 * Math.PI * k / n
                OrderPoint(
                    (0.5f + radius * Math.cos(angle)).toFloat(),
                    (0.5f + radius * Math.sin(angle)).toFloat(),
                    ORDER_INTERVAL_DEFAULT,
                )
            }
        }

        /**
         * The direction a swipe is given when nothing else says which way it goes.
         *
         * <p>A swipe without a direction is a tap: the engine's end point is the start
         * point plus the direction, so a direction of nothing puts the finger down and
         * takes it straight back up. The fallback is up, and it is the same one
         * everywhere a swipe can be born: the palette's own tiles and the type picker.
         */
        const val DEFAULT_SWIPE_DY = -0.15f

        /**
         * A binding made out of one of the palette's own controls.
         *
         * <p>The palette's control is the game's own idea of a control and the binding is
         * what the engine reads, so everything the engine needs comes across: the key and
         * its code, the type, the size, and the direction a swipe travels in.
         *
         * <p>The place is not one of them, and that is on purpose: the place of a new
         * control is the document's own rule ({@link #newControlSpot}), and the palette's
         * place was the catalogue's tile grid, which said nothing to the player.
         *
         * <p>The direction is the one that was easy to lose. The engine's end point is the
         * start point plus the direction, so a swipe that arrives without one puts the
         * finger down and takes it straight back up: it is a tap that never moved.
         */
        internal fun bindingFromPalette(control: GamePalette.Control): Binding {
            val b = Binding()
            b.key = control.key
            b.code = control.code
            // The analog stick's pair of axes and its dead zone. They are the
            // control's own, and they come across with it: an analog stick that
            // arrives with one axis is a key and not a stick.
            b.axisY = control.axisY
            b.axisYCode = control.axisYCode
            b.deadzone = control.deadzone
            // The control's name rides along, so the tile on the board says "Fire" and not
            // "MOUSE_LEFT". The name is the palette's; the engine never sees it.
            b.name = control.name
            b.type = control.type
            // The size the control is for: the fire is big and a skill is small, and a skill
            // that covers the game is a skill the player cannot see past.
            b.sizeDp = control.sizeDp
            b.dx = control.dx
            b.dy = control.dy
            // The palette's own direction wins, and a palette swipe that carries none
            // gets the default: the rule is the binding's own.
            b.ensureSwipeDirection()
            return b
        }

        /**
         * The rate a recoil control pulls the view down at, in fractions of the screen a
         * second.
         *
         * <p>Zero for every other kind of control: the rate belongs to the recoil alone.
         */
        internal fun recoilRate(b: Binding): Float {
            if (!TYPE_RECOIL.equals(b.type)) {
                return 0f
            }
            return b.dx.coerceIn(RECOIL_RATE_MIN, RECOIL_RATE_MAX)
        }

        /**
         * The interval a control of this kind has by default.
         *
         * <p>A tap's length and a rapid's repeat gap are the same field with two meanings,
         * and their defaults are different: the engine's tap was 40 ms and the interval
         * slider's own default is 60.
         */
        internal fun defaultInterval(type: String): Int {
            return if ("tap".equals(type)) TAP_MS_DEFAULT else INTERVAL_DEFAULT
        }

        /**
         * The dead zone at the centre of a movement control, as a fraction of its radius.
         *
         * <p>The middle of a stick is not a direction: a touch there is in the middle of
         * whatever the game has under the stick, and a movement that starts in the middle
         * moves nothing. The engine keeps its touch out of the dead zone, and the control is
         * drawn with it, so what the player sees is what the engine does.
         */
        const val STICK_DEAD_ZONE = 0.25f

        /**
         * The size a key has when the player has not said otherwise.
         *
         * <p>A hundred dots: eighty was a phone's key, and this is a desktop. The keys of a
         * layout are pressed in the same hurry and with the same finger, and the old default
         * was a finger's width too small to hit without looking.
         */
        const val DEFAULT_KEY_DP = 100f

        /**
         * The bottom of the board: where a new control lands.
         *
         * <p>It is a fraction of the screen's height, and it is the one place on the
         * screen every control can be reached from: the thumb rests at the bottom.
         */
        const val NEW_CONTROL_Y = 0.82f

        /**
         * The middle of the screen: where a POV lands.
         *
         * <p>The POV is the sight, and the sight is in the middle of the screen. It is the
         * one control that does not go to the bottom, because the bottom is where the
         * thumb rests and the sight is not pressed at all.
         */
        const val LOOK_SPOT_X = 0.5f
        const val LOOK_SPOT_Y = 0.5f

        /**
         * The gap between two new controls, as a fraction of a control's own width.
         *
         * <p>It is a margin and not a number of pixels, so two controls of any size keep
         * the same distance from one another, and a stick -- which is three times the
         * width of a key -- keeps a stick's gap.
         */
        const val NEW_CONTROL_GAP = 0.25f

        /**
         * How many places the bottom row holds, and how many rows it may grow into.
         *
         * <p>They are here so the row is finite: a layout cannot hold a control in every
         * place, and a rule that never gives up is a rule that can hang.
         */
        const val NEW_CONTROL_SLOTS = 24
        const val NEW_CONTROL_ROWS = 3

        /**
         * The layout file's own format.
         *
         * <p>It is the app's format and not the wire format: the wire is the engine's
         * (AOPCKEYMAP6, or AOPCKEYMAP7 for a layout that holds an analog stick), and it
         * cannot move before the engine does. This one is the file on disk, and the app
         * owns it.
         *
         * <p>Format 1 is the layout written before the system sensitivity became a
         * multiplier: its third number is a pointer-speed offset and not a multiplier,
         * and a negative one is a look that runs backwards. Format 2 is the layout that
         * carries multipliers, and it is what the app writes from now on.
         */
        const val LAYOUT_FORMAT = 2

        /**
         * Whether the engine can use this binding.
         *
         * <p>The engine is given the layout through {@link #toSpec()}, and it drops the
         * bindings it cannot use: one with no key code, one whose key the port refuses, and
         * one whose type the engine does not know. A control the engine dropped is never in
         * the state blob, so the overlay must not draw it.
         */
        internal fun isUsable(b: Binding): Boolean {
            if (b.code == 0 || KeyCatalog.isRefused(b.key) || typeCode(b.type) < 0) {
                return false
            }
            if (TYPE_ANALOG_STICK == b.type) {
                // An analog stick needs two axes: the first is the binding's own key and
                // the second is its own field, and one axis is a key and not a stick.
                //
                // BOTH of them have to be axes. The engine reads the first one as one and
                // drops the binding when it is not, and the second one was only checked
                // for being there: a pad's BUTTON is a key and not an axis, and the
                // engine packs it into a number of its own all the same -- an axis no
                // pad reports, so the stick's vertical axis was dead and the board drew
                // the stick as one disc, which says nothing about why.
                return b.axisYCode != 0 && KeyCatalog.isAxisCode(b.code)
                        && KeyCatalog.isAxisCode(b.axisYCode)
            }
            return true
        }

        /**
         * The engine numbers the binding types; the names are only for the files on disk.
         *
         * <p>A name the engine does not know is -1: it is not a type, and the caller has to
         * say so rather than pass on a number that means "tap".
         */
        internal fun typeCode(type: String): Int {
            for (i in TYPES.indices) {
                if (TYPES[i] == type) {
                    return i
                }
            }
            return -1
        }

        /** Three decimals is finer than one screen pixel and keeps the file readable. */
        private fun round(v: Float): Double {
            return Math.round(v * 1000.0) / 1000.0
        }

        private fun clamp(v: Float, lo: Float, hi: Float): Float {
            return if (v < lo) lo else minOf(v, hi)
        }

        /**
         * A number from the file, inside a range.
         *
         * <p>The file can be a fetched catalog, and a catalog can carry anything. A number too
         * big for a float is an infinity, and an infinity that reaches the model is a layout
         * the engine cannot make sense of: an infinite sensitivity is a look that moves a
         * million pixels for every mouse pixel, and an infinite duration is a swipe the
         * engine would try to play in six thousand steps -- and the largest an int can hold
         * is a hundred and thirty-four million of them. A value that is not a number
         * at all is the same thing.
         *
         * <p>So the number is kept only if it is a number, and it is kept inside the range
         * the app's own controls produce -- which is the range the sliders would show
         * anyway, so the file and the screen agree.
         */
        private fun number(o: JSONObject, name: String, fallback: Float, lo: Float, hi: Float): Float {
            val v = o.optDouble(name, fallback.toDouble())
            if (v.isNaN() || v.isInfinite()) {
                return fallback
            }
            return clamp(v.toFloat(), lo, hi)
        }

        /**
         * The system sensitivity out of the file, with the meaning it was written with.
         *
         * <p>A layout written before the multiplier grid carries a pointer-speed offset in
         * this field, and the two readings are not the same number: the offset -8.8 is a
         * slow pointer speed -- Panda's own curve makes it 0.22 -- and read as a multiplier
         * it is a look that runs backwards at nine times the speed. That is the inversion
         * the player reported, and it is what the two layouts on the port carried.
         *
         * <p>A positive number is left alone. The old slider wrote the number it displayed
         * and it displayed that number as a multiplier, so a positive legacy number is the
         * multiplier the player saw, and converting it would move a look that was already
         * tuned. A number that is not positive cannot be that: a negative one is a look
         * that runs backwards and a zero is a look that does not move at all, and the only
         * thing that was ever negative in this field is a pointer speed below the system's
         * own default.
         *
         * <p>A layout that carries the current format carries a multiplier, and it is
         * clamped into the slider's own range -- the file can be a fetched catalog, and a
         * catalog can carry anything.
         */
        private fun systemSensitivity(o: JSONObject, legacy: Boolean): Float {
            if (!o.has("sensSystem")) {
                // A layout that never carried the number has never been tuned: the
                // neutral.
                return 1f
            }
            val raw = o.optDouble("sensSystem", 1.0)
            if (raw.isNaN() || raw.isInfinite()) {
                return 1f
            }
            val value = raw.toFloat()
            if (legacy && value <= 0f) {
                // A pointer speed below the system's own default, and Panda's curve is
                // what turns it into the look it meant: slower, and the right way round.
                return Sensitivity.legacySystemMultiplier(value)
            }
            return value.coerceIn(Sensitivity.SYSTEM_MIN, Sensitivity.SYSTEM_MAX)
        }

        /** "KEYCODE_SPACE" -> "SPACE"; "MOUSE_LEFT" is already short. Shown inside the buttons. */
        internal fun label(key: String): String {
            return if (key.startsWith("KEYCODE_")) key.substring("KEYCODE_".length) else key
        }

        /**
         * The points of an Order, read out of the file.
         *
         * <p>A file that carries none is not an error: an Order with no points gets the
         * default of two, at the middle of the screen. A file that carries a point with no
         * number in it gets that point's own default, and a file with more points than the
         * bound carries is cut down to it -- the same rule the C library keeps, so the two
         * sides of the bridge cannot disagree about how many points an Order has.
         */
        private fun readPoints(o: JSONObject): List<OrderPoint> {
            val array = o.optJSONArray("points") ?: return fanPoints(ORDER_POINTS_DEFAULT)
            val points = ArrayList<OrderPoint>()
            for (i in 0 until array.length()) {
                if (points.size >= ORDER_POINTS_MAX) {
                    break
                }
                val p = array.optJSONObject(i) ?: continue
                points.add(
                    OrderPoint(
                        number(p, "x", 0.5f, 0f, 1f),
                        number(p, "y", 0.5f, 0f, 1f),
                        p.optInt("ms", ORDER_INTERVAL_DEFAULT)
                            .coerceIn(ORDER_INTERVAL_MIN, ORDER_INTERVAL_MAX),
                    ),
                )
            }
            if (points.isEmpty()) {
                return fanPoints(ORDER_POINTS_DEFAULT)
            }
            return points
        }

        /**
         * Puts a stick's keys in one place, and at one size.
         *
         * <p>The four keys of a stick are one control: the overlay draws the stick as one disc,
         * at the place of the first of its keys, and the engine puts the finger at the middle of
         * them. A stick whose keys are in two places is therefore drawn in one place and
         * injected in another, and the player aims at a disc that is not where the finger goes.
         *
         * <p>It happens: an older build of the editor moved one key of a stick and not the
         * others, and the map it wrote down has been like that ever since. The keys go back to
         * where the first of them is, so the disc the player sees does not move.
         *
         * <p>The size is aligned as well, and it is the same repair. The engine takes the
         * stick's throw from one of its keys, so a key that was resized on its own -- or that
         * never carried a size of its own, and so followed the layout's -- gave the stick a
         * touch that reached a different distance for each of its four directions. A touch
         * that lands outside the game's own widget is a direction the game never sees, and a
         * direction the game never sees is a stick that stays where it was.
         */
        private fun alignSticks(document: MapDocument) {
            for (stick in 0..1) {
                val keys = ArrayList<Binding>()
                var head: Binding? = null
                for (b in document.bindings) {
                    if (b.type != "joystick" || b.stick != stick) {
                        continue
                    }
                    keys.add(b)
                    val first = head
                    if (first == null) {
                        head = b
                        continue
                    }
                    if (b.x != first.x || b.y != first.y) {
                        b.x = first.x
                        b.y = first.y
                    }
                }
                val first = head ?: continue
                // The head's own size, and not the layout's: the head is the key the stick
                // is drawn as, so its size is the stick's size. It is written as a number on
                // every key -- **on the head as well** -- so that none of them follows the
                // layout's size after this. That is the stick's own rule: the size slider is
                // the size of a key, and a stick's throw is not a key's size.
                //
                // The head used to be left out of that, and the four keys drifted apart the
                // moment the layout's size changed: the head followed the slider and the
                // other three kept the number they were written with.
                val size = document.sizeFor(first)
                for (b in keys) {
                    if (b.sizeDp != size) {
                        b.sizeDp = size
                    }
                }
            }
        }

        internal fun parse(json: String?): MapDocument {
            val document = MapDocument()
            if (json == null || json.isEmpty()) {
                return document
            }
            try {
                val root = JSONObject(json)
                document.keySizeDp = number(root, "keySize", DEFAULT_KEY_DP, MIN_KEY_DP, MAX_KEY_DP)
                // The file's own format. A layout written before the system sensitivity
                // became a multiplier carries a pointer-speed offset in that field, and it
                // has to be read with the meaning it was written with.
                val legacy = root.optInt("format", 1) < LAYOUT_FORMAT
                val array = root.optJSONArray("bindings")
                if (array == null) {
                    return document
                }
                for (i in 0 until array.length()) {
                    val o = array.optJSONObject(i)
                    if (o == null) {
                        continue
                    }
                    val b = Binding()
                    b.key = o.optString("key", "")
                    if (b.key.isEmpty()) {
                        continue
                    }
                    b.code = KeyCatalog.codeOf(b.key)
                    if (b.code == 0 || KeyCatalog.isRefused(b.key)) {
                        // A key the engine does not know, or one it refuses: it would be dropped
                        // anyway, and keeping it would show a button that does nothing.
                        continue
                    }
                    b.name = o.optString("name", "")
                    b.type = o.optString("type", "tap")
                    if (b.type == "lock") {
                        // The type was called "lock" when the free look was a toggle. It is a
                        // hold now, and it is called what it is. A layout that was written
                        // before that still says "lock", and it means the same thing.
                        b.type = TYPE_FREE_LOOK
                    }
                    if (typeCode(b.type) < 0) {
                        // A type the engine does not know: it would run as whatever the engine's
                        // number zero is, and the player would get something the catalog never
                        // promised. The binding is dropped, the way an unknown key is.
                        continue
                    }
                    b.x = number(o, "x", 0.5f, 0f, 1f)
                    b.y = number(o, "y", 0.5f, 0f, 1f)
                    b.sizeDp = number(o, "size", 0f, 0f, MAX_KEY_DP)
                    b.dx = number(o, "dx", 0f, -1f, 1f)
                    b.dy = number(o, "dy", 0f, -1f, 1f)
                    // A swipe with no direction is a tap: the file says what the control
                    // is and where it sits, and nothing about where it goes. The
                    // palette's own tiles and the editor's type picker both give a
                    // swipe its direction, so a file that carries none gets the same
                    // default here -- otherwise a control the player swiped with comes
                    // back from the file as one that does not move at all.
                    b.ensureSwipeDirection()
                    if (TYPE_RECOIL == b.type) {
                        // The recoil's rate rides in the dx field, and the file's dx is a
                        // direction: a file that says nothing leaves the rate at zero, and
                        // a recoil that pulls at zero does nothing at all. The rate the
                        // player set is kept, and a rate outside the range is brought back
                        // into it.
                        b.dx = if (b.dx <= 0f) {
                            DEFAULT_RECOIL_RATE
                        } else {
                            b.dx.coerceIn(RECOIL_RATE_MIN, RECOIL_RATE_MAX)
                        }
                    }
                    if (TYPE_PRECISION == b.type) {
                        // The precise aim has no numbers: the file's dx is the stick's
                        // throw and the swipe's travel, and it is not one here. A file
                        // that carries one for a precise aim carries a number the
                        // control does not read.
                        b.dx = 0f
                        b.dy = 0f
                    }
                    b.sensX = number(o, "sensitivity", 1f, Sensitivity.MIN, Sensitivity.MAX)
                    b.sensY = number(o, "sensitivityY", 1f, Sensitivity.MIN, Sensitivity.MAX)
                    // A number the file carried is the player's own and the default does
                    // not touch it. A file that says nothing leaves the look at the
                    // default, which is the speed that matches the mouse.
                    b.sensXGiven = o.has("sensitivity")
                    b.sensYGiven = o.has("sensitivityY")
                    b.sensSystem = systemSensitivity(o, legacy)
                    b.modifier = o.optString("modifier", "")
                    b.ms = o.optInt("ms", defaultInterval(b.type)).coerceIn(INTERVAL_MIN, INTERVAL_MAX)
                    // The count of a Multiply: how many times it taps its point. The
                    // field keeps it inside the library's range, and a count of zero or
                    // less in the file is the default -- a control that swallows the key
                    // and taps nothing is worse than no control at all.
                    b.count = o.optInt("count", MULTIPLY_COUNT_DEFAULT)
                    // The points of an Order: where each one taps and how long it waits.
                    // A file that carries none is not an error -- an Order with no points
                    // gets the default of two, at the middle of the screen.
                    if (TYPE_ORDER == b.type) {
                        b.points = readPoints(o)
                    }
                    b.stick = o.optInt("stick", 0)
                    if (b.stick != 0 && b.stick != 1) {
                        // The engine clamps a stick index it does not know to zero, and the
                        // app's own stickBindings matches the index exactly: a file that
                        // carried an index of two would be a live key that nothing shows.
                        b.stick = 0
                    }
                    b.controlId = o.optInt("control", 0).coerceIn(0, MAX_CONTROL_ID)
                    // The analog stick's pair of axes and its dead zone. The first
                    // axis is the binding's own key; the second one is its own field,
                    // and the code comes from the name, the way every other key's code
                    // does.
                    b.axisY = o.optString("axisY", "")
                    b.axisYCode = KeyCatalog.codeOf(b.axisY)
                    b.deadzone = number(o, "deadzone", DEFAULT_DEADZONE, DEADZONE_MIN, DEADZONE_MAX)
                    // The pan area. A layout that does not carry it gets Panda's own, which is
                    // the area the engine clamps to.
                    b.panW = number(o, "panW", PAN_W_DEFAULT, PAN_MIN, PAN_MAX)
                    b.panH = number(o, "panH", PAN_H_DEFAULT, PAN_MIN, PAN_MAX)
                    document.bindings.add(b)
                }
                alignSticks(document)
            } catch (e: JSONException) {
                // The bytes came from a file or a fetched catalog, so a bad document is "no layout"
                // rather than an error the user can act on. The engine will reject it too.
                document.bindings.clear()
            }
            document.migrate()
            // A layout that predates the ids has no controls to keep, so every binding gets a
            // fresh one here: the ids are read above when the file carries them.
            document.assignControlIds()
            return document
        }
    }

    /**
     * The size every key is drawn and injected at, in dp.
     *
     * <p>One number for the whole map, because the size is a property of the player and not of
     * one key: the keys of a layout are pressed in the same hurry and with the same finger. The
     * limits are the floor and the ceiling of it.
     */
    internal var keySizeDp: Float = DEFAULT_KEY_DP

    /**
     * Whether the mouse's movement is inverted.
     *
     * <p>It is the player's own switch and not a property of the layout: the same mouse
     * is in every game, and the inversion is about the mouse. It is off unless the
     * player turns it on.
     *
     * <p>It is applied where the layout is written for the engine and not in the file:
     * the layout keeps the sensitivity the player tuned, and the engine is given the
     * other way round. The engine honours a negative sensitivity -- that is what the
     * signed system axis is for -- so nothing new is needed to carry it.
     */
    internal var invertLook: Boolean = false

    /**
     * The screen the map is for: its width, its height, and the pixels to a dp.
     *
     * <p>They are set by the service before the map is drawn or written, because the size is a
     * dp and a dp is only a number once the screen it is on is known.
     *
     * <p>The width and the height are here beside the short side because a place on the
     * board is a fraction of one and of the other: a control is as wide as it is tall, so
     * the gap between two of them is a different fraction on each axis.
     */
    internal var screenWidth: Float = 1080f
    internal var screenHeight: Float = 1080f

    /** The screen's short side, which is what a radius is a fraction of. */
    internal var screenSpan: Float = 1080f
    internal var density: Float = 1f

    internal val bindings = ArrayList<Binding>()

    /** The next control id to hand out. One is the first: zero means "no control". */
    private var mNextControlId = 1

    /** The control id of each stick, by the stick's index. There are two sticks. */
    private val mStickControlIds = intArrayOf(-1, -1)

    /**
     * The bindings of one stick.
     *
     * <p>The four direction keys of a stick are one control: the engine gives them one
     * pointer, so the finger does not jump when the player rolls from up to right.
     */
    internal fun stickBindings(stick: Int): MutableList<Binding> {
        val out = ArrayList<Binding>()
        for (b in bindings) {
            if (b.type == "joystick" && b.stick == stick) {
                out.add(b)
            }
        }
        return out
    }

    /**
     * Sets the size of one stick, in dp.
     *
     * <p>All four keys are written, so the four cannot drift apart: they are one control
     * and they are sized together.
     */
    internal fun setStickSize(stick: Int, dp: Int) {
        val clamped = clamp(dp.toFloat(), MIN_KEY_DP, MAX_KEY_DP)
        for (b in stickBindings(stick)) {
            b.sizeDp = clamped
        }
        refreshRadii()
    }

    /**
     * Gives the document the screen it is drawn on.
     *
     * <p>A radius is a fraction of the screen's short side, so the screen is what makes it
     * a fraction, and the two have to be told together. The document's own defaults -- a
     * 1080-wide screen at a scale of 1 -- are a guess, and a guess is what the editor used
     * to push: it read the layout into a document of its own and pushed it without ever
     * telling it the screen, so every radius it pushed was eleven per cent off on a
     * 1200-tall display, and a stick's throw depended on which of the two spoke last.
     *
     * @param width the screen's width, in pixels
     * @param height the screen's height, in pixels
     * @param density the display's scale factor
     */
    internal fun applyScreen(width: Float, height: Float, density: Float) {
        screenWidth = width
        screenHeight = height
        screenSpan = Math.min(width, height)
        this.density = density
        refreshRadii()
    }

    /**
     * Works out the radius of every binding.
     *
     * <p>Called when the screen or a size changes -- the only two things a radius
     * depends on. Everything else reads {@link Binding#radius}.
     */
    internal fun refreshRadii() {
        for (b in bindings) {
            b.radius = radiusFor(b)
        }
    }

    /**
     * The size a key is drawn at, in dp.
     *
     * <p>A key that has been resized keeps its own size; every other key follows the
     * layout's. The limits are the floor and the ceiling of it.
     */
    internal fun sizeFor(b: Binding): Float {
        if (b.sizeDp > 0f) {
            return clamp(b.sizeDp, MIN_KEY_DP, MAX_KEY_DP)
        }
        return clamp(keySizeDp, MIN_KEY_DP, MAX_KEY_DP)
    }

    /**
     * The radius a binding is drawn and injected at.
     *
     * <p>The radius is a fraction of the screen's short side, so the size in dp has to be turned
     * back into one. There is one radius for a binding and it is computed: the key's own size
     * decides it, and a stick is sized like a key, so a stick is drawn as big as the touch it
     * has to hold.
     */
    internal fun radiusFor(b: Binding): Float {
        // The stick is drawn as the circle the touch lives in, like every other control. It
        // used to be a number of its own, and the two could disagree: a stick that was drawn
        // small pushed its touch far outside itself, into whatever the player had put next
        // to it.
        //
        // The arithmetic itself is in the app's own native library, where it is checked on
        // the host without an Android build.
        val sizeDp = sizeFor(b)
        return NativeModel.radiusFor(sizeDp.toDouble(), density.toDouble(), screenSpan.toDouble()).toFloat()
    }

    /**
     * The place of a new control of this kind.
     *
     * <p>A POV is the **sight**, and the sight is in the middle of the screen: that is
     * where the view is centred, the way the middle of a screen is where a gun's own
     * sight is. The player moves it if they want it somewhere else, and the editor is
     * where they do that.
     *
     * <p>Every other control goes to the bottom middle of the screen, where the thumb
     * rests -- that is the rule {@link #newControlSpot} carries, and this is the one
     * place that decides where a control of a given kind lands.
     */
    internal fun newControlSpot(b: Binding): Spot {
        if (isSight(b.type)) {
            val width = if (screenWidth > 0f) screenWidth else 1f
            val height = if (screenHeight > 0f) screenHeight else 1f
            val sizePx = sizeFor(b) * density
            if (isSpotFree(LOOK_SPOT_X, LOOK_SPOT_Y, sizePx, width, height)) {
                return Spot(LOOK_SPOT_X, LOOK_SPOT_Y)
            }
            // The middle is taken -- a second sight would sit on the first one, and two
            // rounds on one another are one round. It goes to the bottom like every
            // other control, and the player drags it where it belongs.
        }
        return newControlSpot(sizeFor(b))
    }

    /**
     * Whether a control of this kind is the **sight**.
     *
     * <p>The POV and the free look are: both are the look itself and not a key the player
     * presses, and both are where the view is centred.
     *
     * <p>The aim is not. It is a circle the player pushes the touch around in, and it is a
     * real control with a real place of its own.
     */
    internal fun isSight(type: String): Boolean {
        return TYPE_POV.equals(type) || TYPE_FREE_LOOK.equals(type)
    }

    /**
     * A free place at the bottom of the board for a new control.
     *
     * <p>Every control the player adds starts at the bottom middle of the screen -- the
     * one place the thumb rests -- and the next one is a step to the side of it, so a row
     * of new controls spreads out along the bottom instead of piling up on one spot.
     *
     * <p>The step is the control's own width and a margin, so two of them cannot land on
     * one another, and a place that is taken is passed over: the place is worked out from
     * the layout as it is now, so a control the player dragged away leaves its place free
     * again.
     *
     * <p>This is the one place a control's place is decided. The catalogue's own entries
     * carried a place as well, and it was a place that meant nothing to the player: the
     * shipped palette's places were the catalogue's own tile grid, so a "Reload" landed
     * in the top left corner and a "Fire" landed somewhere else entirely, and the two
     * were as far apart as the grid said. The grid is gone and the bottom is here.
     *
     * @param sizeDp the size of the control that is being added.
     * @return the place, as a fraction of the screen's width and of its height.
     */
    internal fun newControlSpot(sizeDp: Float): Spot {
        val width = if (screenWidth > 0f) screenWidth else 1f
        val height = if (screenHeight > 0f) screenHeight else 1f
        // The control's own width, in pixels: the step between two places is that width
        // and a margin, so two controls of any size keep the same distance.
        val sizePx = sizeDp * density
        val stepPx = sizePx * (1f + NEW_CONTROL_GAP)
        val stepX = stepPx / width
        val rowStep = stepPx / height
        // A control has to stay on the screen: half of it off the edge is half a control.
        val halfX = (sizePx / 2f) / width
        val halfY = (sizePx / 2f) / height
        for (row in 0 until NEW_CONTROL_ROWS) {
            val y = NEW_CONTROL_Y - row * rowStep
            if (y - halfY < 0f) {
                break
            }
            for (slot in 0 until NEW_CONTROL_SLOTS) {
                val x = slotX(slot, stepX)
                if (x < halfX || x > 1f - halfX) {
                    continue
                }
                if (isSpotFree(x, y, sizePx, width, height)) {
                    return Spot(x, y)
                }
            }
        }
        // Every place is taken. The middle is the best of them, and the player drags the
        // control where it belongs.
        return Spot(0.5f, NEW_CONTROL_Y)
    }

    /**
     * The place of the n-th slot of the bottom row: the middle first, then the ones to
     * the right and to the left of it.
     */
    private fun slotX(slot: Int, stepX: Float): Float {
        if (slot == 0) {
            return 0.5f
        }
        val n = (slot + 1) / 2
        return if (slot % 2 == 1) 0.5f + n * stepX else 0.5f - n * stepX
    }

    /**
     * Whether a place is free: no control of the layout is on it.
     *
     * <p>Two controls are on one another when their boxes touch, and the boxes are
     * measured in pixels: a control is as wide as it is tall, but a fraction of the
     * width is not the same number of pixels as a fraction of the height.
     */
    private fun isSpotFree(x: Float, y: Float, sizePx: Float, width: Float, height: Float): Boolean {
        for (b in bindings) {
            val reach = (sizePx + sizeFor(b) * density) / 2f
            val dx = Math.abs(b.x - x) * width
            val dy = Math.abs(b.y - y) * height
            if (dx < reach && dy < reach) {
                return false
            }
        }
        return true
    }

    /**
     * Gives every binding a control id, and puts a stick's four keys in one control.
     *
     * <p>A stored id is kept, so a control keeps its identity across an edit. A stick's
     * id is the id of its first key, and the other three follow it: a stick is one thing
     * on the board, and four ids would draw four discs.
     *
     * <p>It is idempotent, so it can be called from every read path without tracking
     * the edits: a binding that already has an id keeps it.
     */
    private fun assignControlIds() {
        for (i in mStickControlIds.indices) {
            mStickControlIds[i] = -1
        }
        for (b in bindings) {
            if (b.type != "joystick") {
                takeControlId(b)
                continue
            }
            val stick = if (b.stick == 1) 1 else 0
            if (mStickControlIds[stick] >= 0) {
                b.controlId = mStickControlIds[stick]
                continue
            }
            mStickControlIds[stick] = takeControlId(b)
        }
    }

    /**
     * The id of a binding that has none: the next one, and the counter moves past it.
     *
     * <p>A binding that already has an id keeps it, and the counter moves past that too,
     * so a deleted control's id is not handed out again in the same session.
     */
    private fun takeControlId(b: Binding): Int {
        if (b.controlId == 0) {
            b.controlId = mNextControlId++
        } else {
            // The counter moves past the id, so a deleted control's id is not handed out
            // again in the same session. The arithmetic is done in a long: an id of
            // Int.MAX_VALUE would overflow it to the smallest int there is and the counter
            // would go back to one -- and a control that shared an id with another one is
            // neither drawn nor given a control of its own.
            val next = b.controlId.toLong() + 1L
            val candidate = if (next > Int.MAX_VALUE.toLong()) Int.MAX_VALUE else next.toInt()
            mNextControlId = maxOf(mNextControlId, candidate)
        }
        return b.controlId
    }

    /**
     * The controls the overlay draws, one per control id.
     *
     * <p>A stick's four keys are one control, and they share one id, so they are one
     * control here too: the stick is drawn once, and four views stacked on the same
     * place would be four discs where one belongs. The engine groups the bindings the
     * same way -- by the id -- so the two sides agree on what a control is.
     */
    internal fun controls(): MutableList<Binding> {
        // A binding that was added in the editor has no id until something reads the
        // document, and this is what the board and the overlay read.
        assignControlIds()
        val out = ArrayList<Binding>()
        val seen = LinkedHashSet<Int>()
        for (b in bindings) {
            if (!seen.add(b.controlId)) {
                continue        // the other keys of this control are the same control
            }
            out.add(b)
        }
        return out
    }

    /**
     * The controls the engine has, one per control.
     *
     * <p>Same as {@link #controls()}, but without the controls the engine cannot use.
     * The engine drops those from the layout it is given, so they are never in the state
     * blob, and a view for one would ask for a state that can never arrive.
     */
    internal fun engineControls(): MutableList<Binding> {
        assignControlIds()
        val out = ArrayList<Binding>()
        val seen = LinkedHashSet<Int>()
        for (b in bindings) {
            if (!isUsable(b)) {
                continue        // the engine cannot use this binding, so it has no control
            }
            if (!seen.add(b.controlId)) {
                continue        // the other keys of this control are the same control
            }
            out.add(b)
        }
        return out
    }

    /**
     * The bindings that follow the mouse.
     *
     * <p>The mouse sensitivity belongs to these and to nothing else: an aim and a POV are the
     * only bindings the mouse moves.
     */
    internal fun aimBindings(): MutableList<Binding> {
        return mouseBindings("aim")
    }

    /** The POV bindings: the touch that looks around. */
    internal fun povBindings(): MutableList<Binding> {
        return mouseBindings(TYPE_POV)
    }

    /**
     * The lock bindings: the look that keeps running with nothing held down.
     *
     * <p>The lock is a look of its own. It carries its own anchor and its own sensitivity, so a
     * layout that has only a lock still looks around with the mouse.
     */
    internal fun lockBindings(): MutableList<Binding> {
        return mouseBindings(TYPE_FREE_LOOK)
    }

    /**
     * The bindings the mouse sensitivity applies to.
     *
     * <p>The engine's own precedence: a POV, else a lock, else an aim. The lock is a look of
     * its own, so a layout with only a lock still looks around with the mouse.
     */
    internal fun sensitivityTargets(): MutableList<Binding> {
        val povs = povBindings()
        if (povs.isNotEmpty()) {
            return povs
        }
        val locks = lockBindings()
        if (locks.isNotEmpty()) {
            return locks
        }
        return aimBindings()
    }

    /**
     * The sensitivity a look starts at when nobody has given it one.
     *
     * <p>It is the speed that makes the touch travel the same physical distance as the
     * mouse: the display's own density against the mouse's own. The neutral one -- the touch
     * moving a screen pixel for every mouse pixel -- is several times too fast on a desktop,
     * and the player reaches for the slider every single time.
     *
     * <p>The default is the machine's, not the layout's. The same layout is played with
     * another mouse and on another screen, and the file carries no number, so the file
     * freezes no number either.
     */
    internal var defaultSensX = 1f
    internal var defaultSensY = 1f

    /**
     * Puts the default on every look that has no number of its own.
     *
     * <p>Only the looks: the sensitivity of a tap or a swipe is not read by the engine, and
     * a number on a control that does not read it is a number that surprises whoever reads
     * the layout.
     *
     * <p>A look whose number was given keeps it -- the flags are what says which is which.
     */
    internal fun applyDefaultSensitivity(x: Float, y: Float) {
        defaultSensX = x
        defaultSensY = y
        for (b in bindings) {
            if (b.type != "aim" && b.type != TYPE_POV && b.type != TYPE_FREE_LOOK) {
                continue
            }
            if (!b.sensXGiven) {
                b.sensX = x
            }
            if (!b.sensYGiven) {
                b.sensY = y
            }
        }
    }

    private fun mouseBindings(type: String): MutableList<Binding> {
        val out = ArrayList<Binding>()
        for (b in bindings) {
            if (type == b.type) {
                out.add(b)
            }
        }
        return out
    }

    /**
     * Brings a layout that was written by an older app up to what the engine means now.
     *
     * <p>Three things changed, and each of them is a rename rather than a new feature, so a
     * layout that predates them has to be rewritten or it would keep meaning the old thing:
     *
     * <ul>
     *   <li>The POV is the mouse movement itself. A POV bound to the right mouse button was
     *       the old way of saying it, and the right button is the Zoom now, so the POV moves
     *       to the movement and keeps its place on the board.
     *   <li>The free look is the middle mouse button. The grave key and the right mouse
     *       button were both placeholders for "a key the player can reach", and a mouse has
     *       one that means exactly this. It is the middle button and nothing else: a free look
     *       on any other key is one the middle button cannot reach.
     *   <li>The old "Aim" is the Zoom. The oldest Aim was the right mouse button held down at
     *       a place on the screen, and the right button is the zoom now -- the same button,
     *       the same place, a tap instead of a hold.
     * </ul>
     *
     * <p>The names follow the palette, which is Panda Mouse Pro's own key set now: the Look is
     * the POV, the Look lock is the free look, the Melee is the Attack and the Use is the
     * Interact. A board that says a name the picker cannot produce is a board that lies about
     * where the control came from.
     */

    private fun migrate() {
        var moveTaken = false
        var lockTaken = false
        var zoomTaken = false
        for (b in ArrayList(bindings)) {
            // The type is never rewritten here. The engine has had a live "aim" -- a small
            // anchored circle the mouse pushes around -- as well as a live "pov" (the look
            // that drives the camera), and the picker offers both. This used to turn every
            // "aim" into a "pov" on the way in, so a control the player had deliberately set
            // up changed what it did after the next launch, and nothing on screen said so:
            // the file on disk and the board disagreed about what the control was.
            //
            // What is renamed is the NAME, for the layouts written under the names the
            // palette used before the switch to Panda's key set. The tile on the board
            // carries the name the picker gave it, so a board that still says "Look" is a
            // board that lies about where the control came from.
            if (b.name == "Look") {
                b.name = "POV"
            } else if (b.name == "Look lock") {
                b.name = "Free look"
            } else if (b.name == "Melee") {
                b.name = "Attack"
            } else if (b.name == "Use") {
                b.name = "Interact"
            }
            // A layout that came from somewhere else carries no name at all: the
            // converter writes the key, the kind and the place, and the board then shows
            // the key where the control is -- "MOUSE_RIGHT" and "MOUSE_LEFT" side by
            // side, with nothing to say which is the aim and which is the shoot. The kind
            // says what the control is, and the palette's name for that kind is the name
            // the board carries.
            //
            // A name that is one of the palette's kind names follows the kind. The
            // control was made from the Shoot tile and then turned into a POV, and the
            // board said "Shoot" over the POV -- so the player had no POV on the board
            // and no way to tell which control was the look.
            b.name = if (b.name.isEmpty()) kindName(b.type) else nameForKind(b.name, b.type)
            if (b.type == TYPE_POV && b.key == "MOUSE_RIGHT") {
                if (moveTaken) {
                    // The layout already has a POV on the movement: this one would be a second
                    // view driving the same touch.
                    bindings.remove(b)
                    continue
                }
                b.key = "MOUSE_MOVE"
                b.code = KeyCatalog.codeOf("MOUSE_MOVE")
                moveTaken = true
            }
            if (b.type == TYPE_FREE_LOOK) {
                if (lockTaken) {
                    // The free look is one toggle on the middle button: a second free look
                    // would be a second toggle of the same view.
                    bindings.remove(b)
                    continue
                }
                // The free look is the middle mouse button, wherever it was: the engine is told
                // where it lives, and a free look the middle button cannot reach is one that
                // does nothing.
                b.key = "MOUSE_MIDDLE"
                b.code = KeyCatalog.codeOf("MOUSE_MIDDLE")
                lockTaken = true
            }
            if (b.key == "MOUSE_RIGHT" && b.type == "hold" && b.name == "Aim") {
                // The oldest Aim: the right button held down at a place on the screen. The
                // right button is the zoom now, and the zoom is a tap at a place on the
                // screen -- so the control keeps its button and its place, and gets the name
                // that says what it does.
                b.type = "zoom"
                b.name = "Zoom"
            }
            if (b.type == "zoom") {
                if (zoomTaken) {
                    // One zoom, one place: two of them on the right button would tap twice.
                    bindings.remove(b)
                    continue
                }
                zoomTaken = true
            }
        }
    }

    /**
     * The free look the engine gets, whether the player put one on the board or not.
     *
     * <p>The middle mouse button is the free look, and it always is: a player who put the POV
     * down expects the middle button to look around while it is held, and a layout that made
     * them add a control first was how the look went missing in the first place. The free look
     * is therefore not drawn on the board -- it is the POV's own property -- and it is added
     * here, when the layout is written for the engine.
     *
     * <p>An **aim** counts as a look too. The engine says so itself: its free look "works in
     * a layout that has no POV: the free look's own anchor and its own sensitivity are the
     * ones the mouse drives". So a layout with only an aim still gets the middle button, and
     * the free look drives itself.
     */
    private fun effectiveLock(): Binding? {
        for (b in bindings) {
            if (b.type == TYPE_FREE_LOOK) {
                // The middle mouse button, whatever the board says: a free look on another
                // key is one the middle button cannot reach, and the middle button is it.
                b.key = "MOUSE_MIDDLE"
                b.code = KeyCatalog.codeOf("MOUSE_MIDDLE")
                return b
            }
        }
        val pov = povBindings()
        val aim = aimBindings()
        if (pov.isEmpty() && aim.isEmpty()) {
            return null // no look, so nothing to lock
        }
        val lock = Binding()
        lock.key = "MOUSE_MIDDLE"
        lock.code = KeyCatalog.codeOf("MOUSE_MIDDLE")
        lock.type = TYPE_FREE_LOOK
        lock.name = "Free look"
        // The free look's own place does not matter while there is a POV: the POV is the
        // anchor the mouse drives, and the free look is the button that brings it on.
        val look = if (pov.isNotEmpty()) pov[0] else aim[0]
        lock.x = look.x
        lock.y = look.y
        // The sensitivity as well. The engine says the free look's "own anchor and its own
        // sensitivity are the ones the mouse drives", and the free look the document adds is
        // the look's own property -- it is not on the board, so the sliders edit the POV (or
        // the aim), and a free look with a sensitivity of one is a pan the player cannot tune.
        lock.sensX = look.sensX
        lock.sensY = look.sensY
        lock.sensXGiven = look.sensXGiven
        lock.sensYGiven = look.sensYGiven
        lock.sensSystem = look.sensSystem
        // The pan area as well: the free look is a look of its own when the layout has no
        // POV, and the engine clamps that look to the area the record carries. A free look
        // with the automatic box is a look that pans twice as far as the player set.
        lock.panW = look.panW
        lock.panH = look.panH
        return lock
    }

    /** Writes the document out. An empty layout stays a valid, empty document, not {@code ""}. */
    internal fun toJson(): String {
        // The ids go into the file before it is written. The service saves the file before
        // it builds the spec for the engine, so a file written without the ids is a file
        // that has forgotten which ids were ever handed out: the counter is not persisted
        // and only moves forward, so the next load re-derives the numbering and a control
        // deleted in this session leaves a gap the next new control falls into. The file
        // would then number a control differently from the engine, and the overlay, which
        // keys its state on the id, would draw the wrong control dark.
        assignControlIds()
        val array = JSONArray()
        for (b in bindings) {
            val o = JSONObject()
            try {
                o.put("key", b.key)
                if (b.name.isNotEmpty()) {
                    o.put("name", b.name)
                }
                o.put("type", b.type)
                o.put("x", round(b.x))
                o.put("y", round(b.y))
                if (b.sizeDp > 0f) {
                    o.put("size", round(b.sizeDp))
                }
                if (b.dx != 0f || b.dy != 0f) {
                    o.put("dx", round(b.dx))
                    o.put("dy", round(b.dy))
                }
                // The sensitivity is written when it is the player's own, and when it is
                // not the default. The default is the machine's own -- the speed that
                // matches the mouse -- and a file that carries it freezes it: another
                // mouse, another screen, and the number has to follow. A number the
                // player gave is the player's own even when it happens to be the
                // default: on a 160 dpi display with an 800 dpi mouse the default is
                // exactly 0.20, which is also a step of the slider, so a player who
                // sets the slider to the number the panel shows would have their own
                // number dropped, and the look would follow the machine again.
                if (b.sensXGiven || b.sensX != defaultSensX) {
                    o.put("sensitivity", round(b.sensX))
                }
                if (b.sensYGiven || b.sensY != defaultSensY) {
                    o.put("sensitivityY", round(b.sensY))
                }
                if (b.sensSystem != 1f) {
                    o.put("sensSystem", round(b.sensSystem))
                }
                if (b.modifier.isNotEmpty()) {
                    o.put("modifier", b.modifier)
                }
                // The interval, and only when it is not the default of the control's kind:
                // a file that says "60" on every rapid and "40" on every tap says nothing.
                if (b.ms != defaultInterval(b.type)) {
                    o.put("ms", b.ms)
                }
                // The count of a Multiply, and only when it is not the default: a file that
                // says "3" on every Multiply says nothing. The count belongs to the
                // Multiply alone, so a control of another kind never carries one.
                if ("multiply".equals(b.type) && b.count != MULTIPLY_COUNT_DEFAULT) {
                    o.put("count", b.count)
                }
                // The points of an Order, and only when they are not the ones a new Order
                // starts with: a file that says the same two points on every Order says
                // nothing. The points belong to the Order alone, so a control of another
                // kind never carries any.
                //
                // The fan the comparison is against is the fan of **two** points, and not
                // the fan of the Order's own count: the reader gives an Order with no
                // points in the file the fan of two, so comparing against the Order's own
                // count dropped the points of every Order that had not been dragged - an
                // Order of three points came back with two, and one of them was a tap the
                // player never asked for.
                if (TYPE_ORDER == b.type && b.points != fanPoints(ORDER_POINTS_DEFAULT)) {
                    val array = JSONArray()
                    for (p in b.points) {
                        val point = JSONObject()
                        point.put("x", round(p.x))
                        point.put("y", round(p.y))
                        point.put("ms", p.ms)
                        array.put(point)
                    }
                    o.put("points", array)
                }
                if (b.stick != 0) {
                    o.put("stick", b.stick)
                }
                if (b.controlId != 0) {
                    o.put("control", b.controlId)
                }
                // The analog stick's second axis and its dead zone, and only when
                // they are not the defaults: a file that says the same dead zone on
                // every analog stick says nothing. The fields belong to the analog
                // stick alone, so a control of another kind never carries them.
                if (TYPE_ANALOG_STICK == b.type) {
                    if (b.axisY.isNotEmpty()) {
                        o.put("axisY", b.axisY)
                    }
                    if (b.deadzone != DEFAULT_DEADZONE) {
                        o.put("deadzone", round(b.deadzone))
                    }
                }
                // The pan area, and only when it is not Panda's own: a file that says
                // "0.4 0.8" on every binding is a file that says nothing.
                if (b.panW != PAN_W_DEFAULT) {
                    o.put("panW", round(b.panW))
                }
                if (b.panH != PAN_H_DEFAULT) {
                    o.put("panH", round(b.panH))
                }
            } catch (e: JSONException) {
                return ""
            }
            array.put(o)
        }
        val root = JSONObject()
        try {
            root.put("bindings", array)
            root.put("keySize", round(keySizeDp))
            // The file's own format, so that the next read knows what the system
            // sensitivity in it means: a multiplier, and not the pointer-speed offset a
            // layout written before the grid change carries.
            root.put("format", LAYOUT_FORMAT)
        } catch (e: JSONException) {
            return ""
        }
        return root.toString()
    }

    /**
     * The layout as the engine wants it: a flat, positional list of numbers.
     *
     * <p>The engine is native and has no JSON parser, and it does not need one: a layout is
     * pushed once, when the user saves it, and read once. Everything after that is numbers in a
     * hot loop, so the wire format is numbers too.
     *
     * <pre>
     *   AOPCKEYMAP6 &lt;bindings&gt; &lt;timelines&gt;
     *   &lt;code&gt; &lt;type&gt; &lt;x&gt; &lt;y&gt; &lt;r&gt; &lt;dx&gt; &lt;dy&gt; &lt;sensX&gt; &lt;ms&gt; &lt;stick&gt; &lt;sensY&gt; &lt;modifier&gt;
     *          &lt;scriptId&gt; &lt;paramId&gt; &lt;controlId&gt; &lt;panLeft&gt; &lt;panTop&gt; &lt;panRight&gt; &lt;panBottom&gt;
     *   &lt;timelineId&gt; &lt;downSteps&gt; &lt;upSteps&gt;
     *          &lt;offsetMs&gt; &lt;action&gt; &lt;x&gt; &lt;y&gt; &lt;param&gt;
     *
     *   AOPCKEYMAP7 is the same record with two fields more, at the end of the line:
     *          &lt;axisYCode&gt; &lt;deadzone&gt;
     * </pre>
     *
     * <p>The mouse is in it. There used to be a second form of this, one without the mouse
     * bindings, and the editor pushed that one so the player could drag the board. It is
     * gone: outside the look the mouse belongs to the player, so a map that binds it does
     * not take the mouse away from the desktop any more, and the map the engine gets is
     * the map on the board.
     *
     * <p>The last three fields are the script and the parameter block a macro would use,
     * and the id of the control the binding belongs to. There is no macro engine yet, so
     * the two slots are idle -- except for a Multiply, which borrows the pair, as the next
     * paragraph says. The engine groups the bindings that share an id into the control
     * the player sees as one thing, so the id is what its state comes back keyed on.
     *
     * <p>The parameter block is the macro engine's, and a Multiply uses it: it carries the
     * count, and the library expands the count into the timeline the binding plays. The
     * timeline's id and the count travel in the two slots of the wire, and the timelines
     * themselves follow the bindings.
     *
     * <p>The version of the wire is the one the layout needs, not the one the app is: a
     * layout that holds an analog stick is written as AOPCKEYMAP7, whose record carries the
     * stick's own two fields, and every other layout stays AOPCKEYMAP6. The app is built and
     * installed on its own, so a newer app on an older engine has to keep working, and a
     * layout the engine refuses is a mapping that has stopped working.
     */
    internal fun toSpec(): String {
        // Every binding has a control id before the records are written: the engine groups
        // the bindings that share one id into a control, and a binding without one is in no
        // control at all.
        assignControlIds()
        // The count has to be the number of records that follow it: the native parser reads
        // exactly <count> records and rejects the whole layout if the number is wrong. So the
        // bindings the engine cannot use are dropped first, and the count is taken afterwards.
        val usable = ArrayList<Binding>(bindings.size)
        for (b in bindings) {
            if (isUsable(b)) {
                usable.add(b)
            }
        }
        // The free look is the middle mouse button, and it comes with the POV whether the
        // player put it on the board or not.
        val lock = effectiveLock()
        if (lock != null && isUsable(lock)) {
            var already = false
            for (b in usable) {
                // The type is "free look": the name was "lock" when the free look was a
                // toggle, and a layout that says "lock" is read as the free look it is now.
                // The check has to use the name the binding carries, or the free look is
                // written twice -- and the engine fires every binding a code owns, so two
                // free looks on the middle button are two toggles that cancel each other
                // out and the look never comes on.
                if (b.type == TYPE_FREE_LOOK && b.code == lock.code) {
                    already = true
                    break
                }
            }
            if (!already) {
                // The free look the document does not carry is not drawn, so it is in no
                // control: the overlay has nothing to draw for it. A free look the document
                // does carry is a control of its own, and keeps the id it was given.
                lock.controlId = 0
                usable.add(lock)
            }
        }
        // The model the app's own native library turns into the wire format. The library owns
        // the record's shape and the numbers in it; this is the app's model, handed over.
        val model = StringBuilder()
        for (b in usable) {
            writeRecord(model, b, invertLook)
        }
        return NativeModel.spec(model.toString())
    }

    /**
     * One record of the model.
     *
     * <p>The fields are the model's own: the code, the type, the place, the size, the
     * stick's direction, the two sensitivities, the duration, the stick, the system
     * sensitivity, the modifier, the macro pair, the control id and the look's pan
     * area. The library folds the system sensitivity into the two sensitivities and writes
     * the nineteen fields the engine reads.
     *
     * <p>The macro pair is the script's id and the parameter block, and the second of them
     * is where the Multiply's count goes: it is the number the library expands into the
     * timeline's steps. An Order's parameter block is the number of its points, and the
     * points themselves follow the eighteen numbers -- an Order's line carries its own
     * block, the way the Multiply's line carries its count.
     */
    /**
     * The system sensitivity the engine gets for this binding.
     *
     * <p>The inversion flips the sign of the looks and of nothing else: the sensitivity of
     * a tap or a swipe is not read by the engine, and a number that is negated for no
     * reason is a number that surprises whoever reads the record.
     *
     * <p>The library keeps the sign when it folds the system sensitivity into the two
     * axes, and the engine multiplies the mouse's movement by the result -- so a negative
     * sensitivity is a look that runs the other way round, and that is what the switch
     * asks for.
     */
    private fun systemValue(b: Binding, invert: Boolean): Float {
        if (!invert) {
            return b.sensSystem
        }
        val look = b.type == TYPE_POV || b.type == "aim" || b.type == TYPE_FREE_LOOK
        return if (look) -b.sensSystem else b.sensSystem
    }

    private fun writeRecord(sb: StringBuilder, b: Binding, invert: Boolean) {
        sb.append(b.code).append(' ')
            .append(typeCode(b.type)).append(' ')
            .append(b.x).append(' ')
            .append(b.y).append(' ')
            .append(radiusFor(b)).append(' ')
            .append(b.dx).append(' ')
            .append(b.dy).append(' ')
            .append(b.sensX).append(' ')
            .append(b.ms).append(' ')
            .append(b.stick).append(' ')
            .append(b.sensY).append(' ')
            .append(systemValue(b, invert)).append(' ')
            .append(KeyCatalog.modifierCode(b.modifier)).append(' ')
            // The two slots the wire keeps for the macro engine. The script's slot is
            // reserved at zero -- there is no macro engine yet -- and the parameter
            // block's carries the Multiply's count: the library reads it, expands the
            // count into the timeline's steps, and writes the timeline's id and the
            // count into the two slots of the wire. The control id is what the
            // overlay's state comes back keyed on.
            //
            // An Order's parameter block is its own number of points, and the points
            // follow: the count, then each point's x, y and delay.
            .append(0).append(' ')
            .append(
                when {
                    "multiply".equals(b.type) -> b.count
                    TYPE_ORDER == b.type -> b.points.size
                    else -> 0
                },
            ).append(' ')
            .append(b.controlId).append(' ')
            // The pan area. The library works out the four edges from it and the anchor.
            .append(b.panW).append(' ')
            .append(b.panH)
        if (TYPE_ORDER == b.type) {
            for (p in b.points) {
                sb.append(' ').append(p.x).append(' ').append(p.y).append(' ').append(p.ms)
            }
        }
        // The analog stick's own two fields are the last two of the line: the second
        // axis, packed the way the axis codes are packed, and the dead zone around the
        // centre. They come after an Order's points, because the points are the
        // Order's own block and the line is read in the order it is written.
        sb.append(' ').append(b.axisYCode).append(' ').append(b.deadzone)
        sb.append('\n')
    }
}

/**
 * What a push did.
 */
internal enum class PushResult {
    /** The layout was pushed, and it maps something. */
    PUSHED,

    /** The layout was pushed, and it maps nothing: the player has mapped no key yet. */
    PUSHED_EMPTY,

    /** There was no layout to push. */
    REFUSED,
}

/**
 * Whether a layout may be pushed to the engine.
 *
 * <p>A document that does not exist is refused: there is nothing to push, and "Mapping on"
 * over no map would be a lie. A document that exists but maps nothing **is** pushed: the
 * player launched a game that has no keys yet, and the mapper is armed over an empty map.
 */
internal fun layoutIsPushable(document: String): Boolean {
    return document.isNotEmpty()
}
