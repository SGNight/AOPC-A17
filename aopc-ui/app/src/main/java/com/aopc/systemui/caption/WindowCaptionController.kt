package com.aopc.systemui.caption

import android.content.Context
import android.util.Log
import android.window.WindowContainerToken
import com.aopc.systemui.taskbar.BdTaskInfo
import com.aopc.systemui.taskbar.TaskbarState
import com.aopc.systemui.wm.SetupWizardTask
import com.aopc.systemui.wm.TaskActions
import com.aopc.systemui.wm.isDesktopModeEnabled
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Keeps the window caption on the window in front.
 *
 * The shell already knows which task is in front and where it is -- [TaskbarState] polls
 * the system's task list and publishes it -- so the caption reads that instead of
 * polling a second time. One poller, one answer.
 *
 * The caption is on the focused task's window whatever its windowing mode: a windowed app
 * gets one above its own frame, a fullscreen one gets it at the top of the display.
 * That is what a desktop's title bar does.
 */
class WindowCaptionController(
    private val pluginContext: Context,
    hostContext: Context,
    private val state: TaskbarState,
    private val actions: TaskActions,
) {
    private val caption =
        WindowCaptionWindow(
            pluginContext = pluginContext,
            hostContext = hostContext,
            onMinimize = { id -> withTask(id) { _, token -> actions.minimize(token) } },
            onToggleFullscreen = { id ->
                withTask(id) { task, token ->
                    actions.toggleFullscreen(token, task.mode, task.bounds, task.displayMode)
                }
            },
            onClose = { id -> withTask(id) { _, token -> actions.close(token) } },
            onMove = { id, bounds ->
                withTask(id) { _, token -> actions.setWindowBounds(token, bounds) }
            },
        )

    private var scope: CoroutineScope = MainScope()
    private var collectJob: Job? = null

    /**
     * Whether the keyguard is up.
     *
     * The caption is a shell panel, and the shell's panels sit ABOVE the keyguard -- the
     * action centre has to be dismissed when the device locks for exactly that reason.
     * A caption left up would be drawn over the lock screen, so it goes down with it.
     */
    private var locked = false

    /**
     * Whether this controller is the one drawing the caption.
     *
     * False when the desktop-mode prototypes are on: they draw their own caption and ask
     * for their own window geometry, and two captions would be two answers to the same
     * question. It is false until [start] has actually started the collector, and it
     * stays false when the controller decides to stay out of the way.
     *
     * The flag matters because [setLocked] does not go through the collector: the
     * keyguard state changes on its own, and without this gate a keyguard change was
     * enough to put a caption on the screen in a desktop-mode session -- and nothing
     * could take it away again, because the collector that hides it was never running.
     * That is the orphan caption: a title bar for a window that is not there, left on
     * the desktop after the app behind it was closed.
     */
    private var running = false

    fun start() {
        if (collectJob != null) return
        if (isDesktopModeEnabled()) {
            // The stock desktop-mode prototypes draw their own caption and ask for their
            // own window geometry: two captions would be two answers to the same question.
            Log.i(TAG, "desktop mode is on; the shell's window caption stays out of it")
            return
        }
        running = true
        collectJob =
            scope.launch {
                combine(state.tasks, state.activeTaskId) { tasks, activeId ->
                        // The focused task, or nothing: the shell's task list drops the
                        // launcher and this module's own windows, so the desktop itself
                        // has no caption.
                        tasks.firstOrNull { it.id == activeId }
                    }
                    .collect { task -> apply(task) }
            }
    }

    /**
     * The keyguard came up or went down.
     *
     * The taskbar hides for the lock screen; the caption is the taskbar's sibling here and
     * has to do the same, or it is drawn over the lock screen.
     */
    fun setLocked(locked: Boolean) {
        if (this.locked == locked) return
        this.locked = locked
        // The keyguard is not a reason to bring up a caption this controller does not own.
        // See [running].
        if (!running) return
        apply(currentTask())
    }

    /** The focused task, as the shell's own task list has it. */
    private fun currentTask(): BdTaskInfo? =
        state.tasks.value.firstOrNull { it.id == state.activeTaskId.value }

    /** Put the caption on the window in front, or take it away. */
    private fun apply(task: BdTaskInfo?) {
        // A controller that is not running owns no caption: it must not show one either.
        if (!running) return
        // The setup wizard gets no caption. The caption is the desktop's title bar and it
        // carries the close button, and the person setting the device up must not be able
        // to close the wizard: it is the one window that owns the screen until it is done.
        if (locked || task == null || isSetupWizard(task)) {
            caption.hide()
        } else {
            caption.show(task)
        }
    }

    /**
     * Whether this task is the setup wizard's.
     *
     * The wizard is the port's first-boot flow: it is the HOME activity while it is
     * pending, and it is the one window on the desktop the user may not close.
     */
    private fun isSetupWizard(task: BdTaskInfo): Boolean =
        SetupWizardTask.isSetupWizard(pluginContext, task.component)

    fun stop() {
        collectJob?.cancel()
        collectJob = null
        running = false
        scope.cancel()
        // A cancelled scope is terminal: a later launch on it completes without running
        // the body, so the caption would never come back.
        scope = MainScope()
        caption.hide()
    }

    /**
     * Run [block] on the task with this id and its token, if the shell still knows the
     * task and the task still has a token to act on.
     */
    private inline fun withTask(id: Int, block: (BdTaskInfo, WindowContainerToken) -> Unit) {
        val task = state.tasks.value.firstOrNull { it.id == id }
        val token = task?.token
        if (task == null || token == null) {
            Log.w(TAG, "no task $id to act on")
            return
        }
        block(task, token)
    }

    companion object {
        private const val TAG = "WindowCaption"
    }
}
