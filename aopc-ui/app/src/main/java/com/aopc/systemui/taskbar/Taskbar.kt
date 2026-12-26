package com.aopc.systemui.taskbar

import android.app.WindowConfiguration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDown
import kotlin.math.roundToInt
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.TooltipState
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.aopc.systemui.actioncenter.NotificationFeed
import com.aopc.systemui.NotificationDot
import com.aopc.systemui.WindowCountBadge
import com.aopc.systemui.notifiedPackages
import com.aopc.systemui.onSecondaryClick
import com.aopc.systemui.R
import com.aopc.systemui.isMouseHidden
import com.aopc.systemui.openAppInfo
import com.aopc.systemui.setMouseHidden
import com.aopc.systemui.uninstallApp
import com.aopc.systemui.theme.AopcMaterialTheme
import com.aopc.systemui.wm.SnapPosition

/**
 * Compose's `testTagsAsResourceId=true` writes the raw testTag string into
 * `AccessibilityNodeInfo.setViewIdResourceName`. UiAutomator's `By.res(pkg, id)` matches the exact
 * string `pkg:id/id`, so prefixing every testTag with this constant is what keeps the existing
 * `By.res(PLUGIN_PKG, "…")` test surface working against the Compose taskbar.
 */
private const val ID = "com.android.systemui:id/"

/**
 * The charge at which the tray switches from the full battery glyph to the empty one.
 *
 * AOSP's own low-battery warning threshold (`config_lowBatteryWarningLevel`), so the tray and the
 * system dialog agree on when a battery counts as low.
 */
private const val LOW_BATTERY_PERCENT = 15

/**
 * The gap between two icons in the running-app rail.
 *
 * The rail is a [androidx.compose.foundation.lazy.LazyRow], and a lazy row is as wide as the
 * space it is given -- it does not measure itself to its content. The group around it is
 * centred with weighted spacers, so a greedy rail takes the whole bar, leaves the spacers
 * nothing, and the group stops being centred. The rail is therefore given the width its
 * icons need, and the width is computed from this spacing.
 */
private val RAIL_ITEM_SPACING = 4.dp

/**
 * How big an app icon is drawn, in dp, before the user's icon scale.
 *
 * The slot is `start_button_size` (56dp) and the icon used to be 34dp inside a 42dp chip, so
 * the chip, not the icon, was what the eye measured. The chip is gone; the icon is drawn at
 * 44dp, which fills the slot without touching the badge in the corner or the bar underneath.
 */
private const val ICON_SIZE_DP = 44f

/**
 * The padding the rail keeps at each end of its content, for the same reason as
 * [RAIL_ITEM_SPACING]: the rail's width is computed, not measured.
 */
private val RAIL_CONTENT_PADDING = 4.dp

/**
 * How long the pointer must rest on a rail icon before the window preview appears.
 *
 * Long enough that the card is not in the way of the icon the user was reaching for,
 * short enough that it feels like the pointer caused it.
 */
private const val PREVIEW_OPEN_DELAY_MS = 400L

/**
 * How long the preview survives the pointer leaving the icon.
 *
 * The pointer has to cross the gap between the icon and the card, and a card that was
 * taken down the instant the icon lost the hover could never be used.
 */
private const val PREVIEW_CLOSE_DELAY_MS = 250L

/**
 * Reads a dimension resource as [Dp].
 *
 * The taskbar's horizontal geometry is shared with [com.aopc.systemui.AllAppsWindow], which
 * positions the app drawer over the Start button. Sharing it through resources rather than
 * literals means changing the padding moves both together.
 */
@Composable
internal fun dimen(id: Int) = with(LocalDensity.current) {
    LocalContext.current.resources.getDimension(id).toDp()
}

/**
 * Callbacks the [Taskbar] composable needs from the hosting plugin. Hoisted out of the composable
 * so it doesn't directly touch Android service APIs — keeps recomposition hermetic and makes the
 * preview/testing path cheap.
 */
data class TaskbarCallbacks(
    val onStartClick: () -> Unit,
    val onBellClick: () -> Unit,
    /** Opens the Action Center, where the volume slider lives. */
    val onVolumeClick: () -> Unit,
    /** The network readout: shows the active transport; opens the Action Center to reach Wi-Fi. */
    val onNetworkClick: () -> Unit,
    val onClockClick: () -> Unit,
    /** The nav cluster's Recents button: opens Launcher3's recents. */
    val onOverviewClick: () -> Unit,
    /** The nav cluster's Back button. */
    val onBackClick: () -> Unit,
    /** The nav cluster's Home button. */
    val onHomeClick: () -> Unit,
    /** Opens the battery detail panel. */
    val onBatteryClick: () -> Unit,
    val onTaskClick: (BdTaskInfo) -> Unit,
    val onTaskClose: (BdTaskInfo) -> Unit,
    val onTaskMinimize: (BdTaskInfo) -> Unit,
    val onTaskMaximize: (BdTaskInfo) -> Unit,
    /** Snap the window to a half or a quarter of the display. */
    val onTaskSnap: (BdTaskInfo, SnapPosition) -> Unit,
)

/**
 * Root taskbar composable. Renders the three-column StartCluster | AppRail | Tray onto a
 * surface-container pill pinned to the bottom of the display by
 * [com.aopc.systemui.TaskbarWindow].
 */
