package com.aopc.setupwizard

import com.aopc.setupwizard.model.Locales
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The language list: the locales the framework itself carries.
 *
 * They are shown by the name the user reads and not by the tag, the bare
 * language is left out when the language has countries of its own, and the
 * framework's pseudo-locales are left out altogether.
 */
class LocalesTest {

    @Test
    fun theLanguagesAreSortedByTheNameTheyAreReadBy() {
        val names = Locales.languages(listOf("en-US", "en-GB")).map { it.name }
        assertEquals(names.sortedWith(String.CASE_INSENSITIVE_ORDER), names)
    }

    @Test
    fun theNameIsTheLanguagesOwnName() {
        assertTrue(Locales.displayName("en-GB").contains("English"))
    }

    @Test
    fun everyLanguageHasAName() {
        assertTrue(Locales.displayName("en-GB").isNotBlank())
        assertTrue(Locales.displayName("fr-FR").isNotBlank())
    }

    @Test
    fun theBareLanguageIsLeftOutWhenTheLanguageHasCountries() {
        val tags = Locales.languages(listOf("en", "en-US", "en-GB")).map { it.tag }
        assertFalse(tags.contains("en"))
        assertTrue(tags.contains("en-US"))
        assertTrue(tags.contains("en-GB"))
    }

    @Test
    fun aLanguageWithoutCountriesStays() {
        val tags = Locales.languages(listOf("af", "af-ZA")).map { it.tag }
        assertEquals(listOf("af-ZA"), tags)
    }

    @Test
    fun thePseudoLocalesAreLeftOut() {
        val tags = Locales.languages(listOf("en-XA", "ar-XB", "en-US")).map { it.tag }
        assertFalse(tags.contains("en-XA"))
        assertFalse(tags.contains("ar-XB"))
        assertTrue(tags.contains("en-US"))
    }

    @Test
    fun theRegionSpeaksInTheTagTheImageCarries() {
        val tags = listOf("de", "de-DE", "en", "en-US")
        assertEquals("de-DE", Locales.tagFor("de", "DE", tags))
        assertEquals("de", Locales.tagFor("de", "AT", tags))
    }

    @Test
    fun aLanguageTheImageDoesNotCarryIsNotOffered() {
        // The image carries no "ht" (Haitian Creole), so there is no tag to
        // offer: the caller keeps the language that was already chosen,
        // rather than putting the device in a language the framework has no
        // strings for.
        val tags = listOf("en", "en-US", "fr", "fr-FR")
        assertEquals("", Locales.tagFor("ht", "HT", tags))
    }

    @Test
    fun theOldCodeIsTheSameLanguage() {
        // The image still spells Hebrew "iw" and Filipino "tl"; the
        // platform's ICU answers with "he" and "fil". They are one language,
        // and the tag the image carries is the one that is used.
        val tags = listOf("iw", "iw-IL", "tl", "tl-PH")
        assertEquals("iw-IL", Locales.tagFor("he", "IL", tags))
        assertEquals("tl-PH", Locales.tagFor("fil", "PH", tags))
    }

    @Test
    fun theSearchFindsTheLanguageByItsName() {
        val entries = Locales.languages(listOf("en-US", "de-DE", "fr-FR"))
        val found = Locales.filter(entries, "german")
        assertEquals(listOf("de-DE"), found.map { it.tag })
    }

    @Test
    fun theSearchFindsTheLanguageByItsTagToo() {
        val entries = Locales.languages(listOf("en-US", "de-DE"))
        val found = Locales.filter(entries, "de-")
        assertEquals(listOf("de-DE"), found.map { it.tag })
    }
}
