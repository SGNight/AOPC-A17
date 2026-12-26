package com.aopc.widgets;

import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;
import android.widget.RemoteViewsService;

import java.time.Instant;
import java.time.ZoneId;
import java.util.Locale;

/**
 * The world clock's stack of cities.
 *
 * The widget shows one city at a time and slides to the next, and a widget's body is a
 * RemoteViews: the launcher inflates it in its own process and the widget can only change
 * it by sending new RemoteViews back. A flipper is a collection widget, and a collection
 * widget is filled by an adapter over a service -- this one -- rather than by addView().
 *
 * The city views are built here rather than in the provider because the flipper asks for
 * them one at a time, as it scrolls, and the provider is not running by then.
 */
public class WorldClockService extends RemoteViewsService {

    /** The cities, in the order they are shown. */
    static final String[] CITIES = {"Asia/Kolkata", "Europe/London", "America/New_York", "Asia/Tokyo"};

    /** The names, in the same order. */
    static final int[] CITY_NAMES = {
        R.string.aopc_widget_city_bengaluru,
        R.string.aopc_widget_city_london,
        R.string.aopc_widget_city_new_york,
        R.string.aopc_widget_city_tokyo
    };

    @Override
    public RemoteViewsFactory onGetViewFactory(Intent intent) {
        return new CityFactory(getApplicationContext());
    }

    /** One view per city. */
    private static class CityFactory implements RemoteViewsFactory {
        private final Context context;

        CityFactory(Context context) {
            this.context = context;
        }

        @Override
        public void onCreate() {}

        @Override
        public void onDataSetChanged() {}

        @Override
        public void onDestroy() {}

        @Override
        public int getCount() {
            return CITIES.length;
        }

        @Override
        public RemoteViews getViewAt(int position) {
            int index = Math.floorMod(position, CITIES.length);
            return face(context, CITIES[index], context.getString(CITY_NAMES[index]));
        }

        @Override
        public RemoteViews getLoadingView() {
            return null;
        }

        @Override
        public int getViewTypeCount() {
            return 1;
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public boolean hasStableIds() {
            return false;
        }
    }

    /** One city: its name, its time and its offset. */
    static RemoteViews face(Context context, String zoneId, String cityName) {
        String packageName = context.getPackageName();
        RemoteViews face = new RemoteViews(packageName, R.layout.widget_aopc_world_clock_face);
        face.setTextViewText(R.id.aopc_widget_clock_city, cityName);

        ZoneId zone = ZoneId.of(zoneId);

        // The zone is set on the TextClock at runtime: one layout serves all four cities.
        // setTimeZone is annotated @RemotableViewMethod, which is what RemoteViews
        // requires before it will call a method by name.
        face.setString(R.id.aopc_widget_clock_time, "setTimeZone", zoneId);

        face.setTextViewText(R.id.aopc_widget_clock_offset, offsetLabel(zone, Instant.now()));

        // The device's own zone is the one city worth emphasising: it is the one the user is
        // in, and the reference's widget set does the same thing -- one accent card among
        // neutral ones. The background and the colours are set on *every* face, not only on
        // the local one: the launcher reuses the views between updates, so a face that was
        // the accent would keep the accent after the user travels into another zone.
        boolean local = zone.equals(ZoneId.systemDefault());
        face.setInt(
                R.id.aopc_widget_clock_face,
                "setBackgroundResource",
                local ? R.drawable.aopc_widget_pill_primary : R.drawable.aopc_widget_pill);
        int timeColor =
                context.getColor(
                        local ? R.color.aopc_widget_on_primary : R.color.aopc_widget_primary);
        int labelColor =
                context.getColor(
                        local
                                ? R.color.aopc_widget_on_primary
                                : R.color.aopc_widget_on_surface_variant);
        face.setTextColor(R.id.aopc_widget_clock_city, labelColor);
        face.setTextColor(R.id.aopc_widget_clock_time, timeColor);
        face.setTextColor(R.id.aopc_widget_clock_offset, labelColor);
        return face;
    }

    /**
     * The city's offset from the device's own zone, as "+05:30" or "-04:00".
     *
     * The device's zone is the one the user is in, so that is the useful comparison.
     */
    private static String offsetLabel(ZoneId zone, Instant now) {
        ZoneId deviceZone = ZoneId.systemDefault();
        int deviceMinutes =
                deviceZone.getRules().getOffset(now).getTotalSeconds() / 60;
        int cityMinutes = zone.getRules().getOffset(now).getTotalSeconds() / 60;
        int difference = cityMinutes - deviceMinutes;

        // The sign comes from the difference, not from the hour field: a difference of -15
        // minutes truncates to 0 hours, and "%+03d" would then print "+00:15".
        int hours = Math.abs(difference) / 60;
        int minutes = Math.abs(difference) % 60;
        return String.format(
                Locale.US, "%s%02d:%02d", difference < 0 ? "-" : "+", hours, minutes);
    }
}
