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

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.input.IGameKeyMapperObserver
import android.hardware.input.InputManagerGlobal
import android.net.TrafficStats
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Toast


import java.io.File
import java.io.FileOutputStream
import java.io.FileWriter
import java.io.IOException
import java.io.PrintWriter
import java.io.StringWriter
import java.nio.charset.StandardCharsets
import java.util.Date
import java.util.HashSet

/**
 * The on-screen mapper: a status bar pinned to the top middle of the screen, an editor behind it,
 * and one window per binding while playing.
 *
 * <p>The bar belongs to the game: it goes down when the game is closed. It does survive the
 * mapping being disarmed (or the launch failing), because then it is the only way back to the
 * key layout.
 *
 * <p>The per-binding windows show where each key lands. They are not touchable, and that is the
 * whole point of them: a touchable window takes every touch inside its bounds, and these windows
 * sit exactly where the engine injects. A touchable one would eat the touch the engine just
 * injected -- so the game never saw it, and the window's own handler would press the binding
 * again, a loop that fires thousands of injections a second and leaves the game with a finger
 * that never lifts. The player's own taps on the game's buttons were eaten the same way. The
 * reference implementation does the same thing: its floating window is created with
 * FLAG_NOT_TOUCHABLE.
 *
 * <p>The bar itself is touchable, because its switch and its buttons are the way back to the
 * layout. It is a card at the edge of the screen, not a layer over the game.
 */

/**
 * The display a layout is measured against: its own size, its density and its scale.
 *
 * <p>There is one reader for them, because two callers need them and the radii must not
 * depend on which one ran: the service pushes the layout it holds, and the editor pushes
 * the layout it read from the file, and the two maps have to be the same map. The editor
 * used to read the layout into a document of its own and push it without ever telling it
 * the screen, so every radius it pushed was the document's guess (a 1080-wide screen at a
 * scale of 1) -- eleven per cent off on a 1200-tall display, and a stick whose throw
 * depended on which of the two spoke last.
 *
 * <p>The size is the **display's** own and not the window's: the service runs in the app's
 * process and the app's context is the freeform Game Manager window, so
 * `getCurrentWindowMetrics()` reports that window -- 1382x777 on this device -- while the
 * engine injects at a fraction of the DISPLAY. `getRealMetrics()` is the display's own
 * logical size: the same `appWidth` x `appHeight` the engine reads out of the display
 * info.
 */
internal data class ScreenMetrics(
    val width: Int,
    val height: Int,
    val xDpi: Float,
    val yDpi: Float,
    val density: Float,
) {
    /** The screen's short side, which is what a radius is a fraction of. */
    val span: Float get() = minOf(width, height).toFloat()
}

class MapperService : Service(), OverlayBar.Listener, OverlayMousePanel.Listener {


    /** The game's package. The editor's palette reads it, so it is not private. */
    internal var mPkg = ""
    private var mProfile = Profiles.DESKTOP
    /** The layout being mapped. The editor's canvas reads it, so it is not private. */
    internal var mDocument = MapDocument()
    /**
     * The slots and the preset catalog. One per game session: building it reads the shipped
     * catalog off disk, and the editor saves on every change.
     */
    private lateinit var mProfiles: Profiles

    /**
     * Every window the mapper draws over a game: the bar, the control windows, the
     * crosshair, the handle, the HUD and the editor.
     *
     * <p>They are not fields of the service: they are windows, and one class owns them, so
     * that there is one place where a window is added and one where it is taken away.
     */
    internal val mWindows = OverlayWindows(this)

    /**
     * The editor: its window, its chrome, its palette and every dialog it raises.
     *
     * <p>It is a class of its own because it is a different job -- the service owns the
     * overlay and the model, and the editor owns the questions the player is asked. It is
     * also the editor's two listeners: the panel and the control sheet both take their
     * listener as a constructor argument, so the editor is what they ask.
     */
    private val mEditor = EditorDialogs(this)

    /**
     * The mouse's panel: the sensitivity, over the game.
     *
     * <p>It is a window of its own and not a sheet of a control's, because it is the
     * mouse's and not a control's: the numbers belong to the look the mouse drives, and
     * the panel is the way to reach them without opening the editor.
     */
    private var mMousePanel: OverlayMousePanel? = null

    /** The panel's window: a plain overlay window of the mapper's own, not a dialog. */
    private var mMouseWindow: View? = null

    /**
     * Whether the mouse's numbers moved and the change is not saved yet.
     *
     * <p>The flag has to live between the slider's two calls: the slider writes on every step
     * of the drag and saves when the finger goes up, and the number that arrives with the
     * release is the one the layout already holds. A flag computed from the layout would
     * therefore find nothing to save on the very call that is supposed to save it -- which is
     * how the panel came to move its numbers on the screen and leave the game with the old
     * ones.
     *
     * <p>The editor's own sheet keeps the same flag the same way.
     */
    private var mMouseDirty = false

    /**
     * Whether the editor's window is up.
     *
     * <p>The editor owns the answer and the overlay asks for it: the controls go away while
     * the editor is open, because the editor is where the mouse is the tool.
     */
    internal val editorOpen: Boolean
        get() = mEditor.isOpen

    /** The editor's canvas. It is the editor's own, and the service holds it. */
    internal var mBoard: EditorBoard? = null
    /** The editor's chrome. The canvas opens the look's sheet through it. */
    internal var mPanel: EditorPanel? = null

    /** The display's size in pixels: the canvas lays the keys out in it. */
    internal var mScreenW = 0
    internal var mScreenH = 0
    /**
     * The display's physical density, per axis.
     *
     * <p>Stock Android reports it -- {@code DisplayMetrics.xdpi} and {@code ydpi} -- and the
     * accessibility service uses it for exactly this kind of distance. It is what turns the
     * mouse's counts into a distance on the glass. The mouse's own density is the one number
     * the framework does not know.
     */
    internal var mScreenXDpi = 0f
    internal var mScreenYDpi = 0f
    /** The display's scale factor (1.0, 1.5, 2.0 ...), not a rounded whole number. */
    /** The display's scale factor: the canvas measures the drag in it. */
    internal var mDensity = 0f
    private var mControlsShown = true
    /** True when the mapper was started to open the editor and nothing else. */
    private var mEditorOnly = false
    /** Engine counters as last read, so the bar can show "an injection just happened". */
    private var mSeenInjected = 0L
    private var mSeenDropped = 0L
    private var mSeenAt = 0L
    private var mDroppedAt = 0L
    /** True once the engine has reported this package armed: the game was in front at least once. */
    private var mWasArmed = false
    /** When the engine stopped reporting this package armed. */
    private var mDisarmedSince = 0L
    /** Set once the overlay has been torn down because the game closed. */
    private var mGoneHandled = false
    /**
     * Set when the service is destroyed, and never cleared.
     *
     * <p>The engine's last push arrives after the teardown, not before it: the app asks the
     * engine to disarm and then stops itself, and the engine's answer is already on its way
     * when {@link #onDestroy()} runs. That push says the game is gone, and the app used to
     * read that as "the controls may be shown" -- so it put twenty-one control windows back
     * over the desktop, with no game under them and no bar to dismiss them. The owner saw
     * exactly that: the mapper closed and the keys stayed.
     *
     * <p>So a push that arrives after the service is gone is dropped, and nothing is put
     * back. The flag is set on the main thread and read on the main thread, so there is no
     * window between the two in which the push could be half applied.
     */
    private var mDestroyed = false
    /**
     * The engine's last state: the one blob every push is read into.
     *
     * <p>It is a single blob that is reused, so a push costs a map and a string and no
     * object graph at all. It is also the only source for anything about a control.
     */
    private val mState = StateBlob()

    /**
     * True once the engine has pushed a blob that was read.
     *
     * <p>The blob is there from the start, so this is what says whether the state in it
     * is the engine's answer or nothing at all.
     */
    private var mHaveState = false
    /**
     * The task id the engine has been given, or -1 when it has not been given one.
     *
     * <p>The id is pushed only when it changes: the engine starts a frame-rate listener
     * for it, and a push every second would restart the listener every second.
     */
    private var mPushedTaskId = -1
    /** The last reason a blob was refused, so the reason is logged once and not on every push. */
    private var mStateStatus = StateBlob.Status.EMPTY
    /**
     * The number of the last delivery applied.
     *
     * <p>The observer's call is oneway, so two deliveries can be dispatched on two binder
     * threads and overtake each other. This is the number of the delivery that is on
     * screen, and it is touched only on the main thread.
     */
    private var mLastStateSeq = 0L

    /** Where the HUD sits, as a fraction of the screen. */
    private var mHudX = 0.02f
    private var mHudY = 0.06f

    /** The last network sample, and the time it was taken. */
    private var mLastRxBytes = 0L
    private var mLastRxAt = 0L
    /**
     * When the last injection happened, on the app's own clock.
     *
     * <p>The blob carries the age as of the last push, so the age is turned into a
     * timestamp when the blob arrives and the panel's readout is worked out from the app's
     * clock afterwards -- otherwise it would say "3s ago" about an injection from three
     * minutes ago.
     *
     * <p>-1 means the engine has never injected. -2 means the age is unknown: the engine
     * measures it with a clock that counts the time the machine spent suspended and the
     * app's clock does not, and on a machine that has slept the two cannot be compared.
     */
    private var mLastInjectionAt = -1L
    /** The last engine counters that were logged, so the log only says something when it changed. */
    private var mLoggedState: String? = null
    private var mLoggedEnabled = false
    private var mLoggedLook = false

    /**
     * Whether the hotkey has been answered.
     *
     * <p>The engine's flag is up until the app pushes the layout, and the push is what
     * clears it. So the app answers a request once: the flag comes down with the push,
     * and the next press is a new one.
     */
    private var mHotkeyAnswered = false

    /**
     * The misc card's options.
     *
     * <p>They are the layout's options, so they belong to the game that is being played. The
     * last four are the touch features: they need the engine's options API, which arrives
     * with the touch plan, so for now they only keep their value.
     */
    private var mHideWhileAiming = false
    /**
     * Whether the HUD panel is shown.
     *
     * <p>It is the app's own panel and not the layout's, so it is a preference of the
     * player's and not of the game: a player who wants the game without a frame rate
     * counter over it wants it without one in every game.
     */
    private var mShowHud = true

    /**
     * Which of the HUD's readouts the panel shows.
     *
     * <p>They are the player's and not the layout's, like the panel itself: a player who
     * wants the game without a frame rate counter over it wants it without one in every
     * game. There are two of them -- the frame rate and the network's rate.
     */
    private var mHudItems: MutableSet<String> = HashSet(OverlayModels.HudRows.ALL)

    /** The network rate the panel shows, kept so the panel can be shown again with it. */
    private var mNetworkRate = ""

    /**
     * How opaque the resting controls are over the game, in percent.
     *
     * <p>Panda's global panel has this on a 0-100 slider. It is the resting outline's alpha
     * and nothing else: a control that is pressed or held is drawn at full strength, because
     * that is the moment the player is looking for.
     */
    private var mButtonOpacity = DEFAULT_BUTTON_OPACITY

    /** Whether a crosshair is drawn in the middle of the screen over the game. */
    private var mCrosshair = false

    /** The crosshair's size, in percent of the screen's short side. */
    private var mCrosshairSize = DEFAULT_CROSSHAIR_SIZE

