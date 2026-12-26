package com.aopc.systemui.wm

import android.annotation.SuppressLint
import android.app.WindowConfiguration
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowInsets
import android.view.WindowManager
import android.window.WindowContainerToken
import android.window.WindowContainerTransaction
import android.window.WindowOrganizer

/**
 * Stateless task-control surface shared by the window caption and the taskbar context menu. The
 * three operations mirror the WMShell caption buttons:
 *
 *  - [close]    — analogue of `TaskOperations.closeTask`.
 *  - [minimize] — analogue of `TaskOperations.minimizeTask`, plus a home-launch fallback so a
 *                 user-initiated minimise from outside WMShell never leaves an empty screen
 *                 when the reorder gets coalesced by the transition layer.
 *  - [toggleFullscreen] — the caption's middle button and the taskbar's Maximize/Restore item:
 *                       a window becomes the whole display, and the whole display becomes a
 *                       window. Analogue of `TaskOperations.maximizeTask` (legacy decor) or
 *                       `DesktopTasksController.toggleDesktopTaskSize` (modern desktop-mode
 *                       decor). The variant is chosen by reading
 *                       `persist.wm.debug.desktop_mode[_2]` — same condition
 *                       `DesktopModeStatus.isAnyEnabled` uses to pick the WMShell decor.
 *  - [restoreToWindow] — the desktop's own restore path: a fullscreen task becomes a window with
 *                       the desktop's geometry. The framework's Esc handler asks for it.
 *  - [setWindowBounds] — the caption's drag: the window goes exactly where the pointer left it.
 *  - [applyLaunchMode] — a task's launch mode, without a toggle.
 */
