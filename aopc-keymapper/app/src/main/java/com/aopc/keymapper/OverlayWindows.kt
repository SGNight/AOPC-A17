package com.aopc.keymapper

import android.graphics.Rect
import android.util.Log
import android.view.View
import android.view.WindowManager

/**
 * Every window the mapper draws over a game, and the one place a window is added or removed.
 *
 * <p>The mapper owns six kinds of window: the bar, one window per control, the crosshair,
 * the handle, the HUD and the editor. They were fields on the service, added and
 * removed by two helpers in the middle of it, and the service was where the leaks of the
 * audit lived: a window that was refused stayed in its field with nothing on the screen, and
 * the crosshair was never built again.
 *
 * <p>This class owns the fields and the add/remove pair. The service decides *which* windows
 * are up; this class is the only thing that touches the window manager, so there is one
 * place where a window is added and one where it is taken away.
 */
internal class OverlayWindows(private val service: MapperService) {

    /** The window manager. It is null until the service hands it over. */
    private var mWm: WindowManager? = null

    /** The bar's window: the card over the game with the mapper's actions on it. */
    var bar: View? = null

    /** The bar's layout parameters, so the bar can be moved without being rebuilt. */
    var barParams: WindowManager.LayoutParams? = null

    /**
     * The bar's Compose pane.
     *
     * <p>It is kept beside the view on purpose: the view can be removed from the window
     * manager, but the composition behind it is only released by destroying the pane, and a
     * pane that is not held cannot be destroyed.
     */
    var barPane: OverlayBar? = null

    /** The editor's window: the board's root. */
    var editor: View? = null

    /**
     * The editor's window parameters, so its flags can be changed while it is up.
     *
     * <p>The editor's window is `FLAG_NOT_FOCUSABLE`, and a window that cannot take the focus
     * cannot take the keyboard either -- so a text field inside it cannot be typed into. The
     * catalogue's search is in the card now, and the card is in the editor's window, so the
     * editor's window has to be able to take the focus **while the player is searching** and
     * give it back the moment the search is over.
     */
    var editorParams: WindowManager.LayoutParams? = null

    /**
     * The floating handle: the way back to a hidden overlay.
     *
     * <p>It is its own window, so it survives the removal of the one it hides.
     */
    var handle: View? = null

    /** The handle's Compose pane. It is held so that it can be destroyed. */
    var handlePane: OverlayHandle? = null

    /** The HUD's window: the game's frame rate and the network's rate. */
    var hud: View? = null

    /** The HUD's layout parameters, so the HUD can be moved without being rebuilt. */
    var hudParams: WindowManager.LayoutParams? = null

    /** The HUD's pane: the Compose content of the window. */
    var hudPane: OverlayHud? = null

    /** The crosshair's window, when the crosshair is on and the keys are up. */
    var crosshair: CrosshairView? = null

    /** The play-mode windows: one per binding, in the same order as the document. */
    val controls = ArrayList<View>()

    /** Whether the play-mode windows are up right now. */
    var controlWindowsUp = false

    /** Whether the overlay is hidden behind the handle. */
    var hidden = false

    /** Hands the window manager over. The service gets it once, in onCreate. */
    fun bind(wm: WindowManager) {
        mWm = wm
    }

    /**
     * Adds a window.
     *
     * <p>A refused window is said so once and not thrown: the permission may be missing, and
     * the mapper still has to run without it.
     *
     * @return true when the window is really up. A false means the window manager refused
     *         it, and the caller has to leave no field behind: a field that holds a view
     *         that was never attached is a window that can never be shown again.
     */
    fun add(view: View?, lp: WindowManager.LayoutParams?): Boolean {
        try {
            mWm!!.addView(view!!, lp!!)
            Log.i(AopcLog.TAG, "addWindow: success type=" + lp!!.type)
            return true
        } catch (e: RuntimeException) {
            // Missing SYSTEM_ALERT_WINDOW, or a duplicate token: say so once instead of dying.
            Log.e(AopcLog.TAG, "addWindow failed: " + e.message)
            service.toast(R.string.overlay_permission)
            return false
        }
    }

