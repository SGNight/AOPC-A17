package com.aopc.help

/*
 * The end of an article: the way back and the way on.
 *
 * The guide is one list, so the neighbours of an article are the articles on
 * either side of it in that list. The first article has no previous and the last
 * has no next, and the side that is missing is simply not there.
 */

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** The way back and the way on, at the end of an article. */
@Composable
fun ArticleFooter(previous: Article?, next: Article?, onOpen: (String) -> Unit) {
    Column(Modifier.padding(top = 30.dp)) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
            verticalAlignment = Alignment.Top,
        ) {
            if (previous != null) {
                Neighbour(
                    article = previous,
                    label = stringResource(R.string.article_previous_label),
                    icon = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    forward = false,
                    onClick = { onOpen(previous.id) },
                    modifier = Modifier.weight(1f),
                )
            }
            if (next != null) {
                Neighbour(
                    article = next,
                    label = stringResource(R.string.article_next_label),
                    icon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    forward = true,
                    onClick = { onOpen(next.id) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/** One neighbour: the button that opens it, and the article's own name under it. */
@Composable
private fun Neighbour(
    article: Article,
    label: String,
    icon: ImageVector,
    forward: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        TextButton(
            onClick = onClick,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = if (forward) Arrangement.End else Arrangement.Start,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!forward) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        modifier = Modifier.size(24.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                }
                Text(label)
                if (forward) {
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        }
        Text(
            text = article.title,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = if (forward) TextAlign.End else TextAlign.Start,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
    }
}
