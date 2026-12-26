package com.aopc.systemui

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.os.Handler
import android.util.AttributeSet
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManagerGlobal
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.aopc.systemui.theme.AopcMaterialTheme
import com.aopc.systemui.wm.launchFromDesktop
import com.aopc.systemui.theme.AopcShape
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * UiAutomator's `By.res(pkg, id)` matches the string Compose writes into
 * `AccessibilityNodeInfo.setViewIdResourceName` via `testTagsAsResourceId`. Every testTag must be
 * `pkg:id/`-prefixed so the existing test surface keeps resolving.
 *
 * The package is SystemUI's own: the module is linked INTO `com.android.systemui`, so the
 * resource-name prefix has to name the package the view actually lives in. The test script
 * matches on the `id/<tag>` suffix, so the tags themselves are unchanged.
 */
private const val ID = "com.android.systemui:id/"

/**
 * What a drag out of the drawer is carrying.
 *
 * The drag crosses a boundary: the tiles are Compose and the touch stream is the
 * View's, and only the View sees the pointer once it has left the window. So the
 * two halves meet here -- the View writes the state, the tiles read it, and the
 * tile reports the press back through [onAppPressed].
 *
 * Compose state, so the ghost follows the pointer without a re-layout of the tree.
 */
private class DesktopDragState {
    /** The app being dragged, or null when no drag is running. */
    var app: AppData? by mutableStateOf(null)

    /** Where the pointer is, in the drawer's own pixels. */
    var x by mutableFloatStateOf(0f)
    var y by mutableFloatStateOf(0f)

    /** Set by the tile when the pointer goes down on it. */
    var onAppPressed: (AppData) -> Unit = {}

    /**
     * Puts an app on the desktop. The app only: the launcher puts the icon on the
     * first free cell of the current page, so there is no drop point to carry.
     */
    var onPinToDesktop: (AppData) -> Unit = { }
}

/** The one drag state of the drawer. See [DesktopDragState]. */
private val LocalDesktopDrag = staticCompositionLocalOf<DesktopDragState> {
    error("the drawer did not provide a drag state")
}

/**
 * Grid geometry, read once from resources: [allAppsGridColumns] columns wide and exactly
 * [allAppsVisibleRows] rows tall. AllAppsWindow derives the drawer window height from the same
 * numbers, so the visible row count stays 4 instead of drifting with the display size.
 */
private val allAppsGridColumns: Int
    @Composable get() = LocalContext.current.resources.getInteger(R.integer.all_apps_grid_columns)

private val allAppsVisibleRows: Int
    @Composable get() = LocalContext.current.resources.getInteger(R.integer.all_apps_visible_rows)

/** One grid row at 100% icons: the icon box plus the label, gap and padding around it. */

/**
 * The icon the pointer carries out of the drawer: the size of the tile's own icon box,
 * so the thing under the pointer is the thing that was picked up.
 */
private val DRAG_GHOST_SIZE = 56.dp

/** The glyph inside the ghost. */
private val DRAG_GHOST_ICON_SIZE = 44

/** The 100% icon box, in dp. Matches the dock's icon box so both surfaces agree at one scale. */
private val allAppsIconSize: Float
    @Composable get() = with(LocalDensity.current) { LocalContext.current.resources.getDimension(R.dimen.all_apps_icon_size).toDp().value }

/** The 100% glyph inside the box, in dp. */
private val allAppsIconGlyphSize: Float
    @Composable get() = with(LocalDensity.current) { LocalContext.current.resources.getDimension(R.dimen.all_apps_icon_glyph_size).toDp().value }

/**
 * One grid row at [iconScale]: only the icon box scales, the label and padding around it do not.
 * Single source of truth -- AllAppsLayout sizes the grid with it and AllAppsWindow derives the
 * drawer window height from it, so the two can never disagree about how tall a row is.
 */
internal fun allAppsRowHeightPx(resources: android.content.res.Resources, iconScale: Float): Int =
    (resources.getDimension(R.dimen.all_apps_icon_size) * iconScale +
        resources.getDimension(R.dimen.all_apps_tile_chrome_height)).toInt()

/** First N apps from the alphabetical list act as the "Pinned" row of the M3 Expressive design. */

