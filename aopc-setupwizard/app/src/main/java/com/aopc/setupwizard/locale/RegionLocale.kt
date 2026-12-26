package com.aopc.setupwizard.locale

import android.icu.util.ULocale
import com.aopc.setupwizard.model.Locales

/**
 * The language of a region.
 *
 * The region slide asks where the device is, and the answer carries a
 * language with it: Europe/Berlin is German, Asia/Tokyo is Japanese. So the
 * language the device ends up on is the one the region speaks.
 *
 * **Where the mapping comes from.** The platform's own ICU carries the data:
 * the country of a zone (`ULocale.getISOCountries` and the zones of each
 * country) and the language of a country (the likely subtags, which turn
 * "und-DE" into "de-DE"). Nothing here is written by hand, so a zone the
 * wizard has never heard of still finds its country.
 *
 * **And the tag that goes into the device** is the one the image carries:
 * "de-DE" when the framework has that locale, "de" when it does not. A tag
 * the image does not carry would configure a language the framework has no
 * strings for.
 */
object RegionLocale {

    /**
     * The language tag of the country the zone is in.
     *
     * Empty when the zone is in no country ("GMT", "UTC"), and empty when
     * the image carries no tag for that country's language: there is no
     * language to pick, and the language the person chose on the first
     * screen stands.
     */
    fun tagOf(zone: String, available: List<String>): String {
        val country = countryOf(zone)
        if (country.isEmpty()) return ""
        val language = languageOf(country)
        if (language.isEmpty()) return ""
        return Locales.tagFor(language, country, available)
    }

    /** The country of a zone, or an empty string when it is in none. */
    private fun countryOf(zone: String): String = zoneCountries[zone] ?: ""

    /**
     * The language of a country, by the platform's own likely subtags.
     *
     * "DE" -> "de", "JP" -> "ja", "IN" -> "en": the language a country is
     * written in, which is what a person setting the device up expects.
     */
    private fun languageOf(country: String): String {
        val locale = ULocale.addLikelySubtags(ULocale.forLanguageTag("und-" + country))
        return locale.language
    }

    /**
     * The zones of every country, as one map.
     *
     * The platform's ICU knows which zones belong to which country, but it
     * asks the question the other way round -- "the zones of Germany" -- so
     * the map is built once, from the list of countries, and cached.
     */
    private val zoneCountries: Map<String, String> by lazy {
        val map = HashMap<String, String>()
        for (country in ULocale.getISOCountries()) {
            for (zone in android.icu.util.TimeZone.getAvailableIDs(country)) {
                map[zone] = country
            }
        }
        map
    }
}