    private val mHandler = Handler(Looper.getMainLooper())

    /**
     * The engine's live state, pushed to the app.
     *
     * <p>The call comes on a binder thread, so it hands the blob to the main thread and
     * returns: the overlay is redrawn there.
     *
     * <p>The call is oneway, so two deliveries can be dispatched on two binder threads
     * and overtake each other. The delivery carries a number, and the main thread drops
     * the one that overtook a newer one.
     */
    private val mStateObserver = object : IGameKeyMapperObserver.Stub() {
        override fun onGameKeyMapperState(seq: Long, state: ByteArray?) {
            // The bytes are handed over as they are and are read on the main thread: a
            // delivery that overtook a newer one is dropped before the blob is read at
            // all, and the read itself builds no object graph.
            mHandler.post { onState(seq, state) }
        }
    }

    /**
     * The app's own tick: once a second, re-draw from the last blob.
     *
     * <p>It is here because two of the app's decisions are about the wall clock and
     * not about the engine: the bar's "injecting right now" window and the grace
     * period before the mapper takes itself down when the game closes. A push
     * arrives only when the engine's state changes, so without this tick the dot
     * would never go out and the teardown would never happen.
     *
     * <p>It reads the blob the engine already pushed. It never wakes the engine.
     */
    private val mTick = object : Runnable {
        override fun run() {
            // The engine needs the game's task id, to ask SurfaceFlinger for the game's
            // frame rate. The service is started before the game is launched, so there
            // is no focused game task yet: the id is asked for on every tick and pushed
            // only when it changes.
            pushGameTaskIdIfChanged()
            if (mHaveState) {
                val state = mState
                updateBarState(state)
                // The panel's "ago" readout is worked out from the app's own clock, so
                // something has to refresh it: the blob's age is frozen at the last push.
                mEditor.updateStatus(state, mLastInjectionAt)
                checkGameGone(state.pkg)
                // The counters move on every injection, so they are logged here, once a
                // second, rather than on every blob. And at the default level they are not
                // logged at all: a line a second for a whole game buries the lines that
                // matter. The detail switch raises them when somebody is watching.
                AopcLog.detail("counters: injected=" + state.injected
                        + " dropped=" + state.dropped)
            }
            // The network sample rides the tick: it is a reading of the device, not of
            // the engine, so it does not wait for the engine to push a blob.
            sampleNetwork()
            mHandler.postDelayed(this, POLL_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        mWindows.bind(getSystemService(WINDOW_SERVICE) as WindowManager)
        // The real scale factor, not a whole number derived from it. densityDpi/160 is only
        // an integer on the handful of panels that ship at 160/320 dpi: a 240 dpi screen is
        // 1.5 and a 213 dpi one is 1.33, and rounding either to a whole number made every
        // dp() in the overlay 25-33% the wrong size (too big at 240, too small at 213).
        mDensity = resources.displayMetrics.density
        readDisplaySize()
        // Where the HUD sat last time, in screen fractions.
        loadHudPosition()
        // The readouts first and the visibility after: the panel's visibility follows the
        // readouts, so it cannot be read before them.
        loadHudItems()
        loadHudVisibility()
        // The overlay's own look: the resting controls' opacity and the crosshair.
        loadOverlayOptions()
        installCrashHandler()
        // A foreground service needs a channel before the first post; LOW keeps it silent.
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, getString(R.string.overlay_channel),
                        NotificationManager.IMPORTANCE_LOW))
        // The engine's state is pushed, not asked for. The observer goes in here and not in
        // onStartCommand(): the service is created and destroyed as a unit, and
        // onStartCommand can run more than once for one instance -- a second game -- which
        // would register the same observer twice.
        try {
            InputManagerGlobal.getInstance().registerGameKeyMapperObserver(mStateObserver)
        } catch (e: RuntimeException) {
            // A framework without the mapping patch has no observer either.
        } catch (e: NoSuchMethodError) {
            // A framework without the mapping patch has no observer either.
        }
    }

    /**
     * Gives the document the screen it is drawn on.
     *
     * <p>The key size is a dp and a radius is a fraction of the screen's short side, so
     * the document needs both before it can turn one into the other. It is set whenever
     * the document is read and whenever the display is measured, because a layout can be
     * read before the display is known.
     */
    private fun applyScreenToDocument() {
        mDocument.applyScreen(
            Math.max(1f, mScreenW.toFloat()),
            Math.max(1f, mScreenH.toFloat()),
            mDensity,
        )
        applyDefaultSensitivityToDocument()
    }

    /**
     * The look's default speed: the touch travels the same physical distance as the mouse.
     *
     * <p>Before the display is measured there is no density to match, and the physical
     * match of a display that cannot be asked is the neutral one.
     */
    private fun applyDefaultSensitivityToDocument() {
        val dpi = mouseDpi()
        mDocument.applyDefaultSensitivity(
            Sensitivity.physical(mScreenXDpi, dpi),
            Sensitivity.physical(mScreenYDpi, dpi),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            Log.w(TAG, "onStartCommand: null intent, stopping")
            stopSelf()
            return START_NOT_STICKY
        }
        val pkg = intent.getStringExtra(EXTRA_PKG)
        val profile = intent.getStringExtra(EXTRA_PROFILE)
        mEditorOnly = intent.getBooleanExtra(EXTRA_EDITOR, false)
        if (pkg == null || pkg.isEmpty()) {
            Log.w(TAG, "onStartCommand: no package, stopping")
            stopSelf()
            return START_NOT_STICKY
        }
        Log.i(TAG, "onStartCommand: pkg=" + pkg + " profile=" + profile)
        // The session's header: one line that says what this run is and on what. A log on a
        // device is read by somebody who did not start the mapper and does not know the
        // machine, so the first line of the session carries the package, the profile, the
        // screen and the density -- the four numbers that explain every size on the screen
        // afterwards.
        Log.i(TAG, "session: pkg=" + pkg
                + " profile=" + (if (Profiles.GAMEPAD == profile) Profiles.GAMEPAD else Profiles.DESKTOP)
                + " screen=" + mScreenW + "x" + mScreenH
                + " density=" + mDensity
                + " span=" + Math.min(mScreenW, mScreenH)
                + " editor=" + mEditorOnly
                + " verbose=" + AopcLog.verbose)
        // Started with startForegroundService(): a plain started service is stopped about a
        // minute after the game comes to the front, and the overlay would vanish with it.
        try {
            startForeground(NOTIF_ID, notification(pkg))
        } catch (e: RuntimeException) {
            Log.e(TAG, "startForeground failed: " + e.message)
        }
        if (!pkg.equals(mPkg)) {
            teardown()
            mPkg = pkg
            // A new game is a new question, and the "the game closed" check must not carry
            // the old game's answer over. The flag says "the engine had this package
            // armed", and it was set for the old one: a launch of the new game that fails
            // would be read as "the game was closed", the bar and the HUD would come down,
            // and the player would be left with no way back into the editor but killing
            // the service by hand.
            mWasArmed = false
            mDisarmedSince = 0L
        }
        mProfile = if (Profiles.GAMEPAD == profile) Profiles.GAMEPAD else Profiles.DESKTOP
        // A new session re-reads the catalog: the user may have fetched a new one since the
        // last game was started.
        mProfiles = Profiles(this)
        mDocument = MapDocument.parse(mProfiles.document(mPkg, mProfile))
        applyScreenToDocument()
        mEditor.nameBindings()
        // A game is being armed, so the "the game closed" notice starts over.
        mGoneHandled = false
        if (mEditorOnly) {
            // The editor alone: there is no game in front for the strip or the play-mode
            // keys to sit over.
            if (!editorOpen) {
                mEditor.open()
            }
        } else {
            if (mWindows.bar == null) {
                showBar()
            }
            // The HUD is a window of its own, and it lives as long as the bar does.
            showHud()
            // The rule that says whether the keys belong on the screen is the only
            // one: the service starts, and the keys come up if they should.
            updateControlsVisibility()
        }
        mHandler.removeCallbacks(mTick)
        mHandler.postDelayed(mTick, POLL_MS)
        return START_NOT_STICKY
    }

    /**
     * The size of the <em>display</em>, which is the space the engine injects in.
     *
     * <p>This is not the window's size, and the difference is the whole bug. The service
     * runs in the app's process and the app's context is the freeform Game Manager window,
     * so {@code getCurrentWindowMetrics()} reports that window -- 1382x777 on this device --
     * while the engine injects at a fraction of the DISPLAY, 1920x1080. Every control was
     * therefore placed at 0.87 of the window's width where the game was touched at 0.87 of
     * the display's width, and the picture in the editor was a third of the screen off.
     *
     * <p>{@code Display.getMetrics()} is no good either: it reports the display metrics
     * <em>adjusted for the calling app's configuration</em>, and in desktop mode that
     * adjustment is the freeform window. {@code getRealMetrics()} is the display's own
     * logical size -- the same {@code appWidth} x {@code appHeight} the engine reads out of
     * the display info.
     */
    private fun readDisplaySize() {
        // The display is measured in one place -- [screenOf] -- and this is that place's
        // caller: the size, the density and the rule that a display which cannot be asked
        // falls back to the window's bounds.
        val screen = screenOf(this)
        if (screen != null) {
            mScreenW = screen.width
            mScreenH = screen.height
            // The display's physical density, per axis. Android reports it for every
            // display, and the accessibility service uses it for the same kind of distance.
            mScreenXDpi = screen.xDpi
            mScreenYDpi = screen.yDpi
            // The document is told the screen before the way out of here, not after it:
            // a radius is a fraction of the screen's short side, and the screen is what
            // makes it a fraction.
            applyScreenToDocument()
            return
        }
        // No display to ask: the window metrics are the next best thing.
        val bounds: Rect = mWindows.displayBounds()
        mScreenW = bounds.width()
        mScreenH = bounds.height()
        applyScreenToDocument()
    }

    /**
     * The display changed under the mapper: another resolution, another screen, a
     * rotation, a change of the desktop's scale.
     *
     * <p>The keys live in the display's pixels. The editor's window is the display's own
     * size, the controls over the game are at a fraction of it, the HUD is at a fraction
     * of it -- and the engine injects at a fraction of the display too. A display that
     * changes under all of that leaves the picture and the touch in two different
     * places, so everything has to be placed again.
     *
     * <p>This is measured, not guessed (2026-12-10, on the port). The display was put to
     * 1600x1000 while the mapper was running: the engine followed it -- the Move
     * stick's touch went from 522,698 to 435,582, the same fraction of the new screen
     * -- and the app did not. Its screen size was read once, when the service started,
     * and the editor went on drawing the keys against the old 1920x1200: the Fire key,
     * at 0.874 of the width, was drawn 1679 px from the left on a 1600 px screen --
     * off the screen, and 280 px from where the engine touched.
     *
     * <p>Panda's app measures the display on every configuration change and sends the
     * measurement to its daemon; the port measured it once. This is the port's own
     * answer to the same question.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        onDisplayChanged()
    }

    /**
     * The display's size changed: measure it again, and place everything again.
     *
     * <p>The measurement is the display's own and not the window's, for the same reason
     * {@link #readDisplaySize()} reads it that way: the engine injects at a fraction of
     * the DISPLAY.
     */
    private fun onDisplayChanged() {
        val oldW = mScreenW
        val oldH = mScreenH
        // The scale factor is part of the measurement: a change of the desktop's scale
        // is a change of the display, and every dp on the overlay follows it.
        mDensity = resources.displayMetrics.density
        readDisplaySize()
        if (mScreenW == oldW && mScreenH == oldH) {
            return
        }
        Log.i(TAG, "the display's size changed: " + oldW + "x" + oldH
                + " -> " + mScreenW + "x" + mScreenH)
        // A radius is a fraction of the screen's short side, so the document's own
        // radii changed with the screen, and the engine has to be told: a key that
        // keeps its old fraction is a key that is a fifth too big or too small.
        saveAndPush()
        // The editor's window is the display's own size -- the board's pixels are the
        // screen's pixels -- and it is not a match-parent, so it is resized here.
        resizeEditorWindow()
        // The controls over the game carry their place in their own window's
        // parameters, so a window that stays up keeps the old pixels: they are taken
        // down and put up again, at the new size.
        if (mWindows.controlWindowsUp) {
            hideControls()
        }
        updateControlsVisibility()
        // The HUD and the crosshair are placed in pixels of the display too. A HUD
        // that was dragged to the right edge of a wide screen comes back hanging off the
        // edge of a narrow one, so it is clamped before it is placed.
        mHudX = HudGeometry.clamp(mHudX, 0f, maxHudX())
        mHudY = HudGeometry.clamp(mHudY, 0f, maxHudY())
        updateHudPosition()
        updateCrosshair()
        // And the board's keys are placed in the display's pixels.
        mBoard?.requestLayout()
    }

