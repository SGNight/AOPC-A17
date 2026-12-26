package com.aopc.systemui

import android.content.Context
import android.graphics.Insets
import android.graphics.PixelFormat
import android.os.Binder
import android.view.Gravity
import android.view.InsetsFrameProvider
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.aopc.systemui.taskbar.Taskbar
import com.aopc.systemui.taskbar.TaskbarCallbacks
import com.aopc.systemui.taskbar.TaskbarState
import kotlin.math.roundToInt

/**
 * Owns a boringdroid-managed window pinned to the bottom of the display that hosts the Compose
 * [Taskbar]. The window replaces the NavigationBar on boringdroid builds; SystemUI's native
 * NavigationBarView is suppressed via the RRO shipped alongside this plugin.
 *
 * The ComposeView needs a `LifecycleOwner` + `SavedStateRegistryOwner` on the view tree — attached
 * here because the plugin's `WindowManager.addView` target has no hosting Activity. The same
 * pattern is used in [AllAppsWindow] and
 * [com.aopc.systemui.actioncenter.ActionCenterWindow].
 *
 * The module runs INSIDE SystemUI, so the plugin context and the host context are the same
 * object: there is no plugin classloader and no separate Application to delegate to, and
 * Compose's `WindowRecomposer` / `AndroidCompositionLocals` reach the SystemUI application
 * directly.
 */
class TaskbarWindow(private val pluginContext: Context, private val hostContext: Context) {
    private val windowManager =
        hostContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var root: FrameLayout? = null
    // One owner per show: PluginLifecycleOwner's own contract says the owners are
    // single-use, because LifecycleRegistry rejects DESTROYED->RESUMED. A single field
    // would throw on SystemUI's main thread the first time the taskbar was hidden and
    // shown again.
    private var pluginLifecycle: PluginLifecycleOwner? = null

    /** True while the pin rule is holding the taskbar off screen. */
    private var taskbarPinned = true

    /**
     * Whether the taskbar is showing, and whether it advertises a navigationBars inset.
     * Read by [applyInsets]; written only by [setVisible].
     */
    private var taskbarVisible = true

    /**
     * True while the lock screen is up. The taskbar is hidden for as long as it is, whatever the
     * auto-hide rule asked for -- the taskbar is a navigation-bar panel and would otherwise sit
     * on top of the keyguard.
     */
    private var keyguardHidden = false

    /**
     * True once the device has been entered: the lock screen has been up at least once this
     * boot.
     *
     * The lock screen is late on this device and the desktop is early, so the taskbar has to
     * wait for the lock screen rather than the other way round. See
     * [com.aopc.systemui.SystemUIOverlay.isDeviceEntered].
     */
    private var deviceEntered = false

    // The three scale inputs [applyInsets] and [applyChrome] both need. Captured on show so
    // the inset can be republished on a visibility change without re-reading resources.
    //
    // baseWindowPx and baseGapPx are FIELDS and not locals, because the system density can
    // change while the taskbar is on screen: they are the pixel size of the bar at the
    // current density, and every path that touches the window's height has to read the
    // current ones, not the ones the window was born with.
    private var chromeScale = 1f
    private var baseWindowPx = 0
    private var baseGapPx = 0

    var callbacks: TaskbarCallbacks? = null

