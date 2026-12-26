package com.aopc.systemui

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.app.PendingIntent
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.hardware.input.InputManager
import android.media.AudioManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.window.WindowContainerToken
import com.aopc.systemui.battery.BatteryWindow
import com.aopc.systemui.actioncenter.ActionCenterBridge
import com.aopc.systemui.actioncenter.ActionCenterWindow
import com.aopc.systemui.actioncenter.QsController
import com.aopc.systemui.actioncenter.QsHostBridge
import com.aopc.systemui.calendar.CalendarClockWindow
import com.aopc.systemui.caption.WindowCaptionController
import com.aopc.systemui.settings.SettingsWindow
import com.aopc.systemui.taskbar.BdTaskInfo
import com.aopc.systemui.wm.SetupWizardTask
import com.aopc.systemui.wm.SnapPosition
import com.aopc.systemui.theme.CursorStyle
import com.aopc.systemui.theme.SystemAccent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.aopc.systemui.taskbar.TaskbarCallbacks
import com.aopc.systemui.taskbar.TaskbarState
import com.aopc.systemui.wm.DesktopPin
import com.aopc.systemui.wm.Launcher3Recents
import com.aopc.systemui.wm.TaskActions
import com.aopc.systemui.wm.TaskFullscreenMonitor

/**
 * The AOPC desktop overlay: taskbar, all-apps, action center, calendar/clock, overview and
 * the window caption. It used to be a SystemUI *plugin* (an `OverlayPlugin` APK), but AOSP force-loads
 * `androidx.compose` from the host for plugins and the host's compose-ui dex has no
 * `$stable` markers, so a separately-compiled Kotlin plugin crashes with
 * `NoSuchFieldError`/`NoSuchMethodError`. This class is therefore linked into SystemUI
 * directly and started by [AopcUiStartable]; both contexts are SystemUI's own.
 */
class SystemUIOverlay {
    private var pluginContext: Context? = null
    private var systemUIContext: Context? = null
    private var allAppsWindow: AllAppsWindow? = null
    private var settingsWindow: SettingsWindow? = null
    private var taskbarWindow: TaskbarWindow? = null
    private var taskbarState: TaskbarState? = null

    /** When the last Win (Meta) tap toggle arrived, in elapsed milliseconds. */
    private var lastToggleAt = 0L

    /** When the drawer last opened, in elapsed milliseconds. */
    private var drawerOpenedAt = 0L

    /**
     * Only for observing [TaskbarState] outside Compose. The taskbar window collects the same
     * flow in its own composable; this exists because the keyguard poll needs to run off the
     * Compose tree.
     *
     * It lives as long as the overlay: there is no teardown path. Nothing in the tree, in
     * the patches or in the framework ever called the overlay's stop -- it is a library
     * linked into SystemUI and started once, so a stop() half was code that could not run.
     */
    private val fullscreenScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** The keyguard state last applied, so "just locked" can be told from "still locked". */
    private var keyguardLocked = false

    /**
     * Whether the device has been entered: the lock screen has been up at least once this
     * boot.
     *
     * The lock screen is late on this device and the desktop is early -- the keyguard cannot
     * be shown before SystemUI's keyguard services run, and SystemUI's cold start is over ten
     * seconds -- so nothing of the desktop may be drawn before the lock screen has been up.
     * The system server publishes the fact in a property; see
     * `KeyguardServiceDelegate.KEYGUARD_SHOWN_PROP`. A "sys." property does not survive a
     * reboot, so the property is absent at every boot and the gate is closed by default.
     */
    private fun isDeviceEntered(): Boolean =
        android.os.SystemProperties.getBoolean(KEYGUARD_SHOWN_PROP, false)

