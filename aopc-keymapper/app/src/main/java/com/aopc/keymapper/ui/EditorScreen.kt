package com.aopc.keymapper

/*
 * The editor's chrome, in Compose.
 *
 * XtMapper's editor is a board with cards around it, and this is the port's version of
 * that: a top bar with the game's name, the row of round buttons, the black catalog
 * card of real game controls in the middle of the screen, and the options card at the
 * left edge.
 *
 * The board itself is not here: it is the picture of the game and it owns the drag, and it
 * stays a plain View. Every piece of chrome is its own ComposeView, so a touch that misses a
 * card reaches the board instead of being swallowed by a full-screen composition.
 */

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp

/**
 * The catalogue card's black.
 *
 * <p>It is the one black slab in the app, and it is XtMapper's own: the tiles are Panda's
 * art, and they are read on a black ground. It is deliberately not the scheme's surface --
 * the card sits over a running game, and a card that carried the app's own surface colour
 * would be a rectangle of grey over the picture.
 */
private val CATALOG_BLACK = Color.Black

/**
 * The catalogue's columns: five to a row.
 *
 * <p>It was six, and the owner said the drawer was too wide: six tiles side by side is
 * a row that reaches across the screen, and the card covers more of the game than the
 * catalogue needs. Five to a row, and the card is narrower with it -- the cap below
 * came down by the same fifth -- so a tile keeps the width it had and the name still
 * fits on one line.
 */
private const val CATALOG_COLUMNS = 5

/**
 * The catalogue's rows that are shown at once: three.
 *
 * <p>The card is a drawer over a running game, and a drawer that is half a screen tall
 * is a drawer that covers the game the player is trying to set a key on. Three rows
 * are the rows that fit above the game's own buttons; the rest of the catalogue is a
 * scroll, and the search is the way through it.
 */
private const val CATALOG_ROWS = 3

/**
 * The height of one row of tiles: the name's shape and the key under it.
 *
 * <p>It is a fixed number and not a measurement, so the grid's three rows are three
 * rows whatever the names say. The tile is **fixed to it** -- the row is as tall as
 * the tile in it, so a tile that is only as tall as its own text makes the row
 * shorter than the number and the fourth row peeks over the card's edge.
 *
 * <p>It is 96, because the tile carries its picture again: a circle with the control's art
 * in it, and the name's line under it -- the name and the key, which is on the right of the
 * name in a smaller size.
 */
private const val CATALOG_ROW_DP = 96

/** The gap between two rows of tiles. */
private const val CATALOG_ROW_GAP_DP = 6

/** The gap between two tiles side by side. */
private const val CATALOG_TILE_GAP_DP = 4

/**
 * The editor's top bar: the game's name, the counters, the settings and the one button that
 * closes it.
 *
 * <p>The settings gear is here and not in the row of round buttons under it: the gear is the
 * app's own settings, and the app's own settings belong at the top of the screen with the
 * title. The row under the bar is the game's controls, and it is one button wide now.
 */
@Composable
fun EditorTopBar(
    title: String,
    status: String,
    hint: String,
    onSettings: () -> Unit,
    onDone: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (status.isNotEmpty()) {
                    Text(
                        text = status,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (hint.isNotEmpty()) {
                    Text(
                        text = hint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            // The settings gear: Material's own icon button, so the target is 48dp and the
            // ripple is the platform's. The drawable carries its own tint, so it is an
            // `Image` and not an `Icon` -- an `Icon` would paint it in the content colour
            // and the drawable's own tint would be lost.
            IconButton(onClick = onSettings) {
                Image(
                    painter = painterResource(R.drawable.ic_settings),
                    contentDescription = stringResource(R.string.toggle_gear_desc),
                    modifier = Modifier.size(24.dp),
                )
            }
            TextButton(onClick = onDone) {
                Text(stringResource(R.string.overlay_done))
            }
        }
    }
}

/**
 * The row of round buttons, in XtMapper's order: the game controls.
 *
 * <p>There was a third, the speed dial, and it is gone: the mouse's sensitivity is a
 * control's own number and it is set on the control's sheet, which the dropdown opens.
 *
 * <p>There was a fourth, the shortcuts, and it is gone: it held five global shortcuts that
 * nothing could set.
 *
 * <p>There was a second, the gear, and it moved to the top bar: the gear opens the app's
 * own settings, and the app's own settings are at the top of the screen with the title.
 * The row is the game's own cards, and it is one button wide.
 */
@Composable
fun EditorToggleRow(catalogOpen: Boolean, onToggleCatalog: () -> Unit) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Material's own filled tonal icon button: the round button the editor has always
        // had, drawn by the component instead of by hand, so the pressed state, the shape and
        // the spacing are the platform's.
        FilledTonalIconButton(
            onClick = onToggleCatalog,
            colors = IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = if (catalogOpen) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHighest
                },
                contentColor = if (catalogOpen) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            ),
            // Material's minimum target: the editor's button is 48dp, so a fingertip finds
            // it without aiming.
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_expand),
                contentDescription = stringResource(R.string.toggle_expand_desc),
            )
        }
    }
}

