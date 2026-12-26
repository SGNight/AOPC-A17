package com.aopc.help

/*
 * The app's root: the screens, and the navigation between them.
 *
 * There are four kinds of screen -- the table of contents, a section, an article and
 * the search -- and the stack of where the user has been is one string. There is no
 * navigation library here, and there is no need for one: the stack is a list of route
 * names, and the back button pops the last one.
 *
 * The stack is kept in a rememberSaveable, so a rotation does not throw the user back
 * to the table of contents, and the process being killed and restored does not either.
 *
 * This is its own file and not part of the activity, because the activity is the
 * composition root: the root applies the theme, and the tree under it draws from
 * that theme rather than naming a token of its own.
 */

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext

/** The route of the table of contents. */
private const val ROUTE_HOME = "home"

/** The route of the search. */
private const val ROUTE_SEARCH = "search"

/** The prefix of a section's route; the section's id follows it. */
private const val ROUTE_SECTION = "s:"

/** The prefix of an article's route; the article's id follows it. */
private const val ROUTE_ARTICLE = "a:"

@Composable
fun HelpApp() {
    val context = LocalContext.current

    // The stack, as one string: "home|a:brightness|s:system".
    var stack by rememberSaveable { mutableStateOf(ROUTE_HOME) }
    var query by rememberSaveable { mutableStateOf("") }

    // The search index: every article's plain text, read when the search is opened.
    var index by remember { mutableStateOf<Map<String, String>>(emptyMap()) }

    val routes = remember(stack) { stack.split("|").filter { it.isNotEmpty() } }
    val current = routes.lastOrNull() ?: ROUTE_HOME

    val push: (String) -> Unit = { route -> stack = (routes + route).joinToString("|") }
    val pop: () -> Unit = {
        stack = routes.dropLast(1).joinToString("|").ifEmpty { ROUTE_HOME }
    }

    BackHandler(enabled = routes.size > 1) { pop() }

    val results = remember(query, index) { search(query, index) }

    // The root surface. It does two things: it paints the background the way the
    // window's own theme paints it, so the two cannot disagree, and it sets the
    // content colour for everything under it.
    //
    // The content colour matters more than it looks. A Text that names no colour takes
    // the ambient one, and outside a Card or a Scaffold there is no ambient one --
    // LocalContentColor is black by default. The title on the table of contents was
    // black on a dark surface until this was here.
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
        when {
            current == ROUTE_HOME -> HomeScreen(
                sections = HelpCatalog.sections,
                onOpenSection = { push(ROUTE_SECTION + it) },
                // The quick answers carry a word, and the word is the query: a chip
                // that opens an empty search is a chip that does nothing.
                onOpenSearch = { word ->
                    query = word
                    push(ROUTE_SEARCH)
                },
            )

            current == ROUTE_SEARCH -> {
                LaunchedEffect(Unit) {
                    // The index is read once and kept. Opening the search a second
                    // time must not read the whole guide again.
                    if (index.isEmpty()) {
                        index = loadAllText(context)
                    }
                }
                SearchScreen(
                    query = query,
                    onQueryChange = { query = it },
                    results = results,
                    onOpenArticle = { push(ROUTE_ARTICLE + it) },
                    onBack = { pop() },
                )
            }

            current.startsWith(ROUTE_SECTION) -> {
                val section = HelpCatalog.section(current.removePrefix(ROUTE_SECTION))
                // A route that names nothing is a route that cannot happen; leave it
                // rather than showing an empty screen.
                LaunchedEffect(section) {
                    if (section == null) {
                        pop()
                    }
                }
                if (section != null) {
                    SectionScreen(
                        section = section,
                        onOpenArticle = { push(ROUTE_ARTICLE + it) },
                        onBack = { pop() },
                    )
                }
            }

            current.startsWith(ROUTE_ARTICLE) -> {
                val article = HelpCatalog.article(current.removePrefix(ROUTE_ARTICLE))
                LaunchedEffect(article) {
                    if (article == null) {
                        pop()
                    }
                }
                if (article != null) {
                    ArticleScreen(
                        article = article,
                        // The way on pushes onto the stack, so the back arrow walks
                        // back through the articles the reader has been through.
                        onOpenArticle = { push(ROUTE_ARTICLE + it) },
                        onBack = { pop() },
                    )
                }
            }
        }
    }
}

/**
 * The articles that match the query.
 *
 * The title and the summary are searched first, and the body only after them, so a
 * match on a title is ranked above a match somewhere in the last paragraph. The
 * snippet is a line of the body around the match, so a reader knows what was found
 * before opening the page.
 */
private fun search(query: String, index: Map<String, String>): List<SearchHit> {
    val q = query.trim()
    if (q.isEmpty()) {
        return emptyList()
    }
    // A match on the title is ranked above a match on the summary, and a
    // match on the summary above one in the body.  Inside a rank the articles
    // keep the order of the guide: the sort is stable, so a stable sort is
    // what keeps it.
    val hits = ArrayList<Pair<Int, SearchHit>>()
    for (article in HelpCatalog.articles) {
        val body = index[article.id] ?: ""
        when {
            article.title.contains(q, ignoreCase = true) ->
                hits.add(Pair(0, SearchHit(article, "")))
            article.summary.contains(q, ignoreCase = true) ->
                hits.add(Pair(1, SearchHit(article, "")))
            body.contains(q, ignoreCase = true) ->
                hits.add(Pair(2, SearchHit(article, snippet(body, q))))
        }
    }
    return hits.sortedBy { it.first }.map { it.second }
}

/**
 * The line of the body around the match.
 *
 * The snippet starts at the beginning of the line the match is on, not at a fixed
 * number of characters before it: a snippet that starts in the middle of a word is
 * noise, and a snippet that starts with a heading marker or a bullet is a snippet
 * that shows the reader the markup instead of the sentence.
 */
private fun snippet(body: String, query: String): String {
    val at = body.indexOf(query, ignoreCase = true)
    if (at < 0) {
        return ""
    }
    val lineStart = body.lastIndexOf(NEWLINE, at).let { if (it < 0) 0 else it + 1 }
    val lineEnd = body.indexOf(NEWLINE, at + query.length).let {
        if (it < 0) body.length else it
    }
    var text = body.substring(lineStart, lineEnd).trim()
    // The markers at the head of the line are the writer's, not the reader's.
    text = text.trimStart('#', '>', '-', '*', ' ')
    if (text.length > 170) {
        text = text.take(167) + "..."
    }
    return text
}

/** The end of a line, written as a character so the file carries no escape. */
private const val NEWLINE = 10.toChar()