class TaskActions(
    private val pluginContext: Context,
    private val hostContext: Context,
    /**
     * Called shortly (~150ms) after [toggleFullscreen] applies its WCT, on the main thread. The
     * WCT-only path bypasses WMShell's shell-transition wrapper, so
     * `TaskStackChangeListener.onTaskStackChanged` does NOT fire for in-place windowing-mode
     * flips or bounds changes. Callers that observe task state through that listener need this
     * hook to re-poll once AMS has committed the change. The 150ms delay is grounded in
     * observed WMShell-handler latency between WCT submission and the resulting task-info
     * update being visible via `ActivityManager.getRunningTasks`.
     *
     * [close] and [minimize] don't need this — task removal and home-to-front naturally
     * trigger `onTaskRemoved` / `onTaskMovedToFront` callbacks.
     */
    private val onWctApplied: () -> Unit = {},
) {
    private val windowOrganizer = WindowOrganizer()
    private val mainHandler = Handler(Looper.getMainLooper())

    fun close(token: WindowContainerToken) {
        val wct = WindowContainerTransaction().removeTask(token)
        apply(wct, "close")
    }

    fun minimize(token: WindowContainerToken) {
        // onTop = false
        val wct = WindowContainerTransaction().reorder(token, false)
        apply(wct, "minimize")
        val home =
            Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            hostContext.startActivity(home)
        } catch (e: SecurityException) {
            Log.w(TAG, "could not launch home as minimise fallback", e)
        }
    }

    /**
     * Put [token]'s task into [mode] (a [WindowConfiguration] `WINDOWING_MODE_*` value) without
     * toggling. Used to restore a remembered launch mode and to launch games fullscreen (see
     * `TaskFullscreenMonitor`): tasks are created in the display's default mode (FREEFORM,
     * `device.mk`) and have to be moved afterwards.
     *
     * This mirrors AOSP's `TaskOperations.maximizeTask`
     * (frameworks/base/libs/WindowManager/Shell/.../windowdecor/TaskOperations.java) exactly, and
     * [toggleFullscreen]'s non-desktop path delegates here rather than repeating it.
     *
     * The `UNDEFINED` collapse is the load-bearing part. When [mode] equals [displayMode] (the
     * built-in panel is fixed FULLSCREEN, so a FULLSCREEN target usually does), submitting
     * `setWindowingMode(mode)` leaves the task with an explicit mode override that duplicates the
     * display state -- WMS does not reparent the surface to the display root, so the task's freeform
     * surface stays in place and shows a black underlay where the fullscreen bounds extend past
     * the old freeform rect. `UNDEFINED` tells WMS "inherit from parent", which triggers the
     * surface re-parent / bounds-inherit path. A mode that differs from [displayMode] is passed
     * through as-is: there is no override to collapse.
     */
    fun applyLaunchMode(token: WindowContainerToken, mode: Int, displayMode: Int) {
        val effective =
            if (mode == displayMode) WindowConfiguration.WINDOWING_MODE_UNDEFINED else mode
        val wct = WindowContainerTransaction().setWindowingMode(token, effective)
        if (mode == WindowConfiguration.WINDOWING_MODE_FULLSCREEN) {
            // Null used to clear bounds; A17's setBounds is @NonNull and
            // WindowConfiguration.setBounds(null) is setEmpty() -- Rect() is identical.
            wct.setBounds(token, Rect())
        }
        apply(wct, "applyLaunchMode($mode)")
    }

    /**
     * Put [token]'s task into a WINDOW: freeform, with [bounds].
     *
     * This is the desktop's restore path, and it is the shell's because the geometry of a
     * window is the shell's business: how big a window is, where it sits and what its
     * title bar looks like are the desktop's decisions, not the framework's. The
     * framework's Esc handler asks for it (the aopc-esc-asks-the-shell-for-a-real-window
     * patch), which is why the restore lives here.
     *
     * Both halves are needed. The mode alone leaves the task where it was: a task that
     * was fullscreen keeps its fullscreen bounds when it becomes freeform, so the app
     * stayed exactly the same size and nothing on the screen changed. The bounds alone
     * do nothing either -- the task has to stop being fullscreen for the window to be a
     * window.
     *
     * The mode goes first in the same transaction: [setBounds] is a no-op on a task that
     * is still fullscreen.
     */
    fun restoreToWindow(token: WindowContainerToken, bounds: Rect) {
        val wct =
            WindowContainerTransaction()
                .setWindowingMode(token, WindowConfiguration.WINDOWING_MODE_FREEFORM)
                .setBounds(token, bounds)
        apply(wct, "restoreToWindow")
        mainHandler.postDelayed(onWctApplied, WCT_OBSERVE_DELAY_MS)
    }

    /**
     * The rectangle a task gets when it becomes a window.
     *
     * Four fifths of the display, centred. Big enough to be the app you are working in,
     * small enough that the desktop is still visible around it -- which is the whole
     * point of a window on a desktop.
     *
     * The stable area is the display without the stock status bar, so a window never
     * starts under it (the window manager shifts such a request down, which would move
     * the window out of the caption's reach).
     */
    fun windowBounds(): Rect = defaultWindowBounds(stableDisplayBounds(pluginContext))

    /**
     * Put the task's window at exactly [bounds].
     *
     * The caption computes the rectangle while the pointer is down: the task's own bounds
     * reach the shell on a poll, and the poll is up to half a second behind a drag that
     * is still in flight, so a delta applied to the polled rectangle would move the
     * window back and forth. The rectangle that goes in is absolute, so it is the same
     * answer however late the poll is.
     */
    fun setWindowBounds(token: WindowContainerToken, bounds: Rect) {
        val wct = WindowContainerTransaction().setBounds(token, bounds)
        apply(wct, "setWindowBounds")
    }

    /**
     * Toggle a task between a window and the whole display.
     *
     * This is what the taskbar's Maximize/Restore item and the window caption's middle
     * button both do, so the two agree on what a window is.
     *
     * The desktop-mode prototypes are the one exception: when they are on, WMShell draws
     * its own caption and asks for its own two rectangles, and the shell must not fight
     * it for the geometry.
     */
    fun toggleFullscreen(
        token: WindowContainerToken,
        currentMode: Int,
        currentBounds: Rect,
        displayMode: Int,
    ) {
        if (isDesktopModeEnabled()) {
            val stable = stableDisplayBounds(pluginContext)
            val wct = WindowContainerTransaction()
            if (currentBounds == stable) {
                wct.setBounds(token, defaultDesktopBounds(stable))
            } else {
                wct.setBounds(token, stable)
            }
            apply(wct, "toggleFullscreen")
            mainHandler.postDelayed(onWctApplied, WCT_OBSERVE_DELAY_MS)
        } else if (currentMode == WindowConfiguration.WINDOWING_MODE_FULLSCREEN) {
            // restoreToWindow posts the refresh itself.
            restoreToWindow(token, windowBounds())
        } else {
            applyLaunchMode(token, WindowConfiguration.WINDOWING_MODE_FULLSCREEN, displayMode)
            mainHandler.postDelayed(onWctApplied, WCT_OBSERVE_DELAY_MS)
        }
    }

    /**
     * Put the task's window at [position] of the display.
     *
     * **A snapped window is a window.** The mode goes to FREEFORM in the same transaction as
     * the bounds, because a fullscreen task ignores a bounds request: the bounds would land
     * and the window would stay the size of the screen. So a task that was maximised comes
     * back as a half-screen window, which is what a desktop does.
     *
     * The rectangle is the *stable* area -- the display without the stock status bar -- so a
     * snapped window never starts under the status bar, the same rule the restored window
     * follows (see [windowBounds]).
     */
    fun snapTask(token: WindowContainerToken, position: SnapPosition) {
        val stable = stableDisplayBounds(pluginContext)
        val wct =
            WindowContainerTransaction()
                .setWindowingMode(token, WindowConfiguration.WINDOWING_MODE_FREEFORM)
                .setBounds(token, snapBounds(stable, position))
        apply(wct, "snapTask($position)")
        mainHandler.postDelayed(onWctApplied, WCT_OBSERVE_DELAY_MS)
    }

    /**
     * The desktop's own window rectangle: [WINDOW_AREA_PERCENT] of the stable area, centred.
     *
     * A different number from [defaultDesktopBounds] on purpose: that one is the stock
     * WMShell desktop-mode default (840x630dp), which belongs to the desktop-mode
     * prototypes and is off on this port. This one is the port's own window size.
     */
    private fun defaultWindowBounds(stable: Rect): Rect {
        val width = stable.width() * WINDOW_AREA_PERCENT / 100
        val height = stable.height() * WINDOW_AREA_PERCENT / 100
        val bounds = Rect(0, 0, width, height)
        bounds.offset(stable.centerX() - bounds.centerX(), stable.centerY() - bounds.centerY())
        return bounds
    }

    private fun defaultDesktopBounds(stable: Rect): Rect {
        val density =
            pluginContext.resources.displayMetrics.densityDpi.toFloat() /
                DisplayMetrics.DENSITY_DEFAULT
        val width = (DESKTOP_MODE_DEFAULT_WIDTH_DP * density + 0.5f).toInt()
        val height = (DESKTOP_MODE_DEFAULT_HEIGHT_DP * density + 0.5f).toInt()
        val bounds = Rect(0, 0, width, height)
        bounds.offset(stable.centerX() - bounds.centerX(), stable.centerY() - bounds.centerY())
        return bounds
    }

    private fun apply(wct: WindowContainerTransaction, label: String) {
        try {
            windowOrganizer.applyTransaction(wct)
        } catch (e: RuntimeException) {
            Log.w(TAG, "$label transaction failed", e)
        }
    }

    companion object {
        private const val TAG = "TaskActions"
        // Same constants as wm/shell/desktopmode/DesktopTasksController.kt.
        private const val DESKTOP_MODE_DEFAULT_WIDTH_DP = 840
        private const val DESKTOP_MODE_DEFAULT_HEIGHT_DP = 630
        // How much of the display a restored window takes, in percent. See windowBounds().
        private const val WINDOW_AREA_PERCENT = 80
        // Empirically: ~50ms minimum observed between WCT submission and AMS having the new
        // task-info; 150ms is a comfortable cushion that's still imperceptible to the user.
        private const val WCT_OBSERVE_DELAY_MS = 150L
    }
}