@Composable
@OptIn(ExperimentalComposeUiApi::class, ExperimentalMaterial3ExpressiveApi::class)
fun Taskbar(state: TaskbarState, callbacks: TaskbarCallbacks) {
    AopcMaterialTheme {
        val colors = MaterialTheme.colorScheme
        // Icon factor: icons render at 56*I absolute dp while the bar renders at E.
        // I<=S shrinks icons inside the bar; I>S grows E with them (E=max(S,I) in
        // state), so k<=1 always and icons never overflow the fixed 68dp pill.
        // E>=0.8 always (flows clamp on write), so no div0 guard needed.
        val e by state.densityScale.collectAsState()
        val iconSetting by state.iconScale.collectAsState()
        val k = iconSetting / e
        Box(
            modifier =
                Modifier.fillMaxSize().semantics {
                    testTagsAsResourceId = true
                    testTag = ID + "taskbar_root"
                },
            contentAlignment = Alignment.Center,
        ) {
            // The dock itself: Material 3's own surface, shape and elevation.
            Surface(
                modifier =
                    Modifier.fillMaxWidth()
                        .padding(
                            horizontal = dimen(R.dimen.taskbar_window_padding_horizontal),
                            vertical = 2.dp,
                        )
                        // The pill's height. It is the window's height (taskbar_window_height,
                        // 84dp) minus the 2dp of padding above and below it. The clock is what
                        // sets the floor: it is 56dp tall, so the pill needs 56 + 2x6dp of its
                        // own padding = 68dp to hold it without touching the edges -- and it
                        // needs more than that to not look cramped.
                        .height(80.dp)
                        // Report the as-laid-out pill height so floating panels sit
                        // exactly on top of it instead of trusting the dimen.
                        .onSizeChanged { state.reportContentHeight(it.height) }
                        // The row's own padding, inside the pill: the bar's content is
                        // inset from the shape, not the shape from the content.
                        .padding(
                            horizontal = dimen(R.dimen.taskbar_row_padding_horizontal),
                            vertical = 6.dp,
                        ),
                // Material's own shape scale. `largeIncreased` is a 20dp radius -- the
                // radius the app drawer rounds its top corners at as well
                // (taskbar_corner_radius), so the two keep speaking the same curve.
                shape = MaterialTheme.shapes.largeIncreased,
                // The glassy colour: the bar is drawn over whatever is behind it.
                color = colors.surfaceContainer.copy(alpha = 0.72f),
                // Material's own level hint. It does not tint this surface -- the
                // colour above is a custom one, and Material only tints the plain
                // `surface` role -- and there is no shadow: a shadow under a bar that
                // sits at the very bottom of the screen reads as the frame the border
                // was removed to avoid.
                tonalElevation = 2.dp,
                shadowElevation = 0.dp,
            ) {
                // The bar is one row now: the app drawer button at the left end, the tray
                // and the navigation cluster at the right end, and the app group in
                // between them.
                //
                // The group used to live in a row of its own that spanned the whole bar,
                // with the drawer and the tray in rows of their own on top of it. That
                // put the group under the drawer button when the centring preference was
                // off, because nothing kept the group out of the drawer's space.
                //
                // The two ends are measured, so that the app group can be centred on the
                // whole bar rather than on the space between the ends -- see the comment
                // on the block below.
                var startClusterWidth by remember { mutableStateOf(0) }
                var rightClusterWidth by remember { mutableStateOf(0) }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    // The app drawer is the first thing on the bar, at the left end, where a
                    // desktop puts it. Its left edge is the start of the bar's content, and the
                    // drawer window opens over it -- AllAppsWindow reads the same geometry
                    // from the dimens (taskbar_window_padding_horizontal +
                    // taskbar_row_padding_horizontal + start_button_size/2).
                    StartButton(
                        onStartClick = callbacks.onStartClick,
                        iconFactor = k,
                        modifier = Modifier.onSizeChanged { startClusterWidth = it.width },
                    )

                    // The app group: the pinned apps and the running-app rail, as ONE
                    // cluster, in the space between the drawer button and the tray.
                    //
                    // The cluster is placed by hand rather than by the block's own centring,
                    // because it has to be centred on the WHOLE bar -- see the comment
                    // inside the block.
                    BoxWithConstraints(
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        // One collector for rail + pins (see notifiedPackages()).
                        val notified = notifiedPackages()
                        val pinned by state.pinnedApps.collectAsState()
                        val tasks by state.tasks.collectAsState()
                        val pinnedPackages = pinned.map { it.packageName }.toSet()
                        // The rail shows one icon per app, so the width it needs is the
                        // number of running apps that are not pinned -- not the number of
                        // windows.
                        val railCount =
                            tasks.filterNot { it.packageName in pinnedPackages }
                                .map { it.packageName }
                                .distinct()
                                .size
                        // How wide the rail's icons are, so that the rail can be given the
                        // width its icons need instead of the whole middle of the bar.
                        val itemWidth = dimen(R.dimen.start_button_size) * k
                        val railContentWidth =
                            itemWidth * railCount +
                                RAIL_ITEM_SPACING * (railCount - 1).coerceAtLeast(0) +
                                RAIL_CONTENT_PADDING * 2
                        val density = LocalDensity.current
                        val blockWidthPx = with(density) { maxWidth.toPx() }
                        val itemWidthPx = with(density) { itemWidth.toPx() }
                        val gapPx = with(density) { RAIL_ITEM_SPACING.toPx() }
                        val pinsWidthPx =
                            itemWidthPx * pinned.size +
                                gapPx * (pinned.size - 1).coerceAtLeast(0)
                        val railContentWidthPx = with(density) { railContentWidth.toPx() }
                        // THE CLUSTER: the pinned apps and the rail are one group, with the
                        // rail right next to the pins, and the group centred on the bar.
                        //
                        // They used to be two groups: the pins were centred on their own and
                        // the rail was centred in the room that was left, so a running app
                        // floated far to the right of the pins with a gap between them, and
                        // the two groups did not line up at all. One group fixes both: the
                        // running app sits where the eye expects it, and pinning an app or
                        // opening one moves the group as a whole instead of moving one
                        // half of it.
                        val groupGapPx = gapPx
                        // How wide the rail may be at most: the bar minus the pins and the
                        // gap between the two halves of the cluster. A rail with more apps
                        // than fit scrolls inside that width.
                        val maxRailWidthPx =
                            (blockWidthPx - pinsWidthPx - groupGapPx).coerceAtLeast(0f)
                        val railWidthPx = minOf(railContentWidthPx, maxRailWidthPx)
                        val groupWidthPx = pinsWidthPx + groupGapPx + railWidthPx
                        // The bar's centre, in this block's coordinates: the block starts
                        // after the drawer button and ends before the tray, so its own centre
                        // is off by half the difference between the two ends.
                        //
                        // Not the centre of this block: the block is what is left of the bar
                        // between the drawer button and the tray, and those two ends are not
                        // the same width -- the tray is several times wider than the drawer
                        // button. Centring the group in the block therefore put the pinned
                        // apps well to the left of the middle of the bar, which is what
                        // "the pins sit between the drawer and the clock" looked like.
                        val barCentrePx =
                            blockWidthPx / 2f + (rightClusterWidth - startClusterWidth) / 2f
                        // The cluster is centred on the bar's centre, but it has to stay
                        // inside the block: the drawer button is on the left and the tray on
                        // the right, and the cluster may not run under either of them.
                        val groupLeftPx =
                            (barCentrePx - groupWidthPx / 2f)
                                .coerceIn(0f, (blockWidthPx - groupWidthPx).coerceAtLeast(0f))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(RAIL_ITEM_SPACING),
                            modifier = Modifier.offset(x = with(density) { groupLeftPx.toDp() }),
                        ) {
                            PinnedApps(state = state, notifiedPackages = notified, iconFactor = k,
                                onTaskClose = callbacks.onTaskClose,
                                onTaskMinimize = callbacks.onTaskMinimize,
                                onTaskMaximize = callbacks.onTaskMaximize,
                            )
                        }
                        AppRail(
                            state = state,
                            notifiedPackages = notified,
                            iconFactor = k,
                            modifier = Modifier
                                .width(with(density) { railWidthPx.toDp() })
                                .offset(
                                    x =
                                        with(density) {
                                            (groupLeftPx + pinsWidthPx + groupGapPx).toDp()
                                        }
                                ),
                            onTaskClick = callbacks.onTaskClick,
                            onTaskClose = callbacks.onTaskClose,
                            onTaskMinimize = callbacks.onTaskMinimize,
                            onTaskMaximize = callbacks.onTaskMaximize,
                            onTaskSnap = callbacks.onTaskSnap,
                        )
                    }

                    // Past the tray the bar stops being status and becomes navigation: one
                    // divider, then Back/Home/Recents always in the same place, so they are
                    // never mistaken for tray buttons and never move as tray items come and
                    // go.
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.onSizeChanged { rightClusterWidth = it.width },
                    ) {
                        Tray(
                            state = state,
                            iconFactor = k,
                            onBellClick = callbacks.onBellClick,
                            onVolumeClick = callbacks.onVolumeClick,
                            onNetworkClick = callbacks.onNetworkClick,
                            onClockClick = callbacks.onClockClick,
                            onBatteryClick = callbacks.onBatteryClick,
                        )
                        TrayDivider(iconFactor = k)
                        NavCluster(
                            iconFactor = k,
                            onBackClick = callbacks.onBackClick,
                            onHomeClick = callbacks.onHomeClick,
                            onOverviewClick = callbacks.onOverviewClick,
                        )
                    }
                }
            }
        }
    }
}

@Composable
@OptIn(ExperimentalComposeUiApi::class)
private fun StartButton(
    onStartClick: () -> Unit,
    iconFactor: Float = 1f,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    // The same interaction source for the ripple and the hover, so the two agree about
    // which icon the pointer is over.
    val interactionSource = remember { MutableInteractionSource() }
    // The 56dp box is the touch target. The button inside it is Material 3's own
    // filled icon button -- the badge behind the glyph, with the library's state layer
    // and ripple.
    Box(
        modifier = modifier.size((56 * iconFactor).dp),
        contentAlignment = Alignment.Center,
    ) {
        // The filled square used to be the whole 56dp button, which made the drawer a slab
        // next to the tray icons -- none of which has a background at all. It is now a
        // smaller badge behind the glyph. The button keeps the 56dp box: that is the touch
        // target.
        FilledIconButton(
            onClick = onStartClick,
            modifier =
                Modifier
                    // The badge scales with the dock's icon scale, like the glyph inside
                    // it did: Material's own icon button is a fixed 40dp, and a badge
                    // that stopped growing while the glyph grew read as a mistake.
                    .size((40 * iconFactor).dp)
                    .semantics {
                        testTagsAsResourceId = true
                        testTag = ID + "bt_all_apps"
                    },
            // The badge's own corners: the rounded square the dock has always worn, not
            // the library's circle.
            shape = RoundedCornerShape((10 * iconFactor).dp),
            colors =
                IconButtonDefaults.filledIconButtonColors(
                    containerColor = colors.primary,
                    contentColor = colors.onPrimary,
                ),
            interactionSource = interactionSource,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_apps),
                contentDescription = stringResource(R.string.taskbar_start_description),
                tint = colors.onPrimary,
                modifier = Modifier.size((24 * iconFactor).dp).taskbarHover(interactionSource),
            )
        }
    }
}

