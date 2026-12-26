package com.aopc.widgets;

import android.Manifest;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationManager;
import android.widget.RemoteViews;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The weather widget: where the machine is, its temperature, and the hours ahead.
 *
 * The reading is Open-Meteo, which needs no account and no key: a widget that needs a key is
 * a widget that stops working the day the key expires. Its terms are CC BY 4.0 and the
 * non-commercial free tier, which is what this port is.
 *
 * The place is not fixed in the code any more. A widget that always shows one hard-coded
 * city is a widget that is wrong for everyone who is not in that city, so the place comes
 * from the machine: its own location when it has one, and otherwise the place its public
 * address resolves to. Without a place there is nothing to show, and the widget shows
 * nothing at all: a reading for the wrong city is worse than no reading.
 *
 * The reading is cached, so a widget that cannot reach the network shows the last reading
 * and says when it was taken. A widget that renders nothing is indistinguishable from a
 * broken one. When the service cannot be reached the widget says so in its status line.
 * That error is rendered and not thrown: an exception in a widget takes the launcher down
 * with it.
 */
public class WeatherWidget extends AopcWidgetsProvider {

    /**
     * Where the machine is, when it does not say itself.
     *
     * A keyless, HTTPS service that answers with the coordinates and the city of the address
     * the request came from. The alternative, asking the user to type a city, needs a screen
     * this widget does not have.
     */
    private static final String URL_PLACE = "https://get.geojs.io/v1/ip/geo.json";

    private static final String URL_WEATHER =
            "https://api.open-meteo.com/v1/forecast?latitude=%s&longitude=%s"
                    + "&current=temperature_2m,weather_code&hourly=temperature_2m"
                    + "&forecast_days=1&timezone=auto";

    private static final String PREFS = "weather";
    private static final String KEY_READING = "reading";
    private static final String KEY_PLACE = "place";
    private static final String KEY_ERROR = "error";

    /**
     * How old a cached reading has to be before the widget stops calling it "updated".
     *
     * A widget with no network keeps showing the last reading, and after a couple of hours
     * that reading is no longer today's weather. Saying so is the difference between an
     * offline widget and a lying one.
     */
    private static final long STALE_MS = 2 * 60 * 60 * 1000L;

    /** How many hours ahead the strip shows. */
    private static final int HOURS = 4;