    /** Takes a window away. A window that is already gone is not an error. */
    fun remove(view: View?) {
        if (view == null || view.parent == null) {
            return
        }
        try {
            mWm!!.removeViewImmediate(view)
        } catch (e: RuntimeException) {
            // Already gone.
        }
    }

    /**
     * The bounds of the display the windows are on.
     *
     * <p>Not the window's own size: the mapper's windows are the display, and a game that
     * measures its own screen has to see the display's size and not the freeform one.
     */
    fun displayBounds(): Rect {
        return mWm!!.currentWindowMetrics.bounds
    }

    /** Moves a window that is already up. */
    fun update(view: View, lp: WindowManager.LayoutParams) {
        try {
            mWm!!.updateViewLayout(view, lp)
        } catch (e: RuntimeException) {
            // The window is gone; the caller puts it back up.
            Log.e(AopcLog.TAG, "updateViewLayout failed: " + e.message)
        }
    }

    /**
     * Whether the editor's window may take the focus.
     *
     * <p>It is `FLAG_NOT_FOCUSABLE` while the game is in front: the framework sends the
     * **key** events to the *focused* window, and the mapper's windows must not take the
     * keyboard away from the game. A window that cannot take the focus cannot take the
     * keyboard either, and that is why the catalogue's search used to be a button that
     * opened a picker of its own.
     *
     * <p>The search is in the card now, so the editor's window takes the focus **while the
     * player is typing in it** and gives it back when the field loses it. The game has no
     * keyboard for the length of a search, and it has it again the moment the search is
     * over.
     *
     * <p>The **mouse** is a different matter, and the flag has nothing to do with it: the
     * mouse's button events go to the window **under the pointer**
     * (`InputDispatcher::findTouchedWindowAt`), not to the focused one. The mapper's
     * play-mode windows are `FLAG_NOT_TOUCHABLE`, so the mouse reaches the game through
     * them.
     */
    fun setEditorFocusable(focusable: Boolean) {
        val view = editor ?: return
        val params = editorParams ?: return
        val notFocusable = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        val wanted = if (focusable) {
            params.flags and notFocusable.inv()
        } else {
            params.flags or notFocusable
        }
        if (wanted == params.flags) {
            return
        }
        params.flags = wanted
        update(view, params)
    }

    companion object {
        /**
         * The one overlay type that can receive touches.
         *
         * <p>TYPE_SYSTEM_OVERLAY looks equivalent and is not: DisplayPolicy.adjustWindowParamsLw
         * force-adds FLAG_NOT_TOUCHABLE to it, so every touch on the handle, a control or the
         * editor would go to the game underneath and addView would still succeed without a word.
         */
        const val OVERLAY_TYPE = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

        /**
         * The flags of a window that must not take the touches meant for the game.
         *
         * <p>FLAG_NOT_TOUCHABLE is not optional for a control: these windows sit exactly where
         * the touches are injected, so a touchable one takes the touch the engine just injected.
         * The engine then never sees the touch the game should have got, and the circle's own
         * touch handler would press the binding again -- a loop that fires thousands of
         * injections a second and leaves the game with a finger that never lifts.
         */
        const val TOUCH_THROUGH_FLAGS =
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

        /** The bar's flags: it takes touches, and it is laid out at the top of the screen. */
        const val BAR_FLAGS =
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

        /**
         * The mouse panel's flags.
         *
         * <p>It takes the touches that land on it and leaves the rest of the screen to the
         * game: FLAG_NOT_TOUCH_MODAL is what makes the outside of the panel the game's
         * again. The panel is not focusable, so the game keeps the keyboard while the
         * player reads it.
         *
         * <p>It is a plain window and not a `Dialog`, because a `Dialog` raised from a
         * Service over a game takes no touches at all on this port.
         */
        const val PANEL_FLAGS =
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN

        /**
         * The HUD's flags.
         *
         * <p>The HUD is a readout: the player reads it and does not press it, and the touch
         * belongs to the game underneath.
         */
        const val READOUT_FLAGS =
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN

        /**
         * The editor's flags.
         *
         * <p>It takes every touch: the board is where the keys are dragged. It is the only
         * window of the mapper that is not FLAG_NOT_TOUCH_MODAL.
         */
        const val EDITOR_FLAGS =
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
    }
}