/**
 * Windows 11 style pinned entries, to the right of Start. Pinned apps always show; a running
 * app that is also pinned shows one icon rather than two entries.
 */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun PinnedApps(
    state: TaskbarState,
    notifiedPackages: Set<String>,
    iconFactor: Float = 1f,
    onTaskClose: (BdTaskInfo) -> Unit = {},
    onTaskMinimize: (BdTaskInfo) -> Unit = {},
    onTaskMaximize: (BdTaskInfo) -> Unit = {},
) {
    val pinned by state.pinnedApps.collectAsState()
    val tasks by state.tasks.collectAsState()
    val activeTaskId by state.activeTaskId.collectAsState()
    // How many windows each app has open. An app with one window shows nothing but the icon;
    // an app with several shows how many, because the icon alone does not say how many.
    val windowCounts = remember(tasks) { tasks.groupingBy { it.packageName }.eachCount() }
    // The drag travels one icon's width before the item swaps, so the threshold has to be
    // the width the icon is actually drawn at -- which is the dock's slot size, not a
    // literal: the slot is a resource so that the drawer can find the Start button.
    val itemPx =
        with(LocalDensity.current) { (dimen(R.dimen.start_button_size) * iconFactor).toPx() }
            .coerceAtLeast(1f)
    // Which pinned icon is under the finger, and how far it has been dragged since the last
    // swap. Long-press starts the drag so it does not fight the tap-to-launch gesture.
    var dragIndex by remember { mutableStateOf<Int?>(null) }
    var dragDx by remember { mutableStateOf(0f) }
    // The drag offset the icon is drawn at. While the finger is down it tracks the pointer
    // exactly (snap); when the icon is released it springs back to its slot instead of
    // snapping there, which is what a dragged thing should do.
    var settling by remember { mutableStateOf(false) }
    val drawnDx by
        animateFloatAsState(
            targetValue = if (settling) 0f else dragDx,
            animationSpec =
                if (settling) {
                    spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMedium)
                } else {
                    snap()
                },
            label = "pinnedDragSettle",
        )

    pinned.forEach { app ->
        // Which pinned icon is being dragged. The dragged item is identified by its
        // PACKAGE, not by its slot: the drag reorders the dock under the finger, so the
        // slot index is stale by the next frame, and a stale index is how a drag ends up
        // moving the wrong icon.
        val draggedPackage = dragIndex?.let { pinned.getOrNull(it)?.packageName }
        val dragging = draggedPackage != null && draggedPackage == app.packageName
        // The item is keyed on its package so that the node travels with the app when a
        // swap reorders the dock. Without the key the node stays with the SLOT, the
        // pointerInput key changes to the new occupant, Compose restarts the gesture
        // handler and the in-flight drag is cancelled after the first swap.
        key(app.packageName) {
            // A pinned app that is also running keeps its task actions: the rail
            // dedups it out, so this menu is its only dock Close. The window it acts on is
            // the one the user is looking at, not the app's first window in the rail.
            val liveTask =
                tasks.firstOrNull { it.id == activeTaskId && it.packageName == app.packageName }
                    ?: tasks.firstOrNull { it.packageName == app.packageName }
            val windowCount = windowCounts[app.packageName] ?: 0
            var pinMenuExpanded by remember(app.packageName) { mutableStateOf(false) }
            var pinIconBoundsPx by remember(app.packageName) { mutableStateOf<IntRect?>(null) }
            // The tooltip follows the pointer: the long press is the drag, so it cannot also
            // be what opens the tooltip.
            val pinInteraction = remember(app.packageName) { MutableInteractionSource() }
            val pinTooltipState = rememberPointerTooltip(pinInteraction)
            TooltipBox(
                positionProvider =
                    TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
                tooltip = { PlainTooltip { Text(text = app.label) } },
                state = pinTooltipState,
                enableUserInput = false,
            ) {
                Box(
                    modifier =
                        Modifier.size(dimen(R.dimen.start_button_size) * iconFactor)
                            .clip(RoundedCornerShape((14 * iconFactor).dp))
                            // Right-click opens the pin menu; long-press stays drag-reorder. The
                            // secondary press is consumed here, so it can neither launch the app nor
                            // arm a drag.
                            .onSecondaryClick {
                                // Never arm a drag under an open menu: release would otherwise commit
                                // a reorder the hand did not intend while dismissing the menu.
                                dragIndex = null
                                dragDx = 0f
                                settling = true
                                pinMenuExpanded = true
                            }
                            // Reorder by long-press drag, declared BEFORE clickable so it gets first
                            // refusal on the gesture: clickable would otherwise consume the long press
                            // and launch the app instead of starting a drag.
                            // Each time the drag travels one icon's width the item swaps with its
                            // neighbour and the running offset resets, so the icon under the finger stays
                            // the one being dragged and each swap commits as it happens, not only on drop.
                            .pointerInput(app.packageName, itemPx) {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = {
                                        // Looked up in the live dock order: the gesture handler
                                        // keeps running across a swap, so the slot index
                                        // captured at composition time is stale by now.
                                        dragIndex =
                                            state.pinnedApps.value.indexOfFirst {
                                                it.packageName == app.packageName
                                            }
                                        dragDx = 0f
                                        settling = false
                                    },
                                    onDragEnd = {
                                        dragIndex = null
                                        dragDx = 0f
                                        settling = true
                                    },
                                    onDragCancel = {
                                        dragIndex = null
                                        dragDx = 0f
                                        settling = true
                                    },
                                    onDrag = { change, dragAmount ->
                                        change.consume()
                                        dragDx += dragAmount.x
                                        val from = dragIndex ?: return@detectDragGesturesAfterLongPress
                                        val step =
                                            when {
                                                dragDx > itemPx -> 1
                                                dragDx < -itemPx -> -1
                                                else -> 0
                                            }
                                        if (step != 0) {
                                            state.movePin(
                                                from,
                                                (from + step).coerceIn(0, pinned.lastIndex),
                                            )
                                            dragIndex = (from + step).coerceIn(0, pinned.lastIndex)
                                            dragDx = 0f
                                        }
                                    },
                                )
                            }
                            .clickable { state.activatePackage(app.packageName) }
                            .graphicsLayer {
                                // Lifted while dragging so the icon slides under neighbours instead of
                                // being clipped by them, and scales up as the grab affordance.
                                translationX = drawnDx
                                scaleX = if (dragging) 1.12f else 1f
                                scaleY = if (dragging) 1.12f else 1f
                            }
                            // zIndex is a Modifier extension, not a GraphicsLayerScope property, so it
                            // has to be applied here in the chain rather than inside graphicsLayer { }.
                            .zIndex(if (dragging) 1f else 0f)
                            .onGloballyPositioned { coords ->
                                val origin = coords.positionInWindow()
                                pinIconBoundsPx =
                                    IntRect(
                                        left = origin.x.toInt(),
                                        top = origin.y.toInt(),
                                        right = (origin.x + coords.size.width).toInt(),
                                        bottom = (origin.y + coords.size.height).toInt(),
                                    )
                            }
                            .semantics {
                                testTagsAsResourceId = true
                                testTag = ID + "tb_pin_" + app.packageName
                            },
                    contentAlignment = Alignment.Center,
                ) {
                    TaskIcon(app.icon, app.label, iconFactor, pinInteraction)
                    // NO running bar under the icon. It was a Windows-ism: a 14dp x 3dp
                    // pill under every running pinned app. On this dock it read as a
                    // leftover -- a bar hanging under the glyph, the loudest thing on a
                    // bar that is otherwise nothing but glyphs. A running app is in the
                    // rail on the right anyway, so the bar said nothing the dock did not.
                    // Do not put it back.
                    if (notifiedPackages.contains(app.packageName)) {
                        // The unread dot moves to the other corner when the count badge is there, so the
                        // two never sit on top of each other.
                        NotificationDot(
                            modifier =
                                Modifier.align(
                                    if (windowCount > 1) Alignment.TopStart else Alignment.TopEnd
                                )
                        )
                    }
                    if (windowCount > 1) {
                        WindowCountBadge(
                            count = windowCount,
                            modifier = Modifier.align(Alignment.TopEnd),
                        )
                    }
                    TaskbarContextMenu(
                        expanded = pinMenuExpanded,
                        anchorBounds = pinIconBoundsPx,
                        packageName = app.packageName,
                        onDismissRequest = { pinMenuExpanded = false },
                        isFullscreen = liveTask?.mode == WindowConfiguration.WINDOWING_MODE_FULLSCREEN,
                        hasToken = liveTask?.token != null,
                        isMinimized = liveTask?.isMinimized == true,
                        onClose = {
                            pinMenuExpanded = false
                            liveTask?.let(onTaskClose)
                        },
                        onMinimize = {
                            pinMenuExpanded = false
                            liveTask?.let(onTaskMinimize)
                        },
                        onMaximize = {
                            pinMenuExpanded = false
                            liveTask?.let(onTaskMaximize)
                        },
                        isPinned = true,
                        onTogglePin = {
                            pinMenuExpanded = false
                            state.togglePin(app.packageName)
                        },
                        showTaskActions = liveTask != null,
                    )
                }
            }
        }
    }
}