    fun show(state: TaskbarState) {
        if (root != null) return
        // The context the taskbar is built with: the module lives inside SystemUI, so
        // this is SystemUI's own context and needs no wrapper around it.
        val ctx: Context = pluginContext
        val baseDensity = state.baseDensity.value
        baseWindowPx = dimenPx(R.dimen.taskbar_window_height, baseDensity)
        baseGapPx = dimenPx(R.dimen.panel_taskbar_gap, baseDensity)
        val frame = FrameLayout(ctx)
        val compose = PluginComposeView(ctx) {
            // Resolution/user scale: the whole taskbar subtree (pill, icons, fonts)
            // composes under a scaled Density, so everything grows together with zero
            // per-view math. TaskbarState owns the value (auto from display height,
            // manual slider, icon interlock) -- this just applies it.
            val scale by state.densityScale.collectAsState()
            val pinned by state.pinned.collectAsState()
            // The system density, republished when the display configuration changes. It is
            // part of the composition because it is part of the Density: a system density
            // change has to move the whole bar, not just the parts that read the resources.
            val density by state.baseDensity.collectAsState()
            val fontScale by state.fontScale.collectAsState()
            CompositionLocalProvider(
                LocalDensity provides
                    Density(density = density * scale, fontScale = fontScale)
            ) {
                // A @Composable lambda is not inline, so an early `return@...` out of it is
                // rejected; branch instead. Callbacks are null until SystemUIOverlay wires them,
                // which happens after the window is added, so render nothing rather than crash.
                callbacks?.let { active -> Taskbar(state = state, callbacks = active) }
            }
            // Window chrome follows the same scale at runtime (sliders move while shown), and
            // it follows the system density as well: the window height and the advertised
            // inset are pixel values, so they have to be recomputed when the display
            // configuration changes -- not only when the user moves a slider. Without this
            // the bar kept the pixel size it was built with while the rest of the system grew
            // around it, and moving a slider afterwards shrank the window back to the old
            // size, because the effect below was still holding the values from show().
            LaunchedEffect(scale, density) {
                baseWindowPx = dimenPx(R.dimen.taskbar_window_height, density)
                baseGapPx = dimenPx(R.dimen.panel_taskbar_gap, density)
                applyChrome(scale)
            }
            // Auto-hide: driven from the same state flow as the scale, so it re-evaluates on
            // every task change. setVisible moves the window rather than detaching it — see
            // its KDoc for why hide()/show() must not be used here.
            LaunchedEffect(pinned) {
                taskbarPinned = pinned
                setVisible(pinned)
            }
        }
        frame.addView(
            compose,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        val owner = PluginLifecycleOwner().also { it.moveToResumed() }
        pluginLifecycle = owner
        frame.setViewTreeLifecycleOwner(owner)
        frame.setViewTreeSavedStateRegistryOwner(owner)

        val lp =
            WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                scaledHeightPx(state.densityScale.value, baseWindowPx),
                // TYPE_NAVIGATION_BAR (2019) is a SINGLETON window type: WMS rejects a
                // second one with
                //     BadTokenException: Unable to add window ... another window of type 2019
                //     already exists
                // This used to be safe when AOPCUI was a plugin APK, because boringdroid's
                // config_showNavigationBar=false meant the stock bar was absent. Since AOPCUI
                // moved INSIDE SystemUI (linked as AOPCUIShared) that assumption no longer
                // holds: A17's SystemUI owns the nav bar window, so the collision is real
                // and took the whole system down -- an exception here runs on SystemUI's main
                // thread, kills the process, and every KeyguardService start after it throws
                // too (144 fatals, black screen).
                //
                // TYPE_NAVIGATION_BAR_PANEL (2039) is the supplementary-panel variant and
                // allows multiple windows, which is what the window caption
                // already use. The advertised navigationBars inset is honoured on it:
                // DisplayPolicy turns providedInsets into an insets source for any window
                // type, and SystemUI holds INTERNAL_SYSTEM_WINDOW -- which is what the
                // applyInsets call below relies on to keep apps above the taskbar.
                WindowManager.LayoutParams.TYPE_NAVIGATION_BAR_PANEL,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT,
            )
        lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        lp.token = Binder()
        lp.title = "AOPCTaskbar"
        // Advertise this window as a navigation-bar insets source so Launcher3 (and any other
        // full-height app) leaves room for the taskbar instead of drawing under it. The
        // advertised inset is `taskbar_window_height + panel_taskbar_gap` — the visual taskbar
        // plus the same breathing gap our own panels leave above it. Reporting exactly
        // `taskbar_window_height` made Launcher3's Hotseat icons sit flush against the top
        // edge of the taskbar (`hotseatBarBottomSpacePx = mInsets.bottom + minQsbMargin` in
        // DeviceProfile only adds a minQsbMargin of a couple px), which reads as the taskbar
        // "overlapping" Launcher content. The extra 8dp restores a visible gap.
        // Both scale with the chrome scale (see applyChrome).
        applyInsets(lp, state.densityScale.value, baseWindowPx, baseGapPx)
        windowManager.addView(frame, lp)
        root = frame
    }

