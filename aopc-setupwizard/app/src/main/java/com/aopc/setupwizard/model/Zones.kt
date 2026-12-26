package com.aopc.setupwizard.model

import java.util.TimeZone
import kotlin.math.abs

/**
 * The timezone list.
 *
 * There are six hundred of them, and the person setting the machine up has to
 * find one of them, so the list is read **by the offset, from zero upward**:
 * the zone that is a little ahead of UTC comes first, then the ones further
 * ahead, and the ones behind UTC come after it, the closest to UTC first.
 * The offset is what the person actually knows ("UTC+1"), so it is what the
 * list is ordered by -- not the alphabet, which says nothing about where the
 * person is.
 *
 * The list can also be searched by the city, by the region and by the offset.
 */
object Zones {

    /**
     * The zones that match the query: the region, the city, the whole id, or
     * the offset.
     *
     * The order is the same either way: by the offset, from zero upward.
     */
    fun filter(zones: List<String>, query: String): List<String> {
        val needle = query.trim().lowercase()
        val matching = if (needle.isEmpty()) {
            zones
        } else {
            zones.filter { zone ->
                zone.lowercase().contains(needle) ||
                    zone.substringAfterLast('/').lowercase().contains(needle) ||
                    offsetOf(zone).lowercase().contains(needle)
            }
        }
        // The offset of every zone, once: the sort below asks for it again
        // and again, and a zone's offset is not free to look up.
        val now = System.currentTimeMillis()
        return matching
            .map { it to minutesOf(it, now) }
            .sortedWith(
                compareBy<Pair<String, Int>> { it.second < 0 }
                    .thenBy { abs(it.second) }
                    .thenBy { it.first },
            )
            .map { it.first }
    }

    /**
     * The zone as the list shows it: its own name and its offset.
     *
     * "Africa/Abidjan (UTC+0)" -- the full name, so the search box can hold
     * the same thing the rows hold.
     */
    fun labelOf(zone: String): String = zone + " (" + offsetOf(zone) + ")"

    /**
     * The zone's offset from UTC, as the person choosing reads it.
     *
     * "UTC+0", "UTC+5:30", "UTC-8" -- the compact form, because the point of
     * it is to be read at a glance beside the region's name.
     *
     * The offset is the one the zone has **now**: a zone that keeps daylight
     * saving time moves its offset twice a year, and the wizard is set up
     * once, in the season the person is in.
     */
    fun offsetOf(zone: String): String {
        val minutes = minutesOf(zone, System.currentTimeMillis())
        val sign = if (minutes < 0) "-" else "+"
        val hours = abs(minutes) / 60
        val rest = abs(minutes) % 60
        return if (rest == 0) {
            "UTC" + sign + hours
        } else {
            "UTC" + sign + hours + ":" + rest.toString().padStart(2, '0')
        }
    }

    /** The zone's offset from UTC, in minutes, at the given moment. */
    private fun minutesOf(zone: String, now: Long): Int =
        TimeZone.getTimeZone(zone).getOffset(now) / 60000
}