@Composable
private fun AppRail(
    state: TaskbarState,
    notifiedPackages: Set<String>,
    iconFactor: Float = 1f,
    onTaskClick: (BdTaskInfo) -> Unit,
    onTaskClose: (BdTaskInfo) -> Unit,
    onTaskMinimize: (BdTaskInfo) -> Unit,
    onTaskMaximize: (BdTaskInfo) -> Unit,
    onTaskSnap: (BdTaskInfo, SnapPosition) -> Unit,
    modifier: Modifier = Modifier,
) {
    val entries by state.appEntries.collectAsState()
    val activeTaskId by state.activeTaskId.collectAsState()
    val pinned by state.pinnedApps.collectAsState()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // A pinned app that is also running is represented once, by its pinned entry (which
    // carries a running indicator), so it must not appear again here.
    val pinnedPackages = pinned.map { it.packageName }.toSet()
    // One icon per app, not one per window: the rail shows an app once and says how many
    // windows it has on the badge, exactly like the pinned group does.
    // The rail's index for each app, built once per change: looking it up inside the item
    // made the rail quadratic in the number of entries. Keyed on the two flow values, not
    // on the derived list -- a derived list is a new instance on every recomposition, so a
    // remember keyed on it never hits.
    val (railEntries, railIndexByPkg) =
        remember(entries, pinned) {
            val pinnedPkgs = pinned.mapTo(HashSet()) { it.packageName }
            val rail = entries.filterNot { it.packageName in pinnedPkgs }
            rail to rail.withIndex().associate { (i, e) -> e.packageName to i }
        }
    LazyRow(
        state = listState,
        modifier = modifier.fillMaxHeight(),
        contentPadding = PaddingValues(horizontal = RAIL_CONTENT_PADDING),
        // The icons are centred by the weighted spacers around the rail, not here: the rail
        // has no weight of its own, so it is exactly as wide as its icons and this
        // arrangement has nothing to centre them within.
        horizontalArrangement = Arrangement.spacedBy(RAIL_ITEM_SPACING),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items(items = railEntries, key = { it.packageName }) { entry ->
            val entryIndex = railIndexByPkg[entry.packageName] ?: 0
            AppRailItem(
                entry = entry,
                activeTaskId = activeTaskId,
                hasNotification = notifiedPackages.contains(entry.packageName),
                iconFactor = iconFactor,
                onClick = {
                    // The icon brings the app forward, and cycles through its windows when
                    // it has more than one.
                    state.activateApp(entry)
                    scope.launch { ensureItemFullyVisible(listState, entryIndex) }
                },
                // The menu and the actions act on the window the user is looking at, not
                // on the app's first window in the rail.
                onClose = { entry.focusedTask(activeTaskId)?.let(onTaskClose) },
                onMinimize = { entry.focusedTask(activeTaskId)?.let(onTaskMinimize) },
                onMaximize = { entry.focusedTask(activeTaskId)?.let(onTaskMaximize) },
                onSnap = { position -> entry.focusedTask(activeTaskId)?.let { onTaskSnap(it, position) } },
                onCloseTask = onTaskClose,
                isPinned = entry.packageName in pinnedPackages,
                onTogglePin = { state.togglePin(entry.packageName) },
                onSelectTask = onTaskClick,
            )
        }
    }
}

/**
 * Scroll the LazyRow only when the target item is not already entirely within the viewport. A
 * fully-visible item is left in place — we don't want clicking a centred icon to shove it to
 * the leftmost slot. A clipped or off-screen item is brought just inside the visible edge so
 * the user can see the action they just triggered.
 */
private suspend fun ensureItemFullyVisible(state: LazyListState, index: Int) {
    val info = state.layoutInfo
    val item = info.visibleItemsInfo.firstOrNull { it.index == index }
    if (item == null) {
        state.animateScrollToItem(index)
        return
    }
    val viewportStart = info.viewportStartOffset
    val viewportEnd = info.viewportEndOffset
    val itemStart = item.offset
    val itemEnd = item.offset + item.size
    when {
        itemStart < viewportStart -> state.animateScrollBy((itemStart - viewportStart).toFloat())
        itemEnd > viewportEnd -> state.animateScrollBy((itemEnd - viewportEnd).toFloat())
    }
}