class AllAppsLayout
@JvmOverloads
constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0,
) :
    // The view IS the Compose host. It used to be a FrameLayout that added a
    // PluginComposeView to itself in `init`, and that addView is where the drawer's
    // "The specified child already has a parent" crash came from: the freshly built
    // child came back already parented on the very first open, and go/retraceme
    // attributed the frame to AllAppsWindow.show() rather than to AllAppsLayout's
    // constructor, which sent the investigation after the wrong call site for three
    // build cycles. Having no addView at construction removes the failure entirely
    // rather than working around it.
    PluginComposeView(context) {
    private var apps: List<AppData> by mutableStateOf(emptyList())

    /**
     * True once [setData] has handed us at least one app, i.e. the loader has answered
     * (`H_LOAD_SUCCEED`). It cannot simply be "setData has been called": [AllAppsWindow.show]
     * primes the freshly built drawer with `setData(appLoaderTask.allApps)`, and the loader
     * itself runs from the moment the shell starts, so on a cold first open that list can
     * still be empty -- the loader may not have finished its first pass. An empty list
     * therefore does not prove a load ran, and the grid's loading indicator keys on "no apps
     * have ever arrived" rather than on "a load is in flight" -- `refreshApps()` keeps the
     * previous list on screen, so a spinner during a refresh would blank a grid the user is
     * already reading.
     *
     * shortcut: a device with zero launchable apps spins forever instead of showing
     * "No apps found", because nothing ever flips this flag. This image always has some; plumb
     * a real load-completed signal from AppLoaderTask if that ever stops being true.
     */
    private var appsLoaded by mutableStateOf(false)
    // Named `dispatchHandler` instead of `handler` because `View.getHandler()` already exists and
    // a Kotlin `var handler` would clash with that JVM signature on the parent class.
    private var dispatchHandler: Handler? = null

    /**
     * Set by [AllAppsWindow] once TaskbarState exists. TaskbarState lives in the overlay and the
     * drawer is created before it, so the pin actions are injected rather than passed to the
     * constructor (this View is inflated with @JvmOverloads).
     */
    var onPinToggle: ((AppData) -> Unit)? = null
    var isPinnedApp: ((AppData) -> Boolean)? = null

    /**
     * Asks the launcher to put an app on the desktop.
     *
     * The app only. The desktop is the launcher's own workspace, so the drawer
     * cannot write to it; it asks, and the launcher's patch does the work. See
     * wm/DesktopPin.kt.
     */
    var onPinToDesktop: ((AppData) -> Unit)? = null

    /**
     * The drag that carries an app out of the drawer and onto the desktop.
     *
     * It is here, on the View, because the View is the only thing that sees the
     * whole gesture: a mouse keeps sending its events to the window that took the
     * press, even after the pointer has left the window, but a Compose node drops
     * out of the hit path the moment the pointer is outside it.
     */
    private val dragState = DesktopDragState()

    /** The app the pointer went down on. Reported by the tile, a frame after the press. */
    private var pressedApp: AppData? = null

    /** A drag may start: the press is on the drawer's grid and the pointer is a mouse. */
    private var dragArmed = false

    /** The drag has started: the pointer has travelled past the slop with an app under it. */
    private var dragStarted = false

    /** Where the press landed, so the travel can be measured against the slop. */
    private var dragStartX = 0f
    private var dragStartY = 0f

    /** How far the pointer may travel before it is a drag and not a click. */
    private val touchSlopPx: Float by lazy {
        ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    }
    /** Opens the taskbar settings panel. Injected by AllAppsWindow like the pin actions. */
    var onSettingsClick: (() -> Unit)? = null

    /**
     * Fired the moment the user asks to lock, before the drawer closes and before the keyguard
     * is actually up.
     *
     * The shell needs the warning: closing the drawer hands the screen back to the fullscreen
     * app, which unpins the taskbar, and the taskbar has to be down before the lock screen
     * comes up. Without this the taskbar would sit on the lock screen for as long as it took
     * the shell to notice the keyguard. The keyguard state is re-read on a poll, so an
     * optimistic "the keyguard is coming" here is corrected within a second if the lock does
     * not happen.
     */
    var onLockRequest: (() -> Unit)? = null

    /**
     * Icon size multiplier, shared with the taskbar so the single "Icon size" slider drives both
     * surfaces instead of the drawer silently ignoring it. Compose state: [AllAppsWindow.show]
     * pushes the latest value on every open.
     */
    var iconScale: Float by mutableFloatStateOf(DEFAULT_ICON_SCALE)

    /**
     * Bumped by [AllAppsWindow.show] on every open. The view tree is built once and reused (that
     * is what stopped the drawer throwing "specified child already has a parent"), so the entrance
     * animation is keyed on this instead of `LaunchedEffect(Unit)`.
     */
    var showToken: Int by mutableStateOf(0)

    /** Bumped by [AllAppsWindow.dismiss] to run the exit transition before the window is removed. */
    var dismissToken: Int by mutableStateOf(0)

    /**
     * Invoked once the exit animation has finished, so [AllAppsWindow.dismiss] can defer tearing
     * the window down until the drawer has visibly gone down.
     */
    var onExitFinished: (() -> Unit)? = null

    /**
     * Night mode, pushed by [AllAppsWindow.show] on every open (from the host app's
     * resources, which always carry the current uiMode) and refreshed by
     * [onConfigurationChanged] while the drawer is open. Read explicitly instead of
     * `isSystemInDarkTheme()`: this tree is built once and reused, so an ambient read is
     * frozen at first composition and a later theme switch never reaches it -- that is
     * why the drawer stayed dark in light mode while every rebuilt-per-toggle panel
     * (ActionCenter, Calendar, Battery) followed the system.
     */
    var darkTheme: Boolean by mutableStateOf(context.isNight())

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        darkTheme = newConfig.isNight()
    }

    /**
     * Follows the pointer for the drag onto the desktop.
     *
     * The VIEW has to do this and not the Compose tree. A mouse keeps sending its
     * events to the window that took the press, even after the pointer has left the
     * window -- but a Compose node stops being in the hit path the moment the
     * pointer is outside it, so a drag detector in the tree would be cancelled
     * (or stall) exactly where the drop happens.
     *
     * The events are observed, never consumed: the tiles' own click and long press
     * keep working, and a click that ends outside the tile is still the
     * framework's business, not ours.
     */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        trackDesktopDrag(event)
        return super.dispatchTouchEvent(event)
    }

    private fun trackDesktopDrag(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // A mouse only. A finger cannot be dragged out of the window: the
                // framework takes the gesture away as soon as it leaves, so the drag
                // would die halfway and the app would land nowhere.
                dragArmed = event.isFromSource(InputDevice.SOURCE_MOUSE)
                dragStarted = false
                dragStartX = event.x
                dragStartY = event.y
                pressedApp = null
                dragState.app = null
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragArmed) return
                if (!dragStarted) {
                    val dx = event.x - dragStartX
                    val dy = event.y - dragStartY
                    if (dx * dx + dy * dy <= touchSlopPx * touchSlopPx) return
                    // The tile reports the press a frame later than the View sees it,
                    // so the app may still be unknown here. Wait for the next move
                    // rather than starting a drag with nothing in it.
                    val app = pressedApp ?: return
                    dragStarted = true
                    dragState.app = app
                }
                dragState.x = event.x
                dragState.y = event.y
            }
            MotionEvent.ACTION_UP -> {
                val dropped = dragStarted && dragState.app != null && isOutsideWindow(event)
                if (dropped) pinToDesktop(dragState.app!!)
                resetDrag()
                // The pointer left the drawer, so the drawer gets out of the way.
                if (dropped) dispatchDismiss()
            }
            MotionEvent.ACTION_CANCEL -> resetDrag()
        }
    }

    /** Whether the pointer is off the drawer, and therefore over the desktop. */
    private fun isOutsideWindow(event: MotionEvent): Boolean =
        event.x < 0f || event.y < 0f || event.x > width || event.y > height

    /**
     * Hands the app to the launcher.
     *
     * No drop point: the launcher puts the icon on the first free cell of the
     * current page, so the pointer's position is not sent -- a parameter nobody
     * reads is a lie about what the protocol does.
     */
    private fun pinToDesktop(app: AppData) {
        Log.i(TAG, "putting $app on the desktop")
        onPinToDesktop?.invoke(app)
    }

    private fun resetDrag() {
        dragArmed = false
        dragStarted = false
        pressedApp = null
        dragState.app = null
    }

    /**
     * Whether the drawer's window holds the input focus right now.
     *
     * The search field asks for the focus when the drawer opens, but a window that has not
     * been given the focus yet refuses the request, so the caret never lands in the field.
     * The window is given the focus a frame or two after it is attached, so the request is
     * made again from here, when the focus is really there.
     */
    var windowHasFocus: Boolean by mutableStateOf(false)

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        windowHasFocus = hasWindowFocus
    }

    /** True while the drawer is playing its exit animation and the window must stay attached. */
    var animatingOut: Boolean by mutableStateOf(false)

    @Composable
    override fun Content() {
        // State, not an ambient read: pushed fresh on every open (see darkTheme), so the
        // log below always matches the system theme instead of the first-open one.
        Log.d(TAG, "drawer composition dark=$darkTheme")
        // The tiles report their press through the drag state, so it has to be in
        // the tree: it is the one thing the View and the tiles share.
        dragState.onAppPressed = { pressedApp = it }
        dragState.onPinToDesktop = { app -> onPinToDesktop?.invoke(app) }
        AopcMaterialTheme(darkTheme = darkTheme) {
            CompositionLocalProvider(LocalDesktopDrag provides dragState) {
                StartMenuPanel(
                    apps = apps,
                    appsLoaded = appsLoaded,
                    showToken = showToken,
                    dismissToken = dismissToken,
                    iconScale = iconScale,
                    windowHasFocus = windowHasFocus,
                    onExitFinished = { onExitFinished?.invoke() },
                    onAppClick = ::launchApp,
                    onDismiss = ::dispatchDismiss,
                    onPinToggle = { app -> onPinToggle?.invoke(app) },
                    isPinned = { app -> isPinnedApp?.invoke(app) == true },
                    onSettingsClick = { onSettingsClick?.invoke() },
                    onLockRequest = { onLockRequest?.invoke() },
                )
            }
        }
    }

    fun setData(apps: List<AppData?>?) {
        this.apps = apps.orEmpty().filterNotNull()
        // Only a non-empty result counts as "the loader answered" -- see appsLoaded.
        if (this.apps.isNotEmpty()) appsLoaded = true
    }

    fun setDispatchHandler(handler: Handler?) {
        dispatchHandler = handler
    }

    private fun launchApp(appData: AppData) {
        val componentName = appData.componentName ?: return
        val intent = Intent()
        intent.component = componentName
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
        // The desktop's one launch path: a game is started fullscreen and gets the whole
        // display, every other app lands in a window on the desktop.  See wm/AppLaunch.kt.
        // A refused launch leaves the drawer open, so the user can try again.
        if (!launchFromDesktop(context, intent, componentName.packageName)) return
        dispatchDismiss()
    }

    private fun dispatchDismiss() {
        val h = dispatchHandler
        if (h != null) {
            h.sendEmptyMessage(HandlerConstant.H_DISMISS_ALL_APPS_WINDOW)
        } else {
            Log.e(TAG, "Won't send dismiss event because of handler is null")
        }
    }

    companion object {
        private const val TAG = "AllAppsLayout"

        /** Matches the taskbar's default icon scale; TaskbarState overwrites this on every open. */
        const val DEFAULT_ICON_SCALE = 1.3f
    }
}

