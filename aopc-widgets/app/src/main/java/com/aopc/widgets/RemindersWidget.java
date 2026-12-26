package com.aopc.widgets;

import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.widget.RemoteViews;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * The reminders widget: a short list of things to do, each with a tick box.
 *
 * The list lives in the provider's own SharedPreferences, as a JSON array of
 * {"text": ..., "done": ...}. The widget has no editing screen yet, so the list is only
 * changed by the tick boxes -- but the storage is the shape an editing screen would use.
 *
 * The tick boxes work through a PendingIntent that carries this receiver. The intent's data
 * URI is unique per row, because without that every tick box in the widget would collapse
 * into one intent and toggle the same item.
 */
public class RemindersWidget extends AopcWidgetsProvider {

    /** The broadcast a tick box sends. */
    static final String ACTION_TOGGLE = "com.aopc.widgets.REMINDER_TOGGLE";

    private static final String PREFS = "reminders";
    private static final String KEY_ITEMS = "items";

    /** How many rows the widget shows. */
    private static final int MAX_ROWS = 3;

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (!ACTION_TOGGLE.equals(intent.getAction())) {
            return;
        }

        int index = intent.getIntExtra(EXTRA_INDEX, -1);
        if (index >= 0) {
            toggle(context, index);
        }

        // Re-render every instance: the list is shared, so one instance being ticked off
        // changes all of them.
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        int[] ids = manager.getAppWidgetIds(new ComponentName(context, getClass()));
        for (int id : ids) {
            manager.updateAppWidget(id, buildViews(context, id));
        }
    }

    @Override
    RemoteViews buildViews(Context context, int appWidgetId) {
        String packageName = context.getPackageName();
        RemoteViews views =
                buildShell(
                        context,
                        context.getString(R.string.aopc_widget_reminders_label),
                        R.drawable.ic_aopc_reminders);

        List<Item> items = read(context);
        RemoteViews body = new RemoteViews(packageName, R.layout.widget_aopc_reminders);

        body.removeAllViews(R.id.aopc_widget_reminder_rows);
        if (items.isEmpty()) {
            RemoteViews empty = new RemoteViews(packageName, R.layout.widget_aopc_reminder_row);
            empty.setTextViewText(
                    R.id.aopc_widget_reminder_check, context.getString(R.string.aopc_widget_reminders_empty));
            empty.setBoolean(R.id.aopc_widget_reminder_check, "setEnabled", false);
            body.addView(R.id.aopc_widget_reminder_rows, empty);
        } else {
            for (int i = 0; i < Math.min(items.size(), MAX_ROWS); i++) {
                Item item = items.get(i);
                RemoteViews row = new RemoteViews(packageName, R.layout.widget_aopc_reminder_row);
                row.setTextViewText(R.id.aopc_widget_reminder_check, item.text);
                row.setBoolean(R.id.aopc_widget_reminder_check, "setChecked", item.done);
                // A ticked item is done, not deleted: it stays in the list, one tonal step
                // back, so the eye can skip it and the list does not renumber under a tap.
                row.setTextColor(
                        R.id.aopc_widget_reminder_check,
                        context.getColor(
                                item.done
                                        ? R.color.aopc_widget_on_surface_variant
                                        : R.color.aopc_widget_on_surface));
                row.setOnClickPendingIntent(
                        R.id.aopc_widget_reminder_check,
                        broadcast(context, ACTION_TOGGLE, appWidgetId, i));
                body.addView(R.id.aopc_widget_reminder_rows, row);
            }
        }

        setBody(views, body);
        return views;
    }

    /** Flips the done flag of one item and writes the list back. */
    private void toggle(Context context, int index) {
        List<Item> items = read(context);
        if (index >= items.size()) {
            return;
        }
        Item item = items.get(index);
        item.done = !item.done;
        write(context, items);
    }

    /** The stored list, in order. */
    private List<Item> read(Context context) {
        List<Item> items = new ArrayList<>();
        String raw = prefs(context).getString(KEY_ITEMS, null);
        if (raw == null) {
            return items;
        }
        try {
            JSONArray array = new JSONArray(raw);
            for (int i = 0; i < array.length(); i++) {
                JSONObject object = array.getJSONObject(i);
                items.add(new Item(object.getString("text"), object.optBoolean("done", false)));
            }
        } catch (JSONException e) {
            // The stored list is not readable. Start over rather than showing nothing
            // forever.
            return new ArrayList<>();
        }
        return items;
    }

    /** Writes the list back. */
    private void write(Context context, List<Item> items) {
        JSONArray array = new JSONArray();
        for (Item item : items) {
            JSONObject object = new JSONObject();
            try {
                object.put("text", item.text);
                object.put("done", item.done);
            } catch (JSONException e) {
                // A string and a boolean cannot fail to go into a JSONObject.
                continue;
            }
            array.put(object);
        }
        prefs(context).edit().putString(KEY_ITEMS, array.toString()).apply();
    }

    private SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** One reminder. */
    private static class Item {
        final String text;
        boolean done;

        Item(String text, boolean done) {
            this.text = text;
            this.done = done;
        }
    }
}