@Composable
@OptIn(
    ExperimentalComposeUiApi::class,
    ExperimentalMaterial3Api::class,
    ExperimentalFoundationApi::class,
)
private fun AppRailItem(
    entry: BdAppEntry,
    activeTaskId: Int,
    hasNotification: Boolean,
    iconFactor: Float = 1f,
    onClick: () -> Unit,
    onClose: () -> Unit,
    onMinimize: () -> Unit,
    onMaximize: () -> Unit,
    onSnap: (SnapPosition) -> Unit,
    /** Close one specific window of the app (the preview card's own button). */
    onCloseTask: (BdTaskInfo) -> Unit = {},
    isPinned: Boolean,
    onTogglePin: () -> Unit,
    onSelectTask: (BdTaskInfo) -> Unit = {},
) {
    // The app's name, and the window the menu's task actions apply to: the one the user
    // is looking at, not the app's first window in the rail.
    val task = entry.focusedTask(activeTaskId)
    val label = entry.label.takeIf { it.isNotBlank() } ?: entry.packageName
    // The tooltip follows the pointer, and the long press stays the context menu's.
    val iconInteraction = remember { MutableInteractionSource() }
    val tooltipState = rememberPointerTooltip(iconInteraction)
    var menuExpanded by remember(entry.packageName) { mutableStateOf(false) }
    // The window preview: the app's windows on a card, when the pointer rests on the
    // icon. The card's own hover is tracked separately, because the pointer has to
    // leave the icon to reach the card.
    val cardInteraction = remember { MutableInteractionSource() }
    val iconHovered by iconInteraction.collectIsHoveredAsState()
    val cardHovered by cardInteraction.collectIsHoveredAsState()
    var previewVisible by remember(entry.packageName) { mutableStateOf(false) }
    LaunchedEffect(iconHovered || cardHovered) {
        if (iconHovered || cardHovered) {
            // A card that appeared the instant the pointer arrived would be in the way
            // of the icon the user was reaching for.
            delay(PREVIEW_OPEN_DELAY_MS)
            previewVisible = true
        } else {
            // The pointer crosses the gap between the icon and the card, so the card
            // is not taken down the instant the icon loses the hover.
            delay(PREVIEW_CLOSE_DELAY_MS)
            previewVisible = false
        }
    }
    // Capture the icon's on-screen bounds so the context menu can anchor explicitly above it.
    // Material3's DropdownMenu auto-flip is unreliable inside our TYPE_NAVIGATION_BAR_PANEL
    // overlay window — it sometimes leaves the menu overlapping the icon or the taskbar pill.
    // Using onGloballyPositioned + a custom PopupPositionProvider gives us deterministic
    // "centered above the icon with an 8dp gap" placement regardless of where the icon ends
    // up in the rail.
    var iconBoundsPx by remember(entry.packageName) { mutableStateOf<IntRect?>(null) }
    // PlainTooltipBox was the 1.2 experimental name; the tree's M3 1.5 uses the
    // TooltipBox + PlainTooltip split (same pattern as SystemUI's StyledTooltip).
    TooltipBox(
        positionProvider =
            TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(text = label) } },
        state = tooltipState,
        // The long press opens the context menu, so the tooltip is driven by the pointer
        // instead of by Material's own long-press handling.
        enableUserInput = false,
    ) {
        Box(
            modifier =
                Modifier.size(dimen(R.dimen.start_button_size) * iconFactor)
                    .clip(RoundedCornerShape(14.dp))
                    .onGloballyPositioned { coords ->
                        val origin = coords.positionInWindow()
                        iconBoundsPx =
                            IntRect(
                                left = origin.x.toInt(),
                                top = origin.y.toInt(),
                                right = (origin.x + coords.size.width).toInt(),
                                bottom = (origin.y + coords.size.height).toInt(),
                            )
                    }
                    .onSecondaryClick { menuExpanded = true }
                    .combinedClickable(
                        onClick = onClick,
                        // Long-press and right-click both open the context menu. The
                        // right-click is handled by onSecondaryClick above, which consumes
                        // the press before this clickable can turn it into a launch.
                        onLongClick = { menuExpanded = true },
                    )
                    .semantics {
                        testTagsAsResourceId = true
                        // Per-package testTag so instrumentation tests can target a specific
                        // running-app task by package even when the rail contains orphan
                        // tasks from earlier cases. Compose's `testTagsAsResourceId=true`
                        // writes this through to AccessibilityNodeInfo.viewIdResourceName,
                        // so the resource-id is literally "com.aopc.systemui:id/
                        // iv_task_info_icon__<pkg>" — addressable as
                        // `By.res(PLUGIN_PKG, "iv_task_info_icon__<pkg>")` from UiAutomator.
                        // The double underscore is a delimiter that can't appear inside a
                        // legal package name. Tests that don't care about which icon should
                        // use `By.res(Pattern.compile("iv_task_info_icon__.*"))`.
                        testTag = ID + "iv_task_info_icon__" + entry.packageName
                    },
            contentAlignment = Alignment.Center,
        ) {
            // The icon, and nothing behind it.
            //
            // There used to be a rounded chip behind every rail icon -- a surface-coloured
            // square, and a tinted one for the active app -- and the icon itself was drawn
            // at 34dp inside a 56dp slot. The chip was the padding: it framed the icon at
            // 42dp, so the icon read as a small thing in a large box. The chip is gone and
            // the icon fills more of the slot; the bar under it still says which app is
            // running, which is the only thing the chip was saying anyway.
            TaskIcon(
                entry.icon,
                contentDescription = label,
                iconFactor = iconFactor,
                interactionSource = iconInteraction,
            )
            if (hasNotification) {
                NotificationDot(
                    modifier =
                        Modifier.align(
                            if (entry.tasks.size > 1) Alignment.TopStart else Alignment.TopEnd
                        )
                )
            }
            if (entry.tasks.size > 1) {
                // The same badge the pinned group uses, so both halves of the bar say the
                // same thing in the same way.
                WindowCountBadge(
                    count = entry.tasks.size,
                    modifier = Modifier.align(Alignment.TopEnd),
                )
            }
            // NO bar under the icon. This one was the worst of the two: the active app
            // got a bar in the primary colour, as wide as the icon slot, and every other
            // running app got a muted one -- so the dock wore a row of underlines and the
            // active one was the loudest thing on it. The active app is the one with the
            // raised icon, and the running apps are the ones in the rail at all. Nothing is
            // lost by dropping it. Do not put it back.
            TaskbarContextMenu(
                expanded = menuExpanded,
                anchorBounds = iconBoundsPx,
                packageName = entry.packageName,
                onDismissRequest = { menuExpanded = false },
                isFullscreen = task?.mode == WindowConfiguration.WINDOWING_MODE_FULLSCREEN,
                hasToken = task?.token != null,
                isMinimized = task?.isMinimized == true,
                onClose = {
                    menuExpanded = false
                    onClose()
                },
                onMinimize = {
                    menuExpanded = false
                    onMinimize()
                },
                onMaximize = {
                    menuExpanded = false
                    onMaximize()
                },
                onSnap = { position ->
                    menuExpanded = false
                    onSnap(position)
                },
                isPinned = isPinned,
                onTogglePin = {
                    menuExpanded = false
                    onTogglePin()
                },
                // The app's other windows, so the grouped icon does not swallow the ability
                // to pick a specific window.
                siblingTasks = entry.tasks,
                onSelectTask = { selected ->
                    menuExpanded = false
                    onSelectTask(selected)
                },
            )
            // The window preview. It is not shown while the context menu is open: the
            // two are both about the same icon, and the menu is the one the user
            // asked for.
            if (previewVisible && entry.tasks.isNotEmpty() && !menuExpanded) {
                WindowPreview(
                    entry = entry,
                    activeTaskId = activeTaskId,
                    anchorBounds = iconBoundsPx,
                    cardInteraction = cardInteraction,
                    onSelectTask = { selected ->
                        previewVisible = false
                        onSelectTask(selected)
                    },
                    onCloseTask = { closed ->
                        previewVisible = false
                        onCloseTask(closed)
                    },
                    onDismiss = { previewVisible = false },
                )
            }
        }
    }
}

/**
 * The label of one window in the grouped rail's context menu.
 *
 * The windows of one app usually carry the same app label, so the number is what tells
 * them apart; when the label differs (a second activity of the same app) both are shown.
 */
private fun windowMenuLabel(task: BdTaskInfo, index: Int, total: Int): String {
    val label = task.label?.toString()?.takeIf { it.isNotBlank() } ?: task.packageName
    return "$label — window ${index + 1} of $total"
}

/**
 * Anchors a popup centred horizontally on a target rect (the taskbar icon's window-space
 * bounds) with its bottom edge `verticalGapPx` above the target's top edge. The taskbar
 * lives at the bottom of the display so we always want the menu above. If the popup would
 * extend off the left or right edge of the window it's clamped to the visible area. If
 * there's somehow no room above (shouldn't happen on a bottom-anchored taskbar) we fall
 * back to anchoring just below the target.
 */
internal class AboveTaskbarIconPositionProvider(
    private val targetBoundsPx: IntRect,
    private val verticalGapPx: Int,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val targetCentreX = targetBoundsPx.left + targetBoundsPx.width / 2
        val rawX = targetCentreX - popupContentSize.width / 2
        val maxX = (windowSize.width - popupContentSize.width).coerceAtLeast(0)
        val x = rawX.coerceIn(0, maxX)
        // y is measured relative to the parent window's TOP edge in screen coordinates.
        // For the bottom-pinned TaskbarWindow (parent top is near the bottom of the screen),
        // a NEGATIVE y is exactly what we want: it lifts the popup above the parent window's
        // top edge into the empty space where the actual icon visually lives. That's only
        // possible because we set PopupProperties.clippingEnabled = false (which clears the
        // WMS sub-window clamp via FLAG_LAYOUT_NO_LIMITS).
        val y = targetBoundsPx.top - verticalGapPx - popupContentSize.height
        return IntOffset(x, y)
    }
}

