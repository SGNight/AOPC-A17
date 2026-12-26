package com.aopc.keymapper

/*
 * The library: the games the player can map, and nothing else.
 *
 * The screen is the app's front door, so its subject is the games. The catalog's actions
 * (fetch, import, reset) live in the overflow, the three status lines became one strip of
 * chips, and the search box is gone: on a desktop with a handful of games in view at once,
 * a search field is a phone's answer to a question this screen does not have.
 *
 * The games are laid out the way a desktop lays them out: a wrapping row of tiles that
 * fill the width of the window, not a column of full-width rows. A full-width row on a
 * 1920-pixel screen puts the game's name at the left and its state 1800 pixels away, which
 * is not a list anybody reads.
 *
 * The games the player has already set up are **first**, in their own rows, and the rest
 * are below them: the list somebody opens this screen for is the list of their own games.
 */

import android.graphics.drawable.Drawable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap

/** One game in the library: what it is called, what it is called inside, and how it is set up. */
data class GameEntry(
    val label: String,
    val pkg: String,
    val icon: Drawable?,
    /**
     * Which kind of input the layout is written for, and null when the game is not mapped.
     *
     * <p>The kind says whether the game is mapped: a mapped game has a layout, and a
     * layout is written for the keyboard or for the gamepad. So there is one fact here and
     * not two, and the screen cannot show a mapped game with no kind or an unmapped game
     * with one.
     */
    val kind: InputKind? = null,
)

/**
 * What a mapped game's layout is written for.
 *
 * <p>The mapper has two profiles: the desktop one, which the keyboard, the mouse and the
 * touchpad drive, and the gamepad one. A tile says which of the two its game uses, so the
 * player can tell the two apart without opening the game and looking.
 */
enum class InputKind(val icon: Int, val desc: Int) {
    /** The desktop profile: keys, mouse and touchpad. */
    KEYS(R.drawable.ic_keyboard, R.string.badge_keys),

    /** The gamepad profile: an Android game controller. */
    GAMEPAD(R.drawable.ic_gamepad, R.string.badge_gamepad)
}

/**
 * What a status chip's dot says.
 *
 * <p>The chip's text is a sentence, and a sentence has to be read. The dot is the state,
 * and the dot is the part that can be taken in a glance: green for something running,
 * amber for something idle, red for something down or refusing work.
 */
enum class StatusTone {
    /** Something is running: the daemon is up, the mapper is armed. */
    RUNNING,

    /** Something is there but is doing nothing: the mapper has no game armed. */
    IDLE,

    /** Something is not running, or is running and refusing: the daemon is down. */
    STOPPED;

    /**
     * The resource id of the dot's colour.
     *
     * <p>An id, not a colour: a resource id is not an ARGB value, and handing one to
     * Compose's `Color(Int)` makes a number nobody chose. The colour is resolved from the
     * resource where it is drawn.
     */
    fun colorRes(): Int = when (this) {
        RUNNING -> R.color.status_running
        IDLE -> R.color.status_idle
        STOPPED -> R.color.status_stopped
    }
}

/**
 * One state of the app: what it says, and what its dot means.
 *
 * <p>The two are carried together on purpose: a screen that had to work the colour out
 * from the text would be guessing at a string, and a string is a thing that gets
 * translated.
 */
data class StatusLine(val text: String, val tone: StatusTone?)

/**
 * How many tiles are in a row.
 *
 * <p>Six, and the tiles share the width between them. A fixed width made the row as long
 * as the window wanted it to be: the same list showed eight tiles on a wide screen and
 * three on a narrow one, and every tile was the same size on both. Six to a row is the
 * same list everywhere, and the tiles are as big as the window allows.
 */
private const val TILE_COLUMNS = 6

/** The gap between two tiles. */
private val TILE_SPACING = 16.dp

/** The space at the sides of the grid. */
private val GRID_PADDING = 20.dp

/** The space above and below a group's rows. */
private val GRID_VERTICAL_PADDING = 12.dp

/** The space above a group's name. */
private val GROUP_HEADING_TOP = 14.dp

/** The space between the two groups, so they read as two lists and not one long one. */
private val GROUP_GAP = 32.dp

