package com.aopc.keymapper

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/**
 * The editor's chrome: the top bar, the row of round buttons, and the cards.
 *
 * <p>The screen is XtMapper's: a board with a row of round icon buttons at the top
 * centre, a black catalog card in the middle of the screen and an options card at
 * the left edge. Several cards can be open at once, and they sit clear of the
 * board's own controls on the right.
 *
 * <p>Each piece of chrome is its own [ComposeView], and that is not a style choice: a
 * full-screen composition would take the touches the board needs. The board is the picture of
 * the game and it owns the drag, so a touch that misses a card has to reach it.
 *
 * <p>This class is the editor's look and nothing else. The board, the bindings and the engine
 * calls stay in [MapperService], and the panel calls back into it.
 */
class EditorPanel(private val context: Context, private val listener: Listener) {

    /** What the cards ask the mapper to do. */
    interface Listener {
        /** The user tapped a palette tile: add this control to the board. */
        fun onPaletteControl(control: GamePalette.Control)

        /**
         * The catalogue's search took or gave up the focus.
         *
         * <p>The search is a field in the card, and the card is in the editor's window -- and
         * the editor's window is `FLAG_NOT_FOCUSABLE`, because the mapper's windows must not
         * take the focus away from the game. A window that cannot take the focus cannot take
         * the keyboard either, so a field inside it cannot be typed into.
         *
         * <p>So the editor's window takes the focus while the player is searching and gives it
         * back when the field loses it. The game has no mouse buttons for the length of a
         * search, and it has them again the moment the search is over.
         */
        fun onSearchFocusChanged(focused: Boolean)

        /**
         * The user tapped "Tap": add a control that taps its point once, on a press.
         *
         * <p>It is a tile in the catalog because the catalog is the only way to add a
         * control, and it is a pseudo-tile: a Tap is a kind of control the player binds to a
         * key, and not one of the palette's keys.
         *
         * <p>It is the plainest control there is -- one press, one tap, one place -- and it
         * is the one the palette does not have: every control in the palette is a key a game
         * owns, and a game that needs a tap at an odd place needs the player's own.
         */
        fun onTapRequested()

        /**
         * The user tapped "Macro": open the macro library.
         */
        fun onMacroRequested()

        /**
         * The user tapped "Multiply": add a control that taps its point while its key
         * is held.
         *
         * <p>It is a tile in the catalog because the catalog is the only way to add a
         * control, and it is a pseudo-tile: a Multiply is a kind of control the player
         * binds to a key, and not one of the palette's keys.
         */
        fun onMultiplyRequested()

        /**
         * The user tapped "Order": add a control that taps its points in sequence, one
         * press.
         *
         * <p>It is a tile in the catalog because the catalog is the only way to add a
         * control, and it is a pseudo-tile: an Order is a kind of control the player binds
         * to a key, and not one of the palette's keys.
         */
        fun onOrderRequested()

        /**
         * The user tapped "Move": add a stick.
         *
         * <p>A stick is four keys that push one finger around, so it has to be made in one
         * go. It is a tile in the catalog because the catalog is the only way to add a
         * control: the editor's own Add and Stick buttons are gone.
         */
        fun onAddStickRequested()

        /**
         * A misc card option changed: the option's name and the value chosen. A checkbox
         * reports 0 or 1, a segmented button the index of the segment.
         */
        fun onMiscOptionChanged(option: String, index: Int)

        /** The value a misc card option holds now, so the card is drawn the way it is set. */
        fun miscOption(option: String): Int

        /**
         * The HUD's readouts the panel shows.
         *
         * <p>Panda's status line has a switch per item, and this one has the same five.
         */
        fun hudItems(): Set<String>

        /** The player turned one of the HUD's readouts on or off. */
        fun onHudItemChanged(item: String, shown: Boolean)

        /**
         * The layout's key size, in dp: one number for every key of the layout.
         *
         * <p>It is one number for the whole layout because the keys of a layout are pressed
         * in the same hurry and with the same finger. The joystick keeps its own radius:
         * that is the stick's throw, not the size of a key.
         */
        fun keySize(): Int

        /**
         * The player moved the key-size slider: the new size in dp, and whether the user
         * let go of it.
         *
         * <p>The commit flag is what tells the mapper to write the layout out and push it to
         * the engine: a drag across the track is a hundred pixels, and writing the file a
         * hundred times would be a hundred writes for one change.
         */
        fun onKeySizeChanged(dp: Int, commit: Boolean)