/**
 * The catalog card: the game's own controls, the way Panda Mouse Pro's keymap picker shows
 * them.
 *
 * <p>Tiles that carry the control's own picture, its name and the key it binds, five to
 * a row, and the controls a shooter is played with in front of the player. The picture is
 * Panda Mouse Pro's own art for every control, and the name sits under it with the key on
 * the right of it -- so the line reads "Zoom (MOUSE RIGHT)". A control with no picture at
 * all is not left out: the tile is its name instead.
 *
 * <p>Every control is in the card. There was a "view more keys" button at the bottom, and
 * the rest of the controls were behind it: the palette is fifty-four controls, and a wall
 * of tiles is a wall to scroll through to find the fire. The button is gone and the field
 * is there instead -- a search box that narrows the card as the player types, so the
 * controls are all in front of the player and the one he wants is two letters away.
 *
 * <p>The card is in the alphabet by the name, because the name is what a player reads: the
 * tile that says "Aim" is next to the tile that says "Attack", and the key each of them
 * binds is on the tile's own line.
 *
 * <p>The card is black with 40dp corners, the way XtMapper's is, and it scrolls -- a field
 * the player has to type into to find a control is a field between the player and the
 * control.
 */
@Composable
fun CatalogCard(
    controls: List<GamePalette.Control>,
    iconOf: (String) -> Int,
    editorFocusable: Boolean,
    onSearchFocus: (Boolean) -> Unit,
    onPick: (GamePalette.Control) -> Unit,
    onMove: () -> Unit,
    onMacro: () -> Unit,
    onMultiply: () -> Unit,
    onOrder: () -> Unit,
    onTap: () -> Unit,
) {
    // The app's own controls come first: the movement and the macro have no key of their
    // own, and the Multiply, the Order and the Tap are the kinds of control the player
    // binds to a key -- not one of the palette's keys. They are pseudo-tiles here, the way
    // the movement and the macro are.
    // The app's own tiles: the ones the palette does not carry.
    //
    // The stick's own four keys are in front of the name: the first stick is WASD.
    // The name on the board stays "Move" -- this is the tile, and the tile is where the
    // player looks for what moves it.
    val move = CatalogTile(
        stringResource(
            R.string.catalog_move_label,
            stringResource(R.string.binding_move),
        ),
        R.drawable.ic_joystick,
        null,
        onMove,
    )
    val macro = CatalogTile(
        stringResource(R.string.catalog_macro),
        R.drawable.ic_swipe,
        null,
        onMacro,
    )
    val multiply = CatalogTile(
        stringResource(R.string.catalog_multiply),
        R.drawable.ic_multiply,
        KeyCatalog.display(MapDocument.MULTIPLY_KEY),
        onMultiply,
    )
    val order = CatalogTile(
        stringResource(R.string.catalog_order),
        R.drawable.ic_order,
        KeyCatalog.display(MapDocument.ORDER_KEY),
        onOrder,
    )
    val tap = CatalogTile(
        stringResource(R.string.catalog_tap),
        R.drawable.ic_tap,
        null,
        onTap,
    )
    // The palette's own controls, in the alphabet by the name.
    //
    // The icon is the control's own picture, and it is looked up by the name the
    // catalogue carries. A control with no picture -- one a game's own palette added
    // without one -- has no icon, and the tile is its **name** instead.
    val palette = GamePalette.sortedByName(controls)
    fun tile(control: GamePalette.Control) =
        CatalogTile(control.name, iconOf(control.icon), KeyCatalog.display(control.key)) {
            onPick(control)
        }
    // The row the drawer opens on: the stick, the look, the trigger, a plain key and the
    // scope. The app's own Move and Tap stand in it and the palette fills the gaps
    // between them, so the row is the same row for every game.
    val front = GamePalette.FrontRow.ORDER.mapNotNull { slot ->
        when (slot) {
            GamePalette.FrontRow.Slot.MOVE -> move
            GamePalette.FrontRow.Slot.TAP -> tap
            else -> GamePalette.FrontRow.control(palette, slot)?.let { tile(it) }
        }
    }
    // The rest of the drawer: the app's own other tiles, and then the palette's controls in
    // the alphabet -- without the ones the first row took.
    val taken = GamePalette.FrontRow.ORDER.mapNotNull { GamePalette.FrontRow.control(palette, it) }
    val all = front +
        listOf(macro, multiply, order) +
        palette.filterNot { taken.contains(it) }.map { tile(it) }

    // What the player has typed. It is the card's own state, so it goes when the card goes:
    // a search that is still filtering a card the player closed is a filter they cannot see.
    var query by remember { mutableStateOf("") }
    // The tiles that are shown: the ones that match what the player typed, and every one of
    // them when nothing has been typed. The search shortens the card; it does not open
    // anything over it.
    val tiles = if (query.isBlank()) {
        all
    } else {
        all.filter { GamePalette.matches(it.label, it.key, query) }
    }
    // The card goes back to the top when the search changes: the grid keeps its scroll
    // offset, and a list of four matches shown at the bottom of fifty-four is a list the
    // player has to scroll up to find.
    val gridState = rememberLazyGridState()
    LaunchedEffect(query) {
        gridState.scrollToItem(0)
    }

    Surface(
        color = CATALOG_BLACK,
        shape = RoundedCornerShape(40.dp),
        // As wide as the window allows, and no wider: wide enough for five columns of
        // tiles with their names on one line (a name that does not fit is a name the
        // player cannot read, and "Secondary weapon" is one of them), and capped so a
        // wider window does not pull the tiles apart. The cap is the drawer's width
        // over the game, and the card is a drawer: a wide one covers the buttons the
        // player is setting a key on.
        modifier = Modifier
            // The cap comes first, and the order matters: fillMaxWidth pushes the card's
            // minimum out to the window's width, and widthIn then has a minimum that is
            // already wider than the cap it was given -- so it cannot narrow the card and
            // the card spans the whole window. Capped first, the card is the window's
            // width when the window is narrow and the cap when it is wide.
            .widthIn(max = 800.dp)
            .fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            // The search. It is a field in the card, and it filters the card as the player
            // types.
            //
            // A field needs the keyboard, and the editor's window cannot take the focus
            // while the game is in front: the framework sends the mouse's button events to
            // the focused window, and the mapper's windows must not take the focus away from
            // the game. A window that cannot take the focus cannot take the keyboard either.
            // So the window takes the focus **while the player is searching** and gives it
            // back the moment the search is over -- see EditorPanel and OverlayWindows.
            CatalogSearch(
                query = query,
                editorFocusable = editorFocusable,
                onQueryChanged = { query = it },
                onSearchFocus = onSearchFocus,
            )
            // One lazy grid, and it is the scroll. The tiles used to be composed all at once
            // inside a column that scrolled inside the card: every tile of the catalogue was
            // built even when the card showed four rows.
            LazyVerticalGrid(
                columns = GridCells.Fixed(CATALOG_COLUMNS),
                state = gridState,
                modifier = Modifier
                    .padding(top = 12.dp)
                    // Exactly three rows, and the rest is a scroll: the card is a
                    // drawer over a running game, and a drawer that is half a screen
                    // tall covers the buttons the player is setting a key on.
                    .height(
                        (CATALOG_ROWS * CATALOG_ROW_DP +
                                (CATALOG_ROWS - 1) * CATALOG_ROW_GAP_DP).dp),
                horizontalArrangement = Arrangement.spacedBy(CATALOG_TILE_GAP_DP.dp),
                verticalArrangement = Arrangement.spacedBy(CATALOG_ROW_GAP_DP.dp),
            ) {
                items(tiles, key = { it.label + "|" + (it.key ?: "") }) { tile ->
                    CatalogTileCell(tile)
                }
            }
        }
    }
}