/** Night-mode bit of a [Configuration], shared by the open-time push and the live update. */
internal fun Configuration.isNight(): Boolean =
    uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

private fun Context.isNight(): Boolean = resources.configuration.isNight()

@Composable
@OptIn(ExperimentalComposeUiApi::class)
private fun StartMenuPanel(
    apps: List<AppData>,
    appsLoaded: Boolean,
    showToken: Int,
    dismissToken: Int,
    iconScale: Float,
    windowHasFocus: Boolean,
    onExitFinished: () -> Unit,
    onAppClick: (AppData) -> Unit,
    onDismiss: () -> Unit,
    onPinToggle: (AppData) -> Unit,
    isPinned: (AppData) -> Boolean,
    onSettingsClick: () -> Unit,
    onLockRequest: () -> Unit,
) {
    // remember(showToken) so every open starts hidden again and re-runs the enter transition,
    // rather than only the first time this composition is ever created.
    var visible by remember(showToken) { mutableStateOf(false) }
    LaunchedEffect(showToken) { visible = true }
    // dismissToken is NOT reset when the drawer closes: AllAppsWindow keeps the view tree and
    // only detaches the window. So the next open builds a FRESH composition (AbstractComposeView
    // disposes on detach) whose dismissToken is already > 0. Keying only on the token therefore
    // replayed the dismiss on that first composition and forced visible=false again, which is why
    // the drawer came up as a blank background on every open after the first -- and only when the
    // window had actually been detached, which is what made it look intermittent (a press during
    // the exit cancels it and the surviving composition never replays).
    // Snapshot the token this composition started at and only react to a dismiss that happens
    // while it is alive, so a real dismiss still animates out but a reopen cannot replay one.
    val dismissTokenAtEntry = remember { dismissToken }
    LaunchedEffect(dismissToken) { if (dismissToken != dismissTokenAtEntry) visible = false }
    // The drawer moves as ONE solid piece: it rises from behind the dock and goes back down
    // into it, by its own height. The window's bottom edge is welded to the dock (see
    // AllAppsWindow.weldY), so a full-height slide is what puts the card behind the dock line.
    //
    // There is deliberately no fade and no scale. A fade dims the card's flat background
    // without moving it, so the last ~200ms of a close was a translucent grey rectangle
    // hovering over the wallpaper after the icons had gone -- the "shadow that does not
    // follow the animation" -- and a 0.96 scale only shifted the edges a few pixels while
    // that rectangle was still there.
    AnimatedVisibility(
        visible = visible,
        enter =
            slideInVertically(
                animationSpec =
                    MaterialTheme.motionScheme.defaultSpatialSpec(),
                initialOffsetY = { it },
            ),
        exit =
            slideOutVertically(
                animationSpec =
                    MaterialTheme.motionScheme.fastSpatialSpec(),
                targetOffsetY = { it },
            ),
    ) {
        StartMenuContent(
            apps = apps,
            appsLoaded = appsLoaded,
            iconScale = iconScale,
            showToken = showToken,
            windowHasFocus = windowHasFocus,
            onAppClick = onAppClick,
            onDismiss = onDismiss,
            onPinToggle = onPinToggle,
            isPinned = isPinned,
            onSettingsClick = onSettingsClick,
            onLockRequest = onLockRequest,
        )
        // Fires when the content is disposed, which AnimatedVisibility does only AFTER the exit
        // transition finishes -- the signal AllAppsWindow waits for before dropping the window.
        DisposableEffect(Unit) {
            onDispose { onExitFinished() }
        }
    }
}