/**
 * The library screen.
 *
 * Every parameter is plain data or a callback: the screen draws, the activity decides. That
 * keeps the game's loading off the composition and keeps this file readable on its own.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    games: List<GameEntry>,
    armed: String,
    spoofed: Set<String>,
    mapperStatus: StatusLine,
    daemonStatus: StatusLine,
    catalogState: String,
    refreshing: Boolean,
    restartingDaemon: Boolean,
    onRefresh: () -> Unit,
    onRestartDaemon: () -> Unit,
    onFetch: () -> Unit,
    onImport: () -> Unit,
    onReset: () -> Unit,
    onDeviceManager: () -> Unit,
    onAbout: () -> Unit,
    onOpen: (GameEntry) -> Unit,
) {
    // The menu is the player's state: a rotation is not a reason to close it.
    var menuOpen by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_title)) },
                actions = {
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(
                                painterResource(R.drawable.ic_more),
                                contentDescription = stringResource(R.string.menu_more),
                            )
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.catalog_fetch)) },
                                onClick = {
                                    menuOpen = false
                                    onFetch()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.catalog_import)) },
                                onClick = {
                                    menuOpen = false
                                    onImport()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.catalog_reset)) },
                                onClick = {
                                    menuOpen = false
                                    onReset()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.menu_device_manager)) },
                                onClick = {
                                    menuOpen = false
                                    onDeviceManager()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.menu_about)) },
                                onClick = {
                                    menuOpen = false
                                    onAbout()
                                },
                            )
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            // The status strip on the left and the Device Manager at the top right, on
            // one line: the strip says what the port is doing and the button is the way
            // to the port's identity, and the identity is a thing of its own and not a
            // corner of the games.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = GRID_PADDING,
                        end = GRID_PADDING,
                        top = 8.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusStrip(
                    mapperStatus,
                    daemonStatus,
                    catalogState,
                    restartingDaemon,
                    onRestartDaemon,
                )
                Spacer(modifier = Modifier.weight(1f))
                DeviceManagerButton(onDeviceManager)
            }

            PullToRefreshBox(
                isRefreshing = refreshing,
                onRefresh = onRefresh,
                modifier = Modifier.fillMaxSize(),
            ) {
                // The player's own games are first, in their own rows, and the rest are
                // below them: the list somebody opens this screen for is the list of
                // the games they have already set up. Each group says which it is.
                //
                // One lazy grid, and the group headings are its own items: a hundred
                // games are not all composed to be looked at, and the page is one
                // scroll rather than a scroll inside a scroll.
                val mapped = games.filter { it.kind != null }
                val rest = games.filter { it.kind == null }
                LazyVerticalGrid(
                    columns = GridCells.Fixed(TILE_COLUMNS),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        horizontal = GRID_PADDING,
                        vertical = GRID_VERTICAL_PADDING,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(TILE_SPACING),
                    verticalArrangement = Arrangement.spacedBy(TILE_SPACING),
                ) {
                    if (mapped.isNotEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            GroupHeading(stringResource(R.string.games_mapped))
                        }
                        items(mapped, key = { it.pkg }) { game ->
                            GameTile(game, game.pkg == armed, game.pkg in spoofed, onOpen)
                        }
                    }
                    if (mapped.isNotEmpty() && rest.isNotEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Spacer(modifier = Modifier.height(GROUP_GAP))
                        }
                    }
                    if (rest.isNotEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            GroupHeading(stringResource(R.string.games_not_mapped))
                        }
                        items(rest, key = { it.pkg }) { game ->
                            GameTile(game, game.pkg == armed, game.pkg in spoofed, onOpen)
                        }
                    }
                }
            }
        }
    }
}

/**
 * The name of a group of games.
 *
 * <p>The groups are the list's structure, and this is what says which group is which:
 * the games that are mapped are above, the rest are below.
 */
@Composable
private fun GroupHeading(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = GROUP_HEADING_TOP, bottom = 4.dp),
    )
}

/** One line of the status strip: where the mapper is, where the daemon is, and the catalog. */
@Composable
private fun StatusStrip(
    mapperStatus: StatusLine,
    daemonStatus: StatusLine,
    catalogState: String,
    restartingDaemon: Boolean,
    onRestartDaemon: () -> Unit,
) {
    Card(
        modifier = Modifier.padding(bottom = 4.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(
                modifier = Modifier,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusChip(mapperStatus)
                StatusChip(daemonStatus)
                // The catalog is a fact, not a state: there is nothing running and nothing
                // idle about a list of presets, so it carries no dot.
                StatusChip(StatusLine(catalogState, null))
            }
            // The daemon is the one thing on this screen the player cannot wait out, so
            // it gets a button. It is a button and not a clickable chip because a chip
            // carries a state: a chip that ripples and does something else reads as a
            // label that is broken.
            if (daemonStatus.tone == StatusTone.STOPPED) {
                FilledTonalButton(
                    onClick = onRestartDaemon,
                    enabled = !restartingDaemon,
                    modifier = Modifier.padding(top = 8.dp),
                ) {
                    Text(stringResource(R.string.daemon_restart))
                }
            }
        }
    }
}

/**
 * The Device Manager's button.
 *
 * <p>The page that shows the port's identity and changes it. The button is on the home
 * screen as well as in the overflow menu, because the identity is a thing of its own and
 * not a corner of the games.
 *
 * <p>It is a little bigger than a menu item, and it carries the **devices** icon: the
 * picture says what the button is before the words are read, and the words are read
 * second.
 */