    /**
     * Makes the editor's window the display's new size.
     *
     * <p>The editor's window is the display's own size, because the board's pixels are
     * the screen's pixels. A window that keeps the old size is a window that is bigger
     * than the screen: the keys near the right edge are drawn off the screen, and the
     * touch that goes with them is not where the picture says it is.
     */
    private fun resizeEditorWindow() {
        val editor = mWindows.editor
        val params = mWindows.editorParams
        if (editor == null || params == null || editor.parent == null) {
            return
        }
        params.width = mScreenW
        params.height = mScreenH
        try {
            mWindows.update(editor, params)
        } catch (e: RuntimeException) {
            // A layout update is not worth taking the mapper down for.
            Log.w(TAG, "the editor's window could not be resized: " + e.message)
        }
    }

    override fun onBind(intent: Intent): IBinder? {
        return null
    }

    private fun notification(pkg: String): Notification {
        return Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(getString(R.string.overlay_running, pkg))
                .setContentIntent(PendingIntent.getActivity(this, 0,
                        Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
                .setOngoing(true)
                .build()
    }

    override fun onDestroy() {
        // The mapper is going away, so nothing may be put back. The engine's last push is
        // usually already on its way -- the app disarms and then stops itself -- and it
        // arrives here, after the teardown. Without this the push would put the control
        // windows back over the desktop, with no bar left to take them down.
        mDestroyed = true
        mGoneHandled = true
        mHandler.removeCallbacks(mTick)
        try {
            InputManagerGlobal.getInstance().unregisterGameKeyMapperObserver(mStateObserver)
        } catch (e: RuntimeException) {
            // Nothing to do: the framework is going away too.
        } catch (e: NoSuchMethodError) {
            // Nothing to do: the framework is going away too.
        }
        // The mapper is going away, so the engine must stop listening for the frame
        // rate. Zero means none -- and it must be zero even if the game is still
        // running: the mapper is not serving it any more.
        try {
            InputManagerGlobal.getInstance().setGameKeyMapperTaskId(0)
        } catch (e: RuntimeException) {
            // A framework without the mapping patch has no task id either.
        } catch (e: NoSuchMethodError) {
            // A framework without the mapping patch has no task id either.
        }
        teardown()
        super.onDestroy()
    }

    private fun teardown() {
        mEditor.hide()
        mEditor.dismissSheet()
        dismissMousePanel()
        hideControls()
        removeHandle()
        mWindows.remove(mWindows.bar)
        mWindows.bar = null
        // The bar is a Compose pane: the composition goes with the window, or every
        // teardown leaves a composition and its recomposer behind.
        mWindows.barPane?.destroy()
        mWindows.barPane = null
        // The HUD is a window as well, and the same goes for it.
        hideHud()
        // The hidden state is per session: a new game gets a fresh overlay, and so does a
        // mapper that was started again.
        mWindows.hidden = false
    }

    // -------------------------------------------------------------------------------------
    // Bar: pinned top middle, an MD3 card with the actions on one row and the mouse
    // sensitivity behind the mouse button. It is never torn down for being unarmed, only
    // when the game itself is closed. See the class comment.
    // -------------------------------------------------------------------------------------

    private fun showBar() {
        // The bar is a Compose card in the mapper's own window. The editor's chrome has been
        // Compose in this window since 2026-11-16, and the bar is the same idea applied to
        // the piece of chrome that was still hand-drawn.
        val pane = OverlayBar(this, this)
        mWindows.barPane = pane
        mWindows.bar = pane.view()

        val params = WindowManager.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                OverlayWindows.OVERLAY_TYPE,
                OverlayWindows.BAR_FLAGS,
                PixelFormat.TRANSLUCENT)
        // 16dp clears the 12dp status bar; the bar is drawn under it otherwise.
        params.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        params.y = Dp.of(this, 16)
        mWindows.barParams = params

        mWindows.add(mWindows.bar, params)
        if (mWindows.bar?.parent == null) {
            // The window was refused (no SYSTEM_ALERT_WINDOW). Leave no stale view behind,
            // or the bar can never be shown again: the service only puts it up when the
            // field is empty.
            mWindows.bar = null
            // The composition goes with it: the pane was built and the window refused it,
            // so nothing will ever draw it.
            pane.destroy()
            mWindows.barPane = null
        }
        // The engine has not pushed yet, and the bar does not open empty: it opens with the
        // state the mapper is really in, which is armed for nothing. The dot is the grey of
        // "not mapping anything" and the words say the same thing, instead of the bar
        // sitting there with a hole in it until the first push lands.
        pane.setStatus(
            getString(R.string.overlay_status_off),
            getColor(R.color.md3_on_surface_variant),
        )
    }

    // -------------------------------------------------------------------------------------
    // The bar's actions.
    //
    // The bar is a Compose pane and the mapper is the service, so the bar asks through the
    // pane's listener and the service does the work. Nothing here is new: these are the
    // click listeners the bar's framework views used to carry.
    // -------------------------------------------------------------------------------------

    override fun onMouseTapped() {
        // The mouse's sensitivity, over the game.
        //
        // The numbers live on a look control -- the POV first, then the free look, then the
        // aim -- because that is where the engine reads them from. A layout that has none
        // of them does not follow the mouse at all, and the panel is where that is said
        // and fixed: it offers the POV that makes the layout follow.
        showMousePanel()
    }

    /**
     * Opens the mouse's panel over the game.
     *
     * <p>It is a plain overlay window of the mapper's own, the way the bar is, and not a
     * platform `Dialog`. A `Dialog` raised from a Service over a game takes **no touches
     * at all** on this port: measured on 2026-12-10, the invert switch, "Match the mouse"
     * and the close button were all dead, and the panel was a picture of a panel. The
     * `Dialog`'s own window is the reason -- it is modal and focusable, and the game in
     * front holds the input. A plain window takes the touches that land on it and leaves
     * the ones outside it to the game, which is exactly what this panel wants.
     *
     * <p>It sits at the top of the right-hand edge: the bar is at the top of the middle,
     * so the corner is free, and a panel in the middle of the screen is a panel over the
     * game the player is aiming at.
     */
    private fun showMousePanel() {
        dismissMousePanel()
        val targets = mDocument.sensitivityTargets()
        val pane = OverlayMousePanel(this, this, targets.firstOrNull(),
                getString(R.string.overlay_sens_dpi, mouseDpi()),
                MousePrefs.invert(this))
        // The lock is the engine's, so the switch starts with the engine's answer: a look
        // that is already in force shows as locked before the player touches anything.
        pane.setLocked(lookInForce())
        mMousePanel = pane
        mMouseWindow = pane.view()

        // The panel is a card in a window of its own, and it takes the touches that land
        // on it. FLAG_NOT_TOUCH_MODAL is what leaves the rest of the screen to the game:
        // a tap outside the panel is a tap in the game and not a missed tap.
        val params = WindowManager.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                OverlayWindows.OVERLAY_TYPE,
                OverlayWindows.PANEL_FLAGS,
                PixelFormat.TRANSLUCENT)
        params.gravity = Gravity.TOP or Gravity.END
        params.x = -Dp.of(this, 16)
        params.y = Dp.of(this, 16)
        mWindows.add(mMouseWindow, params)
    }

    /** Takes the mouse's panel away. */
    private fun dismissMousePanel() {
        mWindows.remove(mMouseWindow)
        mMouseWindow = null
        mMousePanel?.destroy()
        mMousePanel = null
        // A change that was never committed is not worth saving later, and a panel that is
        // opened again starts from the layout as it is.
        mMouseDirty = false
    }

    override fun onDismissTapped() {
        dismissMousePanel()
    }

    /**
     * The mouse's numbers are written down and the panel is done.
     *
     * <p>The sliders write themselves when the finger comes off them, so the layout is
     * already written; this is the button that says so out loud, and it is also the way
     * to be finished with the panel: the layout is written, the engine is told, and the
     * panel goes away.
     */
    override fun onSaveTapped() {
        saveAndPush()
        toast(getString(R.string.overlay_sens_saved))
        dismissMousePanel()
    }

    override fun onDpiTapped() {
        askMouseDpi()
    }

    override fun onMatchTapped() {
        matchMouse()
    }

    override fun onAddLookRequested() {
        // The layout does not follow the mouse, and the player asked for the POV that makes
        // it. The panel goes away and the editor opens on the new control, so the player can
        // give it a key and a place.
        dismissMousePanel()
        mEditor.addLookControl()
    }

    override fun onLookChanged(which: Int, position: Int, commit: Boolean) {
        // The slider's position is the slider's own unit; the arithmetic is the model's.
        val value = when (which) {
            EditorPanel.HORIZONTAL -> Sensitivity.value(position)
            EditorPanel.VERTICAL -> Sensitivity.value(position)
            EditorPanel.SYSTEM -> Sensitivity.systemValue(position)
            else -> return
        }
        // Every look the layout has is set: the panel is the mouse's sensitivity, and the
        // mouse drives all of them.
        var changed = false
        for (look in mDocument.sensitivityTargets()) {
            when (which) {
                EditorPanel.HORIZONTAL -> {
                    changed = changed || look.sensX != value
                    look.sensX = value
                    // The number is the player's own from now on, and the default leaves it
                    // alone from now on.
                    look.sensXGiven = true
                }
                EditorPanel.VERTICAL -> {
                    changed = changed || look.sensY != value
                    look.sensY = value
                    look.sensYGiven = true
                }
                EditorPanel.SYSTEM -> {
                    changed = changed || look.sensSystem != value
                    look.sensSystem = value
                }
            }
        }
        if (changed) {
            mMouseDirty = true
        }
        if (commit && mMouseDirty) {
            mMouseDirty = false
            saveAndPush()
        }
    }