@Composable
@OptIn(ExperimentalComposeUiApi::class, ExperimentalMaterial3ExpressiveApi::class)
private fun TaskbarContextMenu(
    expanded: Boolean,
    anchorBounds: IntRect?,
    packageName: String?,
    onDismissRequest: () -> Unit,
    isFullscreen: Boolean,
    hasToken: Boolean,
    /**
     * Whether the user explicitly minimized this task via the menu. A minimized task only
     * offers Close — Maximize/Minimize/Restore have no observable effect until the task is
     * brought back to the foreground (the icon's onClick path does that).
     */
    isMinimized: Boolean,
    onClose: () -> Unit,
    onMinimize: () -> Unit,
    onMaximize: () -> Unit,
    /** Snap the window to a half or a quarter of the display. */
    onSnap: (SnapPosition) -> Unit = {},
    isPinned: Boolean = false,
    onTogglePin: () -> Unit = {},
    // Pinned dock icons are not tasks: hide the task actions, keep pin/info/uninstall.
    showTaskActions: Boolean = true,
    /**
     * The app's windows, when the icon stands for more than one of them.
     *
     * The rail shows one icon per app, so without this the menu could only act on the
     * front window: the other windows would be unreachable.
     */
    siblingTasks: List<BdTaskInfo> = emptyList(),
    onSelectTask: (BdTaskInfo) -> Unit = {},
) {
    if (!expanded || anchorBounds == null) return
    val gapPx = with(LocalDensity.current) { 8.dp.roundToPx() }
    val positionProvider =
        remember(anchorBounds, gapPx) {
            AboveTaskbarIconPositionProvider(anchorBounds, gapPx)
        }
    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onDismissRequest,
        // clippingEnabled = false sets FLAG_LAYOUT_NO_LIMITS on the popup window so WMS
        // does not pin its bottom to the parent TaskbarWindow's bottom edge. Without that
        // flag, AOSP's sub-window clamp forces popup_bottom == parent_bottom, parking the
        // menu on top of the taskbar pill regardless of what the position provider returns.
        properties = PopupProperties(focusable = true, clippingEnabled = false),
    ) {
        // The menu grows and fades in. The Popup is created when `expanded` becomes true, so
        // the Animatables start at their initial values and run once per opening. The alpha
        // goes first and the scale follows it, which is the order the eye reads them in.
        // The names say "menu" because graphicsLayer has an `alpha` of its own, and a local
        // called alpha would be shadowed by it.
        val menuScale = remember { Animatable(0.94f) }
        val menuAlpha = remember { Animatable(0f) }
        // The theme's motion scheme is read here, not inside the effect: the scheme is a
        // composable read, and an effect block is not a composable context.
        val menuFade = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
        LaunchedEffect(Unit) {
            menuAlpha.animateTo(1f, menuFade)
            menuScale.animateTo(1f, spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMedium))
        }
        Surface(
            // Material's own shape and elevation roles: the menu is a surface container
            // lifted off the bar.
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainer,
            tonalElevation = 3.dp,
            shadowElevation = 8.dp,
            modifier =
                Modifier
                    // ponytail: bounded menu width, not fixed — German labels + font-scale expand.
                    .widthIn(min = 200.dp, max = 280.dp)
                    .graphicsLayer {
                        scaleX = menuScale.value
                        scaleY = menuScale.value
                        alpha = menuAlpha.value
                    }
                    .semantics { testTagsAsResourceId = true },
        ) {
            Column {
                if (siblingTasks.size > 1) {
                    // The app's windows, listed so the grouped icon does not swallow the
                    // ability to pick one. The windows of one app usually share a name, so
                    // the number is what tells them apart. A list of windows is a list,
                    // so it is Material 3's list item.
                    siblingTasks.forEachIndexed { index, sibling ->
                        // The clickable ListItem, not the plain one: a row that cannot be
                        // pressed is a window the user cannot bring forward, and the menu
                        // exists for exactly that.
                        ListItem(
                            onClick = { onSelectTask(sibling) },
                            // The menu's own surface colour: the list rows sit on the
                            // menu, not on a slab of their own.
                            colors =
                                ListItemDefaults.colors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainer
                                ),
                            modifier = Modifier.semantics { testTag = ID + "taskbar_menu_window" },
                        ) {
                            Text(windowMenuLabel(sibling, index, siblingTasks.size))
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                if (showTaskActions && !isMinimized && hasToken) {
                    // The snap layouts, as pictures: the user picks where the window
                    // goes, not a number.
                    Box(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                        SnapLayoutRow(
                            onSnap = { position ->
                                onDismissRequest()
                                onSnap(position)
                            }
                        )
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                if (showTaskActions && !isMinimized) {
                    DropdownMenuItem(
                        text = { Text(if (isFullscreen) "Restore" else "Maximize") },
                        leadingIcon = {
                            Icon(
                                painter =
                                    painterResource(
                                        if (isFullscreen) R.drawable.ic_screen_capture_fullscreen
                                        else R.drawable.ic_open_in_full
                                    ),
                                contentDescription = if (isFullscreen) "Restore" else "Maximize",
                                modifier = Modifier.size(24.dp),
                            )
                        },
                        enabled = hasToken,
                        onClick = onMaximize,
                        modifier = Modifier.semantics { testTag = ID + "taskbar_menu_maximize" },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.taskbar_minimize)) },
                        leadingIcon = {
                            Icon(
                                painter = painterResource(R.drawable.ic_remove),
                                contentDescription = stringResource(R.string.taskbar_minimize),
                                modifier = Modifier.size(24.dp),
                            )
                        },
                        enabled = hasToken,
                        onClick = onMinimize,
                        modifier = Modifier.semantics { testTag = ID + "taskbar_menu_minimize" },
                    )
                }
                if (showTaskActions) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.taskbar_close)) },
                        leadingIcon = {
                            Icon(
                                painter = painterResource(R.drawable.ic_close),
                                contentDescription = stringResource(R.string.taskbar_close),
                                modifier = Modifier.size(24.dp),
                            )
                        },
                        enabled = hasToken,
                        onClick = onClose,
                        modifier = Modifier.semantics { testTag = ID + "taskbar_menu_close" },
                    )
                }
                if (!packageName.isNullOrBlank()) {
                    // The app's own commands. They act on the app, not on the window, so
                    // they are buttons at the foot of the menu rather than entries in it.
                    if (siblingTasks.size > 1 || showTaskActions) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    val context = LocalContext.current
                    TextButton(
                        onClick = {
                            onDismissRequest()
                            onTogglePin()
                        },
                        modifier = Modifier.semantics { testTag = ID + "taskbar_menu_pin" },
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_pin),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(if (isPinned) "Unpin from taskbar" else "Pin to taskbar")
                    }
                    val mouseHidden = context.isMouseHidden(packageName)
                    TextButton(
                        onClick = {
                            onDismissRequest()
                            context.setMouseHidden(packageName, !mouseHidden)
                        },
                    ) {
                        Text(
                            stringResource(
                                if (mouseHidden) R.string.mouse_show else R.string.mouse_hide
                            )
                        )
                    }
                    TextButton(
                        onClick = {
                            onDismissRequest()
                            context.openAppInfo(packageName)
                        },
                    ) {
                        Text(stringResource(R.string.taskbar_app_info))
                    }
                    TextButton(
                        onClick = {
                            onDismissRequest()
                            context.uninstallApp(packageName)
                        },
                    ) {
                        Text(stringResource(R.string.taskbar_uninstall))
                    }
                }
            }
        }
    }
}

/**
 * An app icon, drawn at [ICON_SIZE_DP] of the slot.
 *
 * The size is the icon's own, not the chip's: the chip that used to frame every icon in the
 * rail is gone, and the icon is drawn bigger so it fills the slot it is given instead of
 * floating in the middle of it.
 */
@Composable
internal fun TaskIcon(
    drawable: Drawable?,
    contentDescription: String,
    iconFactor: Float = 1f,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
) {
    val density = LocalDensity.current
    if (drawable == null) {
        Icon(
            painter = painterResource(R.drawable.ic_apps),
            contentDescription = contentDescription,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size((ICON_SIZE_DP * iconFactor).dp).taskbarHover(interactionSource),
        )
        return
    }
    // The raster size is quantized to 16 px steps. The size slider moves in small steps, and
    // an exact size re-draws every visible icon on every pointer-move frame -- a software
    // adaptive-icon draw and a fresh 30 KB bitmap per icon per frame. The Image is still
    // laid out at the exact factor, and the bitmap is resampled anyway, so the
    // quantization is invisible.
    val rawPx = with(density) { (ICON_SIZE_DP * iconFactor).dp.toPx().toInt().coerceAtLeast(1) }
    val px = ((rawPx + 15) / 16) * 16
    // The themed loader hands out one Drawable per package, so the pinned entry and the rail
    // entry for the same app would share it -- and drawing a Drawable mutates it. Each call
    // site gets its own instance. A drawable with no constant state falls back to the shared
    // one, which is what the code did before.
    val own = remember(drawable) { drawable.constantState?.newDrawable() ?: drawable }
    // The bitmap is remembered on (drawable, px): without it, every recomposition that changes
    // the scale allocates a new ARGB_8888 bitmap and leaves the old one to the collector.
    val bitmap =
        remember(own, px) {
            try {
                val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                own.setBounds(0, 0, px, px)
                own.draw(canvas)
                bmp
            } catch (t: Throwable) {
                android.util.Log.w("AOPCTaskbar", "icon draw failed", t)
                null
            }
        }
    if (bitmap != null) {
        // Same rounded mask as the drawer glyphs (MaterialTheme.shapes.medium): one icon format
        // everywhere. Inscribed at the existing size: the bitmap is already the
        // AdaptiveIconDrawable's 72dp masked viewport (its layers are drawn 1.5x
        // oversize and cropped by its own squircle mask), so this is simply a
        // stricter mask of an already-masked icon, not a crop of the 108dp bleed area.
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = contentDescription,
            modifier =
                Modifier.size((ICON_SIZE_DP * iconFactor).dp)
                    .taskbarHover(interactionSource)
                    .clip(MaterialTheme.shapes.medium),
        )
    } else {
        Icon(
            painter = painterResource(R.drawable.ic_apps),
            contentDescription = contentDescription,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size((ICON_SIZE_DP * iconFactor).dp).taskbarHover(interactionSource),
        )
    }
}