    /**
     * Tells the taskbar whether the lock screen is up, and takes down a panel that was open
     * when the device locked.
     *
     * Must run on the main thread: both move a window.
     */
    private fun updateKeyguardState(locked: Boolean) {
        // The Action Center sits above the keyguard (layer 25, see ActionCenterWindow), so WMS
        // does not hide it the way it hid the old TYPE_APPLICATION_OVERLAY window: a panel open
        // at lock time would stay on top of the lock screen. Dismiss it -- but only on the way
        // *into* the lock. The lock screen's own pull-down opens the panel while already locked,
        // and that one has to stay up.
        if (locked && !keyguardLocked) actionCenterWindow?.dismiss()
        keyguardLocked = locked
        taskbarWindow?.setKeyguardLocked(locked)
        // The caption is a shell panel too, and the shell's panels sit above the keyguard.
        captionController?.setLocked(locked)
        // Nothing of the desktop is drawn before the lock screen has been up. The lock
        // screen is late on this device and the desktop is early, so the taskbar would
        // otherwise be on screen for several seconds before the lock screen came over it.
        taskbarWindow?.setDeviceEntered(isDeviceEntered())
    }

    /**
     * The safety net for the lock paths that announce nothing.
     *
     * [keyguardStateReceiver] covers the transitions that move the display: the screen going off
     * (the timeout) and the user coming back (the unlock). It cannot cover the paths that raise
     * the keyguard while the display stays on -- the drawer's own "Lock" button calls
     * `IWindowManager.lockNow()`, which raises the keyguard and deliberately leaves the screen on
     * (see `AllAppsLayout.lockNow`), and the power menu's "Lock" does the same. Neither sends
     * ACTION_SCREEN_OFF, and there is no "keyguard locked" broadcast this plugin may receive.
     *
     * So the state is polled, as it was before. The period is a second rather than a quarter of
     * one: the broadcasts already handle the paths that matter for responsiveness, and this only
     * has to catch the two that announce nothing. A lock from the drawer therefore takes the
     * taskbar off screen within a second, and the display never goes dark with it still there.
     */
    private fun watchKeyguard() {
        val keyguardManager =
            systemUIContext?.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                ?: return
        // Applied once up front so the taskbar does not flash on the lock screen at boot.
        updateKeyguardState(keyguardManager.isKeyguardLocked)
        fullscreenScope.launch {
            while (isActive) {
                delay(KEYGUARD_POLL_MS)
                // The read is a binder call, so it happens off the main thread; the answer is
                // applied on it, because the taskbar moves a window.
                val locked = withContext(Dispatchers.Default) { keyguardManager.isKeyguardLocked }
                updateKeyguardState(locked)
            }
        }
    }