    private fun scaledHeightPx(scale: Float, baseWindowPx: Int): Int =
        (baseWindowPx * scale).toInt()

    /**
     * A dimension resource, in pixels, at the given density.
     *
     * Not `resources.getDimensionPixelSize`: that answers for the density the *resources*
     * were last updated with, which can lag the configuration change we are reacting to. The
     * dimension is read at the resources' own density and converted, so the answer is right
     * for the density that was handed to us either way.
     */
    private fun dimenPx(id: Int, density: Float): Int {
        val resources = pluginContext.resources
        val px = resources.getDimension(id)
        val resourceDensity = resources.displayMetrics.density
        if (resourceDensity <= 0f) return px.roundToInt()
        return (px / resourceDensity * density).roundToInt()
    }

    /**
     * Re-applies window height + advertised insets for [scale]. Called once via
     * LaunchedEffect on show and again whenever the scale or the system density changes.
     * No-op while hidden.
     */
    private fun applyChrome(scale: Float) {
        chromeScale = scale
        val view = root ?: return
        pushLayout(view) { lp ->
            lp.height = currentHeightPx()
            applyTouchability(lp)
            applyInsets(lp, scale, baseWindowPx, baseGapPx)
        }
    }

    /**
     * Apply [mutate] to this window's LayoutParams and push it to WMS. No-op once detached.
     *
     * The catch is not defensive noise: [setVisible] can run from a task-state callback that
     * lands after the view was removed, and `updateViewLayout` throws IllegalArgumentException
     * for a view the window manager no longer holds.
     */
    private fun pushLayout(view: View, mutate: (WindowManager.LayoutParams) -> Unit) {
        val lp = view.layoutParams as? WindowManager.LayoutParams ?: return
        mutate(lp)
        try {
            windowManager.updateViewLayout(view, lp)
        } catch (e: IllegalArgumentException) {
            // Detached between the null check and the update -- nothing to do.
        }
    }

    /** The taskbar's full height at the current scale, independent of whether it is showing. */
    private fun expandedHeightPx(): Int = scaledHeightPx(chromeScale, baseWindowPx)

    /** The height the window should have right now: full while shown, an edge strip while hidden. */
    private fun currentHeightPx(): Int =
        if (taskbarVisible) expandedHeightPx() else HIDDEN_HEIGHT_PX

    /**
     * Take this window out of hit-testing entirely while it is hidden.
     *
     * Belt and braces, not a proven fix. Measured on the ThinkPad: a hidden taskbar already stops
     * taking touches without this. `WindowState.isVisible()` keys off `mViewVisibility`, so
     * INVISIBLE hides the surface, SurfaceFlinger then marks the layer NOT_VISIBLE
     * (LayerSnapshotBuilder.java:296), and `InputDispatcher::windowAcceptsTouchAt` rejects a
     * NOT_VISIBLE window before it ever consults the touchable region. Every NOT_VISIBLE window
     * on the device reports `touchableRegion=<empty>`.
     *
     * Kept because it is three lines and states the intent directly instead of depending on that
     * whole chain -- view visibility, surface hidden, SF flag, dispatcher rejection -- holding.
     *
     * [touchable] is passed explicitly where the window's state and its visibility disagree:
     * while the taskbar slides in, its frame is on the screen but its contents are still below
     * the edge, so it must not take touches yet.
     */
    private fun applyTouchability(
        lp: WindowManager.LayoutParams,
        touchable: Boolean = taskbarVisible,
    ) {
        val notTouchable = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        lp.flags =
            if (touchable) lp.flags and notTouchable.inv() else lp.flags or notTouchable
    }

