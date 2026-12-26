package com.aopc.keymapper

/*
 * The screens live in ui/ but keep the app's own package on purpose.
 *
 * The engine, the wire format, the palette and the overlay are package-private, and the
 * screens read all of them. Making five classes public to satisfy a directory name would
 * be the worse trade; the package is what Java's access rules follow, not the folder.
 */

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/**
 * The key picker's field and its list, in Material 3.
 *
 * <p>It lives here and not in the pane that hosts it, and that is the arrangement the
 * editor's chrome and the mouse's panel use too: the pane is the **root** of the
 * composition and it provides the theme ([AopcTheme]), and the drawing lives in a file
 * of its own. A file that draws Material's tokens and hosts a composition at the same
 * time has to carry the theme itself, or Compose falls back to the light baseline and
 * the panel goes pale.
 *
 * <p>The list is a lazy one, because the platform knows several hundred keys and a
 * column that holds them all is a column that scrolls a long way before it finds
 * anything.
 */
@Composable
internal fun KeyPickerContent(
    rows: List<KeyPicker.Row>,
    query: String,
    onQueryChanged: (String) -> Unit,
    onPick: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 24.dp, top = 24.dp, end = 24.dp, bottom = 8.dp),
    ) {
        Text(
            text = stringResource(R.string.overlay_key),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChanged,
            placeholder = { Text(stringResource(R.string.overlay_key_search)) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 16.dp),
        )
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 400.dp),
        ) {
            items(rows) { row ->
                if (row.key == null) {
                    // A heading: the category's name, small and dim, and not a thing to
                    // tap.
                    Text(
                        text = row.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
                    )
                } else {
                    Text(
                        text = row.label,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onPick(row.key) }
                            .padding(vertical = 12.dp),
                    )
                }
            }
        }
    }
}