/**
 * The drawer itself: ONE column -- the search pill, the app grid and the bottom row.
 *
 * It used to be Material 3's **list-detail layout**: the grid on the left and a preview pane on
 * the right, half the drawer's width, showing the app under the pointer. The preview pane was
 * a second way to LOOK at an app and it took the room the grid needed: the columns of icons
 * sat in the left third of a window twice as wide as they needed. The pane is gone; the
 * drawer is the grid again, and the window is sized for it (R.dimen.all_apps_window_width).
 *
 * The selection survives as the tile's own highlight: it follows the pointer, the keyboard
 * focus and the long press, and it is still NOT the click -- a click on a tile launches the app
 * exactly as before. The pin, app-info and uninstall actions stay in the tile's own menu, so
 * nothing is lost with the pane.
 */
@Composable
@OptIn(ExperimentalComposeUiApi::class)
private fun StartMenuContent(
    apps: List<AppData>,
    appsLoaded: Boolean,
    iconScale: Float,
    showToken: Int,
    windowHasFocus: Boolean,
    onAppClick: (AppData) -> Unit,
    onDismiss: () -> Unit,
    onPinToggle: (AppData) -> Unit,
    isPinned: (AppData) -> Boolean,
    onSettingsClick: () -> Unit,
    onLockRequest: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var query by remember { mutableStateOf("") }
    val trimmedQuery = query.trim()
    val filtered =
        remember(apps, trimmedQuery) {
            if (trimmedQuery.isEmpty()) apps
            else apps.filter { (it.name ?: "").contains(trimmedQuery, ignoreCase = true) }
        }
    // The highlighted tile, by the grid's own key: the key is what identifies an app exactly,
    // so the highlight survives a refresh of the app list.
    var selectedKey by remember { mutableStateOf<String?>(null) }
    val focusRequester = remember { FocusRequester() }
    // Whether the search field really holds the focus. The drawer asks for it, and the window
    // may not be focusable yet when it asks -- so this is what the retry below waits for.
    var searchFocused by remember { mutableStateOf(false) }
    val keyboardController = LocalSoftwareKeyboardController.current
    // The search box takes the caret as the drawer opens.
    //
    // The request is made when the composition is built AND again when the window is given
    // the focus, because those are two different moments: a plugin-owned overlay window is
    // given the focus a frame or two after it is attached, and a focus request made before
    // that is refused -- which is why the drawer used to open with the caret nowhere. The
    // retry inside covers the window that takes its focus late, and the key on
    // windowHasFocus brings the request back when the focus really arrives.
    LaunchedEffect(showToken, windowHasFocus) {
        repeat(6) {
            try {
                focusRequester.requestFocus()
            } catch (_: Throwable) {}
            if (searchFocused) return@LaunchedEffect
            delay(100)
        }
    }
    // The drawer's own size in pixels, for the drag ghost: it has to be clamped to
    // the window, because a window cannot draw outside itself.
    var drawerSize by remember { mutableStateOf(IntSize.Zero) }
    Box(modifier = Modifier.fillMaxSize().onSizeChanged { drawerSize = it }) {
    Column(
        // 20dp outer padding, the same rhythm ActionCenterLayout uses. The drawer and the
        // notification panel sit side by side on this desktop; when they used different
        // spacing the drawer read as the looser, emptier of the two.
        modifier = Modifier.fillMaxSize().background(colors.surfaceContainer).padding(20.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            // The two 16dp section gaps of the old single-column drawer. The drawer's total
            // height is unchanged, so R.dimen.all_apps_chrome_height still describes it exactly.
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            SearchPill(
                query = query,
                onQueryChange = { query = it },
                focusRequester = focusRequester,
                onFocusGained = { keyboardController?.hide() },
                onFocusedChange = { searchFocused = it },
            )
            AppsGrid(
                apps = filtered,
                appsLoaded = appsLoaded,
                iconScale = iconScale,
                selectedKey = selectedKey,
                onSelect = { selectedKey = it },
                onAppClick = onAppClick,
                isPinned = isPinned,
                onPinToggle = onPinToggle,
            )
            UserRail(
                onSettingsClick = onSettingsClick,
                onLock = {
                    Log.i("AllAppsLayout", "User rail: lock")
                    // First, so the shell can take the taskbar down
                    // before the drawer closes and hands the screen back to the app behind it.
                    onLockRequest()
                    onDismiss()
                    lockNow()
                },
                onPower = {
                    Log.i("AllAppsLayout", "User rail: power")
                    onDismiss()
                    showPowerMenu()
                },
            )
        }
    }
        // THE GHOST: the icon the pointer is carrying out of the drawer.
        //
        // It is drawn inside the drawer window, so it stops at the window's edge
        // when the pointer goes past it -- the window cannot paint outside itself,
        // and the pointer is on the desktop by then.
        val drag = LocalDesktopDrag.current
        val ghost = drag.app
        if (ghost != null) {
            val ghostPx = with(LocalDensity.current) { DRAG_GHOST_SIZE.toPx() }
            val x = drag.x.coerceIn(0f, (drawerSize.width - ghostPx).coerceAtLeast(0f))
            val y = drag.y.coerceIn(0f, (drawerSize.height - ghostPx).coerceAtLeast(0f))
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = colors.surfaceContainerHighest,
                modifier =
                    Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }
                        .size(DRAG_GHOST_SIZE),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    AppIcon(ghost.icon, ghost.name ?: "", DRAG_GHOST_ICON_SIZE)
                }
            }
        }
    }
}