    /**
     * The inversion switch was turned on or off.
     *
     * <p>It is the player's own switch and not a number of the layout, so it is written
     * down next to the mouse's density and read back at every launch.
     *
     * <p>The layout is pushed again at once: the engine is told the other way round
     * while the game is running, and the look turns round without the game being
     * closed.
     */
    override fun onInvertChanged(invert: Boolean) {
        MousePrefs.setInvert(this, invert)
        saveAndPush()
    }

    /**
     * The lock switch was turned on or off.
     *
     * <p>The free look is the engine's latch, and the middle mouse button is the usual
     * way to reach it -- the app's own migration puts the free look on the middle button
     * whatever the board says. A touchpad has no middle button and a mouse may not have
     * one either, so on this port the look could not be brought on at all and the
     * mouse's buttons never reached the game: measured on 2026-12-10, the engine reads
     * the mouse's buttons only while the look is in force.
     *
     * <p>The switch presses the same binding the middle button presses. The engine does
     * not care where the press came from, and the latch is a latch either way: one press
     * turns it on and the next turns it off.
     *
     * <p>The request is compared with the engine's answer first, so the switch asks for
     * a change and not for a toggle: a look that is already on is not turned off by a
     * switch that was already on.
     */
    override fun onLockChanged(locked: Boolean) {
        val code = KeyCatalog.codeOf("MOUSE_MIDDLE")
        if (code == 0 || mDocument.sensitivityTargets().isEmpty()) {
            // No look in the layout: there is nothing to lock, and the engine has no
            // binding for the middle button either.
            toast(getString(R.string.overlay_sens_lock_refused))
            return
        }
        if (lookInForce() == locked) {
            return // the engine already says what the player asked for
        }
        try {
            val im = InputManagerGlobal.getInstance()
            // The latch is flipped by the press and kept by the release, so the press is
            // what asks for the change and the release is what ends the ask.
            val down = im.setGameKeyMapperBindingPressed(mPkg, code, true)
            val up = im.setGameKeyMapperBindingPressed(mPkg, code, false)
            if (!down) {
                // The engine refused: the layout it holds has no free look, or it is
                // armed for another package. Either way the switch is not the answer.
                toast(getString(R.string.overlay_sens_lock_refused_engine))
            }
        } catch (e: RuntimeException) {
            toast(getString(R.string.overlay_sens_lock_refused_engine))
        } catch (e: NoSuchMethodError) {
            toast(getString(R.string.overlay_sens_lock_refused_engine))
        }
    }

    /**
     * The mouse's density: the one number the framework does not know, so the player says it.
     */
    private fun askMouseDpi() {
        ComposeDialogs.number(
            this,
            title = getString(R.string.overlay_sens_dpi_title),
            message = getString(R.string.overlay_sens_dpi_message),
            initial = mouseDpi().toString(),
        ) { text ->
            setMouseDpi(parseDpi(text))
            mMousePanel?.setDpi(getString(R.string.overlay_sens_dpi, mouseDpi()))
        }
    }

    /**
     * The number the player typed, or the number it was before.
     *
     * <p>One rule for both of the dialogs that ask for it: the panel over the game
     * and the control's own sheet. A number outside the range is not a mouse's
     * density, and the number it was before is the right answer -- not the default,
     * which would silently reset the setting the player had chosen.
     */
    internal fun parseDpi(text: String): Int {
        return try {
            val value = text.trim().toInt()
            if (value < 100 || value > 20000) mouseDpi() else value
        } catch (e: NumberFormatException) {
            mouseDpi()
        }
    }

    /**
     * The sensitivity that makes the touch travel the same physical distance as the mouse.
     *
     * <p>It is written into every look the layout has, and the panel's own sliders are moved
     * with it: the button is in the panel and it changes the panel's sliders, so the numbers
     * have to reach the composition from outside it.
     */
    internal fun matchMouse() {
        // The two axes have their own density: a 16:9 desktop is not square, and the same
        // mouse movement covers more of the screen vertically than horizontally.
        val horizontal = Sensitivity.position(Sensitivity.physical(mScreenXDpi, mouseDpi()))
        val vertical = Sensitivity.position(Sensitivity.physical(mScreenYDpi, mouseDpi()))
        val system = Sensitivity.systemPosition(1f)
        for (look in mDocument.sensitivityTargets()) {
            look.sensX = Sensitivity.value(horizontal)
            look.sensY = Sensitivity.value(vertical)
            look.sensSystem = Sensitivity.systemValue(system)
            // The button writes the player's own number, and the default leaves it alone
            // from now on.
            look.sensXGiven = true
            look.sensYGiven = true
        }
        mMousePanel?.setLook(horizontal, vertical, system)
        saveAndPush()
        toast(getString(R.string.overlay_sens_matched, mouseDpi()))
    }

    override fun onKeysTapped() {
        // The editor takes the screen, and the mouse's panel is over the game: the two are
        // not on at the same time.
        dismissMousePanel()
        mEditor.open()
    }

    override fun onHideTapped() {
        setOverlayHidden(true)
    }

    override fun onCloseTapped() {
        // The mapper is closing, so the controls may not come back. The engine is told
        // first, and its answer arrives here, after the teardown -- without this the
        // answer would put the control windows back over the desktop.
        mGoneHandled = true
        sendActivePackage("")
        stopSelf()
    }

    override fun onStatusTapped() {
        toggleControls()
    }

    override fun onEnabledChanged(enabled: Boolean) {
        setMapperEnabled(enabled)
        // The keys come down with the mapping, and they come down at once: the engine's
        // answer comes with its next push, and a circle left on the glass over a game that
        // is no longer mapped is a circle that says the keys still do something.
        if (!enabled) {
            hideControls()
        }
    }

    /**
     * How far the look can travel across, in screen pixels.
     *
     * <p>Two different areas, and the engine knows which one it is:
     *
     * <ul>
     *   <li>A POV and a free look pan inside the largest box around their anchor that still
     *       fits on the screen, and the engine clamps them to exactly that box.
     *   <li>An aim is a circle the mouse pushes around, and the engine clamps its offset to
     *       the radius of that circle.
     * </ul>
     *
     * <p>Before this the number came from the binding's own radius -- a number that never
     * reached the engine at all -- so the player was told to tune the sensitivity against a
     * distance the look did not have.
     */
    /** The mouse's density, as the user says it is. */
    internal fun mouseDpi(): Int = MousePrefs.dpi(this)

    /**
     * Writes the mouse's density down.
     *
     * <p>It is a mouse's number and not the game's, so it belongs to the mapper and not to
     * the layout: it is the same mouse in every game.
     */
    internal fun setMouseDpi(dpi: Int) = MousePrefs.setDpi(this, dpi)

    private fun toggleControls() {
        mControlsShown = !mControlsShown
        updateControlsVisibility()
        Toast.makeText(this, if (mControlsShown)
            R.string.overlay_controls_shown else R.string.overlay_controls_hidden,
                Toast.LENGTH_SHORT).show()
    }

    /**
     * Whether the engine says the look is in force.
     *
     * <p>The engine is the truth about it, and the state is the only source. "Hide the
     * layout while aiming" hangs on it.
     */
    private fun lookInForce(): Boolean {
        return mHaveState && mState.look
    }

    /**
     * Whether the on-screen controls belong on the screen right now.
     *
     * <p>They are off while the editor is open -- the editor is where they are edited -- and
     * off while the look is in force when the player asked for that: "hide the layout while
     * aiming".
     *
     * <p>They are also off once the game is gone. That is not the same as "the editor is
     * open": the gone check tears the mapper down with the game, and the engine keeps
     * pushing its state for a moment afterwards. Without this, the next push after the
     * teardown would find the controls gone and put them **back** -- over the desktop, with
     * no game under them and no bar to dismiss them. The owner saw exactly that: the game
     * crashed, the bar and the HUD went, and the keys stayed.
     */
    private fun controlsVisible(): Boolean {
        return OverlayModels.Controls.visible(
            OverlayModels.Controls.Facts(
                gameGone = mGoneHandled,
                hiddenByPlayer = !mControlsShown,
                editorOpen = editorOpen,
                mappingEnabled = mappingEnabled(),
                hideWhileAiming = mHideWhileAiming,
                lookInForce = lookInForce(),
            )
        )
    }

    /**
     * Whether the engine says the mapping is on.
     *
     * <p>The engine is the truth about it: the switch in the bar is the engine's own flag,
     * and the engine is what decides whether a key becomes a touch.
     *
     * <p>The keys are the mapping's own face, so they come down with it. A control drawn
     * over a game that is not being mapped says nothing true -- the player turned the
     * mapping off, and the circles stayed on the glass as if the keys still did something.
     *
     * <p>Before the engine's first answer there is nothing to say, and the keys are shown
     * as they always were.
     */
    private fun mappingEnabled(): Boolean {
        return !mHaveState || mState.enabled
    }

    /** Shows or hides the controls to match {@link #controlsVisible()}. */
    private fun updateControlsVisibility() {
        if (controlsVisible()) {
            if (mWindows.controls.isEmpty()) {
                showControls()
            }
        } else if (!mWindows.controls.isEmpty()) {
            hideControls()
        }
    }

    private fun updateBarState(state: StateBlob) {
        val bar = mWindows.barPane ?: return
        // The engine is the truth about the switch: it is the thing that decides whether a key
        // becomes a touch.
        //
        // There is no guard here any more, and there does not need to be one: Compose's
        // `Switch` calls `onCheckedChange` only when the player flips it, so the engine's
        // answer cannot echo back into `setMapperEnabled`. The framework's `Switch` needed
        // `mUpdatingSwitch` for exactly that.
        bar.setEnabled(state.enabled)
        val now = SystemClock.uptimeMillis()
        if (state.injected != mSeenInjected) {
            mSeenInjected = state.injected
            mSeenAt = now
        }
        if (state.dropped != mSeenDropped) {
            mSeenDropped = state.dropped
            mDroppedAt = now
        }
        val live = state.armed && state.enabled
        val recent = now - mSeenAt <= RECENT_MS
        // Red only for a *new* refusal: one dropped event must not colour the bar forever.
        val refused = now - mDroppedAt <= RECENT_MS
        val stroke: Int
        if (!live) {
            stroke = getColor(R.color.md3_on_surface_variant)  // not mapping anything
        } else if (refused) {
            stroke = getColor(R.color.md3_error)               // the framework refused
        } else if (recent) {
            stroke = getColor(R.color.md3_primary)             // injecting right now
        } else {
            stroke = getColor(R.color.md3_tertiary)            // armed, waiting for input
        }
        val status = if (!state.enabled)
            getString(R.string.overlay_status_disabled)
            else if (live) MapDocument.label(state.pkg) else getString(R.string.overlay_status_off)
        bar.setStatus(status, stroke)
    }

    // -------------------------------------------------------------------------------------
    // Play mode: one window per binding
    // -------------------------------------------------------------------------------------

