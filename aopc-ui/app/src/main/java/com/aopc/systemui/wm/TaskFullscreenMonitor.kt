package com.aopc.systemui.wm

import android.app.ActivityManager
import android.app.WindowConfiguration
import android.content.ComponentName
import android.content.Context
import android.window.WindowContainerToken
import com.android.systemui.shared.system.TaskStackChangeListener
import com.android.systemui.shared.system.TaskStackChangeListeners

/**
 * Watches the running-task stack and keeps the desktop's rule about games: a task whose
 * package looks like a game is fullscreen, whatever it was launched into.
 *
 * The launch path itself already asks for that (see [launchFromDesktop]), so this is the
 * fallback for a task that was started some other way -- a relaunch from the recents, a
 * game opened by another app.
 *
 * Uses [TaskStackChangeListeners] (the shared SystemUI binder helper) and remembers each
 * task's previous windowing mode so we can tell "the shell asked for this" from "the user
 * did this".
 */
class TaskFullscreenMonitor(
    private val pluginContext: Context,
    /**
     * Invoked with the task's token when a game task has to be flipped fullscreen.
     * Supplied by the owner rather than constructed here so the WCT submission stays in
     * [TaskActions], which already owns it and already knows the `UNDEFINED` +
     * `setBounds` dance that a fixed-FULLSCREEN panel requires. A no-op callback means
     * the caller does not want games forced fullscreen.
     */
    private val onForceFullscreen: (WindowContainerToken, Int) -> Unit = { _, _ -> },
) {
    private val activityManager =
        pluginContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    private val listeners = TaskStackChangeListeners.getInstance()
    private val listener = MonitorListener()

    private val previousMode = HashMap<Int, Int>()

    /**
     * taskId -> the mode we asked for, while that request is still in flight. Without it we cannot
     * tell our own windowing-mode flip apart from the user's, and would record the forced
     * FULLSCREEN as the user's remembered preference.
     */
    private val pendingMode = HashMap<Int, Int>()

    /**
     * package -> the windowing mode the user last left that app in, so relaunching it comes back
     * the way they set it instead of snapping back to a forced game default. In-memory only: it
     * survives app launches within a boot, not a reboot. Undo with "resize it the other way", which
     * is the same gesture that produced the value.
     */
    private val rememberedMode = HashMap<String, Int>()

    private var started = false

    fun start() {
        if (started) return
        started = true
        listeners.registerTaskStackListener(listener)
        // Seed previousMode only. See refresh(applyLaunchModes).
        refresh(applyLaunchModes = false)
    }

    fun stop() {
        if (!started) return
        started = false
        listeners.unregisterTaskStackListener(listener)
        previousMode.clear()
        pendingMode.clear()
        rememberedMode.clear()
    }

    /**
     * Re-poll the running-task stack and re-apply the game rule.
     *
     * Exposed so [TaskActions]' post-WCT hook can force a refresh after an in-place
     * windowing-mode flip -- the WCT path bypasses WMShell's shell-transition wrapper, so
     * `TaskStackChangeListener.onTaskStackChanged` does NOT fire.
     *
     * [applyLaunchModes] must be false only for the very first poll (see [start]): a task that is
     * missing from `previousMode` reads as "just launched", and on the first poll that is every
     * task already running. Acting on that would flip every open game fullscreen after a SystemUI
     * restart and discard the modes the user had set, since the remembered modes are in-memory and
     * [stop] clears them.
     */
    // getRunningTasks is deprecated in favour of getAppTasks(), which only ever returns our own
    // tasks; the game rule needs the system's MRU list.
    @Suppress("DEPRECATION")
    fun refresh(applyLaunchModes: Boolean = true) {
        val running = activityManager.getRunningTasks(MAX_TASKS)
        val seenIds = HashSet<Int>(running.size)
        for (info in running) {
            val id = info.taskId
            seenIds.add(id)
            val prev = previousMode[id]
            val current = info.configuration.windowConfiguration.windowingMode
            val pkg = info.baseActivity?.packageName

            // Did our own request land? Stop watching for it once it has, so a later change is
            // correctly attributed to the user. A request that never lands (TaskActions.apply
            // swallows a rejected transaction) must not park here forever: the `current != asked`
            // branch below is what keeps the user able to set a mode on a task we failed to move.
            val asked = pendingMode[id]
            if (current == asked) {
                pendingMode.remove(id)
            } else if (prev != null && current != prev) {
                // A change nobody asked for: the user resized this task. Remember it so the next
                // launch of the same package comes back this way.
                if (pkg != null) rememberedMode[pkg] = current
            }

            if (prev == null && applyLaunchModes) {
                // A task we have not seen before is a launch. Apply the mode the user last chose
                // for this package, else the game default, else leave it to the display.
                val want =
                    if (pkg != null && isSetupWizard(pkg)) {
                        // The setup wizard owns the screen before the lock screen, and the
                        // person setting the device up must not be able to close it: its
                        // task is the whole display whatever the user last did with it.
                        WindowConfiguration.WINDOWING_MODE_FULLSCREEN
                    } else {
                        pkg?.let { rememberedMode[it] }
                            ?: if (pkg != null && isGame(pkg)) {
                                WindowConfiguration.WINDOWING_MODE_FULLSCREEN
                            } else {
                                null
                            }
                    }
                // RunningTaskInfo.token is not null on A17, so there is no case where
                // the task cannot be asked for.
                if (want != null && want != current) {
                    pendingMode[id] = want
                    onForceFullscreen(info.token, want)
                }
            }
            previousMode[id] = current
        }
        previousMode.keys.retainAll(seenIds)
        pendingMode.keys.retainAll(seenIds)
    }

    /**
     * Whether [pkg] looks like a game.
     *
     * The decision is the desktop's ONE decision, so it lives in one place:
     * [AppLaunch.kt] owns it, the launcher asks it before it starts a game fullscreen, and
     * this monitor asks the same question when it has to flip a task that was started some
     * other way.  Two answers to "is this a game" are two answers that will disagree.
     */
    private fun isGame(pkg: String): Boolean = isGamePackage(pluginContext, pkg)

    /**
     * Whether [pkg] is the setup wizard's package.
     *
     * The wizard is the port's first-boot flow: it is the HOME activity while it is
     * pending, and it is the one window on the desktop the user may not close.
     */
    private fun isSetupWizard(pkg: String): Boolean =
        SetupWizardTask.isSetupWizardPackage(pluginContext, pkg)

    private inner class MonitorListener : TaskStackChangeListener {
        override fun onTaskCreated(taskId: Int, componentName: ComponentName?) {
            refresh()
        }

        override fun onTaskMovedToFront(taskId: Int) {
            refresh()
        }

        override fun onTaskMovedToFront(taskInfo: ActivityManager.RunningTaskInfo) {
            refresh()
        }

        override fun onTaskStackChanged() {
            refresh()
        }

        override fun onTaskRemoved(taskId: Int) {
            refresh()
        }
    }

    companion object {
        private const val MAX_TASKS = 50

        /**
         * The built-in panel is fixed FULLSCREEN, so this is the display's windowing mode.
         * `WindowConfiguration.getDisplayWindowingMode()` is gone on Android 17, and FULLSCREEN was
         * the only value the old getter returned here, so it is stated rather than queried.
         *
         * Single source of truth on purpose: it feeds the display mode every task carries and
         * [TaskActions.applyLaunchMode]. Hardcoding it separately in each of those is how they
         * drift and only one starts showing a black underlay.
         */
        const val DISPLAY_MODE = WindowConfiguration.WINDOWING_MODE_FULLSCREEN
    }
}
