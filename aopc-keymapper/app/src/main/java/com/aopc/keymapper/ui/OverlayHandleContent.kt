package com.aopc.keymapper

/*
 * The screens live in ui/ but keep the app's own package on purpose.
 *
 * The engine, the wire format, the palette and the overlay are package-private, and the
 * screens read all of them. Making five classes public to satisfy a directory name would be
 * the worse trade; the package is what Java's access rules follow, not the folder.
 */

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp

/**
 * The handle's face: the app's own icon in Material's icon button.
 *
 * <p>It lives here and not in the pane that hosts it, and that is the arrangement the
 * editor's chrome uses too: the pane is the **root** of the composition and it provides the
 * theme ([AopcTheme]), and the drawing lives in a file of its own. A file that draws
 * Material's tokens and hosts a composition at the same time has to carry the theme itself,
 * or Compose falls back to the light baseline and the panel goes pale -- which is what the
 * lint in `tools/precheck-lint.py` checks.
 *
 * <p>The button is 48 dp: Material's own minimum touch target, and the handle is the one
 * control the player has to hit to get the overlay back. The icon is drawn inside it at
 * 40 dp, and it is an [Image] and not an `Icon`, so it keeps the colours the app's icon
 * has instead of being flattened into the theme's colour.
 */
@Composable
fun HandleContent(
    icon: ImageBitmap,
    description: String,
    onTapped: () -> Unit,
) {
    IconButton(
        onClick = { onTapped() },
        modifier = Modifier.size(48.dp),
    ) {
        Image(
            bitmap = icon,
            contentDescription = description,
            contentScale = ContentScale.Fit,
            modifier = Modifier.size(40.dp),
        )
    }
}