/**
 * Lock the device -- the "lock" action.
 *
 * This is `IWindowManager.lockNow`, the same binder call SystemUI's own
 * `accessibility/SystemActions.java` makes. It raises the keyguard and leaves the display on, so
 * the user sees the lock screen instead of a blank panel; `PowerManager.goToSleep` (the old
 * behaviour) blanked it and woke straight back to the launcher.
 *
 * Not an injected `KEYCODE_SLEEP`: our `pc-x86_64-keyboard-shortcuts.patch` rewrites that branch
 * to `powerLongPress()` because ThinkPads report the power button as SLEEP.
 *
 * Requires `DEVICE_POWER`, which SystemUI holds
 * (`frameworks/base/packages/SystemUI/AndroidManifest.xml`). It is a one-way binder call, so it
 * returns immediately and cannot block the drawer's close animation.
 */
private fun lockNow() {
    try {
        WindowManagerGlobal.getWindowManagerService()?.lockNow(null)
    } catch (e: SecurityException) {
        Log.w("AllAppsLayout", "lockNow denied", e)
    } catch (e: Exception) {
        Log.w("AllAppsLayout", "lockNow failed", e)
    }
}

/**
 * The stock power menu (power off / restart / recovery) via `IWindowManager.showGlobalActions()`.
 *
 * This is the same binder call SystemUI's own `accessibility/SystemActions.java:538` makes. It
 * requires `INTERNAL_SYSTEM_WINDOW`, which SystemUI holds
 * (`frameworks/base/packages/SystemUI/AndroidManifest.xml:120`). Deliberately NOT a power-key
 * long-press: on this device that resolves to a clean shutdown, while this binder call bypasses
 * `power_button_long_press` entirely.
 */
private fun showPowerMenu() {
    try {
        WindowManagerGlobal.getWindowManagerService()?.showGlobalActions()
    } catch (e: SecurityException) {
        Log.w("AllAppsLayout", "showGlobalActions denied", e)
    } catch (e: Exception) {
        Log.w("AllAppsLayout", "showGlobalActions failed", e)
    }
}

/**
 * The search field: Material 3's text field, in the drawer's pill shape.
 *
 * The height stays at 52dp, which is what `R.dimen.all_apps_chrome_height` is built around: the
 * drawer's window height is that chrome plus the grid, so a taller field would push the bottom
 * row out of the window instead of the window growing with it.
 */
