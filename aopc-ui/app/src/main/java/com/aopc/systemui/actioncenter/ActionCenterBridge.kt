package com.aopc.systemui.actioncenter

import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Entry point the stock SystemUI uses to hand notification and quick-settings UI over to the
 * Action Center.
 *
 * The stock shade is suppressed on this device (see the aopc-no-stock-status-bar-or-shade
 * patch, which reads `persist.aopc.disable_system_statusbar`). Rather than leaving every stock
 * expand path dead -- a tap, the long-press gesture, the empty-space drag, a quick-settings tile,
 * an accessibility action -- that patch routes them here instead, so they open the one surface
 * this build actually shows.
 *
 * Static because the caller is framework code that has no reference to [SystemUIOverlay]'s
 * instance, and a static_libs dependency cannot be injected the way a Dagger graph could.
 */
object ActionCenterBridge {
    private val main = Handler(Looper.getMainLooper())

    private val ref = StaticRef<ActionCenterWindow>()

    /**
     * Whether the Action Center is on screen.
     *
     * The stock lock screen's pull-down reaches the Action Center through the scene
     * framework's Action Center overlay, which carries no content of its own: showing it is
     * the signal to open the window. The scene framework has to hear when the window goes
     * away again, or the overlay would stay up and the next pull-down would have nothing to
     * open.
     */
    private val showing = MutableStateFlow(false)

    /** Whether the Action Center is on screen. */
    val isShowing: StateFlow<Boolean> = showing

    /** Called once the overlay has built its window. */
    fun attach(w: ActionCenterWindow) = ref.attach(w)

    /**
     * Opens the Action Center, or does nothing if it is already open.
     *
     * Idempotent rather than a toggle on purpose: several stock expand paths can fire for one
     * user gesture (a tap racing the long-press detector, say), and a toggle would let the
     * second one close the panel the first one just opened.
     *
     * Safe to call from any thread. Stock expand requests are not guaranteed to arrive on the
     * main thread, and window mutation from a background thread throws.
     */
    fun show() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            open()
        } else {
            main.post { open() }
        }
    }

    private fun open() {
        val window = ref.get() ?: return
        window.show()
        showing.value = window.isShowing()
    }

    /**
     * Called when the Action Center's window goes away.
     *
     * The window is torn down by the panel itself -- an outside touch, the bell button, the
     * keyguard going up -- so this is the only place that learns about it.
     */
    fun onWindowDismissed() {
        showing.value = false
    }
}
