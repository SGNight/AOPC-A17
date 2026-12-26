package com.aopc.help

/*
 * The article screen and the reader.
 *
 * An article is a list of blocks, and the reader turns each block into one piece of
 * the page. The blocks come from Markdown.kt and are plain data, so the reader has no
 * state of its own and nothing to keep in step with anything else.
 *
 * The page is a scrolling column and not a lazy list: an article is a page of text,
 * and a lazy list would buy nothing over a column that is measured once.
 */

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** One article, read from the assets and rendered. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArticleScreen(article: Article, onOpenArticle: (String) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()

    // The articles on either side of this one, in the order the guide reads.
    val previous = remember(article.id) { HelpCatalog.neighbour(article, -1) }
    val next = remember(article.id) { HelpCatalog.neighbour(article, 1) }

    var blocks by remember(article.id) { mutableStateOf<List<Block>?>(null) }
    var failed by remember(article.id) { mutableStateOf(false) }

    LaunchedEffect(article.id) {
        val loaded = runCatching { loadArticle(context, article) }.getOrNull()
        blocks = loaded
        failed = loaded == null
    }

    // How far down the page the reader is. It is what the bar under the app bar shows.
    val progress by remember {
        derivedStateOf {
            val max = scroll.maxValue
            if (max <= 0) 1f else (scroll.value.toFloat() / max).coerceIn(0f, 1f)
        }
    }
    // The way back to the top, once the reader is far enough down for it to matter.
    val deep by remember {
        derivedStateOf { scroll.value > 600 }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Text(
                            text = article.title,
                            maxLines = 1,
                            style = MaterialTheme.typography.titleMedium,
                        )
                    },
                    navigationIcon = { BackArrow(onBack) },
                    actions = {
                        // The way on, for a reader who would rather read on than go
                        // back. The last article has no next, and then it is not there.
                        if (next != null) {
                            IconButton(onClick = { onOpenArticle(next.id) }) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = stringResource(R.string.article_next),
                                    modifier = Modifier.size(28.dp),
                                )
                            }
                        }
                    },
                )
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        floatingActionButton = {
            AnimatedVisibility(
                visible = deep,
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                SmallFloatingActionButton(
                    onClick = { scope.launch { scroll.animateScrollTo(0) } },
                ) {
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowUp,
                        contentDescription = stringResource(R.string.back_to_top),
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(scroll),
        ) {
            Column(Modifier.padding(horizontal = 22.dp)) {
                Spacer(Modifier.height(8.dp))
                when {
                    failed -> Text(
                        text = stringResource(R.string.article_failed),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.error,
                    )

                    blocks == null -> Text(
                        text = stringResource(R.string.article_loading),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    else -> {
                        // The article's own title is in the app bar already, and the
                        // first line of the body is usually that same title: showing it
                        // twice is the one piece of the page that is decoration.
                        val list = blocks!!
                        val shown = if (list.firstOrNull() is Block.Heading &&
                            (list.first() as Block.Heading).text.trim() == article.title.trim()
                        ) {
                            list.drop(1)
                        } else {
                            list
                        }
                        shown.forEach { block ->
                            BlockView(block)
                        }
                        ArticleFooter(previous = previous, next = next, onOpen = onOpenArticle)
                    }
                }
                Spacer(Modifier.height(48.dp))
            }
        }
    }
}

/** One block of an article. */
@Composable
private fun BlockView(block: Block) {
    when (block) {
        is Block.Heading -> {
            if (block.level <= 2) {
                // A section: the rule in the margin is what tells the reader where a
                // section starts without the heading having to shout.
                Row(
                    modifier = Modifier.padding(top = 26.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .width(4.dp)
                            .height(22.dp)
                            .background(
                                MaterialTheme.colorScheme.primary,
                                RoundedCornerShape(2.dp),
                            ),
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = inlineText(block.text, MaterialTheme.typography.titleLarge),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                }
            } else {
                Text(
                    text = inlineText(block.text, MaterialTheme.typography.titleMedium),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 18.dp, bottom = 4.dp),
                )
            }
        }

        is Block.Paragraph -> {
            Text(
                text = inlineText(block.text, MaterialTheme.typography.bodyLarge),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        }

        is Block.Bullets -> {
            Column(Modifier.padding(vertical = 5.dp)) {
                block.items.forEach { item ->
                    BulletRow(item)
                }
            }
        }

        is Block.Numbered -> {
            Column(Modifier.padding(vertical = 5.dp)) {
                block.items.forEachIndexed { index, item ->
                    NumberRow(index + 1, item)
                }
            }
        }

        is Block.Code -> CodeBlock(block.text)

        is Block.Note -> NoteBox(block.text)
    }
}

/** One bullet. */
@Composable
private fun BulletRow(text: String) {
    val style = MaterialTheme.typography.bodyLarge
    Row(
        modifier = Modifier.padding(vertical = 4.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .padding(top = 10.dp, end = 12.dp)
                .size(7.dp)
                .background(MaterialTheme.colorScheme.primary, CircleShape),
        )
        Text(
            text = inlineText(text, style),
            modifier = Modifier.weight(1f),
            style = style,
        )
    }
}

/** One numbered item: the number in a disc of its own, the way a list reads. */
@Composable
private fun NumberRow(number: Int, text: String) {
    val style = MaterialTheme.typography.bodyLarge
    Row(
        modifier = Modifier.padding(vertical = 4.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .padding(top = 2.dp, end = 12.dp)
                .size(24.dp)
                .background(MaterialTheme.colorScheme.secondaryContainer, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = number.toString(),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
        Text(
            text = inlineText(text, style),
            modifier = Modifier.weight(1f),
            style = style,
        )
    }
}

/** A fenced code block: monospaced, on its own surface, scrollable sideways. */
@Composable
private fun CodeBlock(text: String) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Text(
            text = text,
            modifier = Modifier
                .horizontalScroll(rememberScrollState())
                .padding(16.dp),
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

/** A callout: a note that is set apart from the text around it. */
@Composable
private fun NoteBox(text: String) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        shape = RoundedCornerShape(20.dp),
    ) {
        Row(Modifier.height(IntrinsicSize.Min)) {
            // The accent on the edge of the note: it is what makes a note a note.
            Box(
                modifier = Modifier
                    .width(5.dp)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.primary),
            )
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp)) {
                Text(
                    text = stringResource(R.string.note_label),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = inlineText(text, MaterialTheme.typography.bodyMedium),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }
    }
}

/**
 * One line of text, with its bold and code runs.
 *
 * The base style is left to the Text that draws the line: only the runs that differ
 * from it are pushed as span styles, so the line is in one style and the bold and the
 * code are the exceptions.
 */
@Composable
fun inlineText(text: String, style: TextStyle): AnnotatedString {
    val runs = remember(text) { Markdown.inline(text) }
    val codeBackground = MaterialTheme.colorScheme.surfaceContainerHighest
    // The code run is a little smaller than the text around it. An unspecified size
    // stays unspecified, and the base style decides it.
    val codeSize = if (style.fontSize == TextUnit.Unspecified) {
        TextUnit.Unspecified
    } else {
        style.fontSize * 0.9f
    }
    return remember(runs, style, codeBackground) {
        buildAnnotatedString {
            runs.forEach { run ->
                when (run) {
                    is Inline.Text -> append(run.text)

                    is Inline.Bold -> {
                        pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                        append(run.text)
                        pop()
                    }

                    is Inline.Italic -> {
                        pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                        append(run.text)
                        pop()
                    }

                    is Inline.Code -> {
                        pushStyle(
                            SpanStyle(
                                fontFamily = FontFamily.Monospace,
                                fontSize = codeSize,
                                background = codeBackground,
                            ),
                        )
                        append(run.text)
                        pop()
                    }
                }
            }
        }
    }
}