        /** The gear on a look control was tapped: open the aim sheet for that look. */
        fun onAimSheetRequested(look: MapDocument.Binding)

        /** The editor's Done button: close the editor. */
        fun onEditorDone()
    }

    /**
     * The version of the engine's own numbers, as the composition sees them.
     *
     * The cards read the mapper's state, which is plain Java and not observable, so something
     * has to say "the state moved" for the composition to run again. This is that something --
     * and it is **narrow on purpose**. A slider's own value is the slider's own state, and a
     * tick does not come through here: bumping this counter on every tick composed the whole
     * card, the catalogue's tiles included, once per pixel of drag.
     *
     * <p>What bumps it: a preset applied from outside, the palette changing, and the discrete
     * options -- a checkbox, a segmented button -- whose state the card draws.
     */
    private var engineVersion by mutableStateOf(0)

    /**
     * The open cards, one bit each, as the composition sees them.
     *
     * <p>This is the **only** copy of the mask: [EditorCards] is a set of functions over
     * it and holds nothing, so there is one answer to "which cards are open" and not two
     * to keep in step.
     */
    private var openMask by mutableStateOf(0)

    /** The game's name: the top bar's title. */
    private var titleText by mutableStateOf("")

    /** The editor's own status: the injected and dropped counters. */
    private var statusText by mutableStateOf("")

    /** The palette the catalog card shows. */
    private var palette: List<GamePalette.Control> = emptyList()

    /**
     * Whether the editor's window may take the focus.
     *
     * <p>It may not, while the game is in front: the mapper's windows must not take the focus
     * away from the game. The catalogue's search is a field in the card, and the card is in
     * the editor's window, so the window takes the focus **while the player is searching** and
     * gives it back the moment the search is over.
     */
    private var editorFocusable by mutableStateOf(false)

    /** Where the editor's own bar ends: the row goes below it. */
    private var topInset = 0

    /** Where the row of buttons ends: the cards go below it. */
    private var cardTop = 0

    /** The owner the composition needs: a window of a Service has no Activity to give one. */
    private val owner = ComposeOwner()
    private var bar: ComposeView? = null
    private var row: ComposeView? = null
    private val cardViews = arrayOfNulls<ComposeView>(EditorCards.COUNT)

    /**
     * Builds the chrome and puts it in the editor's window.
     *
     * @param window the editor's window, a FrameLayout exactly the display at the origin.
     */
    fun attach(window: ViewGroup) {
        owner.resume()
        window.setViewTreeLifecycleOwner(owner)
        window.setViewTreeSavedStateRegistryOwner(owner)

        topInset = dp(16)

        val bar = compose {
            EditorTopBar(titleText, statusText, context.getString(R.string.editor_hint), {
                // The settings gear in the top bar opens the options card. It is the same
                // card the row's gear used to open, and the gear moved to the top of the
                // screen with the title: the app's own settings belong there.
                toggle(EditorCards.GEAR)
            }) {
                listener.onEditorDone()
            }
        }
        this.bar = bar
        window.addView(bar, barParams())

        val row = compose {
            EditorToggleRow(isOpen(EditorCards.CATALOG)) {
                toggle(EditorCards.CATALOG)
            }
        }
        this.row = row
        // The row goes under the bar, and the bar's height is only known after the first
        // layout -- so the row waits for it rather than jumping under the bar.
        row.visibility = View.INVISIBLE
        window.addView(row, rowParams())

        for (index in 0 until EditorCards.COUNT) {
            val card = compose { cardContent(index) }
            cardViews[index] = card
            // The card waits for the row: where the cards go is known only after the row
            // of buttons has been laid out, and a card at the top of the screen for one
            // frame is a flash the player sees.
            card.visibility = View.INVISIBLE
            window.addView(card, cardParams(index))
        }

        // The catalog is open when the editor opens.
        //
        // This is XtMapper's own behaviour, read from its source: SettingsOverlay.kt:133-138
        // opens the editor with the catalog VISIBLE and the other three cards GONE, and the
        // chevron's button checked to match.
        //
        // It was not copied, and the editor looked like the old bar with four small icons under
        // it: the screen XtMapper has -- the board with the game controls in a card -- was there
        // but hidden, and the palette the whole change is about was one tap away behind an
        // icon nobody knew to look for.
        openMask = EditorCards.open(openMask, EditorCards.CATALOG)

        // The bar is only as tall as its text, and the row goes under it. The height is known
        // after the first layout, so the row is placed then.
        bar.post {
            topInset = bar.height
            row.layoutParams = rowParams()
            row.visibility = View.VISIBLE
            // The cards go under the row of buttons that opens them: the chevron opens the
            // catalogue and the gear opens the options. The cards used to sit in the middle
            // of the screen with the row of buttons at the top of it, and the wide empty
            // band between the two was the gap the player pointed at.
            row.post {
                cardTop = topInset + row.height + dp(8)
                for (index in 0 until EditorCards.COUNT) {
                    val card = cardViews[index]
                    if (card != null) {
                        card.layoutParams = cardParams(index)
                        card.visibility = View.VISIBLE
                    }
                }
            }
        }
    }