    /** Set the window height, fix its input state for the current visibility, push both to WMS. */
    private fun setHeight(
        view: View,
        height: Int = currentHeightPx(),
        touchable: Boolean = taskbarVisible,
    ) = pushLayout(view) {
        it.height = height
        applyTouchability(it, touchable)
    }

    /**
     * Called when the lock screen comes up or goes away.
     *
     * The auto-hide rule alone is not enough: it only reacts to a fullscreen app, so on the lock
     * screen the taskbar would stay on top of the keyguard.
     */
    fun setKeyguardLocked(locked: Boolean) {
        if (keyguardHidden == locked) return
        keyguardHidden = locked
        setVisible(taskbarPinned)
    }

    /**
     * Called when the device has been entered: the lock screen has been up at least once this
     * boot.
     *
     * Before that, nothing of the desktop is drawn. The lock screen cannot be shown before
     * SystemUI's keyguard services run, and SystemUI's cold start is over ten seconds on this
     * device, while the launcher draws the home screen about five seconds into the boot -- so
     * without this the taskbar was on screen for several seconds before the lock screen came
     * over it.
     */
    fun setDeviceEntered(entered: Boolean) {
        if (deviceEntered == entered) return
        deviceEntered = entered
        setVisible(taskbarPinned)
    }

    /**
     * Show or hide the taskbar without detaching it -- Android's `View.INVISIBLE`, the
     * equivalent of CSS `visibility: hidden` (as opposed to `View.GONE` / `display: none`).
     * The window keeps its frame, so nothing that positions against it jumps when the taskbar
     * comes back. It does not keep its height or its input: hidden collapses the window to
     * [HIDDEN_HEIGHT_PX], drops it out of hit-testing via [applyTouchability], and stops
     * advertising a nav-bar inset via [applyInsets].
     *
     * Deliberately not [hide]/[show]: `hide()` calls `pluginLifecycle.moveToDestroyed()` and
     * `PluginLifecycleOwner` is single-use, so the second call throws on SystemUI's main thread
     * (the 144-fatal `KeyguardService` storm documented above).
     *
     * This REPLACES the previous approach of sliding the window off the bottom edge by setting
     * `lp.y`. That could not work: with `Gravity.BOTTOM`, `Gravity.apply()`'s KDoc states a
     * positive y "pushes it up", so the offset the old code believed hid it actually parked the
     * taskbar at frame [0,890][1920,969] -- 1080-111 minus its 79px height -- floating across
     * the middle of a fullscreen app. That also read as "the taskbar and drawer are clipped to
     * a third of the screen after Esc": the taskbar was never clipped, it was parked mid-screen
     * with the app drawing over the rest of it. Not moving the window at all removes the sign
     * question, the lp.y round-trip through `applyChrome`, and the `updateViewLayout` race.
     *
     * Trade: a hidden taskbar still advertises its navigationBars inset, so an app reserves
     * space for a taskbar that is not drawn. That was already true of the off-screen version.
     */
    fun setVisible(visible: Boolean) {
        val view = root ?: return
        // The keyguard outranks the auto-hide rule: no taskbar on the lock screen. And
        // nothing of the desktop is drawn before the device has been entered.
        val show = visible && !keyguardHidden && deviceEntered
        val changed = taskbarVisible != show
        taskbarVisible = show
        // Travel is the height the taskbar *would* have, not view.height. On the show path the
        // window has just been re-expanded from HIDDEN_HEIGHT_PX and the real height is still a
        // layout pass away, so reading the view here would slide it in over a 3px strip.
        val travel = expandedHeightPx().toFloat()

        // A running animation is cancelled first, so a fast hide/show toggle cannot leave the
        // view stuck at the wrong end: whichever call is last wins.
        //
        // ViewPropertyAnimator does NOT run withEndAction on a cancelled animator -- the
        // framework drops it (`mPendingOnEndAction` is cleared by cancel(), and the running
        // animator's entry is removed from `mAnimatorOnEndMap` by onAnimationCancel) -- and an
        // animation that was prepared but not yet started loses its end action as well. So
        // nothing below may hang its state on an end action: [slideEnd] is the end state, and
        // it is applied from a posted runnable too, so a dropped animation cannot strand the
        // taskbar.
        view.animate().cancel()
        view.removeCallbacks(slideEnd)

        // 0 only before the first applyChrome, so there is no height to animate over. Apply the
        // end state directly rather than running a zero-length slide.
        if (travel <= 0f) {
            view.visibility = if (show) View.VISIBLE else View.INVISIBLE
            view.translationY = 0f
            if (changed) {
                setHeight(view)
                publishInsets()
            }
            return
        }

        if (!show) {
            // Re-expand first, by explicit amount rather than the currentHeightPx() default:
            // taskbarVisible is already false by here, so the default would collapse the window
            // to the strip before it had travelled anywhere.
            setHeight(view, expandedHeightPx())
            // Slide down off the bottom edge, then stop drawing. translationY is positive
            // DOWNWARD, so this travels away from the screen and nothing is rendered past it.
            view.animate()
                .translationY(travel)
                .setDuration(SLIDE_MS)
                .withEndAction { applySlideEnd() }
                .start()
            view.postDelayed(slideEnd, SLIDE_MS + SLIDE_GRACE_MS)
            // Released at once, not when the slide finishes: the taskbar is already on its way
            // out, so the app below should get the space back immediately rather than waiting
            // out the animation.
            if (changed) publishInsets()
            return
        }

        // Park it off the bottom edge first, so not one pixel is rendered at the edge before the
        // slide starts -- it appears to travel in from below rather than blinking in place and
        // then sliding.
        view.translationY = travel
        // Visible *before* the window is re-expanded, not after.
        //
        // The accessibility window list is rebuilt when the window is relaid out, and a window
        // that is INVISIBLE at that moment is left out of it. The old order expanded the window
        // while it was still invisible and only made it visible at the end of the slide, so the
        // relayout that would have published it happened while it was hidden: the taskbar's
        // buttons then stayed unreachable to a screen reader -- and to uiautomator -- until some
        // other window was created or removed. Measured on the device: after one hide and show,
        // the taskbar was gone from the accessibility dump, and opening the app drawer (which
        // creates a window) brought it back.
        //
        // Nothing is drawn here. The window is still the 3px edge strip and its contents are
        // below the bottom of the screen.
        view.visibility = View.VISIBLE
        // Re-expand while it is visible, so the relayout that publishes it to the accessibility
        // tree sees it visible. It keeps FLAG_NOT_TOUCHABLE for the length of the slide: its
        // frame is on the screen from here on, but its contents are still below the edge.
        setHeight(view, expandedHeightPx(), touchable = false)
        view.animate()
            .translationY(0f)
            .setDuration(SLIDE_MS)
            .withEndAction { applySlideEnd() }
            .start()
        // The safety net. The end action above is not a guarantee -- it is dropped when the
        // animation is cancelled, and a cancellation is exactly what happens when a hide and a
        // show land close together. Without this the taskbar could end up parked below the
        // bottom edge with the window still swallowing touches: it would neither show nor
        // could it be brought back, and only opening the app drawer (which asks for the
        // taskbar again) would move it. That is the reported "the taskbar does not come back
        // when I leave a fullscreen app".
        view.postDelayed(slideEnd, SLIDE_MS + SLIDE_GRACE_MS)
        // Claimed only once it has arrived, so the app below is not resized while the taskbar
        // is still travelling up over it.
        if (changed) {
            view.postDelayed({ if (taskbarVisible) publishInsets() }, SLIDE_MS)
        }
    }