/**
 * Where a window goes when it is snapped.
 *
 * The two halves and the four quarters of the display, the way a desktop's snap layouts
 * offer them.
 */
enum class SnapPosition {
    LEFT,
    RIGHT,
    TOP_LEFT,
    TOP_RIGHT,
    BOTTOM_LEFT,
    BOTTOM_RIGHT,
}

/**
 * The rectangle [position] of the display [stable] covers.
 *
 * The halves split the width and the quarters split both, so a quarter is exactly a half
 * of a half -- the numbers agree, which is what makes a snapped window's own edges line up
 * with the window next to it.
 */
internal fun snapBounds(stable: Rect, position: SnapPosition): Rect {
    val w = stable.width()
    val h = stable.height()
    val l = stable.left
    val t = stable.top
    return when (position) {
        SnapPosition.LEFT -> Rect(l, t, l + w / 2, t + h)
        SnapPosition.RIGHT -> Rect(l + w / 2, t, l + w, t + h)
        SnapPosition.TOP_LEFT -> Rect(l, t, l + w / 2, t + h / 2)
        SnapPosition.TOP_RIGHT -> Rect(l + w / 2, t, l + w, t + h / 2)
        SnapPosition.BOTTOM_LEFT -> Rect(l, t + h / 2, l + w / 2, t + h)
        SnapPosition.BOTTOM_RIGHT -> Rect(l + w / 2, t + h / 2, l + w, t + h)
    }
}