    private fun showControls() {
        if (mWindows.hidden) {
            return     // the overlay is hidden: the keys stay hidden too
        }
        if (mGoneHandled) {
            // The game is gone and the mapper is closing with it. The controls were taken
            // down with the bar and the HUD; putting them back now would leave keys over
            // the desktop with nothing to dismiss them.
            return
        }
        hideControls()
        for (b in engineControlBindings()) {
            // The POV is not drawn over the game: it is the mouse's movement and not a
            // key, and a circle in the middle of the game's art looks like a button
            // that is not there. The rule is the overlay's own, so it is a thing a test
            // can reach.
            if (!OverlayModels.Controls.drawn(b.type)) {
                continue
            }
            // A stick's four keys are one control, and the document already groups them.
            val stickKeys = if ("joystick".equals(b.type)) mDocument.stickBindings(b.stick) else null
            val view = ControlView(this, b, b.type, stickKeys)
            val size = buttonSize(b)
            // FLAG_NOT_TOUCHABLE is not optional here.
            //
            // These windows sit exactly where the touches are injected, so a touchable one
            // takes the touch the engine just injected. The engine then never sees the touch
            // the game should have got, and the circle's own touch handler would press the
            // binding again -- a loop that fires thousands of injections a second and leaves
            // the game with a finger that never lifts. The player's own taps on the game's
            // buttons are eaten the same way.
            //
            // The reference implementation does the same thing: its floating window is created
            // with flags 16778040, which is FLAG_NOT_TOUCHABLE among others. An overlay that
            // shows where the controls are has to be invisible to the touch.
            val lp = WindowManager.LayoutParams(
                    size, size,
                    OverlayWindows.OVERLAY_TYPE,
                    OverlayWindows.TOUCH_THROUGH_FLAGS,
                    PixelFormat.TRANSLUCENT)
            lp.gravity = Gravity.TOP or Gravity.START
            lp.x = (b.x * mScreenW).toInt() - size / 2
            lp.y = (b.y * mScreenH).toInt() - size / 2
            // No window-level alpha: the ink carries its own. The controls rest at 30% --
            // an indicator on the game's art, not a layer over it -- and a control that is
            // pressed or held is drawn at full strength by ControlView itself. Dimming the
            // whole window would dim the held state with it.
            if (mWindows.add(view, lp)) {
                mWindows.controls.add(view)
            }
            // A refused window is not a control: the list holds the windows that are
            // really up, and a view that was never attached is a window that can never be
            // shown again.
        }
        mWindows.controlWindowsUp = true
        // The resting controls rest at the player's opacity, and the crosshair comes up with
        // them: both are the overlay's look, and both belong over the game and not over the
        // desktop.
        applyButtonOpacity()
        updateCrosshair()
        // A view that was just made starts idle, and the engine pushes again only when
        // its state changes: without this, a control that is being held would show as
        // idle for as long as it is held.
        applyStateToControls()
    }

    internal fun hideControls() {
        for (v in mWindows.controls) {
            mWindows.remove(v)
        }
        mWindows.controls.clear()
        mWindows.controlWindowsUp = false
        hideCrosshair()
    }

    /**
     * Puts the player's opacity on the resting controls.
     *
     * <p>It is the resting outline's alpha and nothing else: a control that is pressed or
     * held is drawn at full strength, because that is the moment the player is looking for.
     */
    private fun applyButtonOpacity() {
        for (v in mWindows.controls) {
            if (v is ControlView) {
                v.setIdleAlpha(mButtonOpacity)
            }
        }
    }

