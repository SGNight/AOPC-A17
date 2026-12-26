package com.aopc.setupwizard.model

import java.util.Locale

/**
 * The language list.
 *
 * The list is the locales the framework itself carries, and it is shown by
 * the name the person reads rather than by the tag: a list of tags is a list
 * of tags, and the person setting the language up is looking for "English
 * (United Kingdom)".
 *
 * Two things are taken out of it. The framework's pseudo-locales ("English
 * (Pseudo-Accents)", "Arabic (Pseudo-Bidi)") are its own test strings and
 * not a language anybody wants. And the bare language is left out when the
 * language has countries of its own: "English" beside "English (United
 * States)" and "English (United Kingdom)" is a choice nobody makes, and it
 * is the country's row that is meant. This is what the framework's own
 * locale picker does.
 */
object Locales {

    /** One language in the list: the tag it is written with, and the name it is read by. */
    data class LanguageEntry(val tag: String, val name: String)

    /**
     * The tag that speaks [language] in [country], out of the tags the image
     * carries.
     *
     * The country tag when the image has one ("de-DE"), the bare language
     * when it does not ("de"), and an **empty string** when the image carries
     * neither: a tag the image does not carry would configure a language the
     * framework has no strings for, so the caller keeps the language that was
     * already chosen.
     */
    fun tagFor(language: String, country: String, tags: List<String>): String {
        val exact = tags.firstOrNull { tag ->
            val locale = Locale.forLanguageTag(tag)
            locale.country == country && sameLanguage(locale.language, language)
        }
        if (exact != null) return exact
        val bare = tags.firstOrNull { tag ->
            val locale = Locale.forLanguageTag(tag)
            locale.country.isEmpty() && sameLanguage(locale.language, language)
        }
        return bare ?: ""
    }

    /**
     * Whether two codes are the same language.
     *
     * The image still spells a few languages the old way, and the platform's
     * ICU answers with the new ones: Hebrew is "iw" in the image and "he" in
     * ICU, Filipino is "tl" and "fil", Indonesian is "in" and "id", Yiddish
     * is "ji" and "yi". Without this, Israel's own language and the
     * Philippines' own language would be spelled in a tag the image does not
     * carry, and the device would come up in the wrong language.
     */
    private fun sameLanguage(a: String, b: String): Boolean =
        a == b || OLD_CODES[a] == b || OLD_CODES[b] == a

    /** The old code of a language, beside the one that replaced it. */
    private val OLD_CODES = mapOf(
        "he" to "iw",
        "id" to "in",
        "yi" to "ji",
        "fil" to "tl",
    )

    /** The name the language is read by, in the wizard's own language. */
    fun displayName(tag: String): String {
        val name = Locale.forLanguageTag(tag).getDisplayName(Locale.ENGLISH)
        return if (name.isBlank()) tag else name
    }

    /** The languages the person can pick, sorted by the name they are read by. */
    fun languages(tags: List<String>): List<LanguageEntry> {
        val usable = tags.filter { tag ->
            val locale = Locale.forLanguageTag(tag)
            locale.language.isNotEmpty() && !isPseudo(tag)
        }
        // The languages that have a country of their own: the bare language
        // is not shown for those, only the countries are.
        val withCountry = usable
            .filter { countryOf(it).isNotEmpty() }
            .map { languageOf(it) }
            .toSet()
        val entries = usable
            .filter { tag ->
                countryOf(tag).isNotEmpty() || languageOf(tag) !in withCountry
            }
            .map { LanguageEntry(it, displayName(it)) }
            .distinctBy { it.tag }
        return entries.sortedWith(
            compareBy<LanguageEntry, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
                .thenBy { it.tag },
        )
    }

    /** The languages that match the query: the name, or the tag behind it. */
    fun filter(entries: List<LanguageEntry>, query: String): List<LanguageEntry> {
        val needle = query.trim()
        if (needle.isEmpty()) {
            return entries
        }
        return entries.filter { entry ->
            entry.name.contains(needle, ignoreCase = true) ||
                entry.tag.contains(needle, ignoreCase = true)
        }
    }

    /**
     * The framework's own pseudo-locales.
     *
     * These two are the framework's test strings, and the framework's own
     * picker leaves them out too.
     */
    private fun isPseudo(tag: String): Boolean {
        val locale = Locale.forLanguageTag(tag)
        return (locale.language == "en" && locale.country == "XA") ||
            (locale.language == "ar" && locale.country == "XB")
    }

    private fun languageOf(tag: String): String = Locale.forLanguageTag(tag).language

    private fun countryOf(tag: String): String = Locale.forLanguageTag(tag).country
}
