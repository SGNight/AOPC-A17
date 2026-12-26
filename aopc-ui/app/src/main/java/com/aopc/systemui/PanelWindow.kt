package com.aopc.systemui

import android.content.Context
import android.content.res.Resources
import android.graphics.PixelFormat
import android.util.Log
import android.view.View
import android.view.WindowManager
import androidx.annotation.DimenRes
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/**
 * Bottom-edge weld for dock-anchored panels (drawer, action center, calendar, battery).
 *
 * WMS already insets a BOTTOM-gravity window upward by the dock's advertised navigation-bar
 * inset (`taskbar_window_height + panel_taskbar_gap * densityScale`, see
 * TaskbarWindow.applyInsets), which is exactly what clears the dock. The inset area bottom
 * therefore sits one scaled gap above the taskbar's top edge, so negating the scaled gap
 * lands the panel flush on the dock with no dead band. Do NOT "restore" a positive gap
 * here, and do NOT shrink the advertised inset to match: the inset's gap is load-bearing
 * for Launcher3's Hotseat spacing.
 */
fun weldY(resources: Resources, densityScale: Float): Int =
    -(resources.getDimensionPixelSize(R.dimen.panel_taskbar_gap) * densityScale).toInt()

/**
 * A dimen's value in px: the size of a window.
 */
fun Resources.dimPx(@DimenRes dimen: Int): Int = getDimension(dimen).toInt()

/**
 * A dimen's value in dp: the size of a layout.
 *
 * The dp figure is what the pane scaffold's size class is taken from: a panel is an
 * overlay window, not an Activity, so there is no window metrics to ask -- the width the
 * port gives the panel is the width the layout has to work with. Both figures come from
 * the same dimen, so a window and the layout inside it can never disagree.
 */
fun Resources.dimDp(@DimenRes dimen: Int): Dp =
    with(displayMetrics) { (getDimension(dimen) / density).dp }

/**
 * Rebuild-per-toggle overlay window host. Owns add/remove/show/hide and the Compose
 * lifecycle owner; callers supply only the view factory (background, outline and
 * touch handling stay with the content, which differs per panel).
 *
 * Replaces the near-identical toggle/dismiss/lifecycle blocks that every panel window
 * carried. Windows with exit animations or reused hierarchies (drawer, overview, caption)
 * keep their own hosts -- this is for fire-and-forget panels.
 */