    /**
     * The end state of a slide, whichever way it ended.
     *
     * Applied from the animation's end action and from a posted runnable, because the
     * framework does not run an end action for an animation that was cancelled or that never
     * started. Both paths call this, so the taskbar cannot be left half-way.
     */
    private fun applySlideEnd() {
        val view = root ?: return
        if (!taskbarVisible) {
            view.visibility = View.INVISIBLE
            // Park it at the bottom so the next show starts from there without recomputing,
            // and so a re-show never begins from a half-finished offset.
            view.translationY = expandedHeightPx().toFloat()
            // Collapse to the edge strip only now that the travel is done.
            // applyTouchability already took the window out of hit-testing; this also shrinks
            // what it occupies, so the two agree rather than one masking the other.
            setHeight(view, HIDDEN_HEIGHT_PX)
        } else {
            // It has arrived: it may take touches now.
            view.translationY = 0f
            setHeight(view)
        }
    }

    /** The posted end-of-slide runnable. One instance, so it can be cancelled and re-posted. */
    private val slideEnd = Runnable { applySlideEnd() }

    /**
     * The navigationBars inset this window advertises, which is what makes apps lay themselves
     * out above the taskbar instead of under it.
     *
     * Zero while hidden. The taskbar is not drawn then, so reserving ~79px + 8dp for it left
     * every maximized and fullscreen window laid out short with a dead strip along the bottom --
     * worst for a game, which is exactly what the auto-hide exists for.
     *
     * Only [OverviewWindow] reads this back, via `fitInsetsTypes = navigationBars()`, and it
     * comes out right either way: full screen while the taskbar is gone, sitting above it when
     * it is there. The other welded panels position themselves from `panel_taskbar_gap` and
     * their own bottom gravity, so they do not move.
     */
    private fun applyInsets(
        lp: WindowManager.LayoutParams,
        scale: Float,
        baseWindowPx: Int,
        baseGapPx: Int,
    ) {
        val insetBottom =
            if (taskbarVisible) scaledHeightPx(scale, baseWindowPx) + (baseGapPx * scale).toInt()
            else 0
        lp.providedInsets =
            arrayOf(
                InsetsFrameProvider(lp.token, 0, WindowInsets.Type.navigationBars())
                    .setInsetsSize(Insets.of(0, 0, 0, insetBottom))
            )
    }

