package com.aopc.widgets;

import android.content.Context;
import android.database.Cursor;
import android.provider.CalendarContract;
import android.view.View;
import android.widget.RemoteViews;

import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.TextStyle;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * The calendar widget: today's date.
 *
 * It used to be the month as a grid of days, which is a third of a screen of bare numbers
 * for something a glance at the lock screen already says. What the widget is for is the
 * today: the day as the one number a card is about, the weekday, the month, and a dot when
 * the day has an event in the device's calendar.
 */
public class CalendarWidget extends AopcWidgetsProvider {

    /**
     * The views for one instance of the widget.
     *
     * @param context the widget's context
     * @param appWidgetId the widget instance being rendered
     */
    @Override
    RemoteViews buildViews(Context context, int appWidgetId) {
        LocalDate today = LocalDate.now();
        RemoteViews views =
                buildShell(
                        context,
                        context.getString(R.string.aopc_widget_calendar_label),
                        R.drawable.ic_aopc_calendar);
        setBody(views, buildToday(context, today));
        return views;
    }

    /** Today: the day, the weekday, the month, and the dot when there is an event. */
    private RemoteViews buildToday(Context context, LocalDate today) {
        RemoteViews body = new RemoteViews(context.getPackageName(), R.layout.widget_aopc_calendar);

        body.setTextViewText(
                R.id.aopc_widget_calendar_day, String.valueOf(today.getDayOfMonth()));
        body.setTextViewText(
                R.id.aopc_widget_calendar_weekday,
                today.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.getDefault()));
        body.setTextViewText(
                R.id.aopc_widget_calendar_month, monthTitle(context, YearMonth.from(today)));

        // The dot is the one thing a date-only card can still say about the day: an event
        // is what makes today different from any other day.
        boolean hasEvent =
                eventDays(context, today, today.plusDays(1)).contains(today.toEpochDay());
        body.setViewVisibility(
                R.id.aopc_widget_calendar_dot, hasEvent ? View.VISIBLE : View.INVISIBLE);
        return body;
    }

    /** "November 2026": the month on its own is ambiguous on a card that shows no year. */
    private String monthTitle(Context context, YearMonth month) {
        return context.getString(
                R.string.aopc_widget_calendar_month_year,
                month.getMonth().getDisplayName(TextStyle.FULL, Locale.getDefault()),
                month.getYear());
    }

    /**
     * The days in {@code [from, to)} that an event covers, as epoch days.
     *
     * A day is covered when an event *overlaps* it, not only when the event starts on it: an
     * event that began yesterday evening and runs into today is an event today.
     *
     * The permission is granted by the port's default permissions file, but a user can
     * revoke it, so this returns nothing rather than throwing when the query is refused.
     */
    private Set<Long> eventDays(Context context, LocalDate from, LocalDate to) {
        ZoneId zone = ZoneId.systemDefault();
        long windowStart = from.atStartOfDay(zone).toInstant().toEpochMilli();
        long windowEnd = to.atStartOfDay(zone).toInstant().toEpochMilli();
        Set<Long> days = new HashSet<>();

        Cursor cursor = null;
        try {
            cursor =
                    context.getContentResolver()
                            .query(
                                    CalendarContract.Events.CONTENT_URI,
                                    new String[] {
                                        CalendarContract.Events.DTSTART,
                                        CalendarContract.Events.DTEND
                                    },
                                    CalendarContract.Events.DTEND + ">? AND "
                                            + CalendarContract.Events.DTSTART + "<?",
                                    new String[] {
                                        String.valueOf(windowStart), String.valueOf(windowEnd)
                                    },
                                    null);
            if (cursor == null) {
                return days;
            }
            int startColumn = cursor.getColumnIndexOrThrow(CalendarContract.Events.DTSTART);
            int endColumn = cursor.getColumnIndexOrThrow(CalendarContract.Events.DTEND);
            while (cursor.moveToNext()) {
                LocalDate first =
                        Instant.ofEpochMilli(cursor.getLong(startColumn)).atZone(zone).toLocalDate();
                // An event that ends exactly at midnight does not reach into the next day.
                LocalDate last =
                        Instant.ofEpochMilli(cursor.getLong(endColumn) - 1).atZone(zone).toLocalDate();
                // Only the days of the window are collected, so an event that runs for months
                // cannot make this walk the calendar twice.
                for (LocalDate day = first.isBefore(from) ? from : first;
                        !day.isAfter(last) && day.isBefore(to);
                        day = day.plusDays(1)) {
                    days.add(day.toEpochDay());
                }
            }
        } catch (SecurityException e) {
            // The calendar permission was revoked. The widget still works; it just does not
            // show the event dot.
            return days;
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
        return days;
    }
}