@Composable
private fun DeviceManagerButton(onClick: () -> Unit) {
    FilledTonalButton(
        onClick = onClick,
        modifier = Modifier.padding(bottom = 4.dp),
    ) {
        Icon(
            painter = painterResource(R.drawable.devices_24),
            contentDescription = null,
            modifier = Modifier.size(24.dp),
        )
        Text(
            text = stringResource(R.string.menu_device_manager),
            modifier = Modifier.padding(start = 10.dp),
            // The strip's own size: the chips read at titleMedium, and the button is
            // read from the same distance across the desk.
            style = MaterialTheme.typography.titleMedium,
        )
    }
}

/**
 * One chip of the status strip.
 *
 * <p>It is Material's own **AssistChip**, with the dot in the chip's leading icon slot --
 * which is what that slot is for. The chip was drawn by hand before, and it read as a
 * blocky label rather than as a part of the system.
 *
 * <p>The chip carries a state, not an action, so it is **disabled**: a chip that ripples
 * and does nothing is worse than one that reads as a label. A disabled chip is not
 * clickable and does not ripple, and its colours are set here so that it reads as the
 * strip's own label and not as a greyed-out control.
 *
 * <p>The dot in front of the text is the state. It is coloured, and it is small on
 * purpose: a big coloured blob would shout over the games, which are what the screen is
 * for.
 */
@Composable
private fun StatusChip(status: StatusLine) {
    AssistChip(
        onClick = {},
        enabled = false,
        label = {
            Text(text = status.text)
        },
        leadingIcon = {
            val tone = status.tone
            if (tone != null) {
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .background(colorResource(tone.colorRes()), CircleShape),
                )
            }
        },
        colors = AssistChipDefaults.assistChipColors(
            // The chip has a **body** of its own, and not only an outline: an outline in
            // the faint outline colour is nearly invisible on the light card, and a chip
            // whose boundary cannot be seen is a chip that cannot be read. The body is
            // the surface variant and the text is the on-surface variant, and that pair
            // is the one the system picks for a label on a filled surface -- in the
            // light theme and in the dark one.
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
            labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
            disabledLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
        ),
        border = AssistChipDefaults.assistChipBorder(
            enabled = true,
            borderColor = MaterialTheme.colorScheme.outlineVariant,
        ),
    )
}

/**
 * One game: its icon, its name and its package.
 *
 * <p>The icon is in the middle of the tile and the name and the package are under it, all
 * three centred: a tile that reads the way a launcher tile reads -- the picture first,
 * the name under it -- and not the way a list row reads.
 *
 * <p>There is no state chip on the tile. The list already says what it has to say: the
 * games that are mapped are in the first rows and the rest are below them, and a chip on
 * every tile repeated the same word eleven times.
 *
 * <p>Two things the groups cannot say sit on the tile itself. Which kind of input the
 * layout is written for -- a keyboard or a gamepad -- is a green glyph in the top corner
 * of the tile, and which game is running *right now* is a green dot on the bottom corner
 * of the game's own icon.
 */
@Composable
private fun GameTile(
    game: GameEntry,
    running: Boolean,
    spoofed: Boolean,
    onOpen: (GameEntry) -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onOpen(game) },
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box {
                    val icon = game.icon
                    if (icon != null) {
                        Image(
                            bitmap = remember(icon) { icon.toBitmap().asImageBitmap() },
                            contentDescription = null,
                            modifier = Modifier.size(56.dp),
                        )
                    }
                    if (running) {
                        // The game the mapper is armed for. A dot in the corner of the
                        // icon, the same dot the status strip uses.
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .offset(x = 6.dp, y = 6.dp)
                                .size(12.dp)
                                .background(
                                    colorResource(StatusTone.RUNNING.colorRes()),
                                    CircleShape,
                                ),
                        )
                    }
                }
                Text(
                    text = game.label,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = game.pkg,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // Which kind of input the layout is written for: a keyboard for the
            // desktop profile, a gamepad for the other one.
            //
            // It sits on the tile's own box, in its top corner, and it is big: a
            // small mark over the game's own art was easy to miss, and the two
            // profiles are the difference between playing with the keyboard and
            // playing with a controller.
            //
            // The mark wears the device's accent -- the same accent the eye on the
            // other corner wears. It used to be the running green, which is a
            // STATE colour and said nothing about the kind of input; and the green
            // was the app's own, so the tile did not follow the wallpaper the way
            // the rest of the system does.
            val kind = game.kind
            if (kind != null) {
                Icon(
                    painter = painterResource(kind.icon),
                    contentDescription = stringResource(kind.desc),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp)
                        .size(52.dp),
                )
            }
            // The app carries the port's identity: it is told it is another device, so
            // what it really is is hidden. The eye with the line through it is
            // Material's "visibility off", and it is in the corner the other badge is
            // not.
            //
            // An app whose identity is OFF carries no mark at all: the mark says what
            // is in force, and a mark on every tile would say nothing.
            if (spoofed) {
                Icon(
                    painter = painterResource(R.drawable.ic_visibility_off),
                    contentDescription = stringResource(R.string.spoof_tile_on),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(12.dp)
                        .size(22.dp),
                )
            }
        }
    }
}