@Composable
@OptIn(ExperimentalComposeUiApi::class)
private fun SearchPill(
    query: String,
    onQueryChange: (String) -> Unit,
    focusRequester: FocusRequester,
    onFocusGained: () -> Unit,
    onFocusedChange: (Boolean) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier =
            Modifier.fillMaxWidth()
                .height(52.dp)
                .focusRequester(focusRequester)
                // Boringdroid assumes a HW keyboard; on a touch-only emulator Compose's default
                // `SHOW_SOFT_INPUT_BY_INSETS_API` fires on every focus gain and the IME occludes the
                // app grid. Suppress it so the panel is immediately usable — typing on a HW keyboard
                // still routes via the focused field.
                .onFocusChanged {
                    // The gained focus hides the IME (this is a desktop shell with a HW
                    // keyboard) and reports the state, so the opener can tell that the
                    // caret really landed here.
                    if (it.isFocused) onFocusGained()
                    onFocusedChange(it.isFocused)
                }
                .semantics {
                    testTagsAsResourceId = true
                    testTag = ID + "search_field_input"
                },
        placeholder = {
            Text(
                text = "Search apps, files, settings",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
        },
        leadingIcon = {
            Icon(
                painter = painterResource(R.drawable.ic_search),
                contentDescription = stringResource(R.string.all_apps_search_description),
                tint = colors.onSurfaceVariant,
                modifier = Modifier.size(24.dp),
            )
        },
        trailingIcon = {
            if (query.isNotEmpty()) {
                Box(
                    modifier =
                        Modifier.size(48.dp)
                            .clickable { onQueryChange("") }
                            .semantics {
                                testTagsAsResourceId = true
                                testTag = ID + "search_field_clear"
                            },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_clear),
                        contentDescription = stringResource(R.string.all_apps_clear_search_description),
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        },
        singleLine = true,
        shape = AopcShape.pill,
        textStyle = MaterialTheme.typography.bodyMedium,
        colors =
            TextFieldDefaults.colors(
                focusedContainerColor = colors.surfaceContainerHigh,
                unfocusedContainerColor = colors.surfaceContainerHigh,
                disabledContainerColor = colors.surfaceContainerHigh,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent,
            ),
    )
}



/**
 * Report the pointer going down on this tile, without consuming the press.
 *
 * The drag onto the desktop is handled by the View -- it is the only thing that
 * still sees the pointer once it leaves the window -- and the View has to know
 * WHICH app the drag started on. The tile is the only place that knows.
 *
 * The press is watched in the INITIAL pass and nothing is consumed: the clickable
 * below has to see it, or a plain click would stop launching the app. A right-click
 * is consumed by [onSecondaryClick] before this runs, so it does not count as a
 * press on the tile.
 */
@Composable
private fun Modifier.onTilePress(onPress: () -> Unit): Modifier {
    // rememberUpdatedState, not a pointerInput key: the key would restart the gesture
    // on every recomposition and drop a press that lands mid-restart.
    val currentOnPress by rememberUpdatedState(onPress)
    return this.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type == PointerEventType.Press) {
                    event.changes.forEach { change ->
                        if (change.changedToDown()) currentOnPress()
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyHint(text: String) {
    Box(
        modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * The single app grid: every app in one scrollable list, [allAppsGridColumns] wide and exactly
 * [allAppsVisibleRows] rows tall. Overflow scrolls -- the column count never grows past
 * [allAppsGridColumns], so a large app count adds rows rather than columns.
 *
 * [appsLoaded] is false only until the loader has answered at least once, so an empty [apps] means
 * "still loading" during that one window and "search matched nothing" (or "no apps at all")
 * afterwards. See `AllAppsLayout.appsLoaded`.
 *
 * The grid is also the keyboard's half of the drawer: the arrow keys walk it, and the tile they
 * land on is the selected one.
 */
@Composable
@OptIn(ExperimentalComposeUiApi::class, ExperimentalMaterial3ExpressiveApi::class)
private fun AppsGrid(
    apps: List<AppData>,
    appsLoaded: Boolean,
    iconScale: Float,
    selectedKey: String?,
    onSelect: (String) -> Unit,
    onAppClick: (AppData) -> Unit,
    isPinned: (AppData) -> Boolean,
    onPinToggle: (AppData) -> Unit,
) {
    // Row height tracks the icon scale, so growing the icons cannot clip a row. The drawer
    // window height is derived from the same helper (AllAppsWindow), which keeps the visible
    // row count at all_apps_visible_rows instead of silently dropping to whatever fits.
    // Computed before the empty branch so the indicator occupies the grid's exact footprint.
    val rowHeight =
        with(LocalDensity.current) {
            allAppsRowHeightPx(LocalContext.current.resources, iconScale).toDp()
        }
    if (apps.isEmpty()) {
        if (appsLoaded) {
            EmptyHint(text = "No apps found")
        } else {
            // First open: the loader is still querying LauncherApps, so for a few seconds there
            // is nothing to draw. Deliberately NOT "a load is in flight" -- refreshApps() keeps the
            // existing list on screen and a spinner there would replace a readable grid with a
            // blank one.
            Box(
                modifier = Modifier.fillMaxWidth().height(rowHeight * allAppsVisibleRows),
                contentAlignment = Alignment.Center,
            ) {
                LoadingIndicator()
            }
        }
        return
    }
    // One collector for the whole grid: per-tile collectors would re-subscribe per row.
    val notifiedPackages = notifiedPackages()
    val columns = allAppsGridColumns
    // The cursor. ONE index for the three things that move it: the pointer (the tile under
    // the mouse), the keyboard focus (the arrow keys) and the long press. Whichever of them
    // moved it last, the tile it points at is the selected one and the detail pane is about.
    var focusIndex by remember { mutableStateOf(-1) }
    val selectAt: (Int) -> Unit = { i ->
        focusIndex = i
        onSelect(tileKey(apps[i]))
    }
    // One focus requester per tile, so an arrow key can move the real focus and not only the
    // selection. A tile that is not on screen has no requester yet, and the move scrolls the
    // grid to it first.
    val requesters = remember { mutableMapOf<String, FocusRequester>() }
    val scope = rememberCoroutineScope()
    val gridState = rememberLazyGridState()
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        state = gridState,
        modifier =
            Modifier.fillMaxWidth()
                .height(rowHeight * allAppsVisibleRows)
                // The arrow keys are handled HERE, on the grid, and not by the focus system's
                // own traversal: that one walks the focus chain in one dimension, which in a
                // multi-column grid means "Down" lands on the next tile instead of the one
                // below. Consuming the event here keeps the default traversal out of it.
                .onKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                    val delta =
                        when (event.key) {
                            Key.DirectionLeft -> -1
                            Key.DirectionRight -> 1
                            Key.DirectionUp -> -columns
                            Key.DirectionDown -> columns
                            else -> return@onKeyEvent false
                        }
                    // With nothing selected the cursor starts at the first tile.
                    val from = if (focusIndex >= 0) focusIndex else 0
                    val next = (from + delta).coerceIn(0, apps.lastIndex)
                    selectAt(next)
                    // The focus moves with the selection. A tile that is on screen takes it
                    // right away -- and a focused tile scrolls itself into view -- and a tile
                    // that is not on screen is scrolled into view first.
                    val key = tileKey(apps[next])
                    val requester = requesters[key]
                    if (requester != null) {
                        requester.requestFocus()
                    } else {
                        scope.launch {
                            gridState.animateScrollToItem(next)
                            requesters[key]?.requestFocus()
                        }
                    }
                    true
                },
    ) {
        itemsIndexed(apps, key = { _, app -> tileKey(app) }) { index, app ->
            val key = tileKey(app)
            val requester = remember(key) { FocusRequester() }
            // The requester is registered while the tile is on screen and dropped when it
            // scrolls away, so an arrow key only ever asks for the focus of a tile that is
            // really there.
            DisposableEffect(requester) {
                requesters[key] = requester
                // Only drop the entry if it is still ours: a list that changed can dispose the
                // old tile after the new one registered itself under the same key.
                onDispose { if (requesters[key] === requester) requesters.remove(key) }
            }
            AppTile(
                appData = app,
                focusRequester = requester,
                iconScale = iconScale,
                selected = key == selectedKey,
                onFocused = { selectAt(index) },
                onSelect = { selectAt(index) },
                onClick = { onAppClick(app) },
                isPinned = isPinned(app),
                onPinToggle = { onPinToggle(app) },
                hasNotification = app.packageName in notifiedPackages,
            )
        }
    }
}

/**
 * The grid's per-item key.
 *
 * The rule itself lives in [AppGridKey]: it is the kind of rule that has to be checked
 * rather than read, because getting it wrong kills SystemUI and every later drawer open
 * with it.
 */
private fun tileKey(app: AppData): String =
    AppGridKey.of(
        app.componentName?.flattenToShortString(),
        app.packageName.orEmpty(),
        app.name ?: "",
    )

/**
 * One tile of the grid: the app's icon, its name, and the three states a tile can be in.
 *
 * A tile is a Material 3 surface (a card) with the icon box on top of the label. It is
 * SELECTED when the pointer is on it, when it has the keyboard focus or when it was long
 * pressed -- and being selected does not change what a click does: the click still launches
 * the app, and the long press still opens the context menu.
 */
@Composable
@OptIn(ExperimentalComposeUiApi::class)
private fun AppTile(
    appData: AppData,
    focusRequester: FocusRequester,
    iconScale: Float,
    selected: Boolean,
    onFocused: () -> Unit,
    onSelect: () -> Unit,
    onClick: () -> Unit,
    isPinned: Boolean,
    onPinToggle: () -> Unit,
    hasNotification: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val label = appData.name ?: ""
    val context = LocalContext.current
    var menuOpen by remember { mutableStateOf(false) }
    // The drag onto the desktop: the tile reports its press here and asks for the
    // pin from here. See LocalDesktopDrag.
    val drag = LocalDesktopDrag.current
    // The pointer is one of the three things that select a tile. Hover is its own interaction
    // source, so the tile's press and hover states never mix.
    val hoverSource = remember { MutableInteractionSource() }
    val hovered by hoverSource.collectIsHoveredAsState()
    LaunchedEffect(hovered) { if (hovered) onSelect() }
    // Same multiplier the taskbar uses. Base sizes come from dimens so the drawer, its window
    // height and the taskbar cannot drift apart; only the icon box scales, the label and padding
    // around it stay put so a bigger icon grows the tile rather than the space between tiles.
    val iconBoxDp = allAppsIconSize * iconScale
    val iconGlyphDp = allAppsIconGlyphSize * iconScale
    Box {
        Surface(
            // The card's own shape is Material's, so the tile and the icon inside it read as one
            // family.
            shape = MaterialTheme.shapes.large,
            // The tile's own backdrop, and it is mostly nothing.
            //
            // Every tile wore the step above the drawer's surface, so the grid read as a wall
            // of boxes -- in the light theme especially, where that step is only just visible
            // but every tile has it. So the tile takes the step only under the pointer, and
            // the secondary container only when it is the selected one: Material's own way of
            // saying "this one is the current one", and the only thing the selection changes on
            // screen. At rest the tile is the drawer again, and the icon box inside it is what
            // gives the grid its structure.
            color =
                when {
                    hovered -> colors.surfaceContainerHigh
                    selected -> colors.secondaryContainer
                    else -> Color.Transparent
                },
            contentColor =
                when {
                    selected && !hovered -> colors.onSecondaryContainer
                    else -> colors.onSurface
                },
        ) {
            Column(
                modifier =
                    Modifier.fillMaxWidth()
                        .clip(MaterialTheme.shapes.large)
                        .hoverable(hoverSource)
                        // Right-click opens the same menu as the long press. It sits before the
                        // clickable so it consumes the press first: the clickable would otherwise
                        // turn the same right-click into a launch of the app behind the menu.
                        .onSecondaryClick { menuOpen = true }
                        // Reports the press to the View, which owns the drag. It does
                        // not consume anything, so the click below still launches.
                        .onTilePress { drag.onAppPressed(appData) }
                        // The focus requester and the focus observer both sit before the clickable,
                        // because that is where the clickable's focus target is: a focus requester
                        // asks for the focus of the first focus target that FOLLOWS it.
                        .focusRequester(focusRequester)
                        .onFocusChanged { if (it.isFocused) onFocused() }
                        .combinedClickable(
                            onClick = onClick,
                            onLongClick = {
                                // A long press selects the app too: it is the one gesture that
                                // clearly means "this one".
                                onSelect()
                                menuOpen = true
                            },
                        )
                        .padding(vertical = 8.dp, horizontal = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = colors.surfaceContainerHighest,
                    modifier =
                        Modifier.size(iconBoxDp.dp)
                            .semantics {
                                testTagsAsResourceId = true
                                // Per-package testTag so instrumentation tests can target a
                                // specific app's icon in the AllApps grid. Mirrors the
                                // `iv_task_info_icon__<pkg>` pattern from Taskbar.kt — the double
                                // underscore acts as a delimiter that can't legally appear
                                // inside a package name.
                                testTag = ID + "allapps_icon__" + (appData.packageName ?: "unknown")
                            },
                ) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        AppIcon(appData.icon, contentDescription = label, sizeDp = iconGlyphDp.toInt())
                        // Unread dot, top-end of the icon. Driven by the live notification feed.
                        if (hasNotification) {
                            NotificationDot(modifier = Modifier.align(Alignment.TopEnd))
                        }
                    }
                }
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier =
                        Modifier.fillMaxWidth().semantics {
                            testTagsAsResourceId = true
                            testTag = ID + "app_info_name"
                            text = AnnotatedString(label)
                        },
                )
            }
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(
                text = { Text(if (isPinned) "Unpin from taskbar" else "Pin to taskbar") },
                onClick = {
                    menuOpen = false
                    onPinToggle()
                },
            )
            // The desktop is the launcher's own workspace, so this asks the launcher
            // to put the app there. The launcher uses the first free cell of the
            // current page.
            DropdownMenuItem(
                text = { Text(stringResource(R.string.all_apps_pin_to_desktop)) },
                onClick = {
                    menuOpen = false
                    drag.onPinToDesktop(appData)
                },
            )
            val pkg = appData.packageName
            if (!pkg.isNullOrBlank()) {
                val mouseHidden = context.isMouseHidden(pkg)
                DropdownMenuItem(
                    text = {
                        Text(
                            stringResource(
                                if (mouseHidden) R.string.mouse_show else R.string.mouse_hide
                            )
                        )
                    },
                    onClick = {
                        menuOpen = false
                        context.setMouseHidden(pkg, !mouseHidden)
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.taskbar_app_info)) },
                    onClick = {
                        menuOpen = false
                        context.openAppInfo(pkg)
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.taskbar_uninstall)) },
                    onClick = {
                        menuOpen = false
                        context.uninstallApp(pkg)
                    },
                )
            }
        }
    }
}