    /** Push the current inset to WMS. No-op once the view is detached. */
    private fun publishInsets() {
        val view = root ?: return
        pushLayout(view) { applyInsets(it, chromeScale, baseWindowPx, baseGapPx) }
    }

    fun hide() {
        root?.let { view ->
            try {
                windowManager.removeViewImmediate(view)
            } catch (e: IllegalArgumentException) {
                // View was never attached or already detached — nothing to do.
            }
        }
        pluginLifecycle?.moveToDestroyed()
        pluginLifecycle = null
        root = null
    }

    /**
     * Minimal [LifecycleOwner] + [SavedStateRegistryOwner] for the plugin's WindowManager-attached
     * taskbar. Compose needs both on the view tree; no Activity exists to provide them so we
     * hand-drive the lifecycle to RESUMED on show and DESTROYED on hide.
     */
}

/** How long the taskbar takes to slide in or out. */
private const val SLIDE_MS = 220L

/**
 * How long after the slide starts the end state is applied from a posted runnable, on top of
 * the animation's own end action.
 *
 * A margin over [SLIDE_MS], so the animation has normally finished by then and the posted
 * runnable is only the safety net. It is what makes the taskbar survive an animation that
 * the framework dropped -- see [TaskbarWindow.setVisible].
 */
private const val SLIDE_GRACE_MS = 150L

/**
 * Window height while hidden: a strip this thin along the bottom edge.
 *
 * Nothing needs the taskbar's own height to be real while it is away, and the strip frees the
 * 79px the window occupied, so what it declares and what it covers agree rather than one
 * quietly masking the other.
 */
private const val HIDDEN_HEIGHT_PX = 3