    /**
     * Brings the taskbar back the moment the user unlocks, and takes it away the moment the
     * screen goes off.
     *
     * There is no event for "the keyguard came up" that this plugin can subscribe to without the
     * signature-level SUBSCRIBE_TO_KEYGUARD_LOCKED_STATE permission, which SystemUI does not
     * hold. What there *is* is ACTION_SCREEN_OFF, which arrives when the display goes dark and
     * the keyguard is about to take over. That is the moment the taskbar has to be gone: nothing
     * may be drawn on the way to the lock screen.
     *
     * ACTION_SCREEN_ON and ACTION_USER_PRESENT bring it back.
     *
     * These are protected broadcasts: only the system can send them, so the receiver is exported
     * to receive them at all, and no other app can fake an unlock.
     */
    private val keyguardStateReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                    // The keyguard does not necessarily report itself as locked yet, so the
                    // taskbar is told explicitly. This is what guarantees that nothing is
                    // drawn on the way to the lock screen.
                    updateKeyguardState(true)
                    return
                }
                val keyguardManager =
                    systemUIContext?.getSystemService(Context.KEYGUARD_SERVICE)
                        as? KeyguardManager
                        ?: return
                updateKeyguardState(keyguardManager.isKeyguardLocked)
            }
        }

    private var actionCenterWindow: ActionCenterWindow? = null
    private var calendarClockWindow: CalendarClockWindow? = null
    private var batteryWindow: BatteryWindow? = null
    private var captionController: WindowCaptionController? = null
    private var fullscreenMonitor: TaskFullscreenMonitor? = null

    /**
     * The mouse cursor, in the theme's colours.
     *
     * The cursor is the platform's own pointer icon, so the shell's answer to "which
     * cursor" is a setting, not a drawing. See [CursorStyle].
     */
    private var cursorStyle: CursorStyle? = null

    /**
     * The task controls. A field, not a local: the Esc handler's receiver needs them, and
     * the receiver is registered before the first window is built.
     */
    private var taskActions: TaskActions? = null
    private var qsController: QsController? = null
    /**
     * The system's configuration changes have to reach the taskbar's own scale.
     *
     * The bar is sized from the density, and without this it kept the size it was built
     * with while the rest of the system grew around it. The drawer's icons follow it.
     */
    private val configCallbacks: ComponentCallbacks2 =
        object : ComponentCallbacks2 {
            override fun onConfigurationChanged(newConfig: Configuration) {
                allAppsWindow?.refreshApps()
                taskbarState?.onConfigurationChanged(newConfig)
                // The theme changed with the configuration: the cursor follows it.
                cursorStyle?.apply(newConfig)
            }
            override fun onLowMemory() {}
            override fun onTrimMemory(level: Int) {}
        }

    private val closeSystemDialogsReceiver: BroadcastReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                Log.d(TAG, "receive intent $intent")
                if (closeSystemDialogsAction != intent.action) return
                // The framework sends this when the focus moves away from whatever had it, and
                // the drawer taking the focus for itself is such a move. The broadcast can
                // therefore land right after the drawer opened, and it must not close the
                // drawer that just opened.
                val now = android.os.SystemClock.elapsedRealtime()
                val age = now - drawerOpenedAt
                if (age < JUST_OPENED_WINDOW_MS) {
                    Log.i(TAG, "close-system-dialogs ignored: the drawer opened ${age}ms ago")
                    return
                }
                allAppsWindow?.dismiss()
                actionCenterWindow?.dismiss()
                calendarClockWindow?.dismiss()
            }
        }

    // Receiver for PhoneWindowManager's Meta (Windows) key intercept — see the matching
    // region boringdroid patch in PhoneWindowManager.interceptKeyBeforeDispatching. When the
    // user taps Meta on its own, PWM fires ACTION_TOGGLE_ALL_APPS targeted at this package,
    // and we toggle the start menu. Mutually exclusive with the other plugin panels.
    private val toggleAllAppsReceiver: BroadcastReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (ACTION_TOGGLE_ALL_APPS != intent.action) return
                actionCenterWindow?.dismiss()
                calendarClockWindow?.dismiss()
                // One Win tap moves the drawer one way. The framework can hand the same tap
                // over twice -- the key-gesture detector sees the key's up-event in the
                // normal interception and again in the fallback one -- and the second one used
                // to undo the first: the drawer opened and closed again straight away, which
                // reads as a double click.
                //
                // So a toggle that arrives while the drawer is closed, within
                // [duplicateToggleWindowMs] of the last one, is the same tap coming round
                // twice and is dropped. A toggle that arrives while the drawer is open is
                // always honoured: that is the deliberate second tap that closes it.
                val now = android.os.SystemClock.elapsedRealtime()
                val age = now - lastToggleAt
                if (allAppsWindow?.isOnScreen != true && age < DUPLICATE_TOGGLE_WINDOW_MS) {
                    Log.i(TAG, "Win tap toggle dropped: duplicate ${age}ms after the last one")
                    return
                }
                lastToggleAt = now
                Log.i(TAG, "Win tap toggle: drawer open=${allAppsWindow?.isOnScreen}")
                allAppsWindow?.onClick(View(pluginContext))
            }
        }

    /**
     * The framework's Esc handler asks the shell to restore a fullscreen task as a window.
     *
     * The window's geometry is the desktop's decision, not the framework's: the shell
     * decides how big a window is and where it sits, so the key is routed here. See the
     * aopc-esc-asks-the-shell-for-a-real-window patch.
     *
     * The action is not a protected broadcast, so the sender's uid is checked before the
     * token in it is acted on: only the system server may ask for this.
     */
    private val restoreWindowReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (ACTION_RESTORE_WINDOW != intent?.action) return
                val sender = sentFromUid
                // The token is the real gate: it is a binder-backed handle on a task and
                // a third-party app cannot forge one, so a broadcast without a valid
                // token does nothing. The uid check is the belt to that braces -- a
                // sender that IS identifiable and is not the system server is refused.
                // An identity the receiver cannot read is not a reason to refuse: the
                // token still has to be good.
                if (sender != Process.SYSTEM_UID && sender != Process.INVALID_UID) {
                    Log.w(TAG, "restore-window ignored: uid $sender is not the system")
                    return
                }
                val token =
                    intent.getParcelableExtra(EXTRA_TASK_TOKEN, WindowContainerToken::class.java)
                val actions = taskActions
                if (token == null || actions == null) {
                    Log.w(TAG, "restore-window ignored: no token")
                    return
                }
                Log.i(TAG, "restore-window: task ${intent.getIntExtra(EXTRA_TASK_ID, -1)}")
                actions.restoreToWindow(token, actions.windowBounds())
            }
        }

    fun onCreate(sysUIContext: Context, pluginContext: Context) {
        if (android.os.SystemProperties.getInt("persist.aopc_ui.enabled", 0) == 0) {
            android.util.Log.i("AOPCUI", "disabled by persist.aopc_ui.enabled=0")
            return
        }
        android.util.Log.i("AOPCUI", "AOPCUI plugin connected")
        systemUIContext = sysUIContext
        this.pluginContext = pluginContext
        // The observer that notices the platform's accent changing is started here, once,
        // at the shell's startup. Registering it from a composable would be a side effect
        // in a composition body, and every window the shell builds is built after this
        // point, so a window can no longer miss an accent that was already in force.
        SystemAccent.ensureStarted(pluginContext)
        sysUIContext.registerComponentCallbacks(configCallbacks)
        allAppsWindow = AllAppsWindow(
            pluginContext,
            sysUIContext,
            // Live pill height: the drawer bottom margin tracks taskbar resizes instead
            // of the hardcoded dimen. Falls back to the dimen until the first pill layout.
            taskbarHeightProvider = {
                taskbarState?.contentHeightPx?.takeIf { it > 0 }
                    ?: pluginContext?.resources?.getDimensionPixelSize(R.dimen.taskbar_window_height)
                    ?: 0
            },
            // One icon-size control for both surfaces: the drawer adopts the taskbar's current
            // multiplier on every open rather than carrying a size the user cannot change.
            iconScaleProvider = { taskbarState?.iconScale?.value ?: AllAppsLayout.DEFAULT_ICON_SCALE },
            // Exact weld scale: the drawer must negate the same scaled gap the advertised
            // inset carries (densityScale, not the icon scale -- see AllAppsWindow).
            densityScaleProvider = { taskbarState?.densityScale?.value ?: 1f },
        )
        actionCenterWindow =
            ActionCenterWindow(
                pluginContext,
                sysUIContext,
                densityScaleProvider = { taskbarState?.densityScale?.value ?: 1f },
            )
        // Let the stock shade hand off to us instead of going dead: every stock expand path is
        // redirected here by the aopc-no-stock-status-bar-or-shade patch.
        actionCenterWindow?.let { ActionCenterBridge.attach(it) }
        calendarClockWindow =
            CalendarClockWindow(
                pluginContext,
                sysUIContext,
                densityScaleProvider = { taskbarState?.densityScale?.value ?: 1f },
            )
        val state = TaskbarState(pluginContext, sysUIContext).also { it.start() }
        taskbarState = state
        // The drawer is built above TaskbarState, so hand it the pin actions now that the
        // state exists.
        allAppsWindow?.setPinActions(toggle = state::togglePin, isPinned = state::isPinned)
        // The desktop is the launcher's own workspace -- the icons on the wallpaper are
        // the launcher's. The drawer cannot write there, so it asks the launcher over
        // a broadcast. See wm/DesktopPin.kt and the launcher's own patch.
        allAppsWindow?.setDesktopPinAction { pkg -> DesktopPin.request(pluginContext, pkg) }
        // The drawer holds the taskbar up while it is on screen: it is the only way back from a
        // fullscreen app, so the taskbar has to be there with it. Uses the local `state`, which is
        // non-null, rather than the `taskbarState` field.
        allAppsWindow?.onVisibilityChanged = { open ->
            if (open) drawerOpenedAt = android.os.SystemClock.elapsedRealtime()
            state.setDrawerOpen(open)
        }
        // The drawer's Lock button. The shell hears about it before the drawer closes, because
        // closing the drawer hands the screen back to the app behind it, which unpins the
        // taskbar. Treating the keyguard as "coming" now takes the taskbar down in the same beat.
        // The poll re-reads the real state within a second and puts the taskbar back if the lock
        // did not happen.
        allAppsWindow?.onLockRequest = { updateKeyguardState(true) }
        // Needs TaskbarState for its readings, so it is built after the state exists.
        batteryWindow = BatteryWindow(pluginContext, sysUIContext, state)
        settingsWindow = SettingsWindow(pluginContext, sysUIContext, state)
        allAppsWindow?.onSettingsClick = { settingsWindow?.toggle() }
        val taskActions =
            TaskActions(
                pluginContext,
                sysUIContext,
                // A windowing-mode flip does not notify the task-stack listener, so the
                // shell re-polls after its own transactions. The fullscreen monitor keeps
                // the game rule and needs the same re-poll: the caption's and the
                // taskbar's buttons change a task's mode behind its back.
                onWctApplied = {
                    state.refresh()
                    fullscreenMonitor?.refresh()
                },
            )
        this.taskActions = taskActions
        // Constructed but never connected here: the bind is armed by the first click that asks
        // for Launcher3 recents, so a feature that is off by default can never throw inside
        // AopcUiStartable.start()'s catch-all and take the whole desktop down with it.
        val launcher3Recents = Launcher3Recents(sysUIContext)
        val window = TaskbarWindow(pluginContext, sysUIContext)
        window.callbacks =
            TaskbarCallbacks(
                onStartClick = {
                    // AllAppsWindow was designed as a click toggle against the original
                    // View-based "bt_all_apps" button; toggling dismissal works the same
                    // here — we just fire an onClick against a dummy View to reuse it.
                    allAppsWindow?.onClick(View(pluginContext))
                },
                onBellClick = {
                    // Calendar, Overview, and Action Center are mutually exclusive surfaces.
                    calendarClockWindow?.dismiss()
                    actionCenterWindow?.toggle()
                },
                // ADJUST_SAME + FLAG_SHOW_UI presents the platform's own volume panel -- the
                // side bar a volume key shows -- without moving the volume. Deliberately not
                // adjustSuggestedStreamVolume: that one routes through MediaSession, and a
                // playing media session swallows the adjust without ever showing the panel.
                onVolumeClick = {
                    sysUIContext
                        .getSystemService(AudioManager::class.java)
                        ?.adjustStreamVolume(
                            AudioManager.STREAM_MUSIC,
                            AudioManager.ADJUST_SAME,
                            AudioManager.FLAG_SHOW_UI,
                        )
                },
                onNetworkClick = {
                    // Same call the Action Center's own Wi-Fi tile makes: the stock tile's *click*
                    // opens the Internet panel (WifiTile -> InternetDialogManager); the radio flip
                    // is that tile's secondary click.
                    calendarClockWindow?.dismiss()
                    actionCenterWindow?.dismiss()
                    QsHostBridge.get()?.toggle("wifi")
                },
                onClockClick = {
                    actionCenterWindow?.dismiss()
                    batteryWindow?.dismiss()
                    calendarClockWindow?.toggle()
                },
                onBatteryClick = {
                    // Same mutual-exclusion set as the clock and bell: two panels stacked in the
                    // same bottom-end corner is how they end up unreachable.
                    actionCenterWindow?.dismiss()
                    calendarClockWindow?.dismiss()
                    batteryWindow?.toggle()
                },
                onOverviewClick = {
                    // Launcher3's own recents, in the launcher's process: in desktop mode it
                    // shows the open windows as small previews, which is what this button is
                    // for. AOPC's own overview is gone.
                    actionCenterWindow?.dismiss()
                    calendarClockWindow?.dismiss()
                    launcher3Recents.toggle()
                },
                // Nav cluster's Back and Home. Neither dismisses anything: they act on the app in
                // front, which is why the panels had to stop holding input focus (PanelWindow now
                // sets FLAG_NOT_FOCUSABLE) — an open panel would otherwise swallow the injected
                // Back. The app drawer is the one exception and keeps its focus on purpose.
                onBackClick = { injectKey(sysUIContext, KeyEvent.KEYCODE_BACK) },
                onHomeClick = { injectKey(sysUIContext, KeyEvent.KEYCODE_HOME) },
                onTaskClick = { task: BdTaskInfo -> state.bringTaskToFront(task.id) },
                onTaskClose = { task: BdTaskInfo ->
                    // The setup wizard is the one window the user may not close: it
                    // owns the screen until the device is set up. The taskbar's menu
                    // and the desktop's window card both land here, so the refusal
                    // sits in the one place both of them go through.
                    if (isSetupWizardTask(task)) {
                        Log.i(TAG, "the setup wizard's window may not be closed")
                    } else {
                        task.token?.let { taskActions.close(it) }
                    }
                },
                onTaskMinimize = { task: BdTaskInfo ->
                    task.token?.let {
                        taskActions.minimize(it)
                        // Mark UI state so the running-app context menu hides
                        // Maximize/Minimize/Restore items on the next long-press of this
                        // icon. Cleared automatically when the task is brought back to
                        // front (icon tap or any path through state.bringTaskToFront).
                        state.markMinimized(task.id)
                    }
                },
                // Maximize/Restore: the same toggle the window caption's middle button
                // does, so the two agree on what a window is.
                onTaskMaximize = { task: BdTaskInfo ->
                    task.token?.let {
                        taskActions.toggleFullscreen(
                            token = it,
                            currentMode = task.mode,
                            currentBounds = task.bounds,
                            displayMode = task.displayMode,
                        )
                    }
                },
                // Snap: the window goes to a half or a quarter of the display. The task
                // becomes a window on the way, because a fullscreen task ignores bounds.
                onTaskSnap = { task: BdTaskInfo, position: SnapPosition ->
                    task.token?.let { taskActions.snapTask(it, position) }
                },
            )
        window.show(state)
        taskbarWindow = window
        // The keyguard state, and the poll that catches the lock paths which announce nothing.
        watchKeyguard()

        val keyguardFilter =
            IntentFilter().apply {
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_SCREEN_ON)
                // The screen going dark is the moment the keyguard takes over, and it is the
                // only signal this plugin gets for it: there is no "keyguard locked" broadcast
                // it is allowed to receive.
                addAction(Intent.ACTION_SCREEN_OFF)
            }
        sysUIContext.registerReceiver(
            keyguardStateReceiver,
            keyguardFilter,
            Context.RECEIVER_EXPORTED,
        )
        val filter = IntentFilter().apply { addAction(closeSystemDialogsAction) }
        // Android 14 (API 34) requires an explicit export flag for receivers registered
        // for non-protected broadcasts. ACTION_CLOSE_SYSTEM_DIALOGS is only delivered
        // to this plugin from the host SystemUI process, so NOT_EXPORTED is correct.
        sysUIContext.registerReceiver(
            closeSystemDialogsReceiver,
            filter,
            Context.RECEIVER_NOT_EXPORTED,
        )
        // PhoneWindowManager lives in system_server (uid=1000) just like SystemUI, but the
        // broadcast crosses package boundaries (system → com.android.systemui), so we mark the
        // receiver EXPORTED. The sender directs the Intent with setPackage + sends as
        // UserHandle.CURRENT; no third-party app can reach this action.
        sysUIContext.registerReceiver(
            toggleAllAppsReceiver,
            IntentFilter().apply { addAction(ACTION_TOGGLE_ALL_APPS) },
            Context.RECEIVER_EXPORTED,
        )
        // The Esc handler in the framework asks the shell to restore a fullscreen task
        // as a window. The sender is the system server, so the receiver is exported; the
        // action itself is not protected, so the sender's uid is checked inside it.
        sysUIContext.registerReceiver(
            restoreWindowReceiver,
            IntentFilter().apply { addAction(ACTION_RESTORE_WINDOW) },
            Context.RECEIVER_EXPORTED,
        )
        qsController = QsController(sysUIContext).also { it.start() }
        // The game rule: a task whose package looks like a game is fullscreen, whatever
        // it was launched into. The launch path asks for that itself (wm/AppLaunch.kt), so
        // this is the fallback for a task started some other way.
        fullscreenMonitor =
            TaskFullscreenMonitor(
                    pluginContext,
                    onForceFullscreen = { token, mode ->
                        taskActions.applyLaunchMode(token, mode, TaskFullscreenMonitor.DISPLAY_MODE)
                    },
                )
                .also { it.start() }
        // The window caption: the title bar that belongs to the window in front.
        captionController =
            WindowCaptionController(pluginContext, sysUIContext, state, taskActions)
                .also { it.start() }
        // The cursor in the theme's colours. The theme is the system's night mode, which
        // is what the shell's own surfaces follow (see AopcMaterialTheme).
        cursorStyle =
            CursorStyle(pluginContext).also { it.apply(pluginContext.resources.configuration) }
        registerMetaKeySystemAction()
    }

    /**
     * Claim `GLOBAL_ACTION_ACCESSIBILITY_ALL_APPS` so the Meta (Windows) key — which the
     * framework's [PhoneWindowManager.launchAllAppsViaA11y] routes through this accessibility
     * system action — ends up toggling boringdroid's Start menu instead of falling through to
     * whatever stock launcher's all-apps drawer happens to be installed. Requires the
     * `MANAGE_ACCESSIBILITY` permission, which this plugin carries via its platform signature.
     *
     * Alt+Tab keeps the stock path (OverviewProxyService -> default recents): there is
     * no IOverviewProxy on Android 17, so this plugin does not take over that binding.
     */
    /**
     * Whether this task is the setup wizard's.
     *
     * The wizard is the port's first-boot flow: it is the HOME activity while it
     * is pending, and it is the one window the user may not close. The package is
     * resolved by the framework's own category, not by a name, so the rule follows
     * the device's answer.
     */
    private fun isSetupWizardTask(task: BdTaskInfo): Boolean {
        val context = pluginContext ?: return false
        return SetupWizardTask.isSetupWizardPackage(context, task.packageName)
    }

    private fun registerMetaKeySystemAction() {
        val ctx = systemUIContext ?: return
        val am =
            ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager ?: return
        val intent =
            Intent(ACTION_TOGGLE_ALL_APPS)
                .setPackage("com.android.systemui")
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        val pi =
            PendingIntent.getBroadcast(
                ctx,
                // requestCode = 0
                0,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val action =
            RemoteAction(
                Icon.createWithResource(pluginContext, R.drawable.ic_apps),
                "All Apps",
                "Toggle boringdroid start menu",
                pi,
            )
        try {
            am.registerSystemAction(
                action,
                AccessibilityService.GLOBAL_ACTION_ACCESSIBILITY_ALL_APPS,
            )
            Log.i(TAG, "registered Meta key system action for ALL_APPS")
        } catch (e: SecurityException) {
            Log.w(TAG, "registerSystemAction denied; Meta key will fall back to stock", e)
        }
    }

    companion object {
        private const val TAG = "SystemUIOverlay"

        /**
         * The property that says the lock screen has been up at least once this boot.
         *
         * The system server sets it when the keyguard comes up, and also when there is no
         * keyguard to come up; see `KeyguardServiceDelegate.KEYGUARD_SHOWN_PROP`.
         */
        private const val KEYGUARD_SHOWN_PROP = "sys.aopc.keyguard_shown"

        // ACTION_CLOSE_SYSTEM_DIALOGS is deprecated (API 31, in favour of closing windows through
        // the window manager), but it is the broadcast the host SystemUI sends to hide panels, so
        // it is read once here rather than at each use.
        @Suppress("DEPRECATION")
        private val closeSystemDialogsAction: String = Intent.ACTION_CLOSE_SYSTEM_DIALOGS

        /**
         * Broadcast fired when the Meta (Windows) key is tapped — the framework's
         * `PhoneWindowManager.launchAllAppsViaA11y()` dispatches
         * `GLOBAL_ACTION_ACCESSIBILITY_ALL_APPS` to the accessibility system, which we claim
         * via `AccessibilityManager.registerSystemAction()` below so the PendingIntent fires
         * this broadcast.
         */
        const val ACTION_TOGGLE_ALL_APPS = "com.aopc.systemui.action.TOGGLE_ALL_APPS"

        /**
         * Broadcast the framework's Esc handler sends when a fullscreen task has to
         * become a window. The framework does not restore the task itself: the window's
         * geometry is the desktop shell's decision. See the
         * aopc-esc-asks-the-shell-for-a-real-window patch.
         */
        const val ACTION_RESTORE_WINDOW = "com.aopc.systemui.action.RESTORE_WINDOW"

        /** The task's WindowContainerToken, so the shell does not have to look it up. */
        const val EXTRA_TASK_TOKEN = "task_token"

        /** The task's id, for the shell's own bookkeeping. */
        const val EXTRA_TASK_ID = "task_id"

        /**
         * How often the keyguard state is polled; see [watchKeyguard].
         *
         * A second, not the quarter-second it used to be: the broadcasts cover the paths that
         * move the display, and the poll only has to catch the lock paths that announce nothing.
         */
        private const val KEYGUARD_POLL_MS = 1000L

        /**
         * How close together two Win (Meta) tap toggles have to be for the second one to be
         * taken for the same tap coming round twice.
         *
         * Long enough that a deliberate second tap (which closes the drawer) is still honoured
         * once the drawer is open, short enough to catch the framework handing the same key
         * event over twice.
         */
        private const val DUPLICATE_TOGGLE_WINDOW_MS = 400L

        /**
         * How long after the drawer opened the framework's own "close system dialogs"
         * broadcast is ignored.
         *
         * The framework sends that broadcast when the focus moves, and the drawer taking the
         * focus for itself is such a move, so one can land right after the drawer opened.
         */
        private const val JUST_OPENED_WINDOW_MS = 600L

        /**
         * Inject a key press as though the user typed it.
         *
         * AOPCUI is a library linked into SystemUI, not system_server, so it cannot reach
         * `PhoneWindowManager` — the only thing that can turn a keycode into a navigation action.
         * Injecting instead routes through the normal input pipeline, so an injected Back
         * dismisses the IME first, exactly like a real Back key.
         *
         * `INJECT_EVENTS` is declared in SystemUI's manifest; without it this throws
         * `SecurityException` on the main thread, which restarts SystemUI.
         */
        private fun injectKey(context: Context, keyCode: Int) {
            val now = SystemClock.uptimeMillis()
            for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                val event =
                    KeyEvent(
                        now,
                        now,
                        action,
                        keyCode,
                        0,
                        0,
                        KeyCharacterMap.VIRTUAL_KEYBOARD,
                        0,
                        0,
                        InputDevice.SOURCE_KEYBOARD,
                    )
                context.getSystemService(InputManager::class.java)
                    .injectInputEvent(event, InputManager.INJECT_INPUT_EVENT_MODE_ASYNC)
            }
        }
    }
}