    /**
     * How far apart two places have to be before the cached reading belongs to somebody else.
     *
     * A tenth of a degree is about eleven kilometres: far enough that a machine that moved to
     * the next town does not show the old town's weather, near enough that the jitter in an
     * address-based place does not throw the reading away every time.
     */
    private static final double PLACE_EPSILON = 0.1;

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] appWidgetIds) {
        // Show what is cached straight away, then go and get a fresh one.
        for (int appWidgetId : appWidgetIds) {
            manager.updateAppWidget(appWidgetId, buildViews(context, appWidgetId));
        }

        // The update runs on the main thread and the network must not. goAsync() keeps the
        // broadcast alive until the work is done.
        final android.content.BroadcastReceiver.PendingResult pending = goAsync();
        new Thread(
                        () -> {
                            try {
                                refresh(context);
                            } catch (Exception e) {
                                // A failed fetch is not a crash: the widget keeps what it had.
                            } finally {
                                pending.finish();
                            }
                        })
                .start();
    }

    /**
     * Gets the place and the reading, and puts what it found on the screen.
     *
     * Nothing here throws: a widget that crashes takes the launcher down with it.
     */
    private void refresh(Context context) {
        Place place = resolvePlace(context);
        if (place == null) {
            // Neither the machine's own location nor its address, and no place was ever
            // found: there is nothing to show and nowhere to ask.
            writeError(context, null);
            render(context);
            return;
        }
        writePlace(context, place);

        String body = get(weatherUrl(place));
        if (body == null) {
            writeError(context, context.getString(R.string.aopc_widget_weather_error_offline));
            render(context);
            return;
        }

        Reading reading = parse(body);
        if (reading == null) {
            writeError(context, context.getString(R.string.aopc_widget_weather_error_answer));
            render(context);
            return;
        }

        reading.latitude = place.latitude;
        reading.longitude = place.longitude;
        reading.fetched = System.currentTimeMillis();
        write(context, reading);
        writeError(context, null);
        render(context);
    }

    /**
     * Where the machine is: its own location if it has one, otherwise the place its public
     * address resolves to, otherwise the place that was found last time.
     *
     * The address is the one that works on this port: the network location provider is off
     * and the passive provider has never seen a fix. The location is still asked for first,
     * because a machine that has one knows better than its address does.
     */
    private Place resolvePlace(Context context) {
        Place place = devicePlace(context);
        if (place != null) {
            return place;
        }
        place = addressPlace(context);
        if (place != null) {
            return place;
        }
        // The network may be down, or the address service may be unreachable. The place that
        // was found last time is still the best guess, and the cached reading belongs to it.
        return readPlace(context);
    }

    /** The machine's own location, when it has one and the app is allowed to ask. */
    private Place devicePlace(Context context) {
        if (context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            return null;
        }
        LocationManager manager =
                (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
        if (manager == null) {
            return null;
        }
        String[] providers = {
            LocationManager.NETWORK_PROVIDER,
            LocationManager.PASSIVE_PROVIDER,
            LocationManager.GPS_PROVIDER,
        };
        for (String provider : providers) {
            try {
                if (!manager.isProviderEnabled(provider)) {
                    continue;
                }
                Location location = manager.getLastKnownLocation(provider);
                if (location == null) {
                    continue;
                }
                Place place = new Place();
                place.latitude = location.getLatitude();
                place.longitude = location.getLongitude();
                place.source = "location";
                return place;
            } catch (SecurityException | IllegalArgumentException e) {
                // The permission went away, or the provider did.
            }
        }
        return null;
    }

    /** The place the machine's public address resolves to. */
    private Place addressPlace(Context context) {
        String body = get(URL_PLACE);
        if (body == null) {
            return null;
        }
        try {
            JSONObject object = new JSONObject(body);
            Place place = new Place();
            place.latitude = Double.parseDouble(object.getString("latitude"));
            place.longitude = Double.parseDouble(object.getString("longitude"));
            place.city = object.optString("city", "");
            place.source = "address";
            return place;
        } catch (Exception e) {
            // The answer was not the answer this service gives.
            return null;
        }
    }

    @Override
    RemoteViews buildViews(Context context, int appWidgetId) {
        String packageName = context.getPackageName();
        Place place = readPlace(context);
        Reading reading = read(context);
        String error = readError(context);

        // A reading that was taken somewhere else is nobody's weather.
        if (reading != null && place != null && !samePlace(reading, place)) {
            reading = null;
        }

        String title =
                place == null || place.city.isEmpty()
                        ? context.getString(R.string.aopc_widget_weather_label)
                        : place.city;
        RemoteViews views = buildShell(context, title, R.drawable.ic_aopc_weather);
        RemoteViews body = new RemoteViews(packageName, R.layout.widget_aopc_weather);

        // Emptied before the branch, not inside it: the launcher keeps the view tree between
        // updates, so a strip rendered from an earlier reading would stay on screen under
        // "--°" if the cache ever became unreadable.
        body.removeAllViews(R.id.aopc_widget_weather_hours);

        if (place == null) {
            // No place: nothing to show. Not a dash and not a message: the widget has no
            // weather to show and does not pretend otherwise.
            body.setTextViewText(R.id.aopc_widget_weather_temperature, "");
            body.setTextViewText(R.id.aopc_widget_weather_condition, "");
            body.setTextViewText(R.id.aopc_widget_weather_status, "");
        } else if (reading == null) {
            body.setTextViewText(R.id.aopc_widget_weather_temperature, "--°");
            body.setTextViewText(R.id.aopc_widget_weather_condition, "");
            body.setTextViewText(
                    R.id.aopc_widget_weather_status,
                    error != null
                            ? error
                            : context.getString(R.string.aopc_widget_weather_no_data));
        } else {
            body.setTextViewText(
                    R.id.aopc_widget_weather_temperature,
                    String.format(Locale.US, "%.0f°", reading.temperature));
            body.setTextViewText(R.id.aopc_widget_weather_condition, condition(reading.code));
            body.setTextViewText(
                    R.id.aopc_widget_weather_status,
                    error != null ? error : status(context, reading));

            for (Hour hour : reading.hours) {
                RemoteViews cell = new RemoteViews(packageName, R.layout.widget_aopc_weather_hour);
                cell.setTextViewText(R.id.aopc_widget_weather_hour_time, hour.time);
                cell.setTextViewText(
                        R.id.aopc_widget_weather_hour_temperature,
                        String.format(Locale.US, "%.0f°", hour.temperature));
                body.addView(R.id.aopc_widget_weather_hours, cell);
            }
        }

        setBody(views, body);
        return views;
    }

    /** The URL of the reading for a place. */
    private String weatherUrl(Place place) {
        return String.format(
                Locale.US,
                URL_WEATHER,
                String.format(Locale.US, "%.4f", place.latitude),
                String.format(Locale.US, "%.4f", place.longitude));
    }

    /**
     * Asks a service for an answer.
     *
     * @return the body, or null when the service could not be reached or did not answer
     */
    private String get(String url) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) URI.create(url).toURL().openConnection();
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(10000);
            connection.setRequestProperty("User-Agent", "AOPCWidgets/1.0");

            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) {
                return null;
            }

            StringBuilder body = new StringBuilder();
            try (BufferedReader reader =
                    new BufferedReader(
                            new InputStreamReader(
                                    connection.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    body.append(line);
                }
            }
            return body.toString();
        } catch (Exception e) {
            // The network is down, or the service is not answering.
            return null;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    /** Reads the service's answer. */
    private Reading parse(String json) {
        try {
            JSONObject root = new JSONObject(json);

            JSONObject current = root.getJSONObject("current");
            Reading reading = new Reading();
            reading.temperature = current.getDouble("temperature_2m");
            reading.code = current.getInt("weather_code");
            reading.time = current.getString("time").replace('T', ' ');

            JSONObject hourly = root.getJSONObject("hourly");
            JSONArray times = hourly.getJSONArray("time");
            JSONArray temperatures = hourly.getJSONArray("temperature_2m");

            // The first hour is the one that is going on now, so the strip starts after it.
            for (int i = 1; i < Math.min(times.length(), HOURS + 1); i++) {
                Hour hour = new Hour();
                // The last five characters are the hour and the minute.  A
                // substring(11, 16) throws on a timestamp that is shorter than
                // that, and the throw takes the whole reading with it -- the
                // temperature that was already read goes with it.
                String stamp = times.getString(i);
                hour.time = stamp.length() > 5 ? stamp.substring(stamp.length() - 5) : stamp;
                hour.temperature = temperatures.getDouble(i);
                reading.hours.add(hour);
            }
            return reading;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * What the weather code means.
     *
     * The codes are the WMO ones the service uses.
     */
    private String condition(int code) {
        if (code == 0) {
            return "Clear";
        }
        if (code <= 3) {
            return "Partly cloudy";
        }
        if (code == 45 || code == 48) {
            return "Fog";
        }
        if (code <= 57) {
            return "Drizzle";
        }
        if (code <= 67) {
            return "Rain";
        }
        if (code <= 77) {
            return "Snow";
        }
        if (code <= 82) {
            return "Showers";
        }
        if (code <= 86) {
            return "Snow showers";
        }
        return "Thunderstorm";
    }

    /** "Updated 12:45", or "Last reading: 12:45" once the reading is too old to be now. */
    private String status(Context context, Reading reading) {
        long age = System.currentTimeMillis() - reading.fetched;
        return age > STALE_MS
                ? context.getString(R.string.aopc_widget_weather_stale, reading.time)
                : context.getString(R.string.aopc_widget_weather_updated, reading.time);
    }

    /** Whether a reading was taken at the place the widget is showing. */
    private boolean samePlace(Reading reading, Place place) {
        return Math.abs(reading.latitude - place.latitude) < PLACE_EPSILON
                && Math.abs(reading.longitude - place.longitude) < PLACE_EPSILON;
    }

    /** Puts what was found on the screen. */
    private void render(Context context) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        int[] ids = manager.getAppWidgetIds(new ComponentName(context, getClass()));
        for (int id : ids) {
            manager.updateAppWidget(id, buildViews(context, id));
        }
    }

    /** The cached reading, or null if there has never been one. */
    private Reading read(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String raw = prefs.getString(KEY_READING, null);
        if (raw == null) {
            return null;
        }
        try {
            JSONObject object = new JSONObject(raw);
            Reading reading = new Reading();
            reading.temperature = object.getDouble("temperature");
            reading.code = object.getInt("code");
            reading.time = object.getString("time");
            reading.fetched = object.optLong("fetched", 0L);
            reading.latitude = object.optDouble("latitude", 0);
            reading.longitude = object.optDouble("longitude", 0);
            JSONArray hours = object.optJSONArray("hours");
            if (hours != null) {
                for (int i = 0; i < hours.length(); i++) {
                    JSONObject hour = hours.getJSONObject(i);
                    Hour h = new Hour();
                    h.time = hour.getString("time");
                    h.temperature = hour.getDouble("temperature");
                    reading.hours.add(h);
                }
            }
            return reading;
        } catch (Exception e) {
            return null;
        }
    }

    /** Caches the reading. */
    private void write(Context context, Reading reading) {
        try {
            JSONObject object = new JSONObject();
            object.put("temperature", reading.temperature);
            object.put("code", reading.code);
            object.put("time", reading.time);
            object.put("fetched", reading.fetched);
            object.put("latitude", reading.latitude);
            object.put("longitude", reading.longitude);
            JSONArray hours = new JSONArray();
            for (Hour hour : reading.hours) {
                JSONObject h = new JSONObject();
                h.put("time", hour.time);
                h.put("temperature", hour.temperature);
                hours.put(h);
            }
            object.put("hours", hours);
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_READING, object.toString())
                    .apply();
        } catch (Exception e) {
            // The reading could not be cached; the widget still shows it this time.
        }
    }

    /** The cached place, or null if there has never been one. */
    private Place readPlace(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String raw = prefs.getString(KEY_PLACE, null);
        if (raw == null) {
            return null;
        }
        try {
            JSONObject object = new JSONObject(raw);
            Place place = new Place();
            place.latitude = object.getDouble("latitude");
            place.longitude = object.getDouble("longitude");
            place.city = object.optString("city", "");
            place.source = object.optString("source", "");
            return place;
        } catch (Exception e) {
            return null;
        }
    }

    /** Caches the place. */
    private void writePlace(Context context, Place place) {
        try {
            JSONObject object = new JSONObject();
            object.put("latitude", place.latitude);
            object.put("longitude", place.longitude);
            object.put("city", place.city);
            object.put("source", place.source);
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_PLACE, object.toString())
                    .apply();
        } catch (Exception e) {
            // The place could not be cached; the reading is cached all the same.
        }
    }

    /** The last error, or null when there was none. */
    private String readError(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String error = prefs.getString(KEY_ERROR, null);
        return error == null || error.isEmpty() ? null : error;
    }

    /** Caches the last error, or clears it when there is none. */
    private void writeError(Context context, String error) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_ERROR, error == null ? "" : error)
                .apply();
    }

    /** Where the machine is. */
    private static class Place {
        double latitude;
        double longitude;
        /** The city, when the place came with one. */
        String city = "";
        /** "location" or "address": where the place came from. */
        String source = "";
    }

    /** One reading. */
    private static class Reading {
        double temperature;
        int code;
        String time = "";
        /** When this reading was fetched, so the widget can say when it is stale. */
        long fetched;
        /** Where the reading was taken. */
        double latitude;
        double longitude;
        final List<Hour> hours = new ArrayList<>();
    }

    /** One hour ahead. */
    private static class Hour {
        String time = "";
        double temperature;
    }
}
