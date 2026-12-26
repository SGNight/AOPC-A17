package com.aopc.systemui

import android.content.Context
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.os.UserManager
import android.util.Log
import java.lang.ref.WeakReference

/**
 * The app list behind the drawer.
 *
 * The load is in TWO halves, and the split is the whole point of this class:
 *
 * 1. **The names.** [LauncherApps.getActivityList] plus the labels. That is a package
 *    manager query and a sort, and it takes a few tens of milliseconds.
 * 2. **The icons.** Every app's drawable, read out of its own package's resources. That
 *    is the expensive half -- roughly an order of magnitude slower than the names, and
 *    the reason the drawer used to sit on a spinner for seconds after it was opened.
 *
 * The names are published as soon as they are there, so the grid draws its tiles at once
 * with the fallback glyph, and the icons are published as they arrive. The user sees a
 * filled grid almost immediately, and the real icons land on it a moment later.
 *
 * The loader also runs from the moment the shell starts (see AllAppsWindow), not from the
 * first press of the Start button: by the time the drawer is opened the list is normally
 * already there, and the drawer opens on it.
 */
class AppLoaderTask(
    context: Context?,
    target: Handler?,
) : Runnable {
    companion object {
        private val WORK_THREAD = HandlerThread("app-loader-thread")

        init {
            WORK_THREAD.start()
        }

        private const val TAG = "AppLoaderTask"

        /**
         * How many apps get their icons before the list is published again.
         *
         * The grid is sorted by name and shows the first four rows, so the icons of the
         * apps that are actually on screen arrive in the first couple of batches.
         */
        private const val ICON_BATCH = 8
    }

    private val handler = Handler(WORK_THREAD.looper)
    private val loaderContext: WeakReference<Context?>?
    private val loaderTarget: WeakReference<Handler?>?

    /**
     * The loaded apps, published as one finished snapshot.
     *
     * The loader fills this on its own thread while the UI thread reads it, and an ArrayList
     * that is being cleared and refilled during a copy hands the reader half-cleared entries.
     * Building a local list and publishing it in one assignment means the reader always sees a
     * complete list, never a half-written one.
     */
    @Volatile
    private var loaderAllApps: List<AppData> = emptyList()

    /** True while a load is running. Guarded by this object's monitor. */
    private var loading = false

    /** Set when a forced reload was asked for while a load was running. */
    private var reloadRequested = false

    /**
     * True once a load has run to the end at least once.
     *
     * The drawer's own "the apps are loaded" flag lives in the window; this is the loader's
     * answer to the same question, so a caller can tell "not loaded yet" from "loaded and
     * the device has no apps".
     */
    @Volatile
    var hasLoaded: Boolean = false
        private set

    override fun run() {
        try {
            load()
        } finally {
            val again =
                synchronized(this) {
                    loading = false
                    val requested = reloadRequested
                    reloadRequested = false
                    requested
                }
            // A forced reload that arrived during this load runs now, so the themed-icon
            // toggle is never swallowed by a load that was already running.
            if (again) start(force = true)
        }
    }

    private fun load() {
        val context = context ?: return
        val started = SystemClock.uptimeMillis()
        val userManager = context.getSystemService(Context.USER_SERVICE) as UserManager
        val userHandles = userManager.userProfiles
        val activityInfoList: MutableList<LauncherActivityInfo> = ArrayList()
        val launcherApps = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps
        for (userHandle in userHandles) {
            activityInfoList.addAll(launcherApps.getActivityList(null, userHandle))
        }
        // Each app and the info its icon comes from, kept together so the sort cannot
        // separate them.
        val entries = ArrayList<Pair<AppData, LauncherActivityInfo>>(activityInfoList.size)
        for (info in activityInfoList) {
            val appData = AppData()
            // `label` is a CharSequence and is null for activities without one, so the old
            // `as String` threw ClassCastException/NPE and `name!!` blew up the sort.
            appData.name = info.label?.toString().orEmpty()
            appData.componentName = info.componentName
            appData.packageName = info.applicationInfo.packageName
            entries.add(appData to info)
        }
        // ignoreCase so "alpha" sorts after "Beta" instead of by raw ASCII.
        entries.sortWith { (one, _), (two, _) ->
            one.name.orEmpty().compareTo(two.name.orEmpty(), ignoreCase = true)
        }

        // PHASE 1 -- the names. Published right away: the grid draws its tiles with the
        // fallback glyph and the labels are the real ones.
        val namesOnly = ArrayList<AppData>(entries.size)
        for ((appData, _) in entries) {
            namesOnly.add(appData)
        }
        publish(namesOnly)
        Log.d(TAG, "names loaded: ${namesOnly.size} apps in ${SystemClock.uptimeMillis() - started}ms")

        // PHASE 2 -- the icons. Each one is a fresh AppData, so the grid's items are
        // re-composed with the drawable rather than skipped: the tile holds the icon
        // as a plain field, and a composable whose parameter did not change would not
        // re-read it.
        val withIcons = ArrayList<AppData>(entries.size)
        var batch = 0
        for ((appData, info) in entries) {
            val iconed = AppData()
            iconed.name = appData.name
            iconed.componentName = appData.componentName
            iconed.packageName = appData.packageName
            iconed.icon = info.getIcon(0)
            withIcons.add(iconed)
            batch++
            if (batch >= ICON_BATCH) {
                batch = 0
                publish(withIcons)
            }
        }
        publish(withIcons)
        hasLoaded = true
        Log.d(TAG, "icons loaded: ${withIcons.size} apps in ${SystemClock.uptimeMillis() - started}ms")
    }

    /**
     * Publishes a snapshot and tells the drawer to read it.
     *
     * Every publish sends a FRESH list, so the drawer sees a new identity and re-composes
     * the grid. Publishing the same list twice would change nothing on screen.
     */
    private fun publish(apps: List<AppData>) {
        loaderAllApps = ArrayList(apps)
        target?.sendEmptyMessage(HandlerConstant.H_LOAD_SUCCEED)
    }

    /**
     * Starts a load.
     *
     * A load that is already running is not restarted: the icon half is the expensive part
     * and two of them at once would only double the wait for the grid. A [force] request --
     * the themed-icon toggle wants the icons read again -- is remembered and run once the
     * running load is done.
     */
    @Synchronized
    fun start(force: Boolean = false) {
        if (loading) {
            if (force) reloadRequested = true
            return
        }
        loading = true
        handler.post(this)
    }

    val allApps: List<AppData>
        get() = loaderAllApps

    private val target: Handler?
        get() = if (loaderTarget?.get() != null) loaderTarget.get() else null

    private val context: Context?
        get() = if (loaderContext?.get() != null) loaderContext.get() else null

    init {
        loaderContext = WeakReference(context)
        loaderTarget = WeakReference(target)
    }
}
