package com.aopc.systemui

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Outline
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import java.lang.ref.WeakReference

class AllAppsWindow(
    private val mContext: Context?,
    private val hostContext: Context? = null,
    /**
     * Measured taskbar height in px. Defaults to the taskbar_window_height dimen
     * (correct until the first taskbar layout pass); SystemUIOverlay supplies the
     * live pill measurement so panels track resizes instead of hardcoded pixels.
     */
    private val taskbarHeightProvider: () -> Int = {
        mContext?.resources?.getDimensionPixelSize(R.dimen.taskbar_window_height) ?: 0
    },
    /**
     * Current taskbar icon scale (0.8-1.3). Read on every open so the drawer tracks the dock's
     * "Icon size" slider instead of carrying its own size the user cannot reach.
     */
    private val iconScaleProvider: () -> Float = { AllAppsLayout.DEFAULT_ICON_SCALE },
    /**
     * Live chrome scale (max of bar-size and icon-scale settings). The weld below must use
     * this -- the same scale TaskbarWindow advertises its inset with -- not the icon scale:
     * iconScale under-compensates whenever the bar size is set above the icon size and
     * leaves a hairline gap. Defaults to the icon scale so a caller without taskbar state
     * keeps the old behavior.
     */
    private val densityScaleProvider: () -> Float = iconScaleProvider,
) :
    View.OnClickListener {
    private val windowManager: WindowManager
    private var windowContentView: View? = null
    private var allAppsLayout: AllAppsLayout? = null
    private var pinActions: Pair<(AppData) -> Unit, (AppData) -> Boolean>? = null

    /**
     * Puts an app on the desktop. Injected like the pin actions, because the desktop
     * belongs to the launcher and the shell has to ask it.
     */
    private var desktopPinAction: ((String) -> Unit)? = null
    private var shown = false

    /** Whether the drawer is on screen right now. */
    val isOnScreen: Boolean
        get() = shown
    private val appLoaderTask: AppLoaderTask
    private val handler = H(this)
    // Compose's AbstractComposeView#onAttachedToWindow requires a LifecycleOwner
    // and SavedStateRegistryOwner attached to the view tree. Plugin-owned windows
    // added via WindowManager.addView have no Activity to provide them, so we
    // ship our own.
    private var pluginLifecycle = PluginLifecycleOwner()

    /** Built once on first open and reused; see [show]. */
    private var container: View? = null

    /**
     * Re-entrancy guard. One tap can reach [onClick] twice: once from the taskbar button, and
     * once from the open drawer's own FLAG_WATCH_OUTSIDE_TOUCH ACTION_OUTSIDE, which races
     * with it on the same gesture. Showing and then dismissing inside a single tap leaves the
     * drawer closed, which reads to the user as "the Start button does nothing".
     */
    private var opening = false

    /** Set while a dismiss is waiting for the drawer's exit transition to finish. */
    private var removePending = false

    /**
     * Whether the drawer window is currently attached. Guard for add/remove: after an
     * animated dismiss the hierarchy is kept for reuse but detached, and a press during
     * the exit must re-show without addView throwing "already added", while a repeated
     * dismiss must not removeView a window that is already gone.
     */
    private var windowAdded = false

    /** Whether [appLoaderTask] has been kicked off at least once; see [show]. */
    private var appsLoaded = false
    private var packageReceiverRegistered = false
    private var lastPackageRefreshMs = 0L
    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            // Installed/updated/uninstalled while the drawer was closed: the
            // grid is load-once, so re-resolve without reopening anything.
            // refreshApps() posts to the loader thread; setData lands on the
            // kept hierarchy even when the window is detached.
            // Debounced, and the debounce guards ONLY this reload: one app update
            // delivers REMOVED+ADDED+REPLACED, and update bursts would otherwise
            // queue a full icon re-read each.
            val now = SystemClock.uptimeMillis()
            if (now - lastPackageRefreshMs < 2000) return
            lastPackageRefreshMs = now
            refreshApps()
        }
    }

    @SuppressLint("ClickableViewAccessibility", "InflateParams")
    override fun onClick(v: View) {
        if (opening) return
        // A press that lands DURING the exit animation has to cancel the exit, not open again.
        // dismiss() clears `shown` up front but deliberately leaves the window attached until the
        // exit transition finishes, so calling show() here would addView an already-attached
        // container and throw, and the exit callback would then rip out a window we just re-added.
        val layout = allAppsLayout
        if (removePending && layout != null) {
            removePending = false
            layout.animatingOut = false
            // Bumping showToken replays the enter transition without touching the window.
            layout.showToken = layout.showToken + 1
            return
        }
        // `shown` is the single source of truth for "the drawer is on screen".
        // windowContentView is now non-null from the first build onwards (the tree is kept
        // for reuse), so testing it here would make the drawer permanently un-openable.
        if (shown) {
            dismiss()
            return
        }
        opening = true
        try {
            show()
        } finally {
            opening = false
        }
    }

    private fun show() {
        // Null context opens nothing: every dereference below would throw on
        // SystemUI's main thread and restart SystemUI instead of just a drawer.
        mContext ?: return
        // Pull the taskbar's current icon scale in before anything reads geometry, so the drawer
        // is sized and drawn at the same multiplier the dock is using. On the first open there is
        // no layout yet; generateLayoutParams below still gets the right number.
        // Same for night mode: the tree is built once and reused, so push the CURRENT uiMode
        // from the host app's resources on every open -- an ambient read inside the
        // composition would stay frozen at first-open and ignore later theme switches.
        val iconScale = iconScaleProvider()
        allAppsLayout?.iconScale = iconScale
        allAppsLayout?.darkTheme = isNightNow()
        val layoutParams = generateLayoutParams(mContext, windowManager, iconScale)
        // Build the popup hierarchy programmatically. Inflating layout_all_apps.xml
        // would resolve <com.aopc.systemui.AllAppsLayout> through the inflating
        // classloader, and findViewById can then hand back a view whose Class for the
        // same FQCN is not the one this module was compiled against.
        // See the same mitigation in SystemUIOverlay.kt for AppStateLayout.
        //
        // One context serves everything. The module is linked INTO SystemUI, so the
        // context this window is given IS SystemUI's own context -- a real
        // Application -- and there is no plugin context left to delegate to. That
        // also means the application-level APIs Compose invokes on
        // getApplicationContext() are satisfied by it directly:
        //   * WindowRecomposer calls applicationContext.getContentResolver()
        //   * AndroidCompositionLocals calls applicationContext.registerComponentCallbacks
        // So the wrapper that used to delegate just those surfaces is gone.
        val ctx: Context = mContext
        // Build the view tree exactly once and keep it. Reconstructing it on every open was
        // what threw "The specified child already has a parent": the fresh AllAppsLayout came
        // back from its own constructor already parented, and the `as? ViewGroup` detach only
        // helps when the parent IS a ViewGroup, so it silently no-opped. add/remove the window
        // instead -- the hierarchy is immutable from here on.
        //
        // There is deliberately no RelativeLayout wrapper. The drawer window's root IS the
        // AllAppsLayout (a FrameLayout that already fills), so the nesting bought nothing but
        // one more addView on the failure path.
        if (container == null) {
            // The drawer is one column: the search pill, the grid and the bottom row. Its
            // width comes from R.dimen.all_apps_window_width, which is measured for the grid
            // and nothing else.
            val drawer = AllAppsLayout(ctx)
            drawer.id = R.id.all_apps_layout
            drawer.iconScale = iconScale
            drawer.darkTheme = isNightNow()
            // Install lifecycle + saved-state owners so Compose can build a recomposer.
            // Built once and left RESUMED for the life of the overlay: a LifecycleRegistry
            // cannot climb back up from DESTROYED, and rebuilding the owner per show is
            // only safe while the tree itself is discarded too.
            pluginLifecycle.moveToResumed()
            drawer.setViewTreeLifecycleOwner(pluginLifecycle)
            drawer.setViewTreeSavedStateRegistryOwner(pluginLifecycle)
            drawer.setDispatchHandler(handler)
            applyPinActions(drawer)
            drawer.onSettingsClick = { onSettingsClick?.invoke() }
            // The lock button: the shell has to hear about it before the drawer closes, because
            // closing it hands the screen back to the app behind, which unpins the taskbar.
            drawer.onLockRequest = { onLockRequest?.invoke() }
            // Fires once the exit transition has finished composing out; only then is it safe to
            // drop the window, otherwise the drawer would disappear mid-animation.
            drawer.onExitFinished = {
                if (removePending) {
                    removePending = false
                    removeDrawerWindow()
                }
            }
            drawer.elevation = mContext.resources.getInteger(R.integer.all_apps_elevation).toFloat()
            drawer.setOnTouchListener { _: View?, event: MotionEvent ->
                // A click away closes the drawer; a pointer gesture does not. A two-finger
                // scroll on the touchpad left a stale fling behind, and the next touch of the
                // pad was turned into a synthetic touch by the input stack -- which closed the
                // drawer without the user having clicked anything. See isRealOutsidePress.
                if (isRealOutsidePress(event)) {
                    dismiss()
                }
                false
            }
            val taskbarCornerRadius =
                mContext.resources.getDimension(R.dimen.taskbar_corner_radius)
            drawer.outlineProvider =
                object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        // Top corners only, rounded at the dock pill's own radius so the
                        // drawer's top edge continues the dock's curve. The bottom stays
                        // square and the drawer sits flush on the dock (weldY) -- it does
                        // not float. Rounding all four corners is what made it
                        // read as an unrelated card. Outline has no per-corner setRoundRect
                        // overload, so the path is built by hand.
                        val w = view.width.toFloat()
                        val h = view.height.toFloat()
                        val r = taskbarCornerRadius
                        val path = Path().apply {
                            moveTo(0f, h)
                            lineTo(0f, r)
                            quadTo(0f, 0f, r, 0f)
                            lineTo(w - r, 0f)
                            quadTo(w, 0f, w, r)
                            lineTo(w, h)
                            close()
                        }
                        outline.setPath(path)
                    }                }
            drawer.clipToOutline = true
            drawer.setData(appLoaderTask.allApps)
            Log.d(TAG, "built drawer, parent=${drawer.parent} attached=${drawer.isAttachedToWindow}")
            this.container = drawer
            windowContentView = drawer
            allAppsLayout = drawer
        }
        // The pin actions can be wired after the drawer was built -- the overlay
        // hands them over once the taskbar state exists -- so they are pushed on
        // every open, not only on the first build.
        allAppsLayout?.let { applyPinActions(it) }
        // Theme-matching backdrop on every open, not just first build: the tree is reused,
        // so a backdrop set once goes stale across theme switches. Black/white brackets the
        // real surfaceContainer for the 2-3 frames before Compose's first frame (the enter
        // transition starts hidden). Covers first build too.
        // REMOVED: solid backdrop caused laggy appearance.
        // Re-press during the exit animation re-shows without re-adding: the window
        // is still attached until onExitFinished drops it. Unconditional addView
        // threw "already added" here and left the drawer dead.
        if (!windowAdded) {
            windowManager.addView(container ?: return, layoutParams)
            windowAdded = true
        }
        // Query the launcher ONCE, not on every open. Each run re-reads every app's icon and
        // rebuilds every AppData, which hands setData a fresh list and re-rasterises the whole
        // grid; repeating that per press is what made rapid taps on Start stutter and then
        // freeze SystemUI. Once loaded, opening the drawer is just addView. refreshApps() stays
        // the explicit invalidation path (themed icons, configuration change).
        //
        // The loader itself was started with the window (see init), so by the time the drawer
        // is opened the list is normally already there. This is only the fallback for a load
        // that is still running, and the loader ignores a start while one is in flight.
        if (!appsLoaded) {
            appsLoaded = true
            if (!appLoaderTask.hasLoaded) {
                appLoaderTask.start()
            }
        }
        // Retry here if registration failed at startup; the normal path registers in init.
        if (!packageReceiverRegistered) registerPackageReceiver()
        shown = true
        onVisibilityChanged?.invoke(true)
        removePending = false
        // Replay the enter transition. The tree is built once and reused, so bumping the token is
        // what makes the drawer animate up on every press.
        allAppsLayout?.let {
            it.animatingOut = false
            it.showToken = it.showToken + 1
        }
    }

    private fun generateLayoutParams(
        context: Context?,
        windowManager: WindowManager,
        iconScale: Float,
    ): WindowManager.LayoutParams {
        val resources = context?.resources ?: return WindowManager.LayoutParams(0, 0)
        val windowWidth = resources.dimPx(R.dimen.all_apps_window_width)
        // Height is DERIVED from the content -- chrome + visible rows at the current icon scale --
        // not a fixed fraction of the display. A blind 0.5 * heightPixels silently clipped the
        // grid to fewer rows than all_apps_visible_rows promises (it showed 5 of 6), and growing
        // the icons to 130% would have clipped it further. Clamped to the space actually above
        // the dock so a very tall requested grid degrades to "as much as fits" instead of
        // running off the top of the screen.
        val rows = resources.getInteger(R.integer.all_apps_visible_rows)
        val chromePx = resources.getDimension(R.dimen.all_apps_chrome_height)
        val requestedPx = (chromePx + rows * allAppsRowHeightPx(resources, iconScale)).toInt()
        val taskbarPxForClamp =
            taskbarHeightProvider().takeIf { it > 0 }
                ?: resources.getDimensionPixelSize(R.dimen.taskbar_window_height)
        val maxPx = (resources.displayMetrics.heightPixels - taskbarPxForClamp).coerceAtLeast(1)
        val windowHeight = requestedPx.coerceIn(1, maxPx)
        val layoutParams =
            WindowManager.LayoutParams(
                windowWidth,
                windowHeight,
                WindowManager.LayoutParams.TYPE_SYSTEM_DIALOG,
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    // `SOFT_INPUT_STATE_*` only governs the initial show/hide of the IME.
                    // Once the user taps a focusable text field, the IME comes up regardless,
                    // and on this small plugin window it covers the trailing clear icon at the
                    // right edge of the search field. Boringdroid assumes a HW keyboard, so we
                    // want the IME suppressed for the whole lifetime of this window.
                    // `FLAG_ALT_FOCUSABLE_IM`, combined with a focusable window, inverts the
                    // default behavior: the window still takes input focus (so Compose's
                    // `focusRequester` works and HW keystrokes route to the focused field) but
                    // the IME is treated as if the window weren't focusable — so it never
                    // shows. Same effect as an Activity with `android:windowSoftInputMode` of
                    // `stateAlwaysHidden` combined with the input method being "detached".
                    WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM,
                // TRANSLUCENT, like every other window in the module: RGB_565 has no
                // alpha channel at all, so the drawer could not fade against the
                // wallpaper behind it and its colours banded.
                PixelFormat.TRANSLUCENT,
            )
        layoutParams.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
        // Anchor horizontally on the Start button rather than screen centre: the dock's Start
        // button is on the LEFT (Taskbar.kt puts it first in the row), so a screen-centred
        // drawer left the two visually unconnected. Gravity.START with an explicit x, not
        // CENTER_HORIZONTAL.
        // Welded to the dock: WMS already insets this TYPE_SYSTEM_DIALOG upward by
        // the dock's advertised navigationBars inset (taskbar_window_height +
        // panel_taskbar_gap, see TaskbarWindow.applyInsets), which is exactly what clears
        // the dock. Siblings (ActionCenter/CalendarClock/Battery) add panel_taskbar_gap
        // on top for a breathing gap; the drawer deliberately does NOT -- it sits flush
        // on the taskbar with no dead band. Do not "restore" a gap here.
        layoutParams.gravity = Gravity.BOTTOM or Gravity.START
        // Start's left edge is the window padding plus the row padding, so its centre is those
        // two plus half the button width.
        // The half-width is deliberately UNSCALED. Taskbar.kt sizes StartButton as
        // start_button_size * iconFactor, but iconFactor is iconScale / densityScale and
        // densityScale is max(barSizeSetting, iconScale), so iconFactor is at most 1 and is
        // exactly 1 at the defaults (auto-size off -> bar size 1.0, icon size at its 1.3
        // ceiling -> densityScale 1.3). Scaling the half-width by iconScale instead was wrong:
        // it pushed the drawer ~8px RIGHT of the button's centre at the defaults.
        // It drifts in one direction only: if the bar (or auto-resolution) size is set above
        // the icon size, densityScale > iconScale, iconFactor < 1 and the button shrinks while
        // this x stays put -- up to start_button_size/2 px off at iconFactor 0.
        layoutParams.x =
            resources.getDimensionPixelSize(R.dimen.taskbar_window_padding_horizontal) +
                resources.getDimensionPixelSize(R.dimen.taskbar_row_padding_horizontal) +
                resources.getDimensionPixelSize(R.dimen.start_button_size) / 2
        // Welded to the dock: shared helper, same one the PanelWindow siblings use.
        // See weldY: the advertised inset already clears the dock, so negating the
        // scaled gap lands the drawer flush on the taskbar's top edge. Do not
        // "restore" a positive gap here.
        layoutParams.y = weldY(resources, densityScaleProvider())
        Log.d(TAG, "All apps window location (" + layoutParams.x + ", " + layoutParams.y + ")")
        return layoutParams
    }

    /** Detaches the drawer window. Shared by the direct-dismiss path and the exit-animation callback. */
    private fun removeDrawerWindow() {
        try {
            windowManager.removeViewImmediate(windowContentView)
        } catch (e: IllegalArgumentException) {
            Log.e(TAG, "Catch exception when remove all apps window", e)
        } finally {
            windowAdded = false
        }
        allAppsLayout?.animatingOut = false
    }

    /**
     * Wire the drawer's long-press pin menu to the taskbar's pin state. Stored rather than
     * applied immediately: [allAppsLayout] only exists between show() and dismiss(), and the
     * overlay calls this once at startup, long before the drawer is first opened.
     */
    fun setPinActions(toggle: (String) -> Unit, isPinned: (String) -> Boolean) {
        pinActions =
            { app: AppData -> app.packageName?.let(toggle); Unit } to
                { app: AppData -> app.packageName?.let(isPinned) == true }
    }

    /**
     * Wire the drawer's "put this app on the desktop" action.
     *
     * The desktop is the launcher's own workspace, so the drawer cannot write to it:
     * it asks, and the launcher does the work. The package only: the launcher puts
     * the icon on the first free cell of the current page.
     */
    fun setDesktopPinAction(pin: (String) -> Unit) {
        desktopPinAction = pin
    }

    /** Opens the taskbar settings panel. Injected by the overlay like the pin actions. */
    var onSettingsClick: (() -> Unit)? = null

    /**
     * Fired the moment the user asks to lock, before the drawer closes.
     *
     * The shell takes the taskbar down on this, rather than waiting
     * to notice the keyguard: the keyguard takes a moment to come up, and in the meantime the
     * drawer would have closed and the app behind it would have unpinned the taskbar.
     */
    var onLockRequest: (() -> Unit)? = null

    /**
     * Fired with `true` when the drawer opens and `false` when it closes.
     *
     * The taskbar uses this to stay on screen while the drawer is up: the drawer is the only
     * way back from a fullscreen app, so the taskbar has to be there with it.
     */
    var onVisibilityChanged: ((Boolean) -> Unit)? = null

    /**
     * Watches package changes for the lifetime of this window, so apps preloaded or
     * installed after SystemUI starts reach the load-once grid. Registered in init, not
     * on the first drawer open: by then the boot's package broadcasts are already gone.
     */
    private fun registerPackageReceiver() {
        if (packageReceiverRegistered) return
        val packageFilter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        // Check the call, not registerReceiver's return value: package broadcasts are not
        // sticky, so it is always null. Set the flag only on success so a failed attempt
        // can be retried.
        try {
            mContext?.registerReceiver(packageReceiver, packageFilter)
            packageReceiverRegistered = true
        } catch (e: Exception) {
            Log.e(TAG, "package receiver not registered, will retry on next open", e)
        }
    }

    private fun applyPinActions(layout: AllAppsLayout) {
        pinActions?.let { (toggle, isPinned) ->
            layout.onPinToggle = toggle
            layout.isPinnedApp = isPinned
        }
        desktopPinAction?.let { pin ->
            layout.onPinToDesktop = { app -> app.packageName?.let { pin(it) } }
        }
    }

    /** Re-runs the loader task so the AllApps grid re-resolves icons (used by themed-icon toggle). */
    fun refreshApps() {
        appsLoaded = true
        // Forced: the icons have to be read again, and the loader skips a start while a
        // load is running -- a forced one is remembered and run when that load is done.
        appLoaderTask.start(force = true)
    }

    fun dismiss() {
        // CLOSE_SYSTEM_DIALOGS is broadcast for many reasons unrelated to us
        // (home press, power menu, volume dialog). Without this guard every
        // boot would call removeViewImmediate(null) and then try to drive the
        // untouched LifecycleRegistry from INITIALIZED → DESTROYED, which is
        // not a legal transition.
        if (!shown) return
        // Clear the toggle state FIRST. The animated path below returns without
        // touching it, which used to leave shown=true on a detached window --
        // every later press re-ran dismiss on nothing and the drawer never
        // reopened until SystemUI restarted.
        shown = false
        onVisibilityChanged?.invoke(false)
        val layout = allAppsLayout
        if (layout != null) {
            // Already on its way out: the exit callback will remove the window. Falling through
            // here would tear it down mid-animation.
            if (layout.animatingOut) return
            // Play the exit transition first and let the layout tell us when it has finished;
            // removing the window immediately would make the drawer vanish instead of going down.
            layout.animatingOut = true
            layout.dismissToken = layout.dismissToken + 1
            removePending = true
            return
        }
        removePending = false
        removeDrawerWindow()
        // The hierarchy is deliberately KEPT. Rebuilding it per open is what made the drawer
        // unreliable, and the lifecycle owner has to survive too -- a LifecycleRegistry parked
        // at DESTROYED can never go back to RESUMED. Only the window itself is torn down.
    }

    /**
     * Minimal [LifecycleOwner] + [SavedStateRegistryOwner] for the plugin's WindowManager-attached
     * popup. Compose requires both on the view tree; there's no Activity to provide them here, so
     * we hand-drive the lifecycle to RESUMED while the window is shown and to DESTROYED on dismiss.
     */

    private fun notifyLoadSucceed() {
        // The layout only exists between show() and dismiss(), but H_LOAD_SUCCEED is posted by
        // AppLoaderTask and can land outside that window. An `!!` here crashed SystemUI's main
        // thread, which restarts SystemUI and produced a 67-fatal KeyguardService storm.
        allAppsLayout?.setData(appLoaderTask.allApps)
    }

    // The no-arg Handler() constructor is deprecated because it binds to whatever Looper the
    // creating thread happens to have; this is always SystemUI's main thread.
    private class H(allAppsWindow: AllAppsWindow?) : Handler(Looper.getMainLooper()) {
        private val allAppsWindow: WeakReference<AllAppsWindow?>

        override fun handleMessage(msg: Message) {
            when (msg.what) {
                HandlerConstant.H_LOAD_SUCCEED ->
                    runMethodSafely { it.notifyLoadSucceed() }
                HandlerConstant.H_DISMISS_ALL_APPS_WINDOW ->
                    runMethodSafely { it.dismiss() }
                else -> {
                    // Do nothing
                }
            }
        }

        private fun runMethodSafely(method: (AllAppsWindow) -> Unit) {
            // Read the WeakReference exactly once: the old `if (get() != null) method.run(get())`
            // re-read it, and a GC in between turned the `!!` in each callback into an NPE
            // that killed SystemUI's main thread. Non-null signature, so the
            // callbacks below need no dereference at all.
            val window = allAppsWindow.get() ?: return
            method(window)
        }

        init {
            this.allAppsWindow = WeakReference(allAppsWindow)
        }
    }

    companion object {
        private const val TAG = "AllAppsWindow"
    }

    /**
     * Current night mode from the host SystemUI app's resources, which always carry the
     * live uiMode. Falls back to the plugin context. Never rely on the drawer's own
     * composition-local read here: that is exactly the value that goes stale.
     */
    private fun isNightNow(): Boolean {
        val res = (hostContext ?: mContext)?.resources ?: return false
        return res.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
    }

    init {
        windowManager = (mContext?.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)
            ?: error("AllAppsWindow constructed with null context")
        appLoaderTask = AppLoaderTask(mContext, handler)
        registerPackageReceiver()
        // The app list is read in the BACKGROUND from the moment the shell starts, not from
        // the first press of the Start button. Reading every app's icon is the slow half of
        // the drawer's load, and the user is not waiting for it: by the time the drawer is
        // opened the list is normally already there, so the grid comes up filled instead of
        // on a spinner. It runs on the loader's own thread, so it costs the boot nothing.
        appLoaderTask.start()
    }
}
