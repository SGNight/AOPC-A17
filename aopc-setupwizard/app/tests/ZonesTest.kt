package com.aopc.setupwizard

import com.aopc.setupwizard.model.Zones
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The timezone list: six hundred zones, and the user has to find one of them.
 *
 * The grouping and the filter are rules, and a rule that is wrong shows up as a
 * list that cannot be searched -- which on the device looks like "the picker
 * does not work".
 */
class ZonesTest {

    private val zones = listOf(
        "Europe/London",
        "Europe/Berlin",
        "America/New_York",
        "Asia/Kolkata",
        "UTC",
    )

    @Test
    fun theFilterFindsACity() {
        assertEquals(
            listOf("Europe/London"),
            Zones.filter(zones, "london"),
        )
    }

    @Test
    fun theFilterFindsARegion() {
        // London is an hour behind Berlin the whole year, so the order holds
        // whatever the season is.
        assertEquals(
            listOf("Europe/London", "Europe/Berlin"),
            Zones.filter(zones, "europe"),
        )
    }

    @Test
    fun anEmptyFilterKeepsEveryZone() {
        assertEquals(zones.toSet(), Zones.filter(zones, "").toSet())
    }

    @Test
    fun theListIsReadByTheOffsetFromZeroUpward() {
        // The zones that keep the same offset the whole year, so the order
        // is the same whatever the season is: zero first, then the ones
        // further ahead of UTC, then the ones behind it, the closest first.
        val fixed = listOf(
            "Pacific/Honolulu",
            "Asia/Tokyo",
            "America/Bogota",
            "UTC",
            "Asia/Kolkata",
        )
        assertEquals(
            listOf(
                "UTC",
                "Asia/Kolkata",
                "Asia/Tokyo",
                "America/Bogota",
                "Pacific/Honolulu",
            ),
            Zones.filter(fixed, ""),
        )
    }

    @Test
    fun aFilteredListIsReadByTheOffsetToo() {
        assertEquals(
            listOf("Asia/Kolkata", "Asia/Tokyo"),
            Zones.filter(listOf("Asia/Tokyo", "Asia/Kolkata", "UTC"), "asia"),
        )
    }

    @Test
    fun aFilterThatMatchesNothingFindsNothing() {
        assertEquals(emptyList<String>(), Zones.filter(zones, "atlantis"))
    }

    @Test
    fun theOffsetIsReadInItsCompactForm() {
        assertEquals("UTC+0", Zones.offsetOf("UTC"))
        assertEquals("UTC+5:30", Zones.offsetOf("Asia/Kolkata"))
    }

    @Test
    fun theOffsetOfAZoneThatKeepsDaylightSavingMovesWithTheSeason() {
        // London is UTC+0 in the winter and UTC+1 in the summer: the wizard
        // shows the offset the zone has now, and never a wrong one.
        val offset = Zones.offsetOf("Europe/London")
        assertTrue(offset == "UTC+0" || offset == "UTC+1")
    }

    @Test
    fun theLabelIsTheZoneAndItsOffset() {
        // The row and the search box hold the same thing, so what is typed
        // and what is shown are one string.
        assertEquals("Asia/Kolkata (UTC+5:30)", Zones.labelOf("Asia/Kolkata"))
        assertEquals("UTC (UTC+0)", Zones.labelOf("UTC"))
    }

    @Test
    fun theFilterFindsAnOffset() {
        assertEquals(
            listOf("Asia/Kolkata"),
            Zones.filter(zones, "utc+5:30"),
        )
    }
}