    /** Closes every card. Called when the editor closes. */
    fun closeAll() {
        openMask = 0
    }

    /**
     * The editor is gone: the composition is taken down with it.
     *
     * <p>The editor is opened and closed over and over while a game is played, and without
     * this every closing leaves a composition and its recomposer behind.
     */
    fun destroy() {
        owner.destroy()
    }

    /** The game's name, for the top bar. */
    fun setTitle(name: String) {
        titleText = name
    }

    /** The editor's own status: the injected and dropped counters. */
    fun setStatus(text: String) {
        statusText = text
    }

    /** The palette the catalog card shows. */
    fun setPalette(controls: List<GamePalette.Control>) {
        palette = controls
        engineVersion++
    }

    /**
     * The gear on a look control was tapped: the aim sheet for that look.
     *
     * <p>The sheet is a window of the mapper's own, so it is asked for through the listener.
     */
    fun onLookGearTapped(look: MapDocument.Binding) {
        listener.onAimSheetRequested(look)
    }

    /**
     * The catalogue's search took or gave up the focus.
     *
     * <p>The window's flags are changed **first** and the state second: the flag change is a
     * call to the window manager, and it has to have happened before the card asks for the
     * focus -- a window that is still `FLAG_NOT_FOCUSABLE` cannot take it, and the field's
     * own request would be thrown away.
     */
    private fun onSearchFocusChanged(focused: Boolean) {
        listener.onSearchFocusChanged(focused)
        editorFocusable = focused
    }

    /** Opens or closes one card. */
    private fun toggle(index: Int) {
        openMask = EditorCards.toggle(openMask, index)
    }

    /** Whether a card is open, as the composition sees it. */
    private fun isOpen(index: Int): Boolean =
        EditorCards.isOpen(openMask, index)

    /** One card's content, or nothing when the card is closed. */
    @Composable
    private fun cardContent(index: Int) {
        // The counter is read so that a change in the mapper's state runs the composition.
        @Suppress("UNUSED_EXPRESSION")
        engineVersion
        if (!isOpen(index)) {
            return
        }
        when (index) {
            EditorCards.CATALOG -> {
                // The icon lookup is remembered: it is handed to the catalogue card as a
                // plain function parameter, and a fresh one every composition gives the
                // card a fresh identity every time -- so the card's tiles are rebuilt for
                // a reason that has nothing to do with them.
                val iconOf = remember { { name: String -> TypeIcons.byName(name) } }
                CatalogCard(
                    controls = palette,
                    iconOf = iconOf,
                    editorFocusable = editorFocusable,
                    onSearchFocus = { onSearchFocusChanged(it) },
                    onPick = { listener.onPaletteControl(it) },
                    onMove = { listener.onAddStickRequested() },
                    onMacro = { listener.onMacroRequested() },
                    onMultiply = { listener.onMultiplyRequested() },
                    onOrder = { listener.onOrderRequested() },
                    onTap = { listener.onTapRequested() },
                )
            }
            EditorCards.GEAR -> MiscCard(
                keySize = listener.keySize(),
                hideWhileAiming = listener.miscOption(OPT_HIDE_WHILE_AIMING) != 0,
                buttonOpacity = listener.miscOption(OPT_BUTTON_OPACITY),
                crosshair = listener.miscOption(OPT_CROSSHAIR) != 0,
                crosshairSize = listener.miscOption(OPT_CROSSHAIR_SIZE),
                // A **copy** of the set the mapper keeps: the mapper mutates its own set
                // when the player flips one of these checkboxes, and a parameter that is
                // the same object as the one before it is "unchanged" as far as Compose
                // is concerned -- so the card would keep drawing the checkbox as it was.
                hudItems = listener.hudItems().toSet(),
                onOption = { option, value ->
                    listener.onMiscOptionChanged(option, value)
                    engineVersion++
                },
                onSlider = { option, value ->
                    // A slider's tick: the value is written and applied, and the thumb
                    // is the slider's own state. The card is not rebuilt for it.
                    listener.onMiscOptionChanged(option, value)
                },
                onKeySize = { dp, commit ->
                    listener.onKeySizeChanged(dp, commit)
                    if (commit) {
                        engineVersion++
                    }
                },
                onHudItem = { item, shown ->
                    listener.onHudItemChanged(item, shown)
                    engineVersion++
                },
            )
            // The card that held the five global shortcuts is gone. A shortcut is a
            // physical key bound to an action, and nothing here can bind one: the engine is
            // the only thing that sees a key while the game is in front, and it has no
            // shortcut table. Five rows that say "None" and cannot be set are five rows
            // that lie, and the actions they named are elsewhere and work: the wheel is a
            // bindable key (so it zooms), the free look is a binding, and the layout hides
            // from the bar.
        }
    }

