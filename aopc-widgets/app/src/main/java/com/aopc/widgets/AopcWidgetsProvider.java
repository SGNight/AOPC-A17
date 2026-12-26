package com.aopc.widgets;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.widget.RemoteViews;

/**
 * The base of the port's widgets.
 *
 * Every widget is the same shape: a surface, a title, and a body the widget fills in. The
 * shell is built here so that all four read the same way, and each widget only has to say
 * what goes in the body.
 *
 * A widget is a RemoteViews, not a live view tree: the launcher inflates it in its own
 * process, and the widget can only change it by sending new RemoteViews. There is no
 * Compose here -- a widget's public API in this tree is View based.
 */
public class AopcWidgetsProvider extends AppWidgetProvider {

    /**
     * A PendingIntent for a broadcast this widget's own receiver handles.
     *
     * The data URI has to be unique per action, or the intents collapse into one and every
     * row of a list ends up doing the same thing -- the classic RemoteViews bug where every
     * checkbox toggles the same item.
     *
     * @param extra a number that tells the receiver which row or face this is for
     */
    PendingIntent broadcast(Context context, String action, int appWidgetId, int extra) {
        Intent intent = new Intent(context, getClass()).setAction(action);
        intent.setData(Uri.parse("com.aopc.widgets://" + action + "/" + appWidgetId + "/" + extra));
        intent.putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId);
        intent.putExtra(EXTRA_INDEX, extra);
        return PendingIntent.getBroadcast(
                context,
                0,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Which row, face or entry a broadcast is about. */
    static final String EXTRA_INDEX = "com.aopc.widgets.INDEX";

    /**
     * The surface, the title and an empty body.
     *
     * The body is added afterwards with addView(): a RemoteViews cannot include another
     * layout, so the shell and the body are two RemoteViews that are put together here.
     */
    static RemoteViews buildShell(Context context, String title) {
        return buildShell(context, title, R.drawable.ic_aopc_widgets);
    }

    /**
     * The surface, the title, the widget's glyph and an empty body.
     *
     * The glyph is a Material Symbols vector, tinted by the ImageView with the M3
     * onSurfaceVariant role, so it follows the scheme.
     */
    static RemoteViews buildShell(Context context, String title, int icon) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_aopc_shell);
        views.setTextViewText(R.id.aopc_widget_title, title);
        views.setImageViewResource(R.id.aopc_widget_icon, icon);
        return views;
    }

    /**
     * Puts the body into the shell.
     *
     * The container is emptied first, and that is not tidiness. The launcher keeps the
     * widget's view tree between updates and applies the new RemoteViews to it, so a
     * plain addView() *appends*: every update would leave the previous body in place
     * under the new one, and two copies of the same text would be drawn on top of each
     * other. The weather widget showed exactly that -- "Updated at ..." twice, on top of
     * itself -- because it renders twice, once from the cache and once after the fetch.
     */
    static void setBody(RemoteViews views, RemoteViews body) {
        views.removeAllViews(R.id.aopc_widget_body);
        views.addView(R.id.aopc_widget_body, body);
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] appWidgetIds) {
        for (int appWidgetId : appWidgetIds) {
            manager.updateAppWidget(appWidgetId, buildViews(context, appWidgetId));
        }
    }

    /**
     * The views for one instance of the widget.
     *
     * Overridden by each widget. The base renders the shell with no body, which is what a
     * widget with nothing to show yet looks like.
     */
    RemoteViews buildViews(Context context, int appWidgetId) {
        return buildShell(context, "");
    }
}
