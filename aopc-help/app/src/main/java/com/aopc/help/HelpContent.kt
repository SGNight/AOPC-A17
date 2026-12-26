package com.aopc.help

/*
 * Reading the articles.
 *
 * The articles are files in the APK's assets, so reading one is a file read and a
 * parse. Both happen off the main thread: the guide opens on the frame it is asked
 * for, and a phone-class device should not feel the difference between an article
 * that was cached and one that was not.
 *
 * Nothing here reads the device. The app has no permission and asks for none: the
 * guide is a set of text files, and a text file is all it ever looks at.
 */

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The blocks of one article, parsed. */
suspend fun loadArticle(context: Context, article: Article): List<Block> =
    withContext(Dispatchers.IO) {
        val text = context.assets.open(article.asset).bufferedReader().use { it.readText() }
        Markdown.parse(text)
    }

/**
 * Every article's plain text, for the search.
 *
 * The whole guide is a few tens of kilobytes, so the index is read once, when the
 * search is opened, and kept for as long as the app is alive. An article that cannot
 * be read is indexed as empty rather than as a failure: one missing file must not
 * take the search down with it.
 */
suspend fun loadAllText(context: Context): Map<String, String> =
    withContext(Dispatchers.IO) {
        val out = HashMap<String, String>(HelpCatalog.articles.size)
        for (article in HelpCatalog.articles) {
            out[article.id] = runCatching {
                context.assets.open(article.asset).bufferedReader().use { it.readText() }
            }.getOrDefault("")
        }
        out
    }

/** One article the search found, and the line of it that matched. */
data class SearchHit(
    val article: Article,
    val snippet: String,
)