/**
 * The display rectangle a maximised task fills.
 *
 * This is the whole display below the stock status bar, and it is the same rectangle the
 * WMShell caption's maximise button asks for (`DisplayLayout.getDesktopModeWindowBounds`),
 * so that both ways of maximising a window land on the same bounds -- and so that the
 * caption can tell a maximised window from a freeform one.
 *
 * The bottom inset is deliberately not part of it. The only navigation bar on this port is
 * the aopc-ui taskbar itself, and it advertises itself as a dynamic navigationBars inset
 * (88 pixels). Subtracting that inset here produced a rectangle one taskbar-height short
 * of the bottom of the screen -- a dead band under the window -- and a rectangle that
 * changed shape the moment the taskbar auto-hid under the maximised window.
 *
 * The status bar is part of it: the window manager shifts a request that starts above the
 * stable area down to it, so a request for the raw top of the display ends up below the
 * bottom of the screen.
 *
 * Top-level taking a [Context] rather than a member, because `TaskbarState` needs it
 * to decide whether a task is maximised and must not be handed a `TaskActions` to get it —
 * `TaskbarState` is constructed first.
 */
internal fun stableDisplayBounds(context: Context): Rect {
    val wm = context.getSystemService(WindowManager::class.java)
    val metrics = wm.maximumWindowMetrics
    val bounds = Rect(metrics.bounds)
    // The status bar's *stable* inset, not its visible one: the shell's rectangle is built
    // from the insets ignoring visibility, so a hidden status bar must not move this one
    // either, or the two rectangles disagree and the caption cannot tell a maximised window
    // from a freeform one.
    bounds.top += metrics.windowInsets
        .getInsetsIgnoringVisibility(WindowInsets.Type.statusBars())
        .top
    return bounds
}

/**
 * Whether the desktop-mode prototypes are on. Reads two system properties by reflection, so it
 * needs no instance — top-level so `TaskbarState` shares this one implementation instead of
 * re-reading the properties and risking the pair drifting apart.
 */
@SuppressLint("PrivateApi")
internal fun isDesktopModeEnabled(): Boolean =
    readBoolPropStatic(DESKTOP_MODE_PROTO1_PROP, false) || readBoolPropStatic(DESKTOP_MODE_PROTO2_PROP, false)

@SuppressLint("PrivateApi")
private fun readBoolPropStatic(key: String, defaultValue: Boolean): Boolean =
    try {
        val cls = Class.forName("android.os.SystemProperties")
        val get =
            cls.getMethod("getBoolean", String::class.java, Boolean::class.javaPrimitiveType)
        get.invoke(null, key, defaultValue) as Boolean
    } catch (e: ReflectiveOperationException) {
        Log.w(TAG_STATIC, "could not read $key; defaulting to $defaultValue", e)
        defaultValue
    }

private const val TAG_STATIC = "TaskActions"
private const val DESKTOP_MODE_PROTO1_PROP = "persist.wm.debug.desktop_mode"
private const val DESKTOP_MODE_PROTO2_PROP = "persist.wm.debug.desktop_mode_2"
