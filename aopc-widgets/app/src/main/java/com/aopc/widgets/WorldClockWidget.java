package com.aopc.widgets;

import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

/**
 * The world clock widget: one city at a time, sliding to the next.
 *
 * The time is a TextClock told which zone to show: it is the time of day there, and it
 * keeps ticking between the widget's updates -- a RemoteViews cannot hold a live view,
 * so the time has to come from something the framework ticks by itself.
 *
 * The offset is the city's offset from the device's own zone at the moment of the update.
 * It is the one thing that needs the update: a zone that changes its offset (daylight
 * saving) shifts the clock face by an hour until the next update catches up.
 *
 * The cities themselves live in [WorldClockService]: the body is a flipper, and a
 * flipper is a collection widget, which is filled by an adapter over a service.
 */
public class WorldClockWidget extends AopcWidgetsProvider {

    @Override
    RemoteViews buildViews(Context context, int appWidgetId) {
        RemoteViews views =
                buildShell(
                        context,
                        context.getString(R.string.aopc_widget_world_clock_label),
                        R.drawable.ic_aopc_world_clock);

        RemoteViews body = new RemoteViews(context.getPackageName(), R.layout.widget_aopc_world_clock);
        // The adapter over the service fills the flipper. The intent has to name the
        // service explicitly: a collection widget is bound by component, not by action.
        body.setRemoteAdapter(
                R.id.aopc_widget_clock_flipper, new Intent(context, WorldClockService.class));
        setBody(views, body);
        return views;
    }
}