/**
 * The bottom row: the settings, the lock and the power, on the right.
 *
 * The device name that used to sit on the left of this row is gone: it is the
 * user-settable global `device_name`, and on a spoofed build it is a full retail
 * product name ("Samsung Galaxy Tab S9 Ultra") that ran the width of the row and
 * pushed the buttons into a corner. The row is now the three buttons, on the right,
 * and the drawer's width belongs to the grid.
 */
@Composable
@OptIn(ExperimentalComposeUiApi::class)
private fun UserRail(
    onSettingsClick: () -> Unit,
    onLock: () -> Unit,
    onPower: () -> Unit,
) {
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .padding(top = 12.dp)
                .semantics {
                    testTagsAsResourceId = true
                    testTag = ID + "start_menu_user_rail"
                },
        verticalAlignment = Alignment.CenterVertically,
        // End, so the buttons sit on the right where the old row's button group was.
        horizontalArrangement = Arrangement.End,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            UserRailButton(
                iconRes = R.drawable.ic_settings,
                contentDescription = stringResource(R.string.all_apps_settings_description),
                testTagId = "start_menu_settings",
                // NOT tonal: the filled tonal button wore a permanent lavender disc, which
                // read as "this one is selected" for a button that is only ever a button.
                // All three are plain icon buttons now, so none of them looks picked.
                tonal = false,
                onClick = onSettingsClick,
            )
            UserRailButton(
                iconRes = R.drawable.ic_lock,
                contentDescription = stringResource(R.string.all_apps_lock_description),
                testTagId = "start_menu_lock",
                tonal = false,
                onClick = onLock,
            )
            UserRailButton(
                iconRes = R.drawable.ic_lock_power_off,
                contentDescription = stringResource(R.string.all_apps_power_description),
                testTagId = "start_menu_power",
                tonal = false,
                onClick = onPower,
            )
        }
    }
}