/**
 * The catalogue's search: a field that narrows the card as the player types.
 *
 * <p>The tap is taken at the **Initial** pointer pass, before anything else sees it, and it
 * is watched and not consumed: the field still gets the tap and still tries to focus itself.
 * The point of watching it here is that the field's own attempt cannot work -- the editor's
 * window is `FLAG_NOT_FOCUSABLE` until the mapper is told that the player is searching -- so
 * the window is asked to take the focus first and the field is focused again once it can.
 */
@Composable
private fun CatalogSearch(
    query: String,
    editorFocusable: Boolean,
    onQueryChanged: (String) -> Unit,
    onSearchFocus: (Boolean) -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }

    // The window can take the focus now, so the field can have it.
    LaunchedEffect(editorFocusable) {
        if (editorFocusable && !focused) {
            focusRequester.requestFocus()
        }
    }

    Surface(
        color = Color(0xFF141414),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(
                painter = painterResource(R.drawable.ic_search),
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            BasicTextField(
                value = query,
                onValueChange = onQueryChanged,
                singleLine = true,
                textStyle = TextStyle(
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = MaterialTheme.typography.bodyMedium.fontSize,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier
                    .padding(start = 10.dp)
                    .weight(1f)
                    .focusRequester(focusRequester)
                    .onFocusChanged { state ->
                        if (state.isFocused != focused) {
                            focused = state.isFocused
                            onSearchFocus(state.isFocused)
                        }
                    }
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                if (event.changes.any { it.changedToDown() }) {
                                    // The player is searching: the editor's window has to be
                                    // able to take the focus before the field can have it.
                                    onSearchFocus(true)
                                }
                            }
                        }
                    },
                decorationBox = { inner ->
                    if (query.isEmpty()) {
                        Text(
                            text = stringResource(R.string.catalog_search),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    inner()
                },
            )
            // The way out of the search. The button empties the field and gives the focus
            // back, and the editor's window takes the focus back from the game with it.
            if (query.isNotEmpty()) {
                IconButton(
                    onClick = {
                        onQueryChanged("")
                        focusManager.clearFocus()
                    },
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_close),
                        contentDescription = stringResource(R.string.catalog_search_clear),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

/**
 * One tile of the catalogue: the control's picture in a circle, and the name under it with
 * the key it binds on the right.
 *
 * <p>The picture is Panda Mouse Pro's own art, one vector per control, and it is what a
 * player looks for: the fire looks like a fire and the reload looks like a magazine. The
 * name is under it, and the key on the right of the name in a smaller size, so the line
 * reads "Zoom (MOUSE RIGHT)".
 *
 * <p>A control with **no** picture is not left out: the tile is the control's **name** in a
 * tonal shape instead, in the same box the circle and the name took, so the grid stays even.
 * A game's own palette can add a control without a picture, and a control the player cannot
 * see is a control they cannot pick.
 */
@Composable
private fun CatalogTileCell(tile: CatalogTile) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            // The tile is at least a whole row tall, so the row is a whole row tall
            // whatever the tile's own text measures. Without it the row is as tall as
            // its tallest tile -- which is a shade less than the number the grid's
            // height is computed from -- and the fourth row of the catalogue shows
            // over the card's bottom edge.
            .heightIn(min = CATALOG_ROW_DP.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (tile.icon != 0) {
            // The control's own picture: Panda's art, in Material's filled tonal icon
            // button, so the pressed state and the shape are the platform's.
            FilledTonalIconButton(
                onClick = tile.onClick,
                modifier = Modifier.size(56.dp),
            ) {
                Icon(
                    painter = painterResource(tile.icon),
                    contentDescription = tile.label,
                    modifier = Modifier.size(24.dp),
                )
            }
            // The name is in a box of its own height, so a name that takes two lines
            // does not make its row taller than the others.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(40.dp)
                    .padding(top = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                TileCaption(tile, MaterialTheme.colorScheme.onSurface)
            }
        } else {
            // No picture: the name is the tile. It is the face of the button, it is what
            // the player reads, and it takes the box the circle and the name took, so the
            // row is the same height as the rows that have a picture.
            FilledTonalButton(
                onClick = tile.onClick,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(CATALOG_ROW_DP.dp),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
            ) {
                TileCaption(tile, LocalContentColor.current)
            }
        }
    }
}

/**
 * The tile's line: the control's name, and the key it binds on the right of it.
 *
 * <p>The same line in both kinds of tile -- under the picture, and on the face of the tile
 * that has no picture. The colour is the caller's, because the line under the picture sits
 * on the card and the line on the tile sits inside the button.
 */
@Composable
private fun TileCaption(tile: CatalogTile, color: Color) {
    Text(
        text = tileCaption(tile.label, tile.key),
        style = MaterialTheme.typography.labelSmall,
        color = color,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.Center,
    )
}

/**
 * The tile's line: the control's name, and the key it binds on the right of it.
 *
 * <p>The key says what to press, and the icon and the name say what the control is. A tile
 * that said "Fire" and nothing else is a tile the player has to add before they can find out
 * that it is the left bracket, so the key is on the tile -- but on the **right of the name**
 * and in a **smaller** size, so the line reads "Zoom (MOUSE RIGHT)" and the name is still
 * the thing the eye lands on.
 */
@Composable
private fun tileCaption(label: String, key: String?): AnnotatedString {
    val labelSmall = MaterialTheme.typography.labelSmall
    return buildAnnotatedString {
        // The name: a third bigger than Material's own label size, because the name is
        // what the player reads the catalogue for.
        withStyle(SpanStyle(fontSize = labelSmall.fontSize * 1.35f)) {
            append(label)
        }
        if (!key.isNullOrEmpty()) {
            // The key: Material's own label size, which is smaller than the name's, and
            // in the row's own quiet colour.
            withStyle(SpanStyle(fontSize = labelSmall.fontSize)) {
                append(" (" + key + ")")
            }
        }
    }
}

/** One tile of the catalog card. */
private class CatalogTile(
    val label: String,
    /** The control's own picture, or zero when it has none. */
    val icon: Int,
    /** The key the control binds, or null for a control that has none yet. */
    val key: String?,
    val onClick: () -> Unit,
)

/**
 * The key-size slider: the size of every key of the layout, in dp.
 *
 * It is one number for the whole layout, because the keys of a layout are pressed in the
 * same hurry and with the same finger. The joystick is excluded from it -- that is the
 * stick's throw, not the size of a key.
 *
 * The thumb's position is kept by the shared slider and not read back from the mapper, for
 * the same reason the sensitivity slider keeps its own: the value that is committed when the
 * user lets go has to be the last one the drag reached.
 *
 * The track carries no ticks -- the shared slider is continuous -- but the number it holds
 * is a whole dp, so the largest key the layout allows is a number the thumb can reach.
 */
@Composable
private fun KeySizeSlider(
    sizeDp: Int,
    onChange: (Int) -> Unit,
    onRelease: (Int) -> Unit,
) {
    AopcSlider(
        label = stringResource(R.string.misc_key_size),
        value = sizeDp,
        valueRange = MapDocument.MIN_KEY_DP..MapDocument.MAX_KEY_DP,
        onChange = onChange,
        onRelease = onRelease,
    )
}

/**
 * The options card: the size of the keys, the pointer options and the overlay's own look.
 *
 * The four rows that used to be here are gone: "ctrl+wheel zooms", "ctrl+drag zooms", the
 * pointer mode and the touchpad input. They were drawn, they kept their value, and nothing
 * read them. The wheel is not lost with them -- it is a key the picker offers, so binding
 * WHEEL_UP to a control is how the wheel zooms.
 */
@Composable
fun MiscCard(
    keySize: Int,
    hideWhileAiming: Boolean,
    buttonOpacity: Int,
    crosshair: Boolean,
    crosshairSize: Int,
    hudItems: Set<String>,
    onOption: (String, Int) -> Unit,
    onSlider: (String, Int) -> Unit,
    onKeySize: (Int, Boolean) -> Unit,
    onHudItem: (String, Boolean) -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(28.dp),
    ) {
        Column(
            modifier = Modifier
                // The cap first: see the catalogue card for why the order matters.
                .widthIn(max = 360.dp)
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CardTitle(stringResource(R.string.toggle_gear_desc))
            KeySizeSlider(
                sizeDp = keySize,
                onChange = { onKeySize(it, false) },
                onRelease = { onKeySize(it, true) },
            )
            CheckRow(
                stringResource(R.string.misc_hide_while_aiming),
                hideWhileAiming,
            ) { onOption(EditorPanel.OPT_HIDE_WHILE_AIMING, if (it) 1 else 0) }
            // The HUD is the app's own panel and not the layout's, so it is a preference of
            // the player's: a game that wants the screen to itself gets it without the
            // frame rate counter over it.
            //
            // There is one switch per readout and not a switch for the panel as well: the
            // panel and the frame rate were two switches for one thing, and the player
            // asked for one. The panel is up while a readout is on and it goes away when
            // the last one is off -- a panel with nothing in it is a box on the game's
            // screen.
            CheckRow(
                stringResource(R.string.misc_show_fps),
                hudItems.contains(OverlayModels.HudRows.ITEM_FPS),
            ) { onHudItem(OverlayModels.HudRows.ITEM_FPS, it) }
            CheckRow(
                stringResource(R.string.misc_show_network),
                hudItems.contains(OverlayModels.HudRows.ITEM_NETWORK),
            ) { onHudItem(OverlayModels.HudRows.ITEM_NETWORK, it) }
            // How opaque the resting controls are over the game. A control that is pressed
            // or held is drawn at full strength: the resting one is the only thing that is
            // quiet, and this is how quiet the player wants it.
            //
            // The slider's own callback, not the option's: the value is written and applied
            // on every tick, and the thumb is the slider's own state. A tick that rebuilt
            // the whole card would compose every tile of the catalogue for one pixel of
            // drag.
            SliderRow(
                label = stringResource(R.string.misc_button_opacity),
                value = buttonOpacity,
                range = 0f..100f,
                onChange = { onSlider(EditorPanel.OPT_BUTTON_OPACITY, it) },
            )
            // The crosshair: the thing a mouse-driven shooter aims with, now that the
            // cursor goes away while the look is in force.
            CheckRow(
                stringResource(R.string.misc_crosshair),
                crosshair,
            ) { onOption(EditorPanel.OPT_CROSSHAIR, if (it) 1 else 0) }
            if (crosshair) {
                SliderRow(
                    label = stringResource(R.string.misc_crosshair_size),
                    value = crosshairSize,
                    range = 1f..100f,
                    onChange = { onSlider(EditorPanel.OPT_CROSSHAIR_SIZE, it) },
                )
            }
        }
    }
}

/**
 * A row of one name and a slider.
 *
 * <p>The thumb's position is kept by the shared slider and not read back from the mapper,
 * for the same reason the sensitivity slider keeps its own: the value that is committed when
 * the user lets go has to be the last one the drag reached.
 *
 * These two are percentages the player drags, and the shared slider hands back whole
 * numbers, so the last percent is reachable.
 */
@Composable
private fun SliderRow(
    label: String,
    value: Int,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Int) -> Unit,
) {
    AopcSlider(
        label = label,
        value = value,
        valueRange = range,
        onChange = onChange,
    )
}

/** A card's title. */
@Composable
private fun CardTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
    )
}

/** A row of one name and a checkbox. */
@Composable
private fun CheckRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Checkbox(checked = checked, onCheckedChange = onChange)
    }
}