    /** A Compose view with the app's theme around it. */
    private fun compose(content: @Composable () -> Unit): ComposeView {
        val view = ComposeView(context)
        view.setContent { AopcTheme { content() } }
        return view
    }

    private fun dp(value: Int): Int = Dp.of(context, value)

    /** The top bar: the full width at the top of the window. */
    private fun barParams() = FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
        Gravity.TOP,
    )

    /** The toggle row: the top centre, under the bar. */
    private fun rowParams(): FrameLayout.LayoutParams {
        val params = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL,
        )
        params.topMargin = topInset
        return params
    }

    /**
     * The cards sit where the player put them: the catalog in the middle of the screen and
     * the options card at the left edge.
     *
     * <p>The catalog is the card the player opens most, and it is a wide one: in the middle
     * of the board it is where the eye already is. The options card -- the key size, the
     * FPS meter, the crosshair -- goes to the left edge, which is clear of the board's own
     * controls on the right.
     *
     * <p>They sit under the row of buttons that opens them and not in the middle of the
     * screen: the row is at the top, and a drawer half a screen away from the button that
     * opens it is a drawer the player has to find.
     */
    private fun cardParams(index: Int): FrameLayout.LayoutParams {
        val gravity = when (index) {
            EditorCards.CATALOG -> Gravity.TOP or Gravity.CENTER_HORIZONTAL
            else -> Gravity.TOP or Gravity.START
        }
        val params = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            gravity,
        )
        params.setMargins(dp(16), cardTop, dp(16), dp(16))
        return params
    }

    companion object {
        /** The horizontal sensitivity. */
        const val HORIZONTAL = 0
        /** The vertical sensitivity. */
        const val VERTICAL = 1
        /** The system sensitivity: the multiplier over both axes. */
        const val SYSTEM = 2

        /** The width of the area the look may pan inside, as a fraction of the screen. */
        const val PAN_WIDTH = 3

        /** The height of the area the look may pan inside, as a fraction of the screen. */
        const val PAN_HEIGHT = 4


        /**
         * The misc card's options, by name.
         *
         * <p>The panel names them and the mapper acts on them, so the two agree on what an
         * option is called.
         *
         * <p>Four options that used to be here are gone: "ctrl+wheel zooms", "ctrl+drag
         * zooms", the pointer mode and the touchpad input. They were drawn, they kept their
         * value, and nothing read them -- a row the player can tick and that changes nothing
         * is worse than no row. The wheel is not lost with them: it is a key the picker
         * offers (WHEEL_UP and WHEEL_DOWN), so binding it to a control is how the wheel
         * zooms.
         */
        const val OPT_HIDE_WHILE_AIMING = "hideWhileAiming"

        /**
         * How opaque the resting controls are, in percent.
         *
         * <p>Panda's global panel has this on a 0-100 slider. It is the resting outline's
         * alpha and nothing else: a control that is pressed or held is drawn at full
         * strength, because that is the moment the player is looking for.
         */
        const val OPT_BUTTON_OPACITY = "buttonOpacity"

        /** Whether a crosshair is drawn in the middle of the screen over the game. */
        const val OPT_CROSSHAIR = "crosshair"

        /** The crosshair's size, in percent of the screen's short side. */
        const val OPT_CROSSHAIR_SIZE = "crosshairSize"
    }
}