/**
 * One button of the bottom row.
 *
 * The size is fixed at 48dp: the drawer's chrome height is built around this row, and
 * Material's icon buttons are not all the same size.
 */
@Composable
@OptIn(ExperimentalComposeUiApi::class)
private fun UserRailButton(
    @DrawableRes iconRes: Int,
    contentDescription: String,
    testTagId: String,
    tonal: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val tagModifier =
        Modifier.size(48.dp).semantics {
            testTagsAsResourceId = true
            testTag = ID + testTagId
        }
    if (tonal) {
        FilledTonalIconButton(onClick = onClick, modifier = tagModifier) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = contentDescription,
                tint = colors.onSecondaryContainer,
                modifier = Modifier.size(24.dp),
            )
        }
    } else {
        IconButton(onClick = onClick, modifier = tagModifier) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = contentDescription,
                tint = colors.onSurface,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

@Composable
private fun AppIcon(drawable: Drawable?, contentDescription: String, sizeDp: Int = 30) {
    val density = LocalDensity.current
    if (drawable == null) {
        Icon(
            painter = painterResource(R.drawable.ic_apps),
            contentDescription = contentDescription,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(sizeDp.dp),
        )
        return
    }
    val px = with(density) { sizeDp.dp.toPx().toInt().coerceAtLeast(1) }
    // Drawing a Drawable mutates it: the bounds are set on the instance and the drawable
    // is drawn into the bitmap, so a tile that drew the shared instance resized the
    // drawable the next tile was about to draw. Each call site gets its own copy; a
    // drawable with no constant state falls back to the shared one, which is what the
    // code did before.
    val own = remember(drawable) { drawable.constantState?.newDrawable() ?: drawable }
    // The bitmap is remembered on (own, px): without it every recomposition allocated a
    // fresh ARGB_8888 bitmap and left the old one to the collector.
    val bitmap =
        remember(own, px) {
            try {
                val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                own.setBounds(0, 0, px, px)
                own.draw(canvas)
                bmp
            } catch (t: Throwable) {
                null
            }
        }
    if (bitmap != null) {
        // Rounded rectangle, not a circle: the tile box behind it is already a 16dp
        // rounded rect, and full circles read as foreign next to it. Deliberately NOT
        // the taskbar's TaskIcon circle mask -- the dock keeps its circles, the drawer
        // uses MaterialTheme.shapes.medium so icon and tile read as one family. Inscribed at sizeDp.
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = contentDescription,
            modifier = Modifier.size(sizeDp.dp).clip(MaterialTheme.shapes.medium),
        )
    } else {
        Icon(
            painter = painterResource(R.drawable.ic_apps),
            contentDescription = contentDescription,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(sizeDp.dp),
        )
    }
}