    /**
     * Shows or takes away the crosshair.
     *
     * <p>The crosshair is a window of its own: it sits in the middle of the screen, and the
     * control windows are one per control, each the size of its key.
     */
    private fun updateCrosshair() {
        if (!mCrosshair || !mWindows.controlWindowsUp) {
            hideCrosshair()
            return
        }
        if (mWindows.crosshair == null || mWindows.crosshair!!.parent == null) {
            // The window can be **refused**: mWindows.add() swallows a failed addView, and
            // then the field holds a view that was never attached. A crosshair that was
            // never attached is never drawn and never comes back, so the check has to
            // look at the parent and not only at the field.
            mWindows.crosshair = CrosshairView(this)
            val lp = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    OverlayWindows.OVERLAY_TYPE,
                    OverlayWindows.TOUCH_THROUGH_FLAGS,
                    PixelFormat.TRANSLUCENT)
            lp.gravity = Gravity.TOP or Gravity.START
            mWindows.add(mWindows.crosshair, lp)
        }
        mWindows.crosshair!!.setSize(mCrosshairSize, Math.min(mScreenW, mScreenH))
    }

    /** Takes the crosshair's window away. */
    private fun hideCrosshair() {
        val crosshair = mWindows.crosshair
        if (crosshair != null) {
            mWindows.remove(crosshair)
            mWindows.crosshair = null
        }
    }

    /**
     * Hides the on-screen controls and the bar, or brings them back.
     *
     * <p>The player asked for both to go: the keys are in the way of a game that has its
     * own HUD, and the bar is in the way of everything. A small handle stays in the
     * corner, because an overlay that cannot be brought back is a dead end -- and the
     * mapper is a foreground service that the player would otherwise have to kill and
     * restart to get the keys back.
     */
    private fun setOverlayHidden(hidden: Boolean) {
        if (hidden == mWindows.hidden) {
            return
        }
        mWindows.hidden = hidden
        if (hidden) {
            hideControls()
            // The mouse's panel is a window over the game like the rest of them: it goes
            // with them, or it stays floating over the game with no way to dismiss it.
            dismissMousePanel()
            mWindows.remove(mWindows.bar)
            // The HUD is a window too: it goes with the rest of the overlay, or it
            // stays floating over the game with no way to dismiss it.
            hideHud()
            showHandle()
        } else {
            removeHandle()
            if (mWindows.bar != null) {
                mWindows.add(mWindows.bar, mWindows.barParams)
            }
            // The editor alone has no HUD over it.
            if (!mEditorOnly) {
                showHud()
            }
            // The overlay is back, and the keys come up with it if they should: the
            // mapping may be off, and then they stay down.
            updateControlsVisibility()
        }
    }

    /**
     * The floating handle: the way back to a hidden overlay.
     *
     * <p>It is its own window, so it survives the removal of the one it hides. It is
     * **touchable** -- it is the only way back, and a handle that could not be tapped
     * would be no handle at all -- so it eats a tap in the corner it sits in. It is small
     * and in the corner, and that is the trade.
     */
    private fun showHandle() {
        removeHandle()
        val pane = OverlayHandle(this) { setOverlayHidden(false) }
        val view = pane.view()

        val lp = WindowManager.LayoutParams(
                Dp.of(this, HANDLE_DP), Dp.of(this, HANDLE_DP),
                OverlayWindows.OVERLAY_TYPE,
                OverlayWindows.READOUT_FLAGS,
                PixelFormat.TRANSLUCENT)
        lp.gravity = Gravity.BOTTOM or Gravity.START
        lp.x = Dp.of(this, 8)
        lp.y = Dp.of(this, 8)
        mWindows.add(view, lp)
        mWindows.handle = view
        // The pane is kept, not just its view: the composition has to be taken down
        // when the handle goes, and a pane that is not held cannot be destroyed.
        mWindows.handlePane = pane
    }

    /** Takes the handle away. */
    private fun removeHandle() {
        mWindows.remove(mWindows.handle)
        mWindows.handle = null
        // The handle is a Compose pane: the composition goes with the window.
        mWindows.handlePane?.destroy()
        mWindows.handlePane = null
    }

    // -------------------------------------------------------------------------------------
    // The editor: the service's side of it
    //
    // The editor is a class of its own (EditorDialogs) and it is the editor's own two
    // listeners, so what is left here is the small surface the editor asks for: the
    // document, the screen, the windows, and the handful of answers that are the
    // service's own -- the mouse's density, the profile's palette, the save.
    // -------------------------------------------------------------------------------------

    /**
     * The sheet for one control, opened from the board.
     *
     * <p>The sheet is the editor's, and the board asks the service for it because the
     * service is what the board talks to.
     */
    internal fun openControlSheet(control: MapDocument.Binding) {
        mEditor.openSheet(control)
    }

    /**
     * A misc card option changed.
     *
     * <p>A checkbox reports 0 or 1, a slider the value it is at.
     *
     * <p>The option is the overlay's and not the editor's: the switch is in the editor and
     * the thing it switches is the overlay over the game.
     */
    internal fun onMiscOptionChanged(option: String, index: Int) {
        if (EditorPanel.OPT_HIDE_WHILE_AIMING.equals(option)) {
            mHideWhileAiming = index != 0
            // The switch is remembered: without this the layout's own look is written
            // down when the service stops, and this one option was never written at all,
            // so it was forgotten every time the mapper started.
            saveOverlayOptions()
            updateControlsVisibility()
        } else if (EditorPanel.OPT_BUTTON_OPACITY.equals(option)) {
            mButtonOpacity = Math.max(0, Math.min(100, index))
            saveOverlayOptions()
            applyButtonOpacity()
        } else if (EditorPanel.OPT_CROSSHAIR.equals(option)) {
            mCrosshair = index != 0
            saveOverlayOptions()
            updateCrosshair()
        } else if (EditorPanel.OPT_CROSSHAIR_SIZE.equals(option)) {
            mCrosshairSize = Math.max(1, Math.min(100, index))
            saveOverlayOptions()
            updateCrosshair()
        }
    }

    /** The value a misc card option holds now. */
    internal fun miscOption(option: String): Int {
        if (EditorPanel.OPT_HIDE_WHILE_AIMING.equals(option)) {
            return if (mHideWhileAiming) 1 else 0
        }
        if (EditorPanel.OPT_BUTTON_OPACITY.equals(option)) {
            return mButtonOpacity
        }
        if (EditorPanel.OPT_CROSSHAIR.equals(option)) {
            return if (mCrosshair) 1 else 0
        }
        if (EditorPanel.OPT_CROSSHAIR_SIZE.equals(option)) {
            return mCrosshairSize
        }
        return 0
    }

    /** The HUD's readouts the panel shows. */
    internal fun hudItems(): Set<String> {
        return mHudItems
    }

    /** The player turned one of the HUD's readouts on or off. */
    internal fun onHudItemChanged(item: String, shown: Boolean) {
        if (shown) {
            mHudItems.add(item)
        } else {
            mHudItems.remove(item)
        }
        saveHudItems()
        // The panel and its readouts were two switches for one thing, and the player asked
        // for one: the panel is up while a readout is on, and it goes away when the last
        // one is off. A panel with nothing in it is a box on the game's screen.
        setHudVisible(mHudItems.isNotEmpty())
    }

    /**
     * The panel's own visibility, and the one place that says whether it is up.
     *
     * <p>It follows the readouts rather than being a switch of its own: the panel is the
     * readouts, so a panel with nothing in it is not a panel.
     *
     * <p>The panel is brought up and its rows are refreshed on **every** call, and not
     * only when the visibility changes. The two are one thing to the player and two
     * things to the code: a readout turned off while the panel is up has to leave the
     * panel, and a panel that was not up has to come up -- and a flag that only acted
     * when it changed did neither.
     */
    private fun setHudVisible(visible: Boolean) {
        if (mShowHud != visible) {
            mShowHud = visible
            saveHudItems()
        }
        if (!visible) {
            hideHud()
            return
        }
        showHud()
        // The pane is up now, and the readouts it shows are the ones the player just
        // chose: a readout turned off has to leave the panel and one turned on has to
        // come into it.
        mWindows.hudPane?.setShown(mHudItems)
    }

    /**
     * Sets one key's size, in dp.
     *
     * <p>The size is clamped to the limits, and the key is marked as resized so the
     * layout's global size stops moving it. The board is laid out again -- not rebuilt:
     * <code>Board.onLayout()</code> measures every control at its size, so a re-layout
     * <em>is</em> the resize.
     *
     * <p>It does not save. The caller saves: a drag saves once, when it ends.
     */
    internal fun setBindingSize(b: MapDocument.Binding, dp: Int) {
        val clamped = Math.max(MapDocument.MIN_KEY_DP,
                Math.min(MapDocument.MAX_KEY_DP, dp.toFloat()))
        if (Math.abs(b.sizeDp - clamped) < 0.5f) {
            return
        }
        b.sizeDp = clamped
        // The size is one of the two things a radius depends on.
        mDocument.refreshRadii()
        if (mBoard != null) {
            mBoard!!.requestLayout()     // the board lays out at the new size
        }
    }

    /**
     * The editor is closed: the overlay's own windows go back over the game.
     *
     * <p>The controls are drawn at the layout's key size, so a size changed in the editor
     * has to be drawn again: the circles over the game would keep the old size until the
     * mapper was armed afresh.
     */
    internal fun restoreControls() {
        // The rule that says whether the keys belong on the screen is the only one, and
        // the mapping is one of the things it reads: the editor closes over a game that
        // is not being mapped, and the keys stay down.
        updateControlsVisibility()
    }

    /**
     * The mapper was started to open the editor and there is nothing else it is for: the
     * game is not running, so it goes away with the editor.
     */
    internal fun finishEditorOnly() {
        if (!mEditorOnly) {
            return
        }
        mEditorOnly = false
        sendActivePackage("")
        stopSelf()
    }

    /** The controls the overlay draws: the ones the engine has. */
    private fun engineControlBindings(): List<MapDocument.Binding> {
        return mDocument.engineControls()
    }

    // -------------------------------------------------------------------------------------
    // Saving, engine calls, status
    // -------------------------------------------------------------------------------------

    /** The slots and the preset catalog, built once per game session. */
    internal fun profiles(): Profiles {
        if (!::mProfiles.isInitialized) {
            mProfiles = Profiles(this)
        }
        return mProfiles
    }

    internal fun saveAndPush() {
        val json = mDocument.toJson()
        if (json.isEmpty()) {
            return
        }
        val file = profiles().documentFile(mPkg, mProfile)
        val dir = file.parentFile
        if (dir != null && !dir.exists() && !dir.mkdirs()) {
            toast(R.string.overlay_save_failed)
            return
        }
        // Written through a temporary file and renamed into place: a half-written layout is a
        // layout the engine cannot parse, and the user's work is gone. The rename is the point
        // at which the new file replaces the old one, and it cannot be half done.
        val tmp = File(file.path + ".tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(json.toByteArray(StandardCharsets.UTF_8))
                out.fd.sync()
            }
        } catch (e: IOException) {
            tmp.delete()
            toast(R.string.overlay_save_failed)
            return
        }
        if (!tmp.renameTo(file)) {
            tmp.delete()
            toast(R.string.overlay_save_failed)
            return
        }
        // Pushing the same document the engine already has is a no-op reset, so the edit applies
        // to a live game immediately instead of at the next launch.
        if (!pushDocument()) {
            toast(R.string.overlay_push_failed)
        }
    }

    /**
     * The map on the board, pushed to the engine.
     *
     * <p>The engine is native and reads a flat list of numbers, not the JSON the file
     * holds. The map that goes out is the map on the board, mouse bindings included:
     * there is no trimmed form of it any more. The mouse belongs to the player while the
     * editor is open because the ENGINE says so (patch 0013), not because the map leaves
     * the mouse out.
     *
     * <p>The inversion is the player's own switch and it is applied here, where the layout
     * is written for the engine: the file keeps the sensitivity the player tuned, and the
     * engine is given the other way round.
     *
     * @return whether the engine took the map.
     */
    private fun pushDocument(): Boolean {
        mDocument.invertLook = MousePrefs.invert(this)
        val spec = mDocument.toSpec()
        // The wire, as the engine gets it. The record's eleventh number is the system
        // sensitivity, and it is the number the inversion turns round: the log says
        // which way round the engine was told to look.
        AopcLog.detail("push: invert=" + mDocument.invertLook + " spec=" + spec)
        return try {
            InputManagerGlobal.getInstance().setGameKeyMap(mPkg, spec)
        } catch (e: RuntimeException) {
            false
        } catch (e: NoSuchMethodError) {
            false
        }
    }

    /**
     * The switch in the floating bar. It turns the mapping off without uninstalling the layout,
     * so the game can be paused, or the desktop used, without the mapper eating the keys.
     */
    private fun setMapperEnabled(enabled: Boolean) {
        try {
            InputManagerGlobal.getInstance().setGameKeyMapperEnabled(enabled)
        } catch (e: RuntimeException) {
            // Nothing to do: a framework without the mapping patch has no switch either.
        } catch (e: NoSuchMethodError) {
            // Nothing to do: a framework without the mapping patch has no switch either.
        }
    }

    private fun sendActivePackage(pkg: String) {
        try {
            InputManagerGlobal.getInstance().setGameKeyMapperActivePackage(pkg)
        } catch (e: RuntimeException) {
            // Nothing to do: the engine refuses, and the service is going away anyway.
        } catch (e: NoSuchMethodError) {
            // Nothing to do: the engine refuses, and the service is going away anyway.
        }
    }

    /**
     * The engine's live state.
     *
     * <p>Everything the overlay shows about a control comes from here. The app keeps the
     * last blob and its own document, and no derived state: there is no field anywhere in
     * this class that says "the fire is held".
     */
    private fun onState(seq: Long, bytes: ByteArray?) {
        // A push that arrives after the service is gone is dropped. It says the game is gone,
        // and the old code read that as "the controls may be shown" and put twenty-one
        // windows back over the desktop. The flag is set on this thread too, so the order is
        // the order the events happened in.
        if (mDestroyed) {
            return
        }
        // A delivery that overtook a newer one is dropped, and it is dropped *before* the
        // blob is read: the read is the half of the work that costs something, and an
        // older blob would be thrown away anyway. The blob is whole-state, so applying
        // the older one would put the overlay back where it was -- and the engine pushes
        // only when its state changes, so nothing would correct it until the next change.
        if (!StateBlob.isNewerDelivery(seq, mLastStateSeq)) {
            return
        }
        // The read is all or nothing: a blob that is refused leaves the last good state
        // on the screen, and the reason is what says why.
        val status = StateBlob.readInto(mState, bytes)
        if (status != StateBlob.Status.OK) {
            // The reason is logged once, when it changes: the engine pushes up to
            // sixty times a second, and a line on every push would drown the game's
            // own logs. The reason is what tells a developer that the overlay is
            // frozen because the two sides disagree.
            if (status != mStateStatus) {
                mStateStatus = status
                Log.w(TAG, "the mapper's state blob was refused: " + status)
            }
            return
        }
        mLastStateSeq = seq
        mStateStatus = StateBlob.Status.OK
        mHaveState = true
        val state = mState
        // The frame rate is the engine's own, pushed with the blob. It is a dash until
        // the engine reports a non-zero one.
        mWindows.hudPane?.setFps(state.fps)
        // The blob's lastMs is an age: the engine measures it when it packs the blob. It is
        // turned into a timestamp here, on the app's own clock, so the panel's readout keeps
        // moving between pushes.
        //
        // The engine measures the age with boot_clock, which counts the time the machine
        // spent suspended, while the app's clock is uptimeMillis, which does not. On a
        // machine that has slept the difference comes out negative, and a timestamp
        // before the app started would say the injection happened before the device woke
        // up -- and the clamp would turn it into the start of the uptime, which is worse.
        // The age is unknown then, and the panel says so.
        val now = SystemClock.uptimeMillis()
        if (state.lastMs < 0) {
            mLastInjectionAt = -1              // the engine has never injected
        } else if (now - state.lastMs < 0) {
            mLastInjectionAt = -2              // the two clocks cannot be compared
        } else {
            mLastInjectionAt = now - state.lastMs
        }
        // The log line is the diagnostic record of the engine, and it is worth having --
        // but only when something changed.
        //
        // The engine's enabled flag and its look-in-force are compared too: the bar's switch
        // and the "hide the layout while aiming" hang on them, and a flip of either has to
        // show up in the log.
        //
        // The counters are NOT in the guard: the injected counter moves on every
        // injection, and the injection is what makes the engine push, so the line would
        // be written sixty times a second. The tick logs the counters instead, once a
        // second.
        if (mLoggedState == null || mLoggedState != state.pkg
                || mLoggedEnabled != state.enabled || mLoggedLook != state.look) {
            mLoggedState = state.pkg
            mLoggedEnabled = state.enabled
            mLoggedLook = state.look
            Log.i(TAG, "state: pkg=" + state.pkg + " armed=" + state.armed
                    + " enabled=" + state.enabled
                    + " injected=" + state.injected + " dropped=" + state.dropped
                    + " lastMs=" + state.lastMs + " look=" + state.look
                    + " lookX=" + state.lookX + " lookY=" + state.lookY
                    + " fps=" + state.fps)
        }
        updateBarState(state)
        // The lock's state reaches the mouse's panel: the latch is the engine's, and the
        // middle mouse button flips it as well, so the switch shows the engine's answer and
        // not what the player last asked for.
        mMousePanel?.setLocked(state.look)
        // The engine's answer reaches the controls. Each view carries its own control id, so
        // there is nothing else to look up, and the app never decides for itself whether a
        // control is held.
        applyStateToControls()
        updateControlsVisibility()
        mEditor.updateStatus(state, mLastInjectionAt)
        checkGameGone(state.pkg)
        // The hotkey: the player asked for the mapper, from inside the game.
        handleHotkey(state)
    }

    /**
     * The hotkey: the player asked for the mapper.
     *
     * <p>F12 over the game is caught by the engine and carried in the state, because the
     * app is the only thing that can put the mapper over a game.
     *
     * <p>The flag is up until the app answers it, and the answer is the layout the app
     * pushes: the push is what clears the flag in the engine. So a request is answered
     * once, and the press after it is a new one.
     */
    private fun handleHotkey(state: StateBlob) {
        // The engine's flag is a level and the app turns it into an edge: one press is
        // one request, even when the answer never reached the engine.
        val isNew = StateBlob.isNewHotkeyRequest(state.hotkey, mHotkeyAnswered)
        mHotkeyAnswered = state.hotkey && !isNew
        if (!isNew) {
            return
        }
        answerHotkey(state)
    }

    /**
     * The hotkey's answer: the layout goes to the engine, the engine is armed for the
     * game, and the overlay comes up over it.
     *
     * <p>It is the same thing the game's own page does when it launches the game, without
     * the launching: the map on the board is pushed, the engine is armed, and the overlay
     * is put up -- even when the player had put it away behind the handle.
     */
    private fun answerHotkey(state: StateBlob) {
        if (state.pkg != mPkg) {
            // The engine is armed for another game: the request is not ours, and pushing
            // our own layout would put one game's map on another game.
            Log.w(TAG, "the hotkey: the engine is armed for " + state.pkg
                    + " and this mapper serves " + mPkg)
            return
        }
        Log.i(TAG, "the hotkey: the mapper was asked for")
        // The map on the board, with the mouse's own inversion folded in.
        if (!pushDocument()) {
            // The engine kept the map it had, so the mapper would run the wrong
            // bindings: the request is refused and the overlay stays as it was.
            toast(R.string.overlay_hotkey_failed)
            return
        }
        // The engine is armed for the game when it is not already: the blob says whether
        // the mapping is in force, and the hotkey is only caught over the game.
        if (!state.armed) {
            sendActivePackage(mPkg)
        }
        // The overlay comes up over the game. The player may have put it away behind the
        // handle, and the hotkey is the way to get it back.
        if (mWindows.hidden) {
            setOverlayHidden(false)
        } else {
            showHud()
        }
        toast(R.string.overlay_hotkey_armed)
    }

    /**
     * The engine's answer reaches the control views.
     *
     * <p>Each view carries its own control id, so there is nothing else to look up, and
     * the app never decides for itself whether a control is held.
     *
     * <p>It is called from {@link #onState(long, StateBlob)} and from {@link #showControls()},
     * because a view that is made after the last blob has to be given the state that the
     * blob already carries: a fresh view starts idle, and the engine pushes again only
     * when its state changes, so a held key would show as idle for as long as it is held.
     */
    private fun applyStateToControls() {
        if (!mHaveState) {
            return
        }
        val state = mState
        for (view in mWindows.controls) {
            if (view is ControlView) {
                val control = view
                control.setControlState(state.controlState(control.getControlId()))
            }
        }
    }

    /**
     * The game closed: take the overlay down and go back to the Game Manager.
     *
     * <p>The engine only knows whether the game is in front. A game that was switched away
     * from and a game that was closed look the same to it -- both disarm the mapping. The task
     * list tells them apart: a closed game's task is gone, a switched-away game's task is
     * still there. A game that is merely switched away keeps its overlay; a closed game takes
     * it down with it.
     */
    private fun checkGameGone(pkg: String) {
        if (mGoneHandled || mPkg.isEmpty()) {
            return
        }
        val now = SystemClock.uptimeMillis()
        if (mPkg.equals(pkg)) {
            mWasArmed = true
            mDisarmedSince = 0
            return
        }
        if (!mWasArmed) {
            // The engine never had this package armed: a launch that failed, or a game that
            // never reached the foreground. There is nothing to tear down -- and the bar is
            // the user's way back to the keys.
            return
        }
        if (mDisarmedSince == 0L) {
            mDisarmedSince = now
            return
        }
        if (now - mDisarmedSince <= GONE_GRACE_MS) {
            return
        }
        val alive = gameStillRunning()
        Log.i(TAG, "gone check: armed=" + pkg + " wasArmed=" + mWasArmed + " alive=" + alive)
        if (alive) {
            // Switched away, not closed. The mapping is disarmed, but the game is alive and
            // the overlay is how the user gets back to it.
            return
        }
        Log.i(TAG, "game " + mPkg + " is gone: the mapper closes with it")
        mGoneHandled = true
        sendActivePackage("")
        toast(getString(R.string.game_closed, MainActivity.gameLabel(this, mPkg)))
        // The mapper belongs to the game. Once the game is closed there is nothing left to
        // map, and a floating bar over the desktop is a thing the user has to dismiss by
        // hand. stopSelf() runs onDestroy(), which takes every window down.
        stopSelf()
    }

    /**
     * Is the game still running? The task list answers it: a closed game has no task.
     *
     * <p>This needs REAL_GET_TASKS, and the app is signed with the platform key, so the
     * signature half of the permission is enough -- no privapp allowlist entry, no user
     * setting. If the query cannot be made at all the game is assumed to be alive: yanking
     * the overlay away on a failed query would be worse than leaving it up.
     */
    private fun gameStillRunning(): Boolean {
        try {
            // The task list is asked in one place -- RunningTasks, which the frame rate's
            // task id comes from as well -- so the two cannot disagree about which task
            // is the game's.
            //
            // The limit the list is asked for has to be generous. The list is the most
            // recent tasks first, and on a desktop every open window is a task, so a
            // small limit would leave a running game off the list -- and "the game is not
            // in the list" is read here as "the game closed", which would take the overlay
            // down while the game is still there.
            for (task in RunningTasks.query()) {
                if (RunningTasks.belongsTo(mPkg, task)) {
                    return true
                }
            }
            return false
        } catch (e: Throwable) {
            Log.e(TAG, "task query failed, assuming the game is alive: " + e)
            return true
        }
    }

    /**
     * The task id of the game being mapped.
     *
     * <p>The engine needs it to ask SurfaceFlinger for the game's frame rate: the
     * frame-rate listener is per-task, and the task id is the framework's own. No focus
     * path in the tree carries one, so the app supplies it -- and the app already asks
     * for the task list.
     */
    private fun gameTaskId(): Int {
        // The task that BELONGS to the game, not one whose top activity happens to be
        // the game's: a permission dialog on top of the game is the game's task, and
        // the frame rate belongs to the task, not to whatever is drawn over it.
        val task = RunningTasks.forPackage(mPkg).firstOrNull { it.isFocused }
        return task?.taskId ?: 0
    }

    /**
     * Hands the engine the task id of the game being mapped, when it has changed.
     *
     * <p>The id cannot be pushed once, when the service starts: the service is started
     * before the game is launched, so there is no focused game task yet and the id would
     * be zero. The game comes up later, and the id changes then, and it changes again
     * when the game is restarted or another game is brought forward.
     */
    private fun pushGameTaskIdIfChanged() {
        val taskId = gameTaskId()
        if (taskId == mPushedTaskId) {
            return
        }
        mPushedTaskId = taskId
        pushGameTaskId(taskId)
    }

    /** Hands the engine the task id of the game being mapped. Zero means none. */
    private fun pushGameTaskId(taskId: Int) {
        try {
            InputManagerGlobal.getInstance().setGameKeyMapperTaskId(taskId)
        } catch (e: RuntimeException) {
            // A framework without the mapping patch has no task id either.
        } catch (e: NoSuchMethodError) {
            // A framework without the mapping patch has no task id either.
        }
    }

    internal fun toast(res: Int) {
        Toast.makeText(this, res, Toast.LENGTH_SHORT).show()
    }

    internal fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    // -------------------------------------------------------------------------------------
    // HUD: the frame rate and the network rate
    // -------------------------------------------------------------------------------------

    /**
     * The HUD panel: the game's frame rate and the network rate.
     *
     * <p>It is a window of its own and it is draggable. It takes touches, but only within
     * its own bounds: the window is NOT_TOUCH_MODAL, so a tap meant for the game outside
     * the panel still reaches the game.
     */
    private fun showHud() {
        if (mWindows.hud != null || !mShowHud) {
            return
        }
        // The pane draws the card and reports the drag; the service owns the window and
        // moves it, because a ComposeView cannot move its own overlay window.
        val pane = OverlayHud(
            this,
            { dxPixels, dyPixels -> onHudMoved(dxPixels, dyPixels) },
            // The position is written once, when the drag ends: a drag is about a hundred
            // move events, and each one would queue a write of the preferences file.
            { saveHudPosition() },
        )
        val view = pane.view()
        pane.setFps(if (mHaveState) mState.fps else 0f)
        pane.setShown(mHudItems)
        pane.setNetwork(mNetworkRate)
        val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                OverlayWindows.OVERLAY_TYPE,
                // The panel is draggable, so it takes touches -- but only inside itself:
                // NOT_TOUCH_MODAL leaves the rest of the screen to the game.
                OverlayWindows.READOUT_FLAGS,
                PixelFormat.TRANSLUCENT)
        lp.gravity = Gravity.TOP or Gravity.START
        // The position goes into the params before the window is added: updateViewLayout
        // throws on a view that is not attached to the window manager yet.
        lp.x = (mHudX * mScreenW).toInt()
        lp.y = (mHudY * mScreenH).toInt()
        mWindows.hud = view
        mWindows.hudPane = pane
        mWindows.hudParams = lp
        mWindows.add(view, lp)
        if (view.parent == null) {
            // The window was refused (no SYSTEM_ALERT_WINDOW). Leave no stale view
            // behind, or the panel can never be shown again.
            mWindows.hud = null
            // The composition goes with it: the pane was built and the window refused
            // it, so nothing will ever draw it.
            pane.destroy()
            mWindows.hudPane = null
            mWindows.hudParams = null
        }
        // The panel's own width is not known until it has been laid out, and the clamp
        // needs it: a panel that was dragged to the right edge of a wide screen comes
        // back hanging off the edge of a narrow one. The first frame uses the fallback in
        // maxHudX(); this corrects it once the width is known.
        view.post {
            mHudX = HudGeometry.clamp(mHudX, 0f, maxHudX())
            mHudY = HudGeometry.clamp(mHudY, 0f, maxHudY())
            updateHudPosition()
        }
    }

    /**
     * The HUD panel was dragged: the panel follows the finger.
     *
     * <p>The deltas are pixels; the position is a fraction of the screen.
     */
    private fun onHudMoved(dxPixels: Float, dyPixels: Float) {
        mHudX = HudGeometry.clamp(mHudX + hudFraction(dxPixels, mScreenW), 0f, maxHudX())
        mHudY = HudGeometry.clamp(mHudY + hudFraction(dyPixels, mScreenH), 0f, maxHudY())
        updateHudPosition()
    }

    /**
     * A pixel delta as a fraction of the screen.
     *
     * <p>The screen size is read once, in onCreate, but a drag can arrive before it is
     * known. A division by zero would be a NaN, and a NaN in the position would take the
     * panel off the screen for good, so an unknown screen size means no movement.
     */
    private fun hudFraction(pixels: Float, screenSize: Int): Float {
        if (screenSize <= 0) {
            return 0f
        }
        return pixels / screenSize
    }

    /** The largest screen fraction the panel's left edge can take. */
    private fun maxHudX(): Float {
        val w = mWindows.hud?.width ?: 0
        if (mScreenW <= 0 || w <= 0) {
            return 0.9f
        }
        return Math.max(0f, 1f - w.toFloat() / mScreenW)
    }

    /** The largest screen fraction the panel's top edge can take. */
    private fun maxHudY(): Float {
        val h = mWindows.hud?.height ?: 0
        if (mScreenH <= 0 || h <= 0) {
            return 0.95f
        }
        return Math.max(0f, 1f - h.toFloat() / mScreenH)
    }

    /** Moves the HUD to where the fraction says it is. */
    private fun updateHudPosition() {
        val hud = mWindows.hud
        val params = mWindows.hudParams
        if (hud == null || params == null || hud.parent == null) {
            // Not attached: there is nothing to move, and updateViewLayout throws on a
            // view the window manager does not know.
            return
        }
        params.x = (mHudX * mScreenW).toInt()
        params.y = (mHudY * mScreenH).toInt()
        try {
            mWindows.update(hud, params)
        } catch (e: RuntimeException) {
            // A layout update is not worth taking the mapper down for.
            Log.w(TAG, "updateHudPosition failed: " + e.message)
        }
    }

    /** Takes the HUD off the screen. */
    private fun hideHud() {
        mWindows.remove(mWindows.hud)
        mWindows.hud = null
        // The panel is a Compose pane: the composition goes with the window.
        mWindows.hudPane?.destroy()
        mWindows.hudPane = null
        mWindows.hudParams = null
    }

    /**
     * Reads back where the panel was left.
     *
     * <p>The position is stored as a fraction of the screen, so the panel lands in the
     * same place on a different screen -- and the fraction has to be clamped against
     * that screen, or a panel that was dragged to the right edge of a wide screen comes
     * back hanging off the edge of a narrow one, and one that was dragged off the edge
     * entirely cannot be touched at all.
     */
    private fun loadHudPosition() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        // The clamp here is against the screen, not against the panel: the panel does not
        // exist yet, so maxHudX() would answer with its fallback and a HUD that was
        // dragged to the right edge would come back short of it. The clamp against the
        // panel's real width happens once the panel has been laid out.
        mHudX = HudGeometry.clamp(prefs.getFloat(PREFS_X, mHudX), 0f, 1f)
        mHudY = HudGeometry.clamp(prefs.getFloat(PREFS_Y, mHudY), 0f, 1f)
    }

    /** Stores where the panel is, so it comes back in the same place. */
    private fun saveHudPosition() {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putFloat(PREFS_X, mHudX)
                .putFloat(PREFS_Y, mHudY)
                .apply()
    }

    /**
     * Whether the HUD is shown, and where it sits.
     *
     * <p>The visibility is a preference of the player's: a game that wants the screen to
     * itself gets it without the frame rate counter, in every game, not in the one that
     * was open when the player said so.
     */
    /**
     * Reads the panel's own visibility back.
     *
     * <p>The panel's switch of its own is gone: the panel is its readouts, so the
     * visibility follows them, and the pref that used to hold the switch is written back
     * from them. The two cannot disagree.
     */
    private fun loadHudVisibility() {
        mShowHud = mHudItems.isNotEmpty()
        saveHudItems()
    }

    /**
     * Reads the HUD's own readouts back: which of them the panel shows.
     *
     * <p>Panda's status line has a switch per item, and the panel here has the same two.
     * They are the player's and not the layout's, like the panel itself: a player who wants
     * the game without a clock over it wants it without one in every game.
     */
    private fun loadHudItems() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val items = HashSet<String>()
        for (item in OverlayModels.HudRows.ALL) {
            if (prefs.getBoolean(PREFS_ITEM_PREFIX + item, true)) {
                items.add(item)
            }
        }
        mHudItems = items
    }

    /** Writes the HUD's own readouts down, so they survive the service. */
    private fun saveHudItems() {
        val editor = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
        for (item in OverlayModels.HudRows.ALL) {
            editor.putBoolean(PREFS_ITEM_PREFIX + item, mHudItems.contains(item))
        }
        editor.apply()
    }

    /**
     * Reads the overlay's own look back: how opaque the resting controls are, and whether
     * the crosshair is drawn.
     *
     * <p>They are the player's and not the layout's, like the HUD: a game that wants the
     * screen to itself gets it without the overlay over it, in every game and not in the one
     * that was open when the player said so.
     */
    private fun loadOverlayOptions() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        mButtonOpacity = Math.max(0, Math.min(100,
                prefs.getInt(PREFS_OPACITY, DEFAULT_BUTTON_OPACITY)))
        mCrosshair = prefs.getBoolean(PREFS_CROSSHAIR, false)
        mCrosshairSize = Math.max(1, Math.min(100,
                prefs.getInt(PREFS_CROSSHAIR_SIZE, DEFAULT_CROSSHAIR_SIZE)))
        mHideWhileAiming = prefs.getBoolean(PREFS_HIDE_WHILE_AIMING, false)
    }

    /** Writes the overlay's own look down, so it survives the service. */
    private fun saveOverlayOptions() {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putInt(PREFS_OPACITY, mButtonOpacity)
                .putBoolean(PREFS_CROSSHAIR, mCrosshair)
                .putInt(PREFS_CROSSHAIR_SIZE, mCrosshairSize)
                .putBoolean(PREFS_HIDE_WHILE_AIMING, mHideWhileAiming)
                .apply()
    }

    /**
     * The network rate, differenced from the last sample.
     *
     * <p>The total received bytes only go up, so the rate is the difference between two
     * samples. It is sampled once a second, on the same handler as the rest.
     *
     * <p>What it measures: the whole device's inbound rate. TrafficStats counts across
     * all network interfaces and since the device booted, so the readout includes
     * background sync and system traffic -- it is not the game's traffic alone. The
     * label says "NET (device)" because that is what the number is.
     *
     * <p>The read is in a try/catch on purpose: the stats service throws
     * {@link IllegalStateException} when it was never initialised, and an exception on
     * the tick would take the tick down with it.
     */
    private fun sampleNetwork() {
        val now = SystemClock.uptimeMillis()
        val rx: Long
        try {
            rx = TrafficStats.getTotalRxBytes()
        } catch (e: RuntimeException) {
            // No stats service: no rate this second, and the last sample stays.
            return
        }
        if (mLastRxAt != 0L) {
            val bytes = rx - mLastRxBytes
            val ms = now - mLastRxAt
            // What the platform's counter said, and what came of it. A reading of -1 is
            // the platform's way of saying "this device does not count", and the readout
            // has to be able to tell that apart from a device that is counting nothing.
            AopcLog.detail("net: total=" + rx + " delta=" + bytes + " in " + ms + "ms")
            if (ms > 0 && bytes >= 0) {
                val perSecond = bytes * 1000.0 / ms
                val text = if (perSecond >= 1024 * 1024)
                    java.lang.String.format(java.util.Locale.US, "%.1fMB/S", perSecond / (1024 * 1024))
                    else java.lang.String.format(java.util.Locale.US, "%.0fKB/S", perSecond / 1024)
                mNetworkRate = text
                mWindows.hudPane?.setNetwork(text)
            }
        }
        mLastRxBytes = rx
        mLastRxAt = now
    }

    // -------------------------------------------------------------------------------------
    // The crash handler
    // -------------------------------------------------------------------------------------

    /**
     * Log a crash instead of losing it.
     *
     * <p>The overlay is a foreground service in the app's process: a crash there takes the
     * mapper down with it, and the only trace is a tombstone line that says nothing about
     * which window operation failed. The handler writes the stack to logcat and to a file the
     * user can pull, and then lets the crash happen as it would have anyway.
     */
    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val report = describeCrash(thread, error)
                Log.e(TAG, "CRASH " + report)
                writeCrashFile(report)
            } catch (ignored: Throwable) {
                // A crash handler that crashes is worse than no handler.
            }
            if (previous != null) {
                previous.uncaughtException(thread, error)
            }
        }
    }

    private fun describeCrash(thread: Thread, error: Throwable): String {
        val text = StringWriter()
        error.printStackTrace(PrintWriter(text))
        return "thread=" + thread.name + " at " + System.currentTimeMillis() + "\n" + text
    }

    /** The crash log lives in the app's files directory: adb root can pull it. */
    private fun writeCrashFile(report: String) {
        val file = File(getFilesDir(), "mapper-crash.log")
        try {
            FileWriter(file, true).use { writer ->
                writer.write("---- " + Date() + " ----\n")
                writer.write(report)
                writer.write("\n")
            }
        } catch (e: IOException) {
            Log.e(TAG, "could not write the crash log: " + e.message)
        }
    }

    /**
     * The size of a control, in pixels.
     *
     * <p>Each key is its own size: a key the player resized by hand keeps that size, and
     * every other key follows the layout's. The movement pad is a key like the others --
     * the disc is the control's own circle, and the radius it is drawn and injected at is
     * computed from that size.
     */
    internal fun buttonSize(b: MapDocument.Binding): Int {
        val size = Dp.of(this, Math.round(mDocument.sizeFor(b)))
        if ("joystick".equals(b.type)) {
            // The movement pad is always big enough to read: a stick whose circle is a
            // speck tells the player nothing about where the stick is.
            return Math.max(Dp.of(this, MIN_BUTTON_DP), size)
        }
        return size
    }

    companion object {
        /**
         * The display's own size, its density and its scale factor, or null when the
         * display cannot be asked.
         *
         * <p>The size is the **display's** own and not the window's: the service runs in
         * the app's process and the app's context is the freeform Game Manager window, so
         * `getCurrentWindowMetrics()` reports that window while the engine injects at a
         * fraction of the DISPLAY. `getRealMetrics()` is the display's own logical size.
         */
        internal fun screenOf(context: Context): ScreenMetrics? {
            val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager?
            val display = dm?.getDisplay(Display.DEFAULT_DISPLAY) ?: return null
            val metrics = DisplayMetrics()
            display.getRealMetrics(metrics)
            if (metrics.widthPixels <= 0 || metrics.heightPixels <= 0) {
                return null
            }
            return ScreenMetrics(
                width = metrics.widthPixels,
                height = metrics.heightPixels,
                xDpi = if (metrics.xdpi > 0) metrics.xdpi else metrics.densityDpi.toFloat(),
                yDpi = if (metrics.ydpi > 0) metrics.ydpi else metrics.densityDpi.toFloat(),
                density = context.resources.displayMetrics.density,
            )
        }

        const val EXTRA_PKG = "pkg"
        const val EXTRA_PROFILE = "profile"

        /**
         * Open the editor and nothing else.
         *
         * <p>The game page's "Edit controls" is the editor's second door. There is no game in
         * front then, so the strip and the play-mode keys have nothing to sit over: the editor
         * opens alone, and closing it stops the mapper.
         */
        const val EXTRA_EDITOR = "editor"

        /** The tag every line of the mapper's own logging carries. */
        private const val TAG = AopcLog.TAG
        private const val CHANNEL_ID = "mapper"
        /** Where the mouse's dots per inch live: it is a property of the mouse, not of a game. */

        private const val NOTIF_ID = 1
        private const val MIN_BUTTON_DP = 44
        /**
         * The handle's size: Material's own minimum touch target.
         *
         * <p>It is the one control the player has to hit to get the overlay back, and it
         * was 44 dp while it was an `ImageView`. The icon button inside it is 48 dp, so
         * the window is 48 dp too -- a button that is bigger than the window it is in is a
         * button whose corners are not there.
         */
        private const val HANDLE_DP = 48
        private const val POLL_MS = 1000L
        private const val RECENT_MS = 2000L

        /**
         * The resting controls' opacity, as a percentage, when the player has not said otherwise.
         *
         * <p>Thirty per cent is where the overlay's resting outline has always been, and it is
         * the default Panda uses as well.
         */
        private const val DEFAULT_BUTTON_OPACITY = 30

        /** The crosshair's size, as a percentage of the screen's short side. */
        private const val DEFAULT_CROSSHAIR_SIZE = 3

        /**
         * How long the engine may report "not in front" before the game counts as closed.
         *
         * <p>The engine drops mapping 1.5 s after the game leaves the foreground, so anything
         * shorter than that would race it. 2.5 s is past the engine's own grace, so by the time
         * this fires the engine has already disarmed.
         */
        private const val GONE_GRACE_MS = 2500L

        /** Where the HUD sat the last time: the fractions, so it lands in the same place. */
        private const val PREFS_NAME = "aopc_hud"
        private const val PREFS_X = "hud_x"
        private const val PREFS_Y = "hud_y"

        /** The prefix of the per-item switches: "hud_item_fps" and so on. */
        private const val PREFS_ITEM_PREFIX = "hud_item_"
        /** The resting controls' opacity, in percent. */
        private const val PREFS_OPACITY = "button_opacity"
        /** Whether the crosshair is drawn. */
        private const val PREFS_CROSSHAIR = "crosshair"
        /** The crosshair's size, in percent of the screen's short side. */
        private const val PREFS_CROSSHAIR_SIZE = "crosshair_size"
        /** Whether the controls go away while the player is aiming. */
        private const val PREFS_HIDE_WHILE_AIMING = "hide_while_aiming"
    }
}
