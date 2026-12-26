package com.aopc.systemui.caption

import android.app.WindowConfiguration
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Binder
import android.view.Gravity
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.aopc.systemui.PluginComposeView
import com.aopc.systemui.PluginLifecycleOwner
import com.aopc.systemui.R
import com.aopc.systemui.taskbar.BdTaskInfo
import com.aopc.systemui.theme.AopcMaterialTheme
import kotlin.math.roundToInt

/**
 * The desktop's window caption: the strip of chrome that belongs to the window in front,
 * the way a title bar belongs to a window on a desktop.
 *
 * WHERE IT SITS
 *
 * The caption is the window's own frame, so it goes ABOVE the window: the task's bounds
 * are the app's area and the caption is the strip on top of them. Nothing of the app is
 * covered, which is the whole point -- an overlay would sit on the app's own toolbar.
 *
 * The one exception is a window that reaches the top of the display: there is no room
 * above it, so the caption lies on its top edge instead (a fullscreen game keeps the
 * whole display, and the caption is drawn over the top of it).
 *
 * WHAT IT DOES
 *
 * Three buttons, the three a desktop's title bar has: minimise, maximise/restore and
 * close. The middle one is a toggle, and it says what it will do: a window that is not
 * fullscreen offers to go fullscreen, a fullscreen one offers to come back as a window.
 *
 * The caption is also the window's drag handle: dragging it moves the window, the way
 * dragging a title bar does.
 *
 * The window is a NAVIGATION_BAR_PANEL, like every other window this module owns: it
 * sits above the apps without taking the input focus away from them, and it provides no
 * insets of its own -- the taskbar is the one that advertises the navigation-bar inset.
 */
