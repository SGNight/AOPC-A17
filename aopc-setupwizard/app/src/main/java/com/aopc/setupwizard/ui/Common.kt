package com.aopc.setupwizard.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aopc.setupwizard.R
import com.aopc.setupwizard.ScrollHost

/** How wide the wizard's column is at most. The screen is 1920 wide. */
private val WIZARD_WIDTH = 840.dp

/**
 * The frame every screen has.
 *
 * Material 3's own Scaffold: the content stands in the middle of the screen
 * and the button that goes to the next screen sits at the bottom of the
 * window, in the Scaffold's bottom bar. The port's screen is 1920 wide and
 * 1200 high, so a wizard that fills the top left corner of it reads as a
 * phone's layout stretched across a desktop -- everything is in the middle,
 * where the eye is.
 *
 * The Scaffold is also what gives the screen its colours. It hands the
 * content the scheme's own content colour, so a Text with no colour of its
 * own is the scheme's onSurface and not the black that a bare Column leaves
 * behind: the wizard's first version drew its title in black on the dark
 * window, and the title could not be read.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WizardFrame(
    title: String,
    subtitle: String,
    onBack: (() -> Unit)? = null,
    logo: (@Composable () -> Unit)? = null,
    action: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                tonalElevation = 3.dp,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 32.dp, vertical = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(48.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // The way back. The wizard hides the system bars, so the
                    // screen's own button is the only way back there is.
                    if (onBack != null) {
                        OutlinedButton(
                            onClick = onBack,
                            modifier = Modifier.height(56.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.back))
                        }
                    }
                    action()
                }
            }
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 32.dp, vertical = 32.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = WIZARD_WIDTH)
                    .fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // The mark, on the screen that opens the wizard.
                if (logo != null) {
                    logo()
                    Spacer(Modifier.height(24.dp))
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.headlineLarge,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(40.dp))
                content()
            }
        }
    }
}

/** The button that goes to the next screen. */
@Composable
fun WizardButton(label: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier
            .widthIn(max = 360.dp)
            .height(56.dp),
    ) {
        Text(text = label, style = MaterialTheme.typography.labelLarge)
    }
}

/**
 * The card that holds the part of the screen the person chooses from.
 *
 * The card is the wizard's one surface: it says where the choice is, it
 * carries the list's own background, and it is what makes the list read as
 * a list and not as a column of text.
 */
@Composable
fun ChoiceCard(content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
        shape = MaterialTheme.shapes.extraLarge,
    ) {
        Column(modifier = Modifier.padding(vertical = 8.dp)) {
            content()
        }
    }
}

/** The name of a section inside a card. */
@Composable
fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
    )
}

/**
 * How tall one row of a list is.
 *
 * A one-line Material list item is 56dp, and the lists are cut on a row
 * boundary, so this is the unit they are measured in.
 */
internal val RowHeight = 56.dp

/**
 * The room the list of choices takes.
 *
 * Eight rows of 56dp: the card's corner never cuts a row, and the screen has
 * room for them.
 */
internal val ListRoom = 448.dp

/**
 * One row of a list of choices: the name, and the radio button that says
 * which one it is.
 *
 * Material's own list item: the radio button at the end and the name in the
 * middle. The name is in the body size and not in the title size: the
 * wizard's own type scale is a desktop's, and a list of a hundred and
 * eighty names in the title size is a wall of capitals.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChoiceRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    ListItem(
        headlineContent = {
            Text(text = label, style = MaterialTheme.typography.bodyMedium)
        },
        trailingContent = {
            RadioButton(selected = selected, onClick = onClick)
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.selectable(selected = selected, onClick = onClick),
    )
}

/**
 * A list of choices, cut on a row boundary.
 *
 * A scrolling list that stops in the middle of a row looks like a drawing
 * error: the card's own corner cuts the last row's text in half. So the
 * list's height is a whole number of rows.
 */
@Composable
fun ChoiceList(
    room: Dp,
    content: LazyListScope.() -> Unit,
) {
    val rows = (room.value / RowHeight.value).toInt().coerceAtLeast(1)
    val state = rememberLazyListState()
    val host = LocalActivity.current as? ScrollHost
    // The touchpad's scroll. The framework does not give the app a scroll:
    // it puts a finger on the screen's corner and drags it, and the
    // distance the user scrolled is on the event's gesture axes. The list
    // is not under that finger, so the list does not move by itself. The
    // activity reads the distance and hands it over here.
    LaunchedEffect(host, state) {
        host?.pointerScroll?.collect { distance -> state.scrollBy(distance) }
    }
    LazyColumn(
        state = state,
        modifier = Modifier.height(RowHeight * rows),
        content = content,
    )
}

/**
 * The search box the two long lists share.
 *
 * The hint is a placeholder and not a floating label: the box holds the
 * choice itself ("en-US", "UTC+0"), and a label on a box that is never
 * empty sits on the outline in a way that reads as a mistake.
 */
@Composable
fun SearchBox(
    value: String,
    hint: String,
    supporting: String,
    clearLabel: String,
    onChange: (String) -> Unit,
    onClear: () -> Unit,
) {
    // The box holds the choice itself -- the name of the language, or the
    // name of the zone -- so what is in it is selected when the box takes the
    // focus: typing replaces it instead of appending to it, which is what a
    // search field does and what a person expects of one.
    var field by remember { mutableStateOf(TextFieldValue(value, TextRange(0, value.length))) }
    LaunchedEffect(value) {
        if (field.text != value) {
            field = TextFieldValue(value, TextRange(0, value.length))
        }
    }
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    LaunchedEffect(focused) {
        if (focused) {
            field = field.copy(selection = TextRange(0, field.text.length))
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        OutlinedTextField(
            value = field,
            onValueChange = {
                field = it
                onChange(it.text)
            },
            interactionSource = interaction,
            // The box is one line of the same list the rows below it are, so
            // it is written in the size they are written in: a search field
            // that is bigger than the list it filters reads as a title.
            textStyle = MaterialTheme.typography.bodyMedium,
            placeholder = { Text(hint, style = MaterialTheme.typography.bodyMedium) },
            leadingIcon = {
                Icon(imageVector = Icons.Filled.Search, contentDescription = null)
            },
            trailingIcon = {
                if (field.text.isNotEmpty()) {
                    IconButton(onClick = onClear) {
                        Icon(
                            imageVector = Icons.Filled.Clear,
                            contentDescription = clearLabel,
                        )
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(28.dp),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = supporting,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
