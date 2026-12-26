package com.aopc.systemui.taskbar

import android.app.ActivityManager
import android.app.WindowConfiguration
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.os.UserManager
import android.text.format.DateFormat
import android.util.Log
import android.window.WindowContainerToken
import com.android.systemui.shared.system.TaskStackChangeListener
import com.android.systemui.shared.system.TaskStackChangeListeners
import com.aopc.systemui.R
import com.aopc.systemui.wm.SetupWizardTask
import com.aopc.systemui.wm.launchFromDesktop
import java.util.Date
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Snapshot of a running task surfaced by the taskbar app rail.
 *
 * `id` is the `ActivityManager.RunningTaskInfo#id` (stable across the task's lifetime); `icon` is
 * resolved from LauncherApps at observation time so the composable doesn't block on PackageManager
 * while rendering.
 */
/** A taskbar entry the user pinned. Unlike [BdTaskInfo] it has no taskId and needs no window. */
data class PinnedApp(
    val packageName: String,
    val label: String,
    val icon: Drawable?,
)

/**
 * One entry in the running-app rail: an app, and the windows it has open.
 *
 * The rail shows one icon per app, not one per window, so that the rail and the pinned
 * group agree on what an app looks like.
 */
data class BdAppEntry(
    val packageName: String,
    val label: String,
    val icon: Drawable?,
    val tasks: List<BdTaskInfo>,
) {
    /**
     * The window this app's icon stands for when the app has only one, and the window the
     * context menu falls back to when the app has none in front.
     *
     * This is the *first* window in the rail, not the most recent one: the rail keeps its
     * order, so a window opened later lands at the end of it.
     */
    val frontTask: BdTaskInfo? get() = tasks.firstOrNull()

    /**
     * The window the user is looking at, if this app owns it.
     *
     * The rail shows one icon per app, so the window the icon stands for is the one in
     * front -- not simply the first one in the rail.
     */
    fun focusedTask(activeTaskId: Int): BdTaskInfo? =
        tasks.firstOrNull { it.id == activeTaskId } ?: frontTask
}

data class BdTaskInfo(
    val id: Int,
    val packageName: String,
    val component: ComponentName?,
    val icon: Drawable?,
    val label: CharSequence?,
    val token: WindowContainerToken?,
    val mode: Int,
    val bounds: Rect,
    /**
     * The display's windowing mode the task lives on (typically [WindowConfiguration.WINDOWING_MODE_FULLSCREEN]).
     * [com.aopc.systemui.wm.TaskActions.applyLaunchMode] needs it to decide whether to
     * set the task's mode to [WindowConfiguration.WINDOWING_MODE_UNDEFINED] (inherit from
     * display) versus an explicit mode override — the former is what AOSP's
     * `TaskOperations.maximizeTask` does and is required for the fullscreen surface
     * re-parent to settle cleanly.
     */
    val displayMode: Int,
    /**
     * Whether the user explicitly minimized this task via the running-app context menu.
     * Cleared when the task is brought back to front (icon click) or when a fresh task with
     * the same id appears. We track this ourselves because `ActivityManager.RunningTaskInfo.
     * isVisible` is unreliable on AOSP 14 — it can return `false` even for a clearly visible
     * freeform window — so it can't be used to differentiate "user minimized" from "running
     * but happens to be behind another window".
     *
     * Used to gate the context-menu items: a minimized task only offers Close because
     * Maximize/Minimize/Restore have no observable effect on a non-foreground task.
     */
    val isMinimized: Boolean,
)

/** Which transport the system is actually routing traffic over right now. */
enum class NetTransport { NONE, WIFI, ETHERNET }

/**
 * Single source of truth for taskbar-rendered state. Collects task-stack, clock, battery and wifi
 * updates into [StateFlow]s so the Compose taskbar can observe them without threading or receiver
 * plumbing of its own.
 *
 * Lifecycle: call [start] after construction (the plugin calls this from SystemUIOverlay.onCreate);
 * call [stop] on plugin tear-down. Idempotent.
 */
class TaskbarState(
    private val pluginContext: Context,
    private val hostContext: Context,
) {
    private val activityManager =
        pluginContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    private val launcherApps =
        pluginContext.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps
    private val userManager = pluginContext.getSystemService(Context.USER_SERVICE) as UserManager
    private val hostActivityManager =
        hostContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    private val connectivityManager =
        hostContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val audioManager =
        hostContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val _tasks = MutableStateFlow<List<BdTaskInfo>>(emptyList())
    val tasks: StateFlow<List<BdTaskInfo>> = _tasks.asStateFlow()

    /** The running apps, one entry each, each carrying the windows it has open. */
    private val _appEntries = MutableStateFlow<List<BdAppEntry>>(emptyList())
    val appEntries: StateFlow<List<BdAppEntry>> = _appEntries.asStateFlow()

    private val _activeTaskId = MutableStateFlow(-1)
    val activeTaskId: StateFlow<Int> = _activeTaskId.asStateFlow()

    private val _time = MutableStateFlow(formatTime())
    val time: StateFlow<String> = _time.asStateFlow()

    private val _date = MutableStateFlow(formatDate())
    val date: StateFlow<String> = _date.asStateFlow()

    private val _batteryPercent = MutableStateFlow(0)
    val batteryPercent: StateFlow<Int> = _batteryPercent.asStateFlow()

    /** Detail panel rows, all fed by the same ACTION_BATTERY_CHANGED broadcast as the percent. */
    private val _batteryCharging = MutableStateFlow(false)
    val batteryCharging: StateFlow<Boolean> = _batteryCharging.asStateFlow()

    /** Negative means the driver did not report it; the panel renders "n/a". */
    private val _batteryVoltageMv = MutableStateFlow(-1)
    val batteryVoltageMv: StateFlow<Int> = _batteryVoltageMv.asStateFlow()

    private val _batteryTemperatureC = MutableStateFlow(Float.NaN)
    val batteryTemperatureC: StateFlow<Float> = _batteryTemperatureC.asStateFlow()

    private val _batteryHealth = MutableStateFlow("Unknown")
    val batteryHealth: StateFlow<String> = _batteryHealth.asStateFlow()

    /**
     * Minutes until full while charging; null when not charging or not reported.
     *
     * Always -1: Android 17 removed the extra the value came from (see the battery receiver).
     * It was a flow for a value that never changes, so every reader collected a flow to
     * learn that nothing had.
     */
    val batteryMinutesRemaining: Int? = -1

    /**
     * Which transport the network manager is using. On a desktop both Wi-Fi and Ethernet can be
     * up, and the tray has to follow the default network, not whichever radio happens to be
     * stronger.
     */
    private val _transport = MutableStateFlow(NetTransport.NONE)
    val transport: StateFlow<NetTransport> = _transport.asStateFlow()

    /**
     * Media volume, for the tray's sound glyph: the current index of the music stream.
     *
     * The glyph follows the volume instead of being a fixed speaker, so it has to be told when
     * the stream changes -- hence [AudioManager.VOLUME_CHANGED_ACTION] rather than a poll: the
     * clock tick is 10 s, which is far too slow to see a volume key press.
     */
    private val _volumeIndex = MutableStateFlow(0)
    val volumeIndex: StateFlow<Int> = _volumeIndex.asStateFlow()

    /** True while the music stream is muted; the glyph then says "off", not "low". */
    private val _volumeMuted = MutableStateFlow(false)
    val volumeMuted: StateFlow<Boolean> = _volumeMuted.asStateFlow()

    /** The music stream's highest index. The glyph needs it to tell "low" from "full". */
    val volumeMax: Int
        get() = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)

    private fun readVolume() {
        _volumeIndex.value = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        _volumeMuted.value = audioManager.isStreamMute(AudioManager.STREAM_MUSIC)
    }

    private val volumeReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val stream =
                    intent?.getIntExtra(AudioManager.EXTRA_VOLUME_STREAM_TYPE, -1) ?: return
                if (stream != AudioManager.STREAM_MUSIC) return
                readVolume()
            }
        }

    /**
     * Measured pixel height of the rendered taskbar pill, reported by the Taskbar
     * composable via onSizeChanged. Panels (e.g. the app drawer) sit on top of this
     * instead of the taskbar_window_height dimen, so a pill resize never leaves a
     * gap or overlap. 0 until the first layout pass -- callers fall back to the
     * dimen then. Plain var, written once per layout on the UI thread and read
     * from WindowManager calls on the same thread; no flow needed.
     */
    @Volatile
    var contentHeightPx: Int = 0

    /** Called from the pill's onSizeChanged. Ignores degenerate values. */
    fun reportContentHeight(px: Int) {
        if (px > 0) contentHeightPx = px
    }

    /**
     * Pinned taskbar entries, Windows 11 style. Stored as package names in SharedPreferences
     * because AOPCUI runs inside SystemUI and has no Activity to own saved state; the pins have
     * to outlive a SystemUI restart (which, before the AllAppsWindow NPE fix, happened on
     * every boot).
     */
    private val pinPrefs =
        pluginContext.getSharedPreferences("aopc_taskbar_pins", Context.MODE_PRIVATE)

    /**
     * Taskbar sizing, same persistence story as pins. Three inputs, two outputs:
     * - sizeAuto (default false): density follows the display (720p→1.0 … 4K→1.6). Off by
     *   default: on a desktop the bar is a fixed-size surface and the user sizes it, rather
     *   than the bar resizing itself with the display.
     * - manualScale (0.8–1.6): used when sizeAuto is false.
     * - iconScale (0.8–1.3, hard caps): icon/box size multiplier. Default 1.0, the 100%
     *   the settings window shows. The icon-to-bar ratio is fixed in Taskbar.kt (the glyph
     *   is 34dp inside the 68dp pill); this only grows the box and the bar together.
     * - densityScale = max(sizeSetting, iconScale): icons above the bar setting grow
     *   the whole bar with them (the interlock); below it they shrink inside it.
     * - chromeHeightDp = pill + window chrome for the current iconScale, so the
     *   window and insets track icon growth without hardcoded pixels.
     *
     * The defaults only apply until the user moves a slider: every pref is written back on
     * change, so a user who has already set 100% keeps 100%.
     */
    private val uiPrefs =
        pluginContext.getSharedPreferences("aopc_taskbar_ui", Context.MODE_PRIVATE)

    /**
     * The auto-hide switch used to be stored under `auto_hide_fullscreen`, back when the rule
     * was "a window covers the whole screen". It is `auto_hide_maximized` now, and the rule is
     * "a window reaches under the taskbar". A device that has the old key and not the new one
     * carries its choice across the rename rather than silently reverting to the default, and
     * the old key is dropped so the two can never disagree.
     */
    private fun migrateAutoHidePref() {
        if (!uiPrefs.contains(KEY_AUTO_HIDE_FULLSCREEN)) return
        if (!uiPrefs.contains(KEY_AUTO_HIDE_MAXIMIZED)) {
            uiPrefs.edit()
                .putBoolean(KEY_AUTO_HIDE_MAXIMIZED, uiPrefs.getBoolean(KEY_AUTO_HIDE_FULLSCREEN, true))
                .apply()
        }
        uiPrefs.edit().remove(KEY_AUTO_HIDE_FULLSCREEN).apply()
    }

    init {
        // Runs before the flows below read their key, because Kotlin initialises properties and
        // init blocks in declaration order.
        migrateAutoHidePref()
    }

    /**
     * Whether the taskbar is pinned -- that is, on screen.
     *
     * True means showing. The rule that decides it lives in [applyPinRule]; this flag only
     * carries the answer, so the taskbar window and the app drawer both read
     * one value instead of each keeping its own copy of the rule.
     *
     * Published rather than computed by the taskbar window so Compose can collect it -- the
     * window is already driven this way for `densityScale`.
     *
     * NOT persisted: the pin is derived state ([applyPinRule] decides it), so storing it
     * made the taskbar's first published state after a boot whatever the last fullscreen
     * game left behind. It starts visible and the rule re-decides it at once.
     */
    private val _pinned = MutableStateFlow(true)
    val pinned: StateFlow<Boolean> = _pinned.asStateFlow()

    fun setPinned(pinned: Boolean) {
        if (_pinned.value == pinned) return
        _pinned.value = pinned
    }

    private val _sizeAuto = MutableStateFlow(uiPrefs.getBoolean(KEY_SIZE_AUTO, false))
    val sizeAuto: StateFlow<Boolean> = _sizeAuto.asStateFlow()

    /**
     * Whether the taskbar hides at all when a window in front reaches under it.
     *
     * On by default: that is the whole point of the rule. With it off the taskbar stays on
     * screen whatever is in front, for a user who would rather always have it.
     */
    private val _autoHideMaximized =
        MutableStateFlow(uiPrefs.getBoolean(KEY_AUTO_HIDE_MAXIMIZED, true))
    val autoHideMaximized: StateFlow<Boolean> = _autoHideMaximized.asStateFlow()

    fun setAutoHideMaximized(enabled: Boolean) {
        if (_autoHideMaximized.value == enabled) return
        uiPrefs.edit().putBoolean(KEY_AUTO_HIDE_MAXIMIZED, enabled).apply()
        _autoHideMaximized.value = enabled
        applyPinRule()
    }

    private val manualPref = ClampedFloatPref(KEY_MANUAL_SCALE, 1f, MANUAL_MIN, MANUAL_MAX)
    val manualScale: StateFlow<Float> = manualPref.flow

    private val iconPref = ClampedFloatPref(KEY_ICON_SCALE, ICON_DEFAULT, ICON_MIN, ICON_MAX)
    val iconScale: StateFlow<Float> = iconPref.flow

    /**
     * The system display density, as a dp-to-px factor: 1.0 at 160dpi, 1.5 at 240dpi.
     *
     * The taskbar renders under `baseDensity * densityScale`, so this is what makes the bar
     * follow a system density change instead of staying at the size it was built with. It used
     * to be read once, when the taskbar window was created, and the bar then kept its old size
     * for the rest of the session while everything around it grew.
     */
    private val _baseDensity = MutableStateFlow(pluginContext.resources.displayMetrics.density)
    val baseDensity: StateFlow<Float> = _baseDensity.asStateFlow()

    /**
     * The system font scale, for the same reason: a font-scale change has to reach the text
     * in the tray and in the pinned apps' tooltips as well.
     */
    private val _fontScale = MutableStateFlow(pluginContext.resources.configuration.fontScale)
    val fontScale: StateFlow<Float> = _fontScale.asStateFlow()

    private val _densityScale = MutableStateFlow(1f)
    val densityScale: StateFlow<Float> = _densityScale.asStateFlow()

    fun setSizeAuto(auto: Boolean) {
        // apply(), not commit(): the same reason as the size sliders -- a synchronous
        // write fsyncs on SystemUI's main thread.
        uiPrefs.edit().putBoolean(KEY_SIZE_AUTO, auto).apply()
        _sizeAuto.value = auto
        recomputeChrome()
    }

    fun setManualScale(scale: Float) {
        manualPref.set(scale)
        recomputeChrome()
    }

    fun setIconScale(scale: Float) {
        iconPref.set(scale)
        recomputeChrome()
    }

    private fun recomputeChrome() {
        val setting = if (_sizeAuto.value) resolutionScale() else manualPref.flow.value
        _densityScale.value = maxOf(setting, iconPref.flow.value)
    }

    /**
     * The auto size for the current display: how tall the screen is in dp, against a
     * reference of 800dp.
     *
     * A function and not a `by lazy` value, because the screen's height in dp changes with
     * the system density -- 1080px at 160dpi is 1080dp tall, at 240dpi it is 720dp -- and a
     * value computed once would answer for the density the bar was built with.
     */
    private fun resolutionScale(): Float {
        val dm = pluginContext.resources.displayMetrics
        val density = _baseDensity.value.takeIf { it > 0f } ?: dm.density
        return (dm.heightPixels / density / 800f).coerceIn(1f, RES_MAX)
    }

    /**
     * The display configuration changed under us -- a density change, a font-scale change, a
     * rotation.
     *
     * The taskbar's own scale is published here rather than read from the resources where it
     * is used, because the window that hosts the bar was sized with the values it had when it
     * was created, and those have to be recomputed together with the composition.
     */
    fun onConfigurationChanged(config: Configuration) {
        // A synthetic Configuration can carry densityDpi 0 (DENSITY_UNDEFINED), and a zero
        // density would render the whole bar at nothing. Keep the last good value instead.
        val density = config.densityDpi / 160f
        val font = config.fontScale
        if (density > 0f && (density != _baseDensity.value || font != _fontScale.value)) {
            Log.i(TAG, "configuration changed: density $density fontScale $font")
            _baseDensity.value = density
            _fontScale.value = font
            recomputeChrome()
        }
        refresh()
    }

    /** Float pref clamped on read and write. The three sizing knobs share it. */
    private inner class ClampedFloatPref(
        private val key: String,
        default: Float,
        private val min: Float,
        private val max: Float,
    ) {
        private val _flow = MutableStateFlow(uiPrefs.getFloat(key, default).coerceIn(min, max))
        val flow: StateFlow<Float> = _flow.asStateFlow()

        fun set(value: Float) {
            val v = value.coerceIn(min, max)
            // apply(), not commit(): this is the onValueChange of a slider, and Material3
            // fires it on every pointer-move frame. commit() writes the file and fsyncs it
            // before returning, which is one synchronous disk flush per frame on SystemUI's
            // main thread. apply() updates the in-memory map straight away, so the flow and
            // the next read see the new value; only the disk write becomes asynchronous.
            uiPrefs.edit().putFloat(key, v).apply()
            _flow.value = v
        }
    }

    private val _pinnedApps = MutableStateFlow(resolvePins(readPins()))
    val pinnedApps: StateFlow<List<PinnedApp>> = _pinnedApps.asStateFlow()

    private fun readPins(): List<String> {
        // Order lives in its own key. The membership set (KEY_PINS) is a StringSet, which has no
        // defined iteration order, so it cannot carry a user-defined dock order. Package names
        // cannot contain a comma, so a comma-joined string is an unambiguous encoding.
        val ordered =
            pinPrefs.getString(KEY_PIN_ORDER, null)?.split(',')?.filter { it.isNotBlank() } ?: emptyList()
        if (ordered.isNotEmpty()) return applyDefaultPins(ordered)
        // No order recorded yet: seed from the membership set, sorted so the dock is at least
        // stable rather than in hash order, and persist that as the new baseline.
        val seeded = readPinMembership().sorted()
        if (seeded.isNotEmpty()) writePinOrder(seeded)
        return applyDefaultPins(seeded)
    }

    /**
     * One-time merge of the factory default pins (browser, terminal, store), ahead of
     * anything the user pinned. Version-gated so it runs once: seeding on every empty
     * read would resurrect defaults the user deliberately unpinned. Packages that are
     * not installed drop out in [resolvePins], so a renamed package fails safe.
     */
    private fun applyDefaultPins(current: List<String>): List<String> {
        if (pinPrefs.getInt(KEY_PIN_DEFAULTS_VERSION, 0) >= PIN_DEFAULTS_VERSION) return current
        val merged = (DEFAULT_PINS + current).distinct()
        pinPrefs.edit()
            .putStringSet(KEY_PINS, readPinMembership() + DEFAULT_PINS)
            .putString(KEY_PIN_ORDER, merged.joinToString(","))
            .putInt(KEY_PIN_DEFAULTS_VERSION, PIN_DEFAULTS_VERSION)
            .apply()
        return merged
    }

    private fun readPinMembership(): Set<String> =
        pinPrefs.getStringSet(KEY_PINS, emptySet()).orEmpty()

    /**
     * Put the factory default pins back, at the front of the dock.
     *
     * The defaults are seeded once and gated on a version key, so a pin the user removed
     * never comes back on its own -- right for a normal boot, but it leaves a user who
     * emptied the dock with no way back. This is that way back, and the only one.
     *
     * The version key is written, not cleared: the seeding is a one-time merge, and
     * clearing the key would make the defaults come back at every boot afterwards, so the
     * user could not get rid of them again.
     */
    fun restoreDefaultPins() {
        val merged = (DEFAULT_PINS + readPins()).distinct()
        pinPrefs.edit()
            .putStringSet(KEY_PINS, readPinMembership() + DEFAULT_PINS)
            .putString(KEY_PIN_ORDER, merged.joinToString(","))
            .putInt(KEY_PIN_DEFAULTS_VERSION, PIN_DEFAULTS_VERSION)
            .apply()
        _pinnedApps.value = resolvePins(merged)
    }

    private fun writePinOrder(packages: List<String>) {
        // apply(), not commit(): this runs once per icon a drag crosses, on the main thread.
        pinPrefs.edit().putString(KEY_PIN_ORDER, packages.joinToString(",")).apply()
    }

    /**
     * Move the pinned app at [from] to [to], both indices into the current dock order.
     * Out-of-range indices are ignored rather than clamped: they mean the caller raced a
     * concurrent pin/unpin.
     *
     * The reorder is applied to the *persisted* order, not to the resolved one. The resolved
     * list is missing every package that had no launchable activity at the moment it was
     * built -- [resolvePins] drops those -- and writing that list back as the whole order
     * would erase those pins for good. The membership set is only consulted when the order
     * is empty ([readPins]), so they would never come back.
     */
    fun movePin(from: Int, to: Int) {
        val resolved = _pinnedApps.value
        val persisted = readPins()
        val newPersisted =
            PinOrder.movePersisted(persisted, resolved.map { it.packageName }, from, to) ?: return
        writePinOrder(newPersisted)
        // Reorder what is already resolved instead of resolving again: resolving is one
        // binder call per pin, and a drag calls this once for every icon it passes over.
        _pinnedApps.value = PinOrder.reorder(resolved, from, to)
    }

    private fun resolvePins(packages: List<String>): List<PinnedApp> {
        val user = userManager.userProfiles.firstOrNull() ?: return emptyList()
        return packages.mapNotNull { pkg ->
            runCatching {
                val info = launcherApps.getActivityList(pkg, user).firstOrNull() ?: return@mapNotNull null
                PinnedApp(
                    packageName = pkg,
                    label = info.label?.toString().orEmpty(),
                    icon = info.getIcon(0),
                )
            }.getOrNull()
        }
    }

    fun isPinned(packageName: String): Boolean = _pinnedApps.value.any { it.packageName == packageName }

    /**
     * Bring the app to the front if it is already running, otherwise launch it.
     *
     * Clicking a pinned icon for an app that is already running must not start a second
     * copy: an app whose launch activity is `standard` would get a second window, and the
     * user would be looking at a window they did not ask for.
     */
    fun activatePackage(packageName: String) {
        val running = _tasks.value.filter { it.packageName == packageName }
        if (running.isNotEmpty()) {
            // The window the user is looking at, if this app owns it; otherwise the app's
            // first window in the rail. The rail order is not the most-recently-used
            // order -- the first window in it is the one that appeared first, not the one
            // in front -- so taking the first one would jump to the wrong window.
            val focused = running.firstOrNull { it.id == _activeTaskId.value } ?: running.first()
            bringTaskToFront(focused.id)
            return
        }
        launchPackage(packageName)
    }

    /**
     * Bring one of [entry]'s windows forward, cycling through them on repeated clicks.
     *
     * The next window is the one after the app's *current* front window, not the one after
     * whatever was front last time the icon was clicked: a counter goes stale as soon as
     * the user brings a window forward by another route (the app switcher, another app's
     * intent) and then clicks the icon, and it would take them somewhere unexpected.
     */
    fun activateApp(entry: BdAppEntry) {
        if (entry.tasks.isEmpty()) return
        if (entry.tasks.size == 1) {
            bringTaskToFront(entry.tasks[0].id)
            return
        }
        val activeIndex = entry.tasks.indexOfFirst { it.id == _activeTaskId.value }
        val next = if (activeIndex >= 0) (activeIndex + 1) % entry.tasks.size else 0
        bringTaskToFront(entry.tasks[next].id)
    }

    /** Launch a pinned app by package name, the same way the AllApps grid does. */
    fun launchPackage(packageName: String) {
        // Named componentName, not component: inside Intent.apply { } a local `component`
        // would be shadowed by Intent.component and Kotlin resolves `component = component`
        // to a self-assignment on the receiver (it is val-only in the platform stubs).
        val componentName =
            runCatching {
                launcherApps.getActivityList(packageName, userManager.userProfiles.first())
                    .firstOrNull()
                    ?.componentName
            }.getOrNull()
                ?: return
        val intent =
            Intent().apply {
                component = componentName
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
        // The desktop's one launch path, the same one the drawer's grid uses: a game is
        // started fullscreen and gets the whole display.  See wm/AppLaunch.kt.
        launchFromDesktop(pluginContext, intent, packageName)
    }

    /** Drop [packageName] from prefs and the dock; no-op if absent. Uninstall path. */
    fun removePin(packageName: String) {
        if (packageName.isBlank()) return
        val membership = readPinMembership().toMutableSet()
        val ordered = readPins().toMutableList()
        val removed = membership.remove(packageName) or ordered.removeAll { it == packageName }
        if (!removed) return
        pinPrefs.edit().putStringSet(KEY_PINS, membership).apply()
        writePinOrder(ordered)
        _pinnedApps.value = resolvePins(ordered)
    }

    /**
     * Keeps the dock truthful across installs: an uninstalled pin is pruned (not just
     * hidden, or reinstall bookkeeping drifts), and a late install re-resolves so
     * factory defaults that arrived after first boot still appear.
     */
    private val launcherCallback =
        object : LauncherApps.Callback() {
            override fun onPackageRemoved(packageName: String?, user: UserHandle?) {
                invalidatePackageCaches()
                if (packageName.isNullOrBlank()) return
                removePin(packageName)
            }

            override fun onPackageAdded(packageName: String?, user: UserHandle?) {
                invalidatePackageCaches()
                refreshPins()
            }

            override fun onPackageChanged(packageName: String?, user: UserHandle?) {
                invalidatePackageCaches()
                refreshPins()
            }

            override fun onPackagesAvailable(
                packageNames: Array<String>,
                user: UserHandle?,
                replacing: Boolean,
            ) {
                invalidatePackageCaches()
                refreshPins()
            }

            override fun onPackagesUnavailable(
                packageNames: Array<String>,
                user: UserHandle?,
                replacing: Boolean,
            ) {
                invalidatePackageCaches()
                refreshPins()
            }
        }

    /**
     * The launchable activities of every installed package, by package name.
     *
     * The task-stack listener fires on every focus and move event, and asking LauncherApps
     * for the whole activity list each time is one large binder transaction per event. The
     * cache is dropped by the [LauncherApps.Callback] above, which already hears about every
     * package change.
     */
    private var activityCache: Map<String, LauncherActivityInfo> = emptyMap()

    /**
     * Application labels, by package name.
     *
     * The task-stack listener fires on every focus and move event, and a label is a
     * PackageManager query per task. Dropped with [activityCache].
     */
    private val labelCache = HashMap<String, CharSequence>()

    /**
     * The icon of each package, by package name.
     *
     * `LauncherActivityInfo.getIcon(0)` loads the icon out of the app's resources and
     * hands back a new Drawable every call, and the task-stack listener fires on every
     * focus and move event -- so without this cache the rail reloaded every icon on
     * every click. Dropped with [activityCache].
     */
    private val iconCache = HashMap<String, Drawable>()

    /** The activity list, rebuilt only when a package changes. */
    private fun activitiesByPackage(): Map<String, LauncherActivityInfo> {
        if (activityCache.isNotEmpty()) return activityCache
        val byPkg = HashMap<String, LauncherActivityInfo>()
        for (userHandle in userManager.userProfiles) {
            for (info in launcherApps.getActivityList(null, userHandle)) {
                byPkg.putIfAbsent(info.applicationInfo.packageName, info)
            }
        }
        activityCache = byPkg
        return byPkg
    }

    /** The package's icon, loaded once. */
    private fun iconFor(packageName: String, info: LauncherActivityInfo): Drawable? =
        iconCache.getOrPut(packageName) { info.getIcon(0) }

    /** Drop everything that is derived from the set of installed packages. */
    private fun invalidatePackageCaches() {
        TaskFilter.invalidateHomeComponents()
        SetupWizardTask.invalidate()
        activityCache = emptyMap()
        labelCache.clear()
        iconCache.clear()
    }

    /** Recompute the displayed pins from prefs; any package-set change lands here. */
    private fun refreshPins() {
        _pinnedApps.value = resolvePins(readPins())
    }

    /** Pin if absent, unpin if present. No-op for an empty package name. */
    fun togglePin(packageName: String) {
        if (packageName.isBlank()) return
        val membership = readPinMembership().toMutableSet()
        // Ordered list is the source of truth for display order, so pin/unpin has to move it too,
        // or the next readPins() would resurrect a pin that was just removed.
        val ordered = readPins().toMutableList()
        if (!membership.add(packageName)) {
            membership.remove(packageName)
            ordered.removeAll { it == packageName }
        } else if (packageName !in ordered) {
            ordered.add(packageName)
        }
        pinPrefs.edit().putStringSet(KEY_PINS, membership).apply()
        writePinOrder(ordered)
        _pinnedApps.value = resolvePins(ordered)
    }

    private val taskStackListener = TaskbarTaskStackListener()
    private val taskStackListeners = TaskStackChangeListeners.getInstance()

    /**
     * The scope the clock and the foreground poll run in.
     *
     * Re-created on every stop(): a cancelled scope is terminal, so a later launch on it
     * completes without running the body -- the clock would freeze and the taskbar would
     * never re-hide for a fullscreen app, with no error and no log.
     */
    private var scope: CoroutineScope = MainScope()
    private var clockJob: Job? = null
    private var foregroundWatchJob: Job? = null
    private var started = false

    private val batteryReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != Intent.ACTION_BATTERY_CHANGED) return
                val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
                if (level < 0 || scale <= 0) return
                _batteryPercent.value = (level.toFloat() / scale.toFloat() * 100f).toInt()
                // Detail for the battery panel the tray icon opens. All optional extras, so each
                // is read defensively: a desktop kernel may omit them and the panel shows "n/a".
                val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                _batteryCharging.value =
                    status == BatteryManager.BATTERY_STATUS_CHARGING ||
                        status == BatteryManager.BATTERY_STATUS_FULL
                _batteryVoltageMv.value = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)
                _batteryTemperatureC.value =
                    intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) / 10f
                _batteryHealth.value =
                    when (intent.getIntExtra(BatteryManager.EXTRA_HEALTH, -1)) {
                        BatteryManager.BATTERY_HEALTH_GOOD -> "Good"
                        BatteryManager.BATTERY_HEALTH_OVERHEAT -> "Overheating"
                        BatteryManager.BATTERY_HEALTH_DEAD -> "Dead"
                        BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "Over voltage"
                        // Renamed from BATTERY_HEALTH_FAILURE in Android 17.
                        BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE -> "Failure"
                        BatteryManager.BATTERY_HEALTH_COLD -> "Cold"
                        else -> "Unknown"
                    }
                // Android 17 removed BatteryManager.EXTRA_TIME_TO_FULL from the platform outright
                // -- no replacement is exposed through getIntProperty/getLongProperty, and the
                // battery service no longer broadcasts it. There is nothing left to read, so
                // [batteryMinutesRemaining] stays -1 and the tray hides the field rather than
                // inventing a number.
            }
        }

    /** The network [transport] was last read from, so a stale onLost cannot clear it. */
    private var defaultNetwork: Network? = null

    private val networkCallback =
        object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val caps = connectivityManager.getNetworkCapabilities(network)
                defaultNetwork = network
                _transport.value =
                    when {
                        caps == null -> NetTransport.NONE
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ->
                            NetTransport.ETHERNET
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetTransport.WIFI
                        else -> NetTransport.NONE
                    }
            }

            override fun onLost(network: Network) {
                // A superseded default network lingers, so its onLost lands *after* the new
                // default's onAvailable. Only a loss of the network we are actually reading from
                // means "no transport".
                if (network != defaultNetwork) return
                defaultNetwork = null
                _transport.value = NetTransport.NONE
            }
        }

    fun start() {
        if (started) return
        started = true
        // Flows init to 1f; prefs may hold tuned values from a previous run.
        recomputeChrome()
        taskStackListeners.registerTaskStackListener(taskStackListener)
        // Explicit main-looper handler: callbacks must land on the thread that owns
        // _pinnedApps, regardless of which thread calls start().
        launcherApps.registerCallback(launcherCallback, Handler(Looper.getMainLooper()))
        refreshRunningTasks(initial = true)
        hostContext.registerReceiver(
            batteryReceiver,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            Context.RECEIVER_NOT_EXPORTED,
        )
        // ACCESS_NETWORK_STATE is in SystemUI's manifest so the register is allowed, but it can
        // still fail; a throw here would take SystemUI's main thread down. No callback simply
        // means the tray shows no transport.
        runCatching { connectivityManager.registerDefaultNetworkCallback(networkCallback) }
            .onFailure {
                Log.w(TAG, "default network callback not registered", it)
                _transport.value = NetTransport.NONE
            }
        // Seed battery from the sticky broadcast so the taskbar has a value
        // before the first ACTION_BATTERY_CHANGED fires.
        hostContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let {
            batteryReceiver.onReceive(hostContext, it)
        }
        // The sound glyph starts on the real volume, not on a default.
        readVolume()
        // A system broadcast, so RECEIVER_NOT_EXPORTED still delivers it.
        hostContext.registerReceiver(
            volumeReceiver,
            IntentFilter(AudioManager.VOLUME_CHANGED_ACTION),
            Context.RECEIVER_NOT_EXPORTED,
        )
        clockJob =
            scope.launch(Dispatchers.Main) {
                while (true) {
                    _time.value = formatTime()
                    _date.value = formatDate()
                    delay(CLOCK_TICK_MS)
                }
            }
        foregroundWatchJob = scope.launch(Dispatchers.Main) { watchForegroundTask() }
    }

    fun stop() {
        if (!started) return
        started = false
        taskStackListeners.unregisterTaskStackListener(taskStackListener)
        runCatching { launcherApps.unregisterCallback(launcherCallback) }
        try {
            hostContext.unregisterReceiver(batteryReceiver)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "battery receiver not registered: ${e.message}")
        }
        try {
            hostContext.unregisterReceiver(volumeReceiver)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "volume receiver not registered: ${e.message}")
        }
        // Throws IllegalArgumentException if start() never got to register it, so runCatching, not a
        // bare call. Plain unregisterNetworkCallback, not unregisterDefaultNetworkCallback: the
        // latter does not exist in this branch -- every registerDefaultNetworkCallback doc says to
        // unregister with the plain one.
        runCatching { connectivityManager.unregisterNetworkCallback(networkCallback) }
            .onFailure { Log.w(TAG, "network callback not registered: ${it.message}") }
        defaultNetwork = null
        clockJob?.cancel()
        clockJob = null
        foregroundWatchJob?.cancel()
        foregroundWatchJob = null
        scope.cancel()
        // A cancelled scope is dead: a launch on it completes without running the body.
        // Hand out a fresh one, or the clock and the poll would never run again.
        scope = MainScope()
    }

    /**
     * Request the host ActivityManager to bring the task with the given id to the front. Runs on
     * the SystemUI process so the foreground-promotion permission check passes.
     */
    fun bringTaskToFront(taskId: Int) {
        minimizedTaskIds.remove(taskId)
        refreshRunningTasks()
        try {
            hostActivityManager.moveTaskToFront(taskId, 0)
        } catch (e: SecurityException) {
            Log.w(TAG, "moveTaskToFront denied for $taskId", e)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "moveTaskToFront bad task $taskId", e)
        }
    }

    /**
     * Record that the user explicitly minimized [taskId] via the context menu. The menu's
     * Maximize/Minimize/Restore items hide for this task until the user brings it back to
     * front (which calls [bringTaskToFront] and clears the flag).
     */
    fun markMinimized(taskId: Int) {
        // Do NOT call refreshRunningTasks() here. That would re-poll AM and run the
        // "if topId in minimizedTaskIds, clear" branch — which is racy against this call.
        // `TaskActions.minimize(token)` returns immediately while the WCT/reorder is still
        // in flight, so AM may still report the just-minimized task as the top resumed task
        // at the moment we re-poll. The clear branch would then wipe the flag we just set.
        // Instead, re-emit the current task list with isMinimized flipped for this id only —
        // the menu reads from `tasks` (via collectAsState), so a fresh emission is enough to
        // trigger recomposition with the new gate value. The natural TaskStackChangeListener
        // refreshes that follow the AM commit are still responsible for clearing the flag
        // when the task is genuinely brought back to front by an external path.
        if (minimizedTaskIds.add(taskId)) {
            _tasks.value =
                _tasks.value.map { if (it.id == taskId) it.copy(isMinimized = true) else it }
        }
    }

    private val minimizedTaskIds = mutableSetOf<Int>()

    /**
     * Re-poll [ActivityManager.getRunningTasks] and re-emit [tasks]. Needed after a
     * [com.aopc.systemui.wm.TaskActions.toggleFullscreen] call because the AOSP
     * `TaskStackChangeListener` is not notified for in-place windowing-mode flips, so the
     * cached [BdTaskInfo.mode] would otherwise lag behind the system until the next foreground
     * task change.
     */
    fun refresh() {
        refreshRunningTasks()
    }

    /**
     * Whether the task in front reaches under the taskbar: a fullscreen window, or a freeform
     * window the user maximised to the display bounds. The single source of truth for the hide
     * decision. Written by [updateForegroundCover], read by [applyPinRule].
     */
    private var foregroundCoversTaskbar = false

    /**
     * Whether one task reaches under the taskbar.
     *
     * Two ways a task does. Its windowing mode is FULLSCREEN -- which is what a game is
     * launched into, and what it is restored out of. Or its bounds reach the bottom of the
     * display -- a freeform window the user maximised with the title-bar button, whose
     * windowing mode is still FREEFORM, so only the geometry can see it.
     */
    private fun taskCoversTaskbar(task: ActivityManager.RunningTaskInfo): Boolean {
        val config = task.configuration.windowConfiguration
        return config.windowingMode == WindowConfiguration.WINDOWING_MODE_FULLSCREEN ||
            coversTaskbar(Rect(config.bounds))
    }

    /**
     * Recompute [foregroundCoversTaskbar] from the task the system says is in front, and
     * re-apply the pin rule.
     *
     * The front task is read from the system's own list rather than from the filtered task
     * list the taskbar keeps: the filter deliberately drops the launcher, and the desktop has
     * to be visible for the taskbar to come back, so a rule that could not see the desktop
     * could never bring the bar back.
     */
    private fun updateForegroundCover(front: ActivityManager.RunningTaskInfo?) {
        val covers =
            front != null &&
                !TaskFilter.shouldIgnoreTopTask(pluginContext, front.topActivity) &&
                taskCoversTaskbar(front)
        if (covers != foregroundCoversTaskbar) {
            Log.i(TAG, "foreground covers the taskbar: $covers")
            foregroundCoversTaskbar = covers
        }
        applyPinRule()
    }

    /**
     * Whether a window with these bounds fills the screen.
     *
     * The taskbar is a dynamic navigation-bar inset and it is *inside* the screen, so the
     * question is not "does the window go under the taskbar" but "does the window fill the
     * display". A maximised window fills it: the window manager maximises a freeform window
     * to the display, and the taskbar sits on top of the last rows of it.
     *
     * The taskbar's own height is not the number to compare against: the bar floats
     * [panel_taskbar_gap] above the bottom edge and advertises both as one navigation-bar
     * inset, so a window that reaches the bottom of the display minus that inset is a
     * maximised window. A window that stops above it is a window, and the taskbar stays.
     */
    private fun coversTaskbar(bounds: Rect): Boolean {
        val dm = pluginContext.resources.displayMetrics
        val taskbarInsetPx = pluginContext.resources
            .getDimensionPixelSize(R.dimen.taskbar_window_height) * densityScale.value +
            pluginContext.resources
                .getDimensionPixelSize(R.dimen.panel_taskbar_gap) * densityScale.value
        return bounds.width() >= dm.widthPixels &&
            bounds.bottom >= dm.heightPixels - taskbarInsetPx
    }

    /**
     * The one rule that decides whether the taskbar is showing.
     *
     * It takes no argument on purpose. The task-stack callback and the maximise poll are two
     * *triggers* for this rule, not two rules: a parameter would let either of them decide on
     * its own, and the two would drift apart. The drawer adds its own clause in
     * [setDrawerOpen], which also goes through here.
     */
    private fun applyPinRule() {
        setPinned(drawerOpen || !foregroundCoversTaskbar || !_autoHideMaximized.value)
    }

    /**
     * Whether the app drawer is on screen.
     *
     * The drawer is our own window, so [TaskFilter] drops it from the running-task list and the
     * front task stays the game. That makes it the one thing that can hold the taskbar up while
     * a fullscreen app owns the screen -- which is exactly what the Win key needs, since the
     * Win key is the only way back once the bottom reveal edges are gone.
     */
    private var drawerOpen = false

    /** Called by the drawer window when it opens or closes. Re-applies the pin rule. */
    fun setDrawerOpen(open: Boolean) {
        if (drawerOpen == open) return
        drawerOpen = open
        applyPinRule()
    }

    // getRunningTasks is deprecated in favour of getAppTasks(), which only ever returns our own
    // tasks; the taskbar needs the system's MRU list.
    @Suppress("DEPRECATION")
    private fun refreshRunningTasks(initial: Boolean = false) {
        val running =
            try {
                activityManager.getRunningTasks(MAX_RUNNING_TASKS)
            } catch (e: SecurityException) {
                Log.w(TAG, "getRunningTasks denied", e)
                return
            } catch (e: RuntimeException) {
                Log.w(TAG, "getRunningTasks failed", e)
                return
            }
        val ordered = if (initial) running.reversed() else running
        // The front task: the first one in MRU order that the filter does not drop.
        //
        // getRunningTasks returns MRU order, so running[0] is the task actually in front.
        // `ordered` is reversed on the initial pass -- the rail keeps the launch order --
        // so it cannot answer this, and taking its first surviving entry named the OLDEST
        // app after every boot, which the rail then painted the "focused" pill on.
        //
        // A front task the filter drops (the launcher, SystemUI, our own package) must not be
        // allowed to decide whether to hide the taskbar, and neither must the app that happens
        // to be next in MRU order: a fullscreen game sitting behind the launcher would
        // otherwise hide the taskbar on the desktop. The hide decision is made from the front
        // task itself in [updateForegroundCover].
        val topId =
            running.firstOrNull { !TaskFilter.shouldIgnoreTopTask(pluginContext, it.topActivity) }
                ?.taskId ?: -1
        // One LauncherApps query per pass, not one per task: getActivityList
        // is a binder call, and stack changes fire on every focus/move event.
        // The list itself is cached, because it is the whole activity list and
        // it only changes when a package does.
        val activitiesByPkg = activitiesByPackage()
        val filtered = mutableListOf<BdTaskInfo>()
        for (info in ordered) {
            val topActivity = info.topActivity
            if (TaskFilter.shouldIgnoreTopTask(pluginContext, topActivity)) continue
            val pkg = info.baseActivity?.packageName ?: continue
            val icon = activitiesByPkg[pkg]?.let { iconFor(pkg, it) }
            val label = resolveLabel(pkg)
            val snapshot =
                BdTaskInfo(
                    id = info.taskId,
                    packageName = pkg,
                    component = info.topActivity,
                    icon = icon,
                    label = label,
                    token = info.token,
                    mode = info.configuration.windowConfiguration.windowingMode,
                    bounds = Rect(info.configuration.windowConfiguration.bounds),
                    // WindowConfiguration.getDisplayWindowingMode() is gone on
                    // Android 17; this panel is a fixed fullscreen display, which is
                    // the only value the old getter ever returned here.
                    displayMode = WindowConfiguration.WINDOWING_MODE_FULLSCREEN,
                    isMinimized = info.taskId in minimizedTaskIds,
                )
            if (filtered.none { it.id == snapshot.id }) {
                filtered.add(snapshot)
            }
        }
        // Preserve the rail order across refreshes — tasks the user has seen stay where they
        // are even when `getRunningTasks` reshuffles its MRU order (e.g. after the user taps
        // an icon to bring a task to front). Existing tasks keep their slot with the freshly
        // observed payload; new tasks land at the end in launch order.
        val railOrdered = mergeRailOrder(filtered)
        _tasks.value = railOrdered
        // One entry per app, not one per window: the rail shows an app once and says how
        // many windows it has, so it agrees with the pinned group on what an app is.
        _appEntries.value = groupByApp(railOrdered)
        _activeTaskId.value = topId
        // Decided here rather than in the taskbar window so Compose can collect one flow for
        // both the window mode and the chrome scale.
        //
        // The front task is `running[0]`, in MRU order, and it is handed to the shared rule in
        // [updateForegroundCover] -- the same rule the poll uses, so the two can never decide
        // differently. The filtered list cannot answer this on its own: the filter drops the
        // launcher, and the desktop has to be in front for the taskbar to come back.
        updateForegroundCover(running.firstOrNull())
        // Drop minimized-tracking ids for tasks no longer running (e.g. force-stopped or
        // removed via the Close menu). Without this, a new task that happens to reuse an
        // old id would inherit a stale "minimized" gate.
        val aliveIds = filtered.mapTo(HashSet()) { it.id }
        minimizedTaskIds.retainAll(aliveIds)
        // If the top resumed task is in our minimized set, it was brought back to front
        // (via direct task switch or another app's intent) — clear the flag.
        if (topId != -1 && topId in minimizedTaskIds) {
            minimizedTaskIds.remove(topId)
        }
    }

    /**
     * Watch the task in front and keep the hide decision honest.
     *
     * The taskbar's hide decision has to be re-made when the system says nothing, and the
     * system says nothing in two cases that matter here:
     *
     *   - the desktop-mode caption's maximise button resizes the task to the display bounds,
     *     which is not a task-stack change at all: `notifyTaskStackChanged` fires for
     *     visibility changes, not for bounds changes;
     *   - an in-place windowing-mode flip -- a fullscreen game restored to a freeform window
     *     -- is not reported to `TaskStackChangeListener` either, so the flag made in
     *     [refreshRunningTasks] kept saying "the game owns the screen" after the game had
     *     already left it. That is the reported "the taskbar does not come back when I leave
     *     a fullscreen app, I have to press the Win key to make it reappear".
     *
     * Polling the front task is the cheapest reliable signal -- one AMS call per tick, and
     * only the windowing mode and the bounds are read. The poll goes through the same rule as
     * the task-stack callback, so the two can never decide differently.
     */
    private suspend fun watchForegroundTask() {
        while (true) {
            delay(FOREGROUND_POLL_MS)
            updateForegroundCover(frontTask())
        }
    }

    /** The task in front, or null when the system will not say. */
    @Suppress("DEPRECATION")
    private fun frontTask(): ActivityManager.RunningTaskInfo? =
        try {
            activityManager.getRunningTasks(1).firstOrNull()
        } catch (e: SecurityException) {
            Log.w(TAG, "getRunningTasks denied", e)
            null
        } catch (e: RuntimeException) {
            Log.w(TAG, "getRunningTasks failed", e)
            null
        }

    private fun mergeRailOrder(fresh: List<BdTaskInfo>): List<BdTaskInfo> {
        val freshById = fresh.associateBy { it.id }
        val previous = _tasks.value
        val result = ArrayList<BdTaskInfo>(fresh.size)
        for (existing in previous) {
            freshById[existing.id]?.let { result.add(it) }
        }
        val keptIds = result.mapTo(HashSet()) { it.id }
        for (snapshot in fresh) {
            if (snapshot.id !in keptIds) result.add(snapshot)
        }
        return result
    }

    /**
     * One entry per running app: its name, its icon and the windows it has open.
     *
     * `groupBy` keeps the order of first appearance, so the rail's order still follows the
     * task order the user has seen.
     */
    private fun groupByApp(tasks: List<BdTaskInfo>): List<BdAppEntry> =
        tasks.groupBy { it.packageName }.map { (pkg, pkgTasks) ->
            BdAppEntry(
                packageName = pkg,
                label = pkgTasks.first().label?.toString().orEmpty(),
                icon = pkgTasks.first().icon,
                tasks = pkgTasks,
            )
        }

    private fun resolveLabel(packageName: String): CharSequence? {
        labelCache[packageName]?.let { return it }
        val label =
            try {
                val pm = pluginContext.packageManager
                pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0))
            } catch (e: android.content.pm.PackageManager.NameNotFoundException) {
                packageName
            }
        labelCache[packageName] = label
        return label
    }

    // System locale + user 12/24h setting win over any hardcoded pattern.
    private fun formatTime(): String = DateFormat.getTimeFormat(pluginContext).format(Date())

    private fun formatDate(): String = DateFormat.getMediumDateFormat(pluginContext).format(Date())

    private inner class TaskbarTaskStackListener : TaskStackChangeListener {
        override fun onTaskCreated(taskId: Int, componentName: ComponentName?) {
            refreshRunningTasks()
        }

        override fun onTaskMovedToFront(taskId: Int) {
            refreshRunningTasks()
        }

        override fun onTaskMovedToFront(taskInfo: ActivityManager.RunningTaskInfo) {
            refreshRunningTasks()
        }

        override fun onTaskStackChanged() {
            refreshRunningTasks()
        }

        override fun onTaskRemoved(taskId: Int) {
            refreshRunningTasks()
        }
    }

    companion object {
        private const val TAG = "TaskbarState"
        private const val MAX_RUNNING_TASKS = 50
        private const val CLOCK_TICK_MS = 10_000L
        /** How often the front task is re-read to catch a maximise. */
        private const val FOREGROUND_POLL_MS = 500L
        private const val KEY_PINS = "packages"

        /** Comma-joined dock order; see [readPins]. Package names cannot contain a comma. */
        private const val KEY_PIN_ORDER = "order"

        /**
         * Factory default pins, first in dock order. Package names verified against the
         * pinned vendor APKs (`aapt2 dump badging`); note AuroraStore is the nightly
         * flavor (`...nightly`), not `com.aurora.store`.
         */
        private val DEFAULT_PINS =
            listOf(
                "com.duckduckgo.mobile.android",
                "com.termux",
                "com.aurora.store.nightly",
            )

        /** Bumped whenever the defaults above change; see [applyDefaultPins]. */
        private const val PIN_DEFAULTS_VERSION = 1
        private const val KEY_PIN_DEFAULTS_VERSION = "defaults_version"
        private const val KEY_SIZE_AUTO = "size_auto"
        private const val KEY_AUTO_HIDE_MAXIMIZED = "auto_hide_maximized"

        /**
         * The name this switch had before the rule changed; see [migrateAutoHidePref].
         */
        private const val KEY_AUTO_HIDE_FULLSCREEN = "auto_hide_fullscreen"

        private const val KEY_MANUAL_SCALE = "manual_scale"
        private const val KEY_ICON_SCALE = "icon_scale"

        /** Taskbar-size slider hard limits. */
        const val MANUAL_MIN = 0.8f
        const val MANUAL_MAX = 1.6f

        /** Icon-size slider hard limits. Above 1.0 the bar grows with the icons. */
        const val ICON_MIN = 0.8f
        const val ICON_MAX = 1.3f
        /** Fresh-install default: 100%. Users who moved the slider keep their value. */
        const val ICON_DEFAULT = 1.0f

        /** Auto-scale ceiling on tall panels (resolutionScale already floors at 1.0). */
        private const val RES_MAX = 1.6f
    }
}