/**
 * A tooltip that follows the pointer.
 *
 * Material's own TooltipBox opens on a long press as well as on hover. A long press in the
 * taskbar is already spoken for -- it opens the context menu on a rail icon, and it drags a
 * pinned icon -- so the tooltip is driven from the hover state instead and
 * `enableUserInput` is off. The long press stays the gesture it is, and no tooltip pops
 * up over the bar while something is being dragged.
 */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun rememberPointerTooltip(interactionSource: MutableInteractionSource): TooltipState {
    val tooltipState = rememberTooltipState()
    val hovered by interactionSource.collectIsHoveredAsState()
    LaunchedEffect(hovered) {
        if (hovered) tooltipState.show() else tooltipState.dismiss()
    }
    return tooltipState
}

@Composable
@OptIn(ExperimentalComposeUiApi::class)
private fun Tray(
    state: TaskbarState,
    iconFactor: Float = 1f,
    onBellClick: () -> Unit,
    onVolumeClick: () -> Unit,
    onNetworkClick: () -> Unit,
    onClockClick: () -> Unit,
    onBatteryClick: () -> Unit,
) {
    val time by state.time.collectAsState()
    val date by state.date.collectAsState()
    val battery by state.batteryPercent.collectAsState()
    val charging by state.batteryCharging.collectAsState()
    val transport by state.transport.collectAsState()
    // The sound glyph follows the music stream: off when muted, low when it is under half, up
    // otherwise. A fixed speaker glyph could not say "this is muted".
    val volumeIndex by state.volumeIndex.collectAsState()
    val volumeMuted by state.volumeMuted.collectAsState()
    // The bell flips to the "unread" glyph while the mirror holds anything the user has not
    // looked at yet.
    val unread by NotificationFeed.unreadCount.collectAsState()
    val colors = MaterialTheme.colorScheme
    // One interaction source per glyph, shared by the ripple and the hover so the two
    // agree about which icon the pointer is over.
    val bellInteraction = remember { MutableInteractionSource() }
    val soundInteraction = remember { MutableInteractionSource() }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        // 2dp; Material's icon buttons are 40dp wide, so the glyphs sit close together
        // without squeezing the touch target.
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        // The bell. Material 3's filled tonal button is what carries the unread state:
        // the tonal container says "there is something here", and the plain icon button
        // says there is not.
        if (unread == 0) {
            IconButton(
                onClick = onBellClick,
                modifier =
                    Modifier.semantics {
                        testTagsAsResourceId = true
                        testTag = ID + "action_center_bell"
                    },
                shape = RoundedCornerShape((14 * iconFactor).dp),
                interactionSource = bellInteraction,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_notification_bell),
                    contentDescription = stringResource(R.string.action_center_bell_description),
                    tint = colors.onSurface,
                    modifier = Modifier.size((24 * iconFactor).dp).taskbarHover(bellInteraction),
                )
            }
        } else {
            FilledTonalIconButton(
                onClick = onBellClick,
                modifier =
                    Modifier.semantics {
                        testTagsAsResourceId = true
                        testTag = ID + "action_center_bell"
                    },
                shape = RoundedCornerShape((14 * iconFactor).dp),
                colors =
                    IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = colors.secondaryContainer,
                        contentColor = colors.onSecondaryContainer,
                    ),
                interactionSource = bellInteraction,
            ) {
                Icon(
                    painter = painterResource(R.drawable.notifications_unread_24),
                    contentDescription = stringResource(R.string.action_center_bell_description),
                    tint = colors.onSecondaryContainer,
                    modifier = Modifier.size((24 * iconFactor).dp).taskbarHover(bellInteraction),
                )
            }
        }
        // The sound.
        IconButton(
            onClick = onVolumeClick,
            modifier =
                Modifier.semantics {
                    testTagsAsResourceId = true
                    testTag = ID + "taskbar_sound"
                },
            shape = RoundedCornerShape((14 * iconFactor).dp),
            interactionSource = soundInteraction,
        ) {
            Icon(
                painter =
                    painterResource(
                        when {
                            volumeMuted || volumeIndex == 0 -> R.drawable.ic_volume_off
                            volumeIndex < state.volumeMax / 2 -> R.drawable.ic_volume_down
                            else -> R.drawable.ic_volume_up
                        }
                    ),
                contentDescription = stringResource(R.string.taskbar_sound_description),
                tint = colors.onSurface,
                modifier = Modifier.size((24 * iconFactor).dp).taskbarHover(soundInteraction),
            )
        }
        NetworkIcon(
            // One stock Android glyph per transport: the wired-network plug, the Wi-Fi arc,
            // and the crossed-out Wi-Fi arc for "no network". The old 5-state Wi-Fi arc set
            // could not say "wired", and the globe for "no network" read as "the internet".
            iconRes =
                when (transport) {
                    // The "fully" variant is the plain plug. The other stock ethernet glyph has
                    // the "no internet" exclamation mark in its path data, so a live wire read
                    // as broken.
                    NetTransport.ETHERNET -> R.drawable.stat_sys_ethernet_fully
                    NetTransport.WIFI -> R.drawable.ic_wifi
                    NetTransport.NONE -> R.drawable.wifi_off_24
                },
            connected = transport != NetTransport.NONE,
            iconFactor = iconFactor,
            onClick = onNetworkClick,
        )
        // The battery readout used to be inert, so the tray showed a number the user
        // could not act on. It opens the battery detail panel instead: a Material 3 text
        // button, because a labelled control is what a text button is.
        TextButton(
            onClick = onBatteryClick,
            modifier =
                Modifier.semantics(mergeDescendants = true) {
                    testTagsAsResourceId = true
                    testTag = ID + "textViewBatteryPercent"
                    text = AnnotatedString("$battery%")
                },
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
        ) {
            // One Material Symbols glyph per battery state, chosen the same way the sound
            // button chooses between its three. The glyph this replaces was the platform's
            // horizontal 24x14 battery, the only wide flat shape in a row of 24x24 icons, and
            // at 26dp it crowded the percentage beside it.
            //
            // The glyph is picked from the level, not just from "low vs full": the old pair
            // drew the same full battery for 40% and for 100%, so the tray said nothing about
            // how much was left. Material Symbols ships a fill-per-level set (20, 30, 50, 60,
            // 80, 90, full); the gaps in that set (40, 70) fall back to the level below.
            // Charging has its own glyph -- a full battery with the bolt -- because a
            // discharging percentage and a charging one are different facts.
            Icon(
                painter =
                    painterResource(
                        when {
                            charging -> R.drawable.battery_charging_full_24
                            battery <= LOW_BATTERY_PERCENT -> R.drawable.battery_0_bar_24
                            battery <= 30 -> R.drawable.battery_20_24
                            battery <= 40 -> R.drawable.battery_30_24
                            battery <= 60 -> R.drawable.battery_50_24
                            battery <= 70 -> R.drawable.battery_60_24
                            battery <= 90 -> R.drawable.battery_80_24
                            else -> R.drawable.battery_full_24
                        }
                    ),
                contentDescription = stringResource(R.string.taskbar_battery_description),
                tint = colors.onSurface,
                modifier = Modifier.size((24 * iconFactor).dp),
            )

            Text(
                text = "$battery%",
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSurface,
            )
        }
        // A rule between the status readouts and the clock: the battery is device state, the
        // clock is time, and without the rule the two run together as one block of numbers.
        TrayDivider(iconFactor = iconFactor)
        // The clock is a button too: it opens the calendar. Material 3's text button, with
        // the value and the label stacked the way a desktop clock stacks them.
        TextButton(
            onClick = onClockClick,
            modifier =
                Modifier.heightIn(min = 56.dp)
                    .semantics {
                        testTagsAsResourceId = true
                        testTag = ID + "clock"
                        text = AnnotatedString(time)
                    },
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
        ) {
            ClockStack(time = time, date = date)
        }
        // The glyph that used to sit here was wired to the same onBellClick as the notification
        // bell, so two visibly different icons opened the identical panel -- which reads as a
        // broken button.
        //
        // Recents used to sit here too; it now lives in the NavCluster past a divider on the
        // far right, so there is exactly one recents button on the bar.
    }
}