class PanelWindow(
    private val pluginContext: Context,
    /**
     * The host SystemUI context.
     *
     * The module runs INSIDE SystemUI, so this and the plugin context are the same
     * object: there is no separate plugin context to wrap any more, and the window
     * manager is taken from here. The parameter stays because the callers pass both
     * contexts positionally.
     */
    private val hostContext: Context,
    private val widthPx: Int,
    private val heightPx: Int,
    private val gravity: Int,
    private val x: Int = 0,
    /**
     * The window's vertical offset in px, read on every show so the weld tracks taskbar
     * resizes.
     *
     * What it is an offset *from* is the window's own gravity: a dock-anchored panel is
     * anchored at the bottom, so for it the value is a bottom offset (the dock-anchored
     * panels pass `{ weldY(resources, scale) }`), while a window with `Gravity.CENTER`
     * is anchored at the centre of the display and the value is an offset from that
     * centre -- negative moves the window up. The settings panel is the second kind: it
     * is centred and is moved up by half the dock's height so that it does not sit on
     * the dock.
     */
    private val yProvider: () -> Int = { 0 },
    /** Runs after teardown for content-owned cleanup (e.g. stopping loaders). */
    private val onDismissed: () -> Unit = {},
    /**
     * The window type.
     *
     * TYPE_APPLICATION_OVERLAY is right for a desktop panel: it sits above the apps. But its
     * layer (11) is below the keyguard's own window (TYPE_NOTIFICATION_SHADE, 17), and WMS
     * hides every window whose layer is below that one while the keyguard is up
     * (WindowState.canBeHiddenByKeyguard). A panel that has to be visible on the lock screen
     * asks for TYPE_NAVIGATION_BAR_PANEL (layer 25) instead -- the same type the dock uses.
     */
    private val windowType: Int = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
    /**
     * The window flags.
     *
     * The default set is what a dock-anchored panel needs: hardware accelerated, watching for
     * touches outside the panel, not touch-modal (so the desktop behind stays live) and not
     * focusable (so an injected BACK key is not swallowed).
     *
     * A panel that is only a readout passes FLAG_NOT_TOUCHABLE instead: it must not take the
     * touches that belong to whatever is underneath it.
     *
     * FLAG_NOT_FOCUSABLE is not optional: the panel's root is a bare View with no DecorView, so
     * a focusable panel has nothing to consume an injected KEYCODE_BACK and drops it. The drawer
     * (AllAppsWindow) builds its own window and keeps focus on purpose -- do not "fix" it here.
     */
    private val flags: Int =
        WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
) {
    private val windowManager: WindowManager =
        hostContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var root: View? = null
    private var pluginLifecycle: PluginLifecycleOwner? = null

    fun isShowing(): Boolean = root != null

    fun toggle(viewFactory: (Context) -> View) {
        if (isShowing()) {
            dismiss()
            return
        }
        show(viewFactory)
    }

    fun show(viewFactory: (Context) -> View) {
        if (isShowing()) return
        // The context the content is built with: the module lives inside SystemUI, so
        // this is SystemUI's own context and needs no wrapper around it.
        val ctx = pluginContext
        val owner = PluginLifecycleOwner().also { it.moveToResumed() }
        pluginLifecycle = owner
        val view = viewFactory(ctx)
        view.setViewTreeLifecycleOwner(owner)
        view.setViewTreeSavedStateRegistryOwner(owner)
        root = view
        windowManager.addView(
            view,
            WindowManager.LayoutParams(
                effectiveWidthPx(),
                heightPx,
                windowType,
                flags,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = this@PanelWindow.gravity
                this.x = this@PanelWindow.x
                this.y = yProvider()
                // WMS merges inset sources only from the windows *above* the target
                // (WindowState.mAboveInsetsState). A panel at the dock's own layer (25) stacks
                // above the dock, so the dock's navigationBars inset is invisible to it and the
                // weld in weldY lands on the screen edge, over the taskbar. Ask for the display's
                // raw state instead, which carries the dock's inset regardless of z-order.
                if (windowType == WindowManager.LayoutParams.TYPE_NAVIGATION_BAR_PANEL) {
                    receiveInsetsIgnoringZOrder = true
                }
            },
        )
    }

    /**
     * The window's width, capped to what the display can show.
     *
     * A panel is anchored to an edge of the display, so a width wider than the display
     * would hang off the far side of the screen. The panels are sized in dp and the
     * port's displays vary -- a panel widened for the desktop's two-pane layout is
     * still too wide for a small one -- so the width is clamped here rather than
     * trusted.
     */
    private fun effectiveWidthPx(): Int {
        val metrics = hostContext.resources.displayMetrics
        val margin = (EDGE_MARGIN_DP * metrics.density).toInt()
        val room = (metrics.widthPixels - 2 * margin).coerceAtLeast(1)
        return minOf(widthPx, room)
    }

    fun dismiss() {
        val view = root ?: return
        try {
            windowManager.removeViewImmediate(view)
        } catch (e: IllegalArgumentException) {
            Log.e(TAG, "remove panel window failed", e)
        }
        pluginLifecycle?.moveToDestroyed()
        pluginLifecycle = null
        root = null
        onDismissed()
    }

    companion object {
        private const val TAG = "PanelWindow"

        /** The breathing room kept between a panel and the display's edges. */
        private const val EDGE_MARGIN_DP = 16f
    }
}
