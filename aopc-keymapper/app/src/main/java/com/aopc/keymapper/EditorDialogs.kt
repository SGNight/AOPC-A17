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

import android.app.Dialog
import android.graphics.PixelFormat
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout

import org.json.JSONException

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets

/**
 * The editor's own half: its window, its chrome, its palette, and every dialog it raises.
 *
 * <p>The mapper is three jobs -- the overlay over the game, the engine calls, and the editor
 * -- and the editor was the biggest of them. It lives here, apart from the service, because
 * it is a different kind of work: the service owns the overlay and the model, and this class
 * owns the questions the player is asked.
 *
 * <p>It is also the editor's two listeners. The panel ([EditorPanel]) and the control sheet
 * ([OverlaySheet]) both take their listener as a constructor argument, so this class can be
 * what they ask, and the service is left with the work that is really its own: the overlay,
 * the engine, and the options the panel reads.
 *
 * <p>What it needs from the service is small and named: the document being edited, the
 * screen it is drawn on, the windows it lives in, and the handful of the service's own
 * answers -- the mouse's density, the profile's palette, the save that pushes the layout.
 */
internal class EditorDialogs(private val service: MapperService) :
        EditorPanel.Listener, OverlaySheet.Listener {

    /**
     * The editor's window is up.
     *
     * <p>The editor is the one thing that takes the whole screen, so the overlay's controls
     * go away while it is open: the service asks this, and it asks for the answer back.
     */
    var isOpen = false
        private set

    /**
     * True when a slider moved the layout but it has not been saved yet.
     *
     * <p>The look's numbers are written down when the player lets go of the slider, and the
     * flag is what says there is something to write.
     */
    private var mSensDirty = false

    /**
     * The control's own sheet: the window, the pane inside it, and the control it edits.
     *
     * <p>All three or none: the pane is a composition and it goes with the window.
     */
    private var mSheet: Dialog? = null
    private var mSheetPane: OverlaySheet? = null
    private var mSheetControl: MapDocument.Binding? = null

    // -------------------------------------------------------------------------------------
    // The editor's window
    // -------------------------------------------------------------------------------------

    /**
     * Opens the editor: the board, the chrome, and the window they live in.
     */
    fun open() {
        if (isOpen) {
            return
        }
        isOpen = true
        service.hideControls()

        // The map on the board goes out as it stands, so the engine answers to the
        // board the player is looking at from the moment the editor opens.
        //
        // There is no trimmed map any more: the map that goes out is the map on the
        // board, mouse bindings included, and the mouse belongs to the player while
        // the editor is open because the ENGINE says so (patch 0013), not because the
        // map leaves the mouse out.  What this push is for is the map itself: without
        // it the engine keeps the map it had, and the board and the engine answer to
        // two different layouts.
        service.saveAndPush()

        // The board owns the whole window and the chrome floats on top of it.
        //
        // The board used to be the third child of a vertical LinearLayout, so it was laid out
        // below the bar and the hint: 908px tall instead of 1080, and 142px down. The editor
        // drew the keys against those 908px while the engine injected at a fraction of the
        // 1080px screen, so the picture and the touch were two different places -- up to 25px
        // of vertical error, and the bottom of the screen was not reachable at all. One
        // coordinate space, one screen: the board is the window, and the chrome floats over it.
        val root = FrameLayout(service)
        // MD3 scrim: 32% black over the game behind the editor.
        root.setBackgroundColor(service.getColor(R.color.md3_scrim_32))

        val board = EditorBoard(service, service)
        service.mBoard = board
        root.addView(board, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // The editor's chrome: the top bar, the row of four round buttons and the four cards.
        //
        // It is Compose, and each piece is its own ComposeView: a full-screen composition
        // would take the touches the board needs, because a touch that misses a card has to
        // reach the board -- that is where the keys are dragged.
        //
        // The bar carries the game's name, the counters and the hint, and the one button that
        // closes the editor. The Add and Stick buttons are gone: the catalog is the only way
        // to add a control, the way XtMapper does it.
        val panel = EditorPanel(service, this)
        service.mPanel = panel
        panel.attach(root)
        panel.setTitle(MainActivity.gameLabel(service, service.mPkg))
        panel.setPalette(catalogPalette())

        // The window is exactly the display, at the origin: the board's pixels are the screen's
        // pixels, which is the space the engine injects in.
        val lp = WindowManager.LayoutParams(
                service.mScreenW, service.mScreenH,
                OverlayWindows.OVERLAY_TYPE,
                OverlayWindows.EDITOR_FLAGS,
                PixelFormat.TRANSLUCENT)
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = 0
        lp.y = 0
        service.mWindows.editor = root
        // The parameters are kept, not just the view: the editor's window has to be able to
        // take the focus while the player is typing in the catalogue's search, and a flag can
        // only be changed on a window that is up.
        service.mWindows.editorParams = lp
        service.mWindows.add(root, lp)
        rebuildBoard()
    }

    /**
     * Closes the editor for good: the work is saved, the windows go away, and the overlay
     * comes back over the game.
     */
    fun close() {
        if (!isOpen) {
            return
        }
        tearDown()
        service.restoreControls()
        // The mapper was started to open the editor and there is nothing else it is
        // for: the game is not running, so it goes away with the editor.
        service.finishEditorOnly()
    }

    /**
     * Takes the editor off the screen without closing it: the mapper is going away, and the
     * editor's work is saved before it goes.
     */
    fun hide() {
        if (!isOpen) {
            return
        }
        tearDown()
    }

    /**
     * The editor's own teardown: the work is saved, the sheet goes, and the editor's window,
     * board and chrome are taken away.
     *
     * <p>It is one place because closing the editor and hiding it are the same work with two
     * different endings: the overlay comes back after one and not after the other.
     */
    private fun tearDown() {
        isOpen = false
        // The work in the editor is saved before the editor goes: closing the mapper
        // with the editor open used to throw the work away. The save is safe on the
        // teardown path -- it writes a file and pushes to the engine, and both catch
        // their own failures.
        service.saveAndPush()
        dismissSheet()
        service.mWindows.remove(service.mWindows.editor)
        service.mWindows.editor = null
        service.mWindows.editorParams = null
        service.mBoard = null
        val panel = service.mPanel
        if (panel != null) {
            panel.closeAll()
            // The panel is a Compose pane: the composition goes with the editor.
            panel.destroy()
            service.mPanel = null
        }
    }

    // -------------------------------------------------------------------------------------
    // The board: the picture of the layout
    // -------------------------------------------------------------------------------------

    /** Rewrites every button after a change: the list is short, and one path is one bug. */
    private fun rebuildBoard() {
        // A control that was just added has no radius yet, and the radius is what the board
        // draws it at and the engine injects it with. It is worked out here, before the early
        // return, so a control added while the board is not up is still the right size when
        // the board comes back.
        service.mDocument.refreshRadii()
        val board = service.mBoard ?: return
        board.removeAllViews()
        for (b in service.mDocument.controls()) {
            if (MapDocument.TYPE_ORDER == b.type) {
                // An Order is drawn as its points: one numbered circle each, and each of
                // them is dragged on its own. The control's own home is not drawn -- the
                // points are the taps, and they are what the player places.
                for (i in b.points.indices) {
                    board.addView(BindingView(service, service, b, true, i))
                }
                continue
            }
            board.addView(BindingView(service, service, b, true))
        }
        board.requestLayout()
    }

    // -------------------------------------------------------------------------------------
    // The palette: the controls the catalog card offers
    // -------------------------------------------------------------------------------------

    /**
     * The game controls the catalog card offers.
     *
     * <p>The shipped palette, with the game's own overrides on top: an override wins over
     * the built-in control of the same name, and a name nobody knows adds a control. The
     * entries the engine cannot use are dropped, and the first reason is said out loud --
     * two controls on one mouse button would leave one of them inert, and the player has to
     * know which two.
     */
    private fun palette(): List<GamePalette.Control> {
        val controls: List<GamePalette.Control>
        try {
            controls = GamePalette.merge(
                    GamePalette.parse(readRaw(R.raw.gamepalette)),
                    service.profiles().palette(service.mPkg))
        } catch (e: JSONException) {
            Log.w(AopcLog.TAG, "the shipped palette does not parse: " + e.message)
            return ArrayList()
        }
        val problems = GamePalette.problems(controls)
        if (!problems.isEmpty()) {
            service.toast(problems[0])
        }
        return GamePalette.accept(controls)
    }

    /**
     * The controls the catalog card offers.
     *
     * <p>The mouse's own movement is in it: the **POV** is the control that puts the look's
     * area on the board, and it stands in the drawer's first row. The tile that made one
     * was gone for a while -- the mouse belonged to the player until the look was in force
     * -- and the owner asked for the POV back on the 2026-12-24. The control was never the
     * problem: the engine knows the type, the naming finds it, and a layout that came with
     * one keeps it, keeps its name and keeps working.
     *
     * <p>The card is in the alphabet by the key, and the first row is put in front of the
     * alphabet by the card itself -- see {@link GamePalette.FrontRow}.
     */
    private fun catalogPalette(): List<GamePalette.Control> {
        // The catalogue is a list of keys, and it is in the alphabet: the tile that binds
        // "A" is the first one, so a player looking for a key finds it without reading
        // every tile.
        return GamePalette.sortedByKey(palette())
    }

    /**
     * Gives every binding a name, so the board says "Fire" and not "MOUSE_LEFT".
     *
     * <p>A layout saved before the names existed has none, and the tile would go on saying the
     * keycode -- the list of keycodes the palette was meant to replace, written on the board in
     * the one place the player looks. The palette is the authority: a binding that matches a
     * palette control takes its name, first by key *and* type and then by key alone, because a
     * player is allowed to change a control's type without it losing its name.
     *
     * <p>A joystick is "Move": the four keys of a stick are one control, and the board draws
     * them as one circle, so the circle has to say what the control is rather than which of the
     * four keys it happens to be showing.
     */
    fun nameBindings() {
        val controls = palette()
        for (b in service.mDocument.bindings) {
            if (!b.name.isEmpty()) {
                continue
            }
            var match: GamePalette.Control? = null
            for (c in controls) {
                if (c.key.equals(b.key) && c.type.equals(b.type)) {
                    match = c
                    break
                }
            }
            if (match == null) {
                for (c in controls) {
                    if (c.key.equals(b.key)) {
                        match = c
                        break
                    }
                }
            }
            if (match != null) {
                b.name = match.name
            } else if ("joystick".equals(b.type)) {
                b.name = service.getString(R.string.binding_move)
            }
        }
    }

    // -------------------------------------------------------------------------------------
    // The pickers: the questions the editor asks
    // -------------------------------------------------------------------------------------

    /**
     * Chooses the physical key that drives a control.
     *
     * <p>This is the one place a letter of the keyboard is chosen, and it is reached from a
     * control's own sheet: the action is chosen first, in the catalog, and the button that
     * fires it second. The catalog itself has no letters in it -- a control is a game key
     * or a macro, never a bare key.
     *
     * <p>The picker used to offer 31 keys. The platform knows several hundred, and a flat list
     * of them cannot be read or scrolled, so it is two levels: a category, then the keys in
     * that category.
     *
     * <p>A key that is already bound is offered. The engine keeps every binding a keycode
     * owns and fires all of them, so the same key in two places is how one key covers two
     * places -- and it is the only way to put a key on a second position.
     *
     * @param target the binding to re-key
     */
    private fun pickKey(target: MapDocument.Binding) {
        // One list and a field, and not a category and then a list: the platform knows
        // several hundred keys, and the one the player wants was in the other category.
        //
        // The picker is asked for the category's name and it is given the one the editor
        // uses, so the two cannot spell the same category two ways.
        KeyPicker(service, { id -> service.getString(categoryTitle(id)) }, { key ->
            target.key = key
            target.code = KeyCatalog.codeOf(target.key)
            rebuildBoard()
            // The edit is saved and pushed: the game has to answer to the new key now, and
            // not at the next launch.
            service.saveAndPush()
            // The sheet is still open and its own row is now the new key.
            openSheet(target)
        }).show()
    }

    /** The category titles live in resources so they can be translated. */
    private fun categoryTitle(id: String): Int {
        return when (id) {
            "letters" -> R.string.keys_letters
            "digits" -> R.string.keys_digits
            "function" -> R.string.keys_function
            "navigation" -> R.string.keys_navigation
            "modifiers" -> R.string.keys_modifiers
            "numpad" -> R.string.keys_numpad
            "punctuation" -> R.string.keys_punctuation
            "gamepad" -> R.string.keys_gamepad
            "media" -> R.string.keys_media
            "mouse" -> R.string.keys_mouse
            "other" -> R.string.keys_other
            else -> R.string.keys_other
        }
    }

    /**
     * Adds a whole stick: four keys that push one finger around.
     *
     * <p>A stick is not one key but four, and the four share a pointer: the engine gives the
     * stick one pointer id and the direction keys move it. So a stick has to be made in one
     * go -- four bindings that share the stick number and the anchor, each with its own
     * direction. Making them one at a time left every direction pointing up, because the
     * direction is a property of the binding.
     *
     * <p>The engine has two sticks and no more, each with a pointer of its own.
     */
    private fun addStick() {
        makeStick(null)
    }

    /**
     * Makes a movement control: four keys that share one pointer.
     *
     * <p>A control cannot become a movement control by itself -- a stick with one direction
     * is a control that can only ever push up. So a control that is turned into a stick
     * keeps its own key and becomes the stick's fourth key, and the three missing
     * directions get the stick's own keys.
     *
     * <p>The engine has two sticks and no more, so a stick that is already full has no room
     * and the player is told rather than being given a five-key stick.
     *
     * @param carry the control that is being turned into a stick, or null to add a new one
     */
    private fun makeStick(carry: MapDocument.Binding?) {
        // What each stick already has: the keys it uses and the directions it pushes. A
        // stick that is half finished is finished off, and only a stick with nothing in it
        // needs a new number.
        val stickKeys = ArrayList<MutableSet<String>>()
        val stickDirs = ArrayList<MutableSet<String>>()
        for (i in 0 until 2) {
            stickKeys.add(HashSet<String>())
            stickDirs.add(HashSet<String>())
        }
        for (b in service.mDocument.bindings) {
            if ("joystick".equals(b.type) && b.stick >= 0 && b.stick < 2) {
                stickKeys[b.stick].add(b.key)
                val dir = SheetModel.directionIndex(b)
                if (dir >= 0) {
                    stickDirs[b.stick].add(SheetModel.STICK_DIRECTION_NAMES[dir])
                }
            }
        }
        var stick = -1
        if (carry != null) {
            // The carried control needs a stick that does not push the way it pushes and
            // that does not have its key yet: a key on two bindings fires both of them.
            for (i in 0 until 2) {
                if (stick >= 0) {
                    break
                }
                if (!stickKeys[i].contains(carry.key)
                        && freeDirection(stickDirs[i]) >= 0) {
                    stick = i
                }
            }
        } else {
            for (i in 0 until 2) {
                if (stick >= 0) {
                    break
                }
                if (!stickKeys[i].isEmpty() && stickKeys[i].size < 4) {
                    stick = i
                }
            }
            for (i in 0 until 2) {
                if (stick >= 0) {
                    break
                }
                if (stickKeys[i].isEmpty()) {
                    stick = i
                }
            }
        }
        if (stick < 0) {
            service.toast(R.string.overlay_no_stick_free)
            return
        }
        // The second stick gets IJKL: the first one has WASD, and a key on two bindings fires
        // both of them.
        val keys = if (stick == 0)
            arrayOf("KEYCODE_W", "KEYCODE_S", "KEYCODE_A", "KEYCODE_D")
        else arrayOf("KEYCODE_I", "KEYCODE_K", "KEYCODE_J", "KEYCODE_L")
        // The direction the carried control takes. A control whose key is one of the
        // stick's own keys takes that key's direction: the stick has four keys and the
        // carry is one of them, so the stick cannot be one direction short.
        var carried = -1
        if (carry != null) {
            for (i in keys.indices) {
                if (keys[i].equals(carry.key)
                        && !stickDirs[stick].contains(SheetModel.STICK_DIRECTION_NAMES[i])) {
                    carried = i
                    break
                }
            }
            if (carried < 0) {
                // Otherwise the control keeps the direction it had, if the stick is not
                // pushing that way already.
                val dir = SheetModel.directionIndex(carry)
                if (dir >= 0 && !stickDirs[stick].contains(SheetModel.STICK_DIRECTION_NAMES[dir])) {
                    carried = dir
                }
            }
            if (carried < 0) {
                // Otherwise it takes the first direction the stick is missing.
                carried = freeDirection(stickDirs[stick])
            }
            if (carried < 0) {
                service.toast(R.string.overlay_no_stick_free)
                return
            }
            stickKeys[stick].add(carry.key)
            stickDirs[stick].add(SheetModel.STICK_DIRECTION_NAMES[carried])
        }
        // The stick's place. A control that is turned into a stick keeps the place it
        // was dragged to, and a new stick goes to the bottom of the board like every other
        // new control -- and all four of its keys share the one place, because they are
        // one control.
        val x: Float
        val y: Float
        if (carry != null) {
            x = carry.x
            y = carry.y
        } else {
            val spot = service.mDocument.newControlSpot(STICK_SIZE_DP)
            x = spot.x
            y = spot.y
        }
        for (i in keys.indices) {
            if (i == carried) {
                continue   // the carried control is this direction
            }
            if (stickKeys[stick].contains(keys[i])) {
                continue // this key is already on the stick
            }
            if (stickDirs[stick].contains(SheetModel.STICK_DIRECTION_NAMES[i])) {
                continue // this direction is already on the stick
            }
            val b = MapDocument.Binding()
            b.key = keys[i]
            b.code = KeyCatalog.codeOf(keys[i])
            if (b.code == 0) {
                continue
            }
            b.type = "joystick"
            b.stick = stick
            b.dx = SheetModel.STICK_DIRECTIONS[i][0]
            b.dy = SheetModel.STICK_DIRECTIONS[i][1]
            b.x = x
            b.y = y
            // The stick is the biggest control on the board, and it is the one whose touch
            // has to stay inside it: the touch is the radius of the circle the stick is
            // drawn as, so the stick is drawn big enough to hold it.
            b.sizeDp = STICK_SIZE_DP
            service.mDocument.bindings.add(b)
            stickKeys[stick].add(keys[i])
            stickDirs[stick].add(SheetModel.STICK_DIRECTION_NAMES[i])
        }
        if (carry != null) {
            // The carried control is the stick's fourth key. Its throw is the stick's
            // throw: the four keys move one pointer, and a pointer that moves a
            // different distance for each key is a pointer that jumps.
            carry.type = "joystick"
            carry.stick = stick
            carry.dx = SheetModel.STICK_DIRECTIONS[carried][0]
            carry.dy = SheetModel.STICK_DIRECTIONS[carried][1]
            carry.sizeDp = STICK_SIZE_DP
        }
        rebuildBoard()
        // The stick is saved and pushed: the game has to answer to the four new keys
        // now, and not at the next launch. The caller does not save it again.
        service.saveAndPush()
    }

    /**
     * The first of the four directions a stick is not pushing yet, or -1 when it pushes all
     * four.
     */
    private fun freeDirection(taken: MutableSet<String>): Int {
        for (i in SheetModel.STICK_DIRECTION_NAMES.indices) {
            if (!taken.contains(SheetModel.STICK_DIRECTION_NAMES[i])) {
                return i
            }
        }
        return -1
    }

    /**
     * Removes a binding from the layout.
     *
     * <p>The control's sheet has this action, for a player who does not know the button is
     * there. It saves: a key that is deleted and not written down comes back on the next
     * start, and the player would delete it again.
     */
    private fun deleteBinding(b: MapDocument.Binding) {
        service.mDocument.bindings.remove(b)
        rebuildBoard()
        service.saveAndPush()
    }

    /** The direction picker: the four ways a stick can push. */
    private fun pickDirection(b: MapDocument.Binding) {
        val names = listOf("up", "down", "left", "right")
        ComposeDialogs.list(service, service.getString(R.string.overlay_direction), names) { which ->
            when (which) {
                0 -> {
                    b.dx = 0f
                    b.dy = -1f
                }
                1 -> {
                    b.dx = 0f
                    b.dy = 1f
                }
                2 -> {
                    b.dx = -1f
                    b.dy = 0f
                }
                else -> {
                    b.dx = 1f
                    b.dy = 0f
                }
            }
            rebuildBoard()
            // The edit is saved and pushed: the game has to answer to the new
            // direction now, and not at the next launch.
            service.saveAndPush()
            // The sheet is still open and its own row is now the new direction.
            openSheet(b)
        }
    }

    /**
     * The modifier a binding needs.
     *
     * <p>Only the eight the engine can gate are offered: it reads the modifier as a meta-state
     * bit, and a key with no bit would leave the binding firing whatever the player held.
     */
    private fun pickModifier(b: MapDocument.Binding) {
        val keys = KeyCatalog.modifiers()
        val labels = ArrayList<String>()
        labels.add(service.getString(R.string.overlay_none))
        for (key in keys) {
            labels.add(KeyCatalog.display(key))
        }
        ComposeDialogs.list(service, service.getString(R.string.overlay_modifier), labels) { which ->
            b.modifier = if (which == 0) "" else keys[which - 1]
            rebuildBoard()
            // The edit is saved and pushed: the game has to answer to the new
            // modifier now, and not at the next launch.
            service.saveAndPush()
            // The sheet is still open and its own row is now the new modifier.
            openSheet(b)
        }
    }

    /**
     * The same key somewhere else on the screen.
     *
     * <p>The engine fires every binding a key owns, so a second circle with the same key is
     * how one key covers two places. It is a copy of the binding, so the two behave the same
     * way, and each one can be dragged and deleted on its own.
     */
    private fun addAnotherPosition(b: MapDocument.Binding) {
        val copy = b.copyOf()
        // The copy is a new control, so it goes where a new control goes: at the bottom
        // of the board, in a place of its own. The place is worked out before the copy
        // joins the layout, so the control it was copied from is still in it -- and the
        // copy does not land on it.
        placeNew(copy)
        service.mDocument.bindings.add(copy)
        rebuildBoard()
        // The edit is saved and pushed: the game has to answer to the new position
        // now, and not at the next launch.
        service.saveAndPush()
    }


    // -------------------------------------------------------------------------------------
    // The control sheet: the look's own settings, in a window of its own
    // -------------------------------------------------------------------------------------

    /**
     * Opens the sheet for one control.
     *
     * <p>It is not a focusable dialog: it is the overlay's own window, like every other panel
     * in the mapper, so the game keeps the focus and the mapper stays armed while it is open.
     * It edits the control it was opened for and not every mouse binding in the layout.
     *
     * <p>**One sheet per type**, and each sheet shows only that type's own parameters. The
     * look's sheet is the sheet the gear opens and the sheet a tap opens: they are the same
     * sheet, because there is one sheet for the look.
     *
     * <p>The sheet's content is Compose, and the rows it shows are the model's
     * ([OverlayModels.SheetPlan]): the sheet's shape is a plain-Kotlin rule and not an `if`
     * chain here.
     *
     * <p>The `Dialog` stays a platform `Dialog`, and only its content is Compose. The reason
     * is the overlay window: a `Dialog` raised from a Service has to be typed as an overlay
     * window **before** it is shown, and Compose's own `Dialog` shows itself the moment it is
     * composed -- with no window to re-type. The pickers are platform dialogs for the same
     * reason.
     */
    fun openSheet(control: MapDocument.Binding) {
        dismissSheet()

        val pane = OverlaySheet(service, this, service.mDocument, control,
                service.getString(R.string.overlay_sens_dpi, service.mouseDpi()))
        val sheet = Dialog(service, R.style.Theme_GamesManager_Dialog)
        sheet.setContentView(pane.view())
        // The sheet cannot be cancelled by a tap outside it -- the touches outside it belong to
        // the game -- so it is closed by its own button and by the editor closing.
        sheet.setCancelable(false)
        val window: Window? = sheet.window
        if (window != null) {
            window.setType(OverlayWindows.OVERLAY_TYPE)
            window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
        }
        mSheet = sheet
        mSheetPane = pane
        mSheetControl = control
        sheet.show()
    }

    /**
     * Sets a control's size.
     *
     * <p>A stick is one control, so all four of its keys are written: they cannot drift
     * apart.
     */
    private fun setControlSize(b: MapDocument.Binding, dp: Int) {
        if ("joystick".equals(b.type)) {
            service.mDocument.setStickSize(b.stick, dp)
            if (service.mBoard != null) {
                service.mBoard!!.requestLayout()
            }
        } else {
            service.setBindingSize(b, dp)
        }
    }

    /**
     * The type picker.
     *
     * <p>It is the list the old sheet carried, on its own: the type is one of the things a
     * control has, and it is a choice among the engine's types.
     *
     * <p>The list is the engine's types without the "hold": the engine's "shoot" type IS the
     * "hold" type, one `case` under two names, and a picker that offered both would offer
     * two names for one behaviour. The catalogue's Shoot tile carries the "shoot" type, so
     * that is the name the player picks. The parser keeps both names, because the array's
     * index is the engine's type number and a layout written before this says "hold".
     */
    private fun pickType(b: MapDocument.Binding) {
        val types = MapDocument.pickerTypes()
        val items = ArrayList<String>(types)
        ComposeDialogs.list(service, service.getString(R.string.overlay_binding_type), items) { which ->
            val type = types[which]
            if ("joystick".equals(type)) {
                // A movement control is four keys that share one pointer, so a
                // control cannot become one by itself: it becomes the whole
                // stick, and the stick's other three directions come with it.
                makeStick(b)
                // The sheet is still open and its own rows are now the new type's.
                openSheet(b)
            } else {
                // A movement control that stops being one takes its other three keys
                // with it. They are one control, and the board draws them as one
                // circle: three keys left behind would be three controls the board
                // never shows and the player cannot reach.
                if ("joystick".equals(b.type)) {
                    for (other in service.mDocument.stickBindings(b.stick)) {
                        if (other != b) {
                            service.mDocument.bindings.remove(other)
                        }
                    }
                }
                b.type = type
                // A swipe is a direction, not a place: without one the engine has
                // nothing to move the finger towards, and the control turns into a
                // tap. The direction is the binding's own rule now -- the type's
                // setter gives a control that becomes a swipe the default one, and it
                // is what keeps a stick's throw out of a swipe's travel.
                if (b.type.equals(MapDocument.TYPE_FREE_LOOK)) {
                    // The control became the free look, so it is the middle mouse button
                    // now: the free look is that button and nothing else.
                    b.key = "MOUSE_MIDDLE"
                    b.code = KeyCatalog.codeOf("MOUSE_MIDDLE")
                }
                rebuildBoard()
                // The edit is saved and pushed: the game has to answer to the
                // new type now, and not at the next launch. The stick path
                // saves for itself, in makeStick().
                service.saveAndPush()
                // The sheet is still open and its own rows are now the new type's.
                openSheet(b)
            }
        }
    }
    fun dismissSheet() {
        val sheet = mSheet
        if (sheet != null) {
            sheet.dismiss()
            mSheet = null
        }
        // The sheet's composition goes with it: every choice in the sheet opens it again,
        // and a composition that is not taken down is a recomposer that is never stopped.
        mSheetPane?.destroy()
        mSheetPane = null
        mSheetControl = null
    }

    /**
     * Moves one of the look's numbers.
     *
     * <p>The layout is saved and pushed when the user lets go of the slider: a drag across the
     * track is a hundred pixels, and writing the file and calling into system_server a hundred
     * times would be a hundred writes for one change.
     */
    private fun setLookNumber(look: MapDocument.Binding, which: Int, value: Float, commit: Boolean) {
        var changed = false
        when (which) {
            EditorPanel.HORIZONTAL -> {
                changed = look.sensX != value
                look.sensX = value
                // The number is the player's own from now on, and the default leaves it
                // alone from now on.
                look.sensXGiven = true
            }
            EditorPanel.VERTICAL -> {
                changed = look.sensY != value
                look.sensY = value
                look.sensYGiven = true
            }
            EditorPanel.SYSTEM -> {
                changed = look.sensSystem != value
                look.sensSystem = value
            }
            EditorPanel.PAN_WIDTH -> {
                changed = look.panW != value
                look.panW = value
            }
            EditorPanel.PAN_HEIGHT -> {
                changed = look.panH != value
                look.panH = value
            }
            else -> Unit
        }
        if (changed) {
            mSensDirty = true
        }
        if (commit && mSensDirty) {
            mSensDirty = false
            service.saveAndPush()
        }
    }

    /** Puts the sheet's sliders and its density line back in step with the look. */
    private fun refreshSheet() {
        val look = mSheetControl ?: return
        val pane = mSheetPane ?: return
        pane.setLook(Sensitivity.position(look.sensX), Sensitivity.position(look.sensY))
        pane.setDpi(service.getString(R.string.overlay_sens_dpi, service.mouseDpi()))
    }

    /**
     * The one field the calculation needs: the mouse's dots per inch.
     *
     * <p>It is the same mouse in every game, so the number is the mapper's and not the
     * layout's: the dialog writes it down and the sheet's own line follows it.
     */
    fun askMouseDpi() {
        ComposeDialogs.number(
            service,
            title = service.getString(R.string.overlay_sens_dpi_title),
            message = service.getString(R.string.overlay_sens_dpi_message),
            initial = service.mouseDpi().toString(),
        ) { text ->
            // The service's own rule, so the two dialogs that ask for the
            // mouse's density cannot disagree about what a number means.
            service.setMouseDpi(service.parseDpi(text))
            refreshSheet()
        }
    }

    // -------------------------------------------------------------------------------------
    // The panel's cards: what the catalog asks the mapper to do
    // -------------------------------------------------------------------------------------

    /** A palette tile was tapped: the control becomes a binding on the board. */
    override fun onPaletteControl(control: GamePalette.Control) {
        // The palette's own control becomes a binding: the key, the type, the size and the
        // direction a swipe travels in.
        val b = MapDocument.bindingFromPalette(control)
        // The place is the document's own rule, and it is worked out before the control
        // joins the layout: a place is free when nothing is on it, and the control is
        // about to be on it.
        placeNew(b)
        service.mDocument.bindings.add(b)
        rebuildBoard()
        service.saveAndPush()
    }

    /**
     * Puts a new control in the place its own kind belongs in.
     *
     * <p>Every control the player adds starts at the bottom middle of the screen -- the
     * one place the thumb rests -- and the next one is a step to the side of it, so a row
     * of new controls spreads out along the bottom instead of piling up on one spot. The
     * POV is the one exception: it is the sight, and the sight is in the middle of the
     * screen.
     *
     * <p>The rule is the document's ({@link MapDocument#newControlSpot}) and this is only
     * the call: a rule of the editor's own would be a second rule, and the two would
     * disagree about where a control lands.
     */
    private fun placeNew(b: MapDocument.Binding) {
        val spot = service.mDocument.newControlSpot(b)
        b.x = spot.x
        b.y = spot.y
    }

    /**
     * The catalogue's search took or gave up the focus.
     *
     * <p>The search is a field in the card, and the card is in the editor's window -- and the
     * editor's window is `FLAG_NOT_FOCUSABLE`, because the mapper's windows must not take the
     * focus away from the game. A window that cannot take the focus cannot take the keyboard
     * either, so a field inside it cannot be typed into.
     *
     * <p>So the editor's window takes the focus **while the player is searching** and gives it
     * back when the field loses it. The game has no mouse buttons for the length of a search,
     * and it has them again the moment the search is over.
     */
    override fun onSearchFocusChanged(focused: Boolean) {
        service.mWindows.setEditorFocusable(focused)
    }

    /**
     * The catalog's "Tap" tile was tapped: add a control that taps its point, once, on a
     * press.
     *
     * <p>It is the app's own control and not one of the palette's: the palette's fifty-odd
     * are the keys a game owns, and a Tap is a kind of control the player binds to a key.
     * So it is a pseudo-tile in the catalog, the way the movement, the macro, the Multiply
     * and the Order are.
     *
     * <p>It is the plainest control there is -- one press, one tap, one place -- and it is
     * the one the palette does not have: a game that needs a tap at an odd place needs the
     * player's own.
     *
     * <p>The control is made at the bottom of the screen on a key nothing else in the layout
     * uses, and its sheet opens on it, so the key and the place are one tap away.
     */
    override fun onTapRequested() {
        val b = MapDocument.Binding()
        b.type = "tap"
        b.key = MapDocument.freeTapKey(service.mDocument)
        b.code = KeyCatalog.codeOf(b.key)
        // The name the tile on the board carries: the control is a Tap, and the board says
        // what it is.
        b.name = service.getString(R.string.catalog_tap)
        placeNew(b)
        service.mDocument.bindings.add(b)
        rebuildBoard()
        service.saveAndPush()
        openSheet(b)
    }

    /** "Macro": the library arrives with the macro engine. */
    override fun onMacroRequested() {
        service.toast(R.string.catalog_macro_soon)
    }

    /**
     * The bar's mouse button, on a layout that does not follow the mouse yet: add the
     * POV that makes it follow, and open its sheet on it.
     *
     * <p>The POV is the app's own control in the same way the movement and the macro are:
     * it is a kind of control the player binds to a key, and not one of the palette's
     * keys. It is made at the bottom of the screen and the player drags it where it
     * belongs, and the sheet opens on it so the sensitivity can be set at once.
     */
    fun addLookControl() {
        val b = MapDocument.Binding()
        b.key = "MOUSE_MOVE"
        b.code = KeyCatalog.codeOf("MOUSE_MOVE")
        b.type = MapDocument.TYPE_POV
        b.name = service.getString(R.string.overlay_sensitivity_pov)
        placeNew(b)
        service.mDocument.bindings.add(b)
        rebuildBoard()
        service.saveAndPush()
        openSheet(b)
    }

    /**
     * The catalog's "Multiply" tile was tapped: add a control that taps its point
     * while its key is held.
     *
     * <p>It is the app's own control and not one of the palette's: the palette's
     * forty-nine are the keys a game owns, and a Multiply is a kind of control the
     * player binds to a key. So it is a pseudo-tile in the catalog, the way the
     * movement and the macro are.
     *
     * <p>The control is made at the bottom of the screen, with the default count of
     * three, and the player drags it where it belongs -- the way the stick's own
     * placement does.
     */
    override fun onMultiplyRequested() {
        val b = MapDocument.Binding()
        b.type = "multiply"
        b.key = MapDocument.MULTIPLY_KEY
        b.code = KeyCatalog.codeOf(MapDocument.MULTIPLY_KEY)
        // The name the tile on the board carries: the control is a Multiply, and the
        // board says what it is.
        b.name = service.getString(R.string.catalog_multiply)
        placeNew(b)
        service.mDocument.bindings.add(b)
        rebuildBoard()
        service.saveAndPush()
    }

    /**
     * The catalog's "Order" tile was tapped: add a control that taps its points in
     * sequence, one press.
     *
     * <p>It is the app's own control and not one of the palette's: the palette's
     * forty-nine are the keys a game owns, and an Order is a kind of control the player
     * binds to a key. So it is a pseudo-tile in the catalog, the way the movement, the
     * macro and the Multiply are.
     *
     * <p>The control is made at the bottom of the screen with the default of two points,
     * and the points are laid out in a small fan around the middle so that they can be
     * told apart and dragged: ten circles in the same place are one circle.
     */
    override fun onOrderRequested() {
        val b = MapDocument.Binding()
        b.type = MapDocument.TYPE_ORDER
        b.key = MapDocument.ORDER_KEY
        b.code = KeyCatalog.codeOf(MapDocument.ORDER_KEY)
        // The name the tile on the board carries: the control is an Order, and the board
        // says what it is.
        b.name = service.getString(R.string.catalog_order)
        placeNew(b)
        service.mDocument.bindings.add(b)
        rebuildBoard()
        service.saveAndPush()
    }

    /**
     * The catalog's "Move" tile was tapped: add a stick.
     *
     * <p>This is the editor's old Stick button, moved into the catalog. The catalog is the
     * only way to add a control, the way XtMapper does it, so the button is gone and the
     * tile is here.
     */
    override fun onAddStickRequested() {
        addStick()
    }

    /** The editor's Done button: close the editor. */
    override fun onEditorDone() {
        close()
    }

    /** The gear on a look control was tapped: the sheet for that control. */
    override fun onAimSheetRequested(look: MapDocument.Binding) {
        openSheet(look)
    }

    // -------------------------------------------------------------------------------------
    // The panel's status line
    // -------------------------------------------------------------------------------------

    /**
     * The editor panel's status line: the armed package, the counters, and how long ago the
     * last injection happened.
     *
     * <p>The age is the app's own and not the blob's: the blob carries the age as of the
     * last push, and the tick calls this every second, so the readout keeps moving the way
     * it did when the engine was polled.
     *
     * @param state the engine's last answer, or null when there is none yet.
     * @param lastInjectionAt when the last injection happened, on the app's own clock.
     */
    fun updateStatus(state: StateBlob?, lastInjectionAt: Long) {
        val panel = service.mPanel ?: return
        if (state == null) {
            return
        }
        val age = if (lastInjectionAt < 0) -1L else SystemClock.uptimeMillis() - lastInjectionAt
        val when_: String
        if (lastInjectionAt == -1L) {
            when_ = service.getString(R.string.overlay_never)
        } else if (lastInjectionAt == -2L) {
            when_ = service.getString(R.string.overlay_unknown)
        } else {
            when_ = service.getString(R.string.overlay_ago, age)
        }
        // The editor's bar is Compose, so the counters go through the panel.
        panel.setStatus(service.getString(R.string.overlay_status,
                if (state.armed) MapDocument.label(state.pkg)
                        else service.getString(R.string.overlay_status_off),
                state.injected, state.dropped,
                when_))
    }

    // -------------------------------------------------------------------------------------
    // The panel's options: the overlay's own settings, which are the service's answers
    // -------------------------------------------------------------------------------------

    /**
     * A misc card option changed.
     *
     * <p>A checkbox reports 0 or 1, a slider the value it is at.
     *
     * <p>The option is the overlay's, not the editor's: the switch is in the editor and the
     * thing it switches is the overlay over the game.
     */
    override fun onMiscOptionChanged(option: String, index: Int) {
        service.onMiscOptionChanged(option, index)
    }

    /** The value a misc card option holds now. */
    override fun miscOption(option: String): Int {
        return service.miscOption(option)
    }

    /** The HUD's readouts the panel shows. */
    override fun hudItems(): Set<String> {
        return service.hudItems()
    }

    /** The player turned one of the HUD's readouts on or off. */
    override fun onHudItemChanged(item: String, shown: Boolean) {
        service.onHudItemChanged(item, shown)
    }

    /** The layout's key size, in dp. */
    override fun keySize(): Int {
        return Math.round(service.mDocument.keySizeDp)
    }

    /**
     * The player moved the key size.
     *
     * <p>The size is applied to the controls that are drawn and to the record the engine
     * gets, so a change has to redraw the board and push the layout again. The push waits
     * for the drag to end: a drag across the track is a hundred pixels, and writing the file
     * a hundred times would be a hundred writes for one change.
     */
    override fun onKeySizeChanged(dp: Int, commit: Boolean) {
        val clamped = Math.max(MapDocument.MIN_KEY_DP,
                Math.min(MapDocument.MAX_KEY_DP, dp.toFloat()))
        if (service.mDocument.keySizeDp == clamped) {
            return
        }
        service.mDocument.keySizeDp = clamped
        // The layout's key size is one of the two things a radius depends on.
        service.mDocument.refreshRadii()
        // The board is laid out again, not rebuilt: every control is measured at the layout's
        // key size when the board lays itself out, so a re-layout is the whole resize. A
        // rebuild would take every control down and build it again -- a hundred times over a
        // drag across the track, which is a hundred times more work than the size change is
        // worth.
        if (service.mBoard != null) {
            service.mBoard!!.requestLayout()
        }
        if (commit) {
            // The engine is told when the finger is lifted: the layout is written out and
            // pushed once, and not once per pixel of the drag.
            service.saveAndPush()
        }
    }

    // -------------------------------------------------------------------------------------
    // The sheet's rows: the control's own settings
    // -------------------------------------------------------------------------------------

    /** The sheet's close button was tapped: the sheet goes away. */
    override fun onDismissTapped() {
        dismissSheet()
    }

    /** A key was tapped: the key picker opens for this binding. */
    override fun onKeyTapped(binding: MapDocument.Binding) {
        pickKey(binding)
    }

    /** The type was tapped: the type picker opens. */
    override fun onTypeTapped(binding: MapDocument.Binding) {
        pickType(binding)
    }

    /**
     * The recoil's rate: the one number the recoil has, typed by the player.
     *
     * <p>The number is in hundredths of the screen a second, because a fraction of the
     * screen is not a thing a player types. The rule is the model's: the number is
     * clamped into the rate's own range, and the sheet is told to show what was written.
     */
    override fun onRecoilTapped(binding: MapDocument.Binding) {
        ComposeDialogs.number(
            service,
            title = service.getString(R.string.overlay_recoil_rate_title),
            message = service.getString(R.string.overlay_recoil_rate_message),
            initial = (MapDocument.recoilRate(binding) * 100f).toInt().toString(),
        ) { text ->
            val typed = text.toFloatOrNull()
            if (typed == null) {
                return@number
            }
            binding.dx = (typed / 100f).coerceIn(
                MapDocument.RECOIL_RATE_MIN,
                MapDocument.RECOIL_RATE_MAX,
            )
            service.saveAndPush()
            refreshSheet()
        }
    }

    /** The direction was tapped: the direction picker opens. */
    override fun onDirectionTapped(binding: MapDocument.Binding) {
        pickDirection(binding)
    }

    /**
     * The second axis of an analog stick: the axes and nothing else.
     *
     * <p>The picker used to offer the gamepad's own category, and that category holds the
     * pad's **buttons** as well as its axes. A button in an axis's place is a key and not
     * an axis: the engine packs it into a number of its own all the same, and the stick's
     * vertical axis is then an axis no pad reports -- while the board draws the stick as
     * one disc, so nothing on screen says why the stick only moves one way.
     *
     * <p>So the list is the twenty-four axes, and it is a plain list and not the key
     * picker: a fixed set of twenty-four is not a list anybody has to search.
     */
    override fun onAxisYTapped(binding: MapDocument.Binding) {
        val axes = KeyCatalog.axisNames()
        val labels = ArrayList<String>(axes.size)
        for (axis in axes) {
            labels.add(KeyCatalog.display(axis))
        }
        ComposeDialogs.list(service, service.getString(R.string.overlay_second_axis), labels) { which ->
            val key = axes[which]
            binding.axisY = key
            binding.axisYCode = KeyCatalog.codeOf(key)
            rebuildBoard()
            service.saveAndPush()
            openSheet(binding)
        }
    }

    /**
     * The dead zone around the centre of an analog stick.
     *
     * <p>The number is in hundredths of the axes' full travel, because a fraction
     * of a stick's travel is not a thing a player types. The rule is the model's:
     * the number is clamped into the dead zone's own range.
     */
    override fun onDeadzoneTapped(binding: MapDocument.Binding) {
        ComposeDialogs.number(
            service,
            title = service.getString(R.string.overlay_deadzone_title),
            message = service.getString(R.string.overlay_deadzone_message),
            initial = (binding.deadzone * 100f).toInt().toString(),
        ) { text ->
            val typed = text.toFloatOrNull()
            if (typed == null) {
                return@number
            }
            binding.deadzone = (typed / 100f).coerceIn(
                MapDocument.DEADZONE_MIN,
                MapDocument.DEADZONE_MAX,
            )
            service.saveAndPush()
            refreshSheet()
        }
    }

    /** The modifier was tapped: the modifier picker opens. */
    override fun onModifierTapped(binding: MapDocument.Binding) {
        pickModifier(binding)
    }

    /** The mouse's density was tapped: the one number the framework does not know. */
    override fun onDpiTapped() {
        askMouseDpi()
    }

    /**
     * "Match the mouse": the sensitivity that matches the mouse's density.
     *
     * <p>It is the service's rule and not a second copy of it: the editor's copy wrote the
     * raw physical number, which is not on the slider's own grid (so the sheet showed one
     * number and the file held another), and it left the system's multiplier alone (so the
     * engine ran a product the player could not see). One rule, one place.
     */
    override fun onMatchTapped(binding: MapDocument.Binding) {
        service.matchMouse()
        refreshSheet()
    }

    /**
     * The mouse's numbers are written down and the sheet is done.
     *
     * <p>The sliders write themselves when the finger comes off them, so the layout is
     * already written; this is the button that says so out loud, and it is also the way
     * to be finished with the sheet.
     */
    override fun onSaveTapped() {
        service.saveAndPush()
        service.toast(service.getString(R.string.overlay_sens_saved))
        dismissSheet()
    }

    /** The same key somewhere else on the screen. */
    override fun onAnotherPlaceTapped(binding: MapDocument.Binding) {
        addAnotherPosition(binding)
    }

    /** The control's removal. */
    override fun onDeleteTapped(binding: MapDocument.Binding) {
        dismissSheet()
        deleteBinding(binding)
    }

    /**
     * One of the look's numbers moved.
     *
     * @param binding the control the number belongs to.
     * @param which the number: the horizontal, the vertical, the system, the pan area's
     *        width or its height.
     * @param position the slider's position: the model owns the arithmetic.
     * @param commit the user let go, so the change is worth saving.
     */
    override fun onLookChanged(
        binding: MapDocument.Binding,
        which: Int,
        position: Int,
        commit: Boolean,
    ) {
        // The slider's position is the slider's own unit; the arithmetic is the model's.
        val value = when (which) {
            EditorPanel.HORIZONTAL -> Sensitivity.value(position)
            EditorPanel.VERTICAL -> Sensitivity.value(position)
            EditorPanel.SYSTEM -> Sensitivity.systemValue(position)
            EditorPanel.PAN_WIDTH -> SheetModel.panWidthValue(position)
            EditorPanel.PAN_HEIGHT -> SheetModel.panHeightValue(position)
            else -> return
        }
        setLookNumber(binding, which, value, commit)
    }

    /** The key's size moved. */
    override fun onSizeChanged(binding: MapDocument.Binding, position: Int, commit: Boolean) {
        setControlSize(binding, SheetModel.sizeValue(position))
        if (commit) {
            service.saveAndPush()
        }
    }

    /** The control's interval moved. */
    override fun onIntervalChanged(binding: MapDocument.Binding, position: Int, commit: Boolean) {
        binding.ms = SheetModel.intervalValue(position)
        if (commit) {
            service.saveAndPush()
        }
    }

    /** The Multiply control's count moved. */
    override fun onMultiplyCountChanged(
        binding: MapDocument.Binding,
        position: Int,
        commit: Boolean,
    ) {
        binding.count = SheetModel.multiplyCountValue(position)
        if (commit) {
            service.saveAndPush()
        }
    }

    /** The Multiply control's interval moved. */
    override fun onMultiplyIntervalChanged(
        binding: MapDocument.Binding,
        position: Int,
        commit: Boolean,
    ) {
        binding.ms = SheetModel.multiplyIntervalValue(position)
        if (commit) {
            service.saveAndPush()
        }
    }

    /** The Order control's number of points moved. */
    override fun onOrderPointsChanged(binding: MapDocument.Binding, count: Int) {
        val wanted = count.coerceIn(MapDocument.ORDER_POINTS_MIN, MapDocument.ORDER_POINTS_MAX)
        val points = binding.points.toMutableList()
        while (points.size > wanted) {
            points.removeAt(points.size - 1)
        }
        while (points.size < wanted) {
            // A new point goes into the fan the other points are in: the last place the
            // player's own points reach, so a point that is added is a point that can be
            // told apart from the others and dragged.
            points.add(MapDocument.fanPoints(wanted)[points.size])
        }
        binding.points = points
        rebuildBoard()
        service.saveAndPush()
        // The sheet is rebuilt on every choice, so the row that said how many points there
        // were says the new number.
        openSheet(binding)
    }

    /** One of the Order control's points had its delay changed. */
    override fun onOrderPointDelayChanged(
        binding: MapDocument.Binding,
        index: Int,
        delayMs: Int,
    ) {
        val points = binding.points.toMutableList()
        if (index < 0 || index >= points.size) {
            return
        }
        points[index] = points[index].copy(ms = delayMs)
        binding.points = points
        service.saveAndPush()
    }

    // -------------------------------------------------------------------------------------
    // The raw resource the palette is written in
    // -------------------------------------------------------------------------------------

    /** A raw resource as text: the shipped palette is JSON in res/raw. */
    private fun readRaw(resId: Int): String {
        try {
            service.resources.openRawResource(resId).use { stream ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(4096)
                while (true) {
                    val n = stream.read(buf)
                    if (n <= 0) {
                        break
                    }
                    out.write(buf, 0, n)
                }
                return String(out.toByteArray(), StandardCharsets.UTF_8)
            }
        } catch (e: IOException) {
            Log.w(AopcLog.TAG, "cannot read the raw resource: " + e.message)
            return ""
        }
    }

    companion object {
        /**
         * The size a movement control is drawn at, in dp.
         *
         * <p>The stick is the biggest control on the board, because its touch is the radius of
         * the circle it is drawn as: a small stick would put its touch outside itself, and the
         * touch would land on whatever the player had put next to it.
         */
        private const val STICK_SIZE_DP = 192f
    }
}
