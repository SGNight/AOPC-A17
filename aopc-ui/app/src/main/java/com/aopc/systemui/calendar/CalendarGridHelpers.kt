// Copyright (C) 2026 The BoringDroid Project
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//      http://www.apache.org/licenses/LICENSE-2.0
package com.aopc.systemui.calendar

import java.util.Calendar
import java.util.TimeZone

/**
 * The month-grid arithmetic.
 *
 * A file of its own, and free of Android imports, because it is pure: the rules here are
 * the ones that decide which days a month shows and which month a chevron moves to, and
 * they are checked offline by tools/check-aopc-rules.sh.
 */
object CalendarGridHelpers {
    /** Begin-of-day timestamp (00:00:00.000) for [millis] in the device's default time zone. */
    fun startOfDay(millis: Long): Long {
        val cal = Calendar.getInstance(TimeZone.getDefault())
        cal.timeInMillis = millis
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    /**
     * The starts of the [count] days that begin at [millis].
     *
     * Adding 24 hours is not the same as adding a day. On a day that is 23 hours long (the
     * clocks spring forward) the fixed step lands at 01:00 of the next day, and on a 25-hour
     * day (they fall back) it lands at 23:00 of the SAME day, so the grid repeated one date
     * and skipped the next. Calendar.add() adds the day field and keeps the wall-clock time of
     * day, which is what a calendar grid wants.
     */
    fun startOfDays(millis: Long, count: Int): LongArray {
        val cal = Calendar.getInstance(TimeZone.getDefault())
        cal.timeInMillis = startOfDay(millis)
        val out = LongArray(count)
        for (i in 0 until count) {
            out[i] = cal.timeInMillis
            cal.add(Calendar.DAY_OF_MONTH, 1)
        }
        return out
    }

    /** Start of the day after [millis] -- the exclusive end of [millis]'s day. */
    fun endOfDay(millis: Long): Long = startOfDays(millis, 2)[1]

    /** First day rendered in a month grid: the Sunday on or before the first of the month. */
    fun monthGridStart(yearMonthMillis: Long): Long {
        val cal = Calendar.getInstance(TimeZone.getDefault())
        cal.timeInMillis = yearMonthMillis
        cal.set(Calendar.DAY_OF_MONTH, 1)
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        val daysBack = cal.get(Calendar.DAY_OF_WEEK) - Calendar.SUNDAY
        cal.add(Calendar.DAY_OF_MONTH, -daysBack)
        return cal.timeInMillis
    }

    /** Last millisecond rendered in a 6-row month grid starting at [gridStartMillis]. */
    fun monthGridEnd(gridStartMillis: Long): Long = startOfDays(gridStartMillis, GRID_DAYS + 1)[GRID_DAYS] - 1L

    /** Move the selected-month cursor by [monthsDelta] calendar months. */
    fun shiftMonth(yearMonthMillis: Long, monthsDelta: Int): Long {
        val cal = Calendar.getInstance(TimeZone.getDefault())
        cal.timeInMillis = yearMonthMillis
        cal.set(Calendar.DAY_OF_MONTH, 1)
        cal.add(Calendar.MONTH, monthsDelta)
        return cal.timeInMillis
    }

    const val GRID_DAYS = 42
}