class WindowCaptionWindow(
    private val pluginContext: Context,
    private val hostContext: Context,
    private val onMinimize: (Int) -> Unit,
    private val onToggleFullscreen: (Int) -> Unit,
    private val onClose: (Int) -> Unit,
    /**
     * The window has been dragged to [bounds]. The rectangle is absolute, not a delta:
     * the task's own bounds reach the shell on a poll, and the poll is up to half a
     * second behind a drag that is still in flight, so a delta applied to the polled
     * rectangle would move the window back and forth.
     */
    private val onMove: (taskId: Int, bounds: Rect) -> Unit,
) {
    private val windowManager =
        hostContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var pluginLifecycle: PluginLifecycleOwner? = null
    private var root: FrameLayout? = null
    private val heightPx =
        pluginContext.resources.getDimensionPixelSize(R.dimen.window_caption_height)

    /**
     * The window the caption belongs to.
     *
     * Compose state, not a plain field: the window is built once and kept, so a task that
     * changes under it has to be pushed INTO the existing composition for the icon, the
     * label and the buttons to follow.
     */
    private var task by mutableStateOf<BdTaskInfo?>(null)

    /**
     * The rectangle the caption is positioned from, and how far the pointer has dragged
     * it since.
     *
     * The task's bounds reach the shell on a poll, and the poll can be up to half a
     * second behind a drag that is still in flight -- so the caption cannot simply
     * follow the poll while the pointer is down. It follows the pointer, and the poll's
     * rectangle is taken as the new anchor once the two agree.
     */
    private var anchor: Rect? = null
    private var dragDx = 0
    private var dragDy = 0

    /**
     * Where the last drag put the window, and the windowing mode the caption was last
     * told about.
     *
     * The drag's rectangle is what the shell asked the window manager for, so the poll
     * is behind it until the window manager says otherwise; the mode is what tells a
     * maximise or a restore from a move, because those change the window's size without
     * a drag.
     */
    private var pending: Rect? = null
    private var lastMode: Int? = null
    private var lastTaskId: Int? = null

    /**
     * Put the caption on [task]'s window, creating the window the first time.
     */
    fun show(task: BdTaskInfo) {
        this.task = task
        val bounds = task.bounds
        val modeChanged = lastMode != null && lastMode != task.mode
        lastMode = task.mode
        val taskChanged = lastTaskId != null && lastTaskId != task.id
        lastTaskId = task.id
        val dragged = pending
        when {
            // Another window is in front: the poll's rectangle is the new truth.
            taskChanged -> reanchor(bounds)
            // The window was maximised or restored: the poll's rectangle is the new
            // truth and any drag is over.
            modeChanged -> reanchor(bounds)
            // The poll has caught up with the drag: it is the truth again.
            dragged != null && bounds == dragged -> reanchor(bounds)
            // The poll is still behind the drag, or the pointer is still down: the
            // caption stays where the pointer left it.
            dragged != null -> {}
            // An ordinary poll.
            else -> reanchor(bounds)
        }
        if (root == null) create()
        position(currentBounds())
    }

    /** Take the poll's rectangle as the new truth. */
    private fun reanchor(bounds: Rect) {
        anchor = Rect(bounds)
        dragDx = 0
        dragDy = 0
        pending = null
    }

    /** Where the caption is: the anchor plus whatever the pointer has dragged it. */
    private fun currentBounds(): Rect {
        val current = task ?: return Rect()
        val origin = anchor ?: return Rect(current.bounds)
        return Rect(origin).apply { offset(dragDx, dragDy) }
    }

    /** Take the caption off the screen. */
    fun hide() {
        val view = root ?: return
        root = null
        task = null
        anchor = null
        dragDx = 0
        dragDy = 0
        pending = null
        lastMode = null
        lastTaskId = null
        try {
            windowManager.removeViewImmediate(view)
        } catch (e: IllegalArgumentException) {
            // Never attached, or already gone.
        }
        pluginLifecycle?.moveToDestroyed()
        pluginLifecycle = null
    }

    /**
     * Put the caption where the window is.
     *
     * Above the window's top edge when there is room for it, on the window's top edge
     * when there is not -- a window that reaches the top of the display has no room
     * above it, and a fullscreen app keeps the whole display.
     */
    private fun position(bounds: Rect) {
        val view = root ?: return
        val lp = view.layoutParams as? WindowManager.LayoutParams ?: return
        lp.width = bounds.width()
        lp.height = heightPx
        lp.x = bounds.left
        lp.y = if (bounds.top >= heightPx) bounds.top - heightPx else bounds.top
        try {
            windowManager.updateViewLayout(view, lp)
        } catch (e: IllegalArgumentException) {
            // Detached between the null check and the update.
        }
    }

    /**
     * The pointer dragged the caption: move the window and the caption with it.
     *
     * The rectangle that goes to the shell is the one the caption is at, not a delta:
     * the task's own bounds reach the shell on a poll, and the poll is up to half a
     * second behind a drag that is still in flight.
     */
    private fun onDrag(dx: Int, dy: Int) {
        val current = task ?: return
        val origin = anchor ?: Rect(current.bounds).also { anchor = it }
        dragDx += dx
        dragDy += dy
        val moved = Rect(origin).apply { offset(dragDx, dragDy) }
        pending = moved
        position(moved)
        onMove(current.id, moved)
    }

    private fun create() {
        val ctx: Context = pluginContext
        val frame = FrameLayout(ctx)
        val compose = PluginComposeView(ctx) {
            // The theme is not optional: without it Compose falls back to its own default
            // scheme, which is the LIGHT baseline.
            AopcMaterialTheme {
                val shown = task
                if (shown != null) {
                    CaptionContent(
                        task = shown,
                        isFullscreen =
                            shown.mode == WindowConfiguration.WINDOWING_MODE_FULLSCREEN,
                        onMinimize = { onMinimize(shown.id) },
                        onToggleFullscreen = { onToggleFullscreen(shown.id) },
                        onClose = { onClose(shown.id) },
                        onDrag = { dx, dy -> onDrag(dx, dy) },
                    )
                }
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
                heightPx,
                WindowManager.LayoutParams.TYPE_NAVIGATION_BAR_PANEL,
                // NOT_FOCUSABLE so the app keeps the keyboard, and NOT_TOUCH_MODAL so a
                // touch that misses the caption goes to the app underneath it.
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT,
            )
        lp.gravity = Gravity.TOP or Gravity.START
        lp.token = Binder()
        lp.title = "AOPCCaption"
        windowManager.addView(frame, lp)
        root = frame
    }

    @Composable
    private fun CaptionContent(
        task: BdTaskInfo,
        isFullscreen: Boolean,
        onMinimize: () -> Unit,
        onToggleFullscreen: () -> Unit,
        onClose: () -> Unit,
        onDrag: (dx: Int, dy: Int) -> Unit,
    ) {
        val density = LocalDensity.current
        val stripHeight = with(density) { heightPx.toDp() }
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.surfaceContainer,
            shape = MaterialTheme.shapes.medium,
            tonalElevation = 4.dp,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
            ) {
                // The title is the window's drag handle. The gesture is on the title
                // and NOT on the whole strip, so a press that starts on a button is a
                // button press and not the start of a drag.
                Box(
                    modifier =
                        Modifier.weight(1f).pointerInput(task.id) {
                            detectDragGestures { _, dragAmount ->
                                onDrag(dragAmount.x.roundToInt(), dragAmount.y.roundToInt())
                            }
                        },
                ) {
                    Row(
                        modifier = Modifier.align(Alignment.CenterStart),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier =
                                Modifier.size(14.dp).semantics {
                                    testTagsAsResourceId = true
                                    testTag = "com.android.systemui:id/window_caption_icon"
                                },
                        ) {
                            task.icon?.let { drawable ->
                                AndroidView(
                                    factory = { ctx -> ImageView(ctx) },
                                    update = { view -> view.setImageDrawable(drawable) },
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }
                        Box(modifier = Modifier.width(8.dp))
                        Text(
                            text = task.label?.toString().orEmpty(),
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(end = 8.dp),
                        )
                    }
                }
                Box {
                    Row(
                        modifier = Modifier.align(Alignment.CenterEnd),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Material's icon button keeps a 48dp touch target around its 40dp
                        // button, and the caption strip is only as tall as the button:
                        // without this the buttons would hang over the top and the bottom
                        // of the strip and the window would crop them.
                        CompositionLocalProvider(
                            LocalMinimumInteractiveComponentSize provides stripHeight,
                        ) {
                            IconButton(
                                onClick = onMinimize,
                                shape = IconButtonDefaults.standardShape,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_remove),
                                    contentDescription = stringResource(R.string.taskbar_minimize),
                                )
                            }
                            FilledTonalIconButton(
                                onClick = onToggleFullscreen,
                                shape = IconButtonDefaults.filledShape,
                            ) {
                                Icon(
                                    painter =
                                        painterResource(
                                            if (isFullscreen) R.drawable.ic_restore_window
                                            else R.drawable.ic_screen_capture_fullscreen
                                        ),
                                    contentDescription =
                                        stringResource(
                                            if (isFullscreen) R.string.taskbar_restore
                                            else R.string.taskbar_fullscreen
                                        ),
                                )
                            }
                            IconButton(
                                onClick = onClose,
                                shape = IconButtonDefaults.standardShape,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_close),
                                    contentDescription = stringResource(R.string.taskbar_close),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