/**
 * The tray's network readout: the active transport.
 *
 * An outlined icon button when there is no network, so the empty state is a shape and not
 * only a dimmed glyph.
 */
@Composable
@OptIn(ExperimentalComposeUiApi::class)
private fun NetworkIcon(
    @DrawableRes iconRes: Int,
    connected: Boolean,
    iconFactor: Float,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val colors = MaterialTheme.colorScheme
    // The tint carries the dimming: the button stays a full-size click target either way,
    // so a disconnected network reads as "nothing here" without shrinking the target.
    val tint = colors.onSurface.copy(alpha = if (connected) 1f else 0.38f)
    if (connected) {
        IconButton(
            onClick = onClick,
            modifier =
                Modifier.semantics {
                    testTagsAsResourceId = true
                    testTag = ID + "taskbar_network"
                },
            shape = RoundedCornerShape((14 * iconFactor).dp),
            interactionSource = interactionSource,
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = stringResource(R.string.taskbar_network_description),
                tint = tint,
                modifier = Modifier.size((24 * iconFactor).dp).taskbarHover(interactionSource),
            )
        }
    } else {
        OutlinedIconButton(
            onClick = onClick,
            modifier =
                Modifier.semantics {
                    testTagsAsResourceId = true
                    testTag = ID + "taskbar_network"
                },
            shape = RoundedCornerShape((14 * iconFactor).dp),
            colors = IconButtonDefaults.outlinedIconButtonColors(contentColor = colors.onSurface),
            border = BorderStroke(1.dp, colors.outlineVariant),
            interactionSource = interactionSource,
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = stringResource(R.string.taskbar_network_description),
                tint = tint,
                modifier = Modifier.size((24 * iconFactor).dp).taskbarHover(interactionSource),
            )
        }
    }
}

/**
 * Thin vertical rule separating the status tray from the nav cluster. Width is fixed at 1dp;
 * only the height follows [iconFactor], so dividers never thicken as icon scale rises.
 *
 * Material 3's own vertical divider, in the outline role: the rule is a divider, not a
 * hand-drawn line.
 */
@Composable
private fun TrayDivider(iconFactor: Float, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.height((20 * iconFactor).dp),
        contentAlignment = Alignment.Center,
    ) {
        VerticalDivider(
            thickness = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant,
        )
    }
}

/**
 * Back / Home / Recents, in that order, pinned to the far right of the bar. Kept out of [Tray]
 * on purpose: navigation controls that share a row with status indicators read as status
 * indicators, and they move around as tray items are added or removed.
 */
@Composable
private fun NavCluster(
    iconFactor: Float,
    onBackClick: () -> Unit,
    onHomeClick: () -> Unit,
    onOverviewClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        NavButton(
            iconRes = R.drawable.ic_nav_back_24,
            contentDescription = stringResource(R.string.taskbar_back_description),
            iconFactor = iconFactor,
            tint = colors.onSurface,
            onClick = onBackClick,
            testTag = ID + "taskbar_nav_back",
        )
        NavButton(
            iconRes = R.drawable.ic_nav_home_24,
            contentDescription = stringResource(R.string.taskbar_home_description),
            iconFactor = iconFactor,
            tint = colors.onSurface,
            onClick = onHomeClick,
            testTag = ID + "taskbar_nav_home",
        )
        NavButton(
            // The outlined square, not the "home quick step" bar: the bar says "home", the
            // square says "recents", and the button next to it already says home.
            iconRes = R.drawable.ic_nav_recents_24,
            contentDescription = stringResource(R.string.taskbar_recents_description),
            iconFactor = iconFactor,
            tint = colors.onSurface,
            onClick = onOverviewClick,
            testTag = ID + "taskbar_nav_recents",
        )
    }
}

/**
 * One nav button, same shape as the tray's bell so the cluster reads as one unit.
 *
 * A press is answered with a halo and a nudge: a soft circle blooms in the
 * button's background where the pointer landed, and the glyph is pushed away
 * from that point, the way a key is pushed under a finger. The stock ripple is
 * off, because a ripple spreads from the centre and says nothing about where
 * the mouse actually was.
 */
@Composable
@OptIn(ExperimentalComposeUiApi::class)
private fun NavButton(
    iconRes: Int,
    contentDescription: String,
    iconFactor: Float,
    tint: Color,
    onClick: () -> Unit,
    testTag: String,
) {
    val density = LocalDensity.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    // Where the pointer went down, in the button's own coordinates.
    var touch by remember { mutableStateOf(Offset.Zero) }
    // The direction the glyph is pushed in: away from the pointer.
    var pushDir by remember { mutableStateOf(Offset.Zero) }
    // 0 at rest, 1 fully pushed. A scalar, so the spring animates one number.
    val push = remember { Animatable(0f) }
    val halo = remember { Animatable(0f) }
    val halfPx = with(density) { (28 * iconFactor).dp.toPx() }

    LaunchedEffect(pressed, touch) {
        val away = Offset(halfPx, halfPx) - touch
        val distance = away.getDistance()
        val hit = pressed && distance > 0.5f
        pushDir =
            if (hit) Offset(away.x / distance, away.y / distance) else Offset.Zero
        push.animateTo(
            if (hit) 1f else 0f,
            animationSpec =
                spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMedium,
                ),
        )
    }
    LaunchedEffect(pressed) { halo.animateTo(if (pressed) 1f else 0f) }

    Box(
        modifier =
            Modifier.size((56 * iconFactor).dp)
                .clip(RoundedCornerShape((14 * iconFactor).dp))
                .drawBehind {
                    val a = halo.value
                    if (a > 0.01f) {
                        val radius = size.minDimension * 0.55f
                        drawCircle(
                            brush =
                                Brush.radialGradient(
                                    colors =
                                        listOf(tint.copy(alpha = 0.22f * a), Color.Transparent),
                                    center = touch,
                                    radius = radius,
                                ),
                            radius = radius,
                            center = touch,
                        )
                    }
                }
                // Initial pass: watch the pointer without consuming it, so the click
                // below still fires normally.
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            event.changes.forEach { change ->
                                if (change.changedToDown()) touch = change.position
                            }
                        }
                    }
                }
                .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
                .semantics {
                    testTagsAsResourceId = true
                    this.testTag = testTag
                },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = contentDescription,
            tint = tint,
            modifier =
                Modifier.size((24 * iconFactor).dp)
                    .offset {
                        val step = 3.dp.toPx()
                        IntOffset(
                            (pushDir.x * push.value * step).roundToInt(),
                            (pushDir.y * push.value * step).roundToInt(),
                        )
                    },
        )
    }
}

/**
 * The tray's clock, in the AOPC widget design.
 *
 * A widget reads as a label and a value: the time is the value, the date is the small muted
 * label, and the one accent belongs to the value because that is the one thing the clock is
 * about.
 *
 * The colours come from the theme, not from a fixed palette. The clock used to be painted
 * with the widget family's NIGHT palette -- the light green of a dark surface -- whatever
 * the theme was, so on the light bar the time was a pale green on a pale grey and the date
 * with it: the clock did not change colour when the theme changed, and it was hard to read
 * in the light one. The bar is Material chrome, so the clock follows the bar's own scheme.
 *
 * The value is on top and the label under it, the way a desktop clock stacks them: the time is
 * what the eye goes to, and the date is the quiet line below it.
 */
@Composable
@OptIn(ExperimentalComposeUiApi::class)
private fun ClockStack(time: String, date: String) {
    val colors = MaterialTheme.colorScheme
    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.Center) {
        Text(
            text = time,
            // Material's own type scale: the time is the value, the date the label.
            style = MaterialTheme.typography.titleLarge,
            color = colors.primary,
            textAlign = TextAlign.End,
        )
        Text(
            text = date,
            style = MaterialTheme.typography.labelMedium,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.End,
        )
    }
}
