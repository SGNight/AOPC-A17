// Copyright (C) 2026 The BoringDroid Project
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//      http://www.apache.org/licenses/LICENSE-2.0
package com.aopc.systemui.actioncenter

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Keeps [NotificationFeed] in step with the system's active notifications.
 *
 * This used to be half of a two-process design. AOPCUI ran in its own process
 * (`com.aopc.systemui`, uid 10094) beside SystemUI (uid 1000), so this service and the
 * action-center UI were separate processes holding separate copies of the per-process
 * [NotificationFeed] `object`, and every change had to be relayed across a broadcast bridge.
 *
 * AOPCUI is now a static library inside SystemUI, so both halves are the same process and the
 * bridge is gone: this writes straight into the feed the UI observes. That also means
 * [SbnSummary.contentIntent] survives, which the bridge dropped to `null` because it is not
 * parcelable in a broadcast -- so click-to-open now works, and it previously did not.
 *
 * A listener *service* is still required because the alternative,
 * `NotificationManager.addNotificationListener`, is backed by `INotificationListener`, a hidden
 * system API this library is not built against. It does need notification-listener access to be
 * granted, or the feed stays empty.
 */
class NotificationMirrorService : NotificationListenerService() {

    /**
     * Scope for re-reading the system's notifications.
     *
     * The query is a synchronous binder transaction into system_server that answers with
     * every posted notification, and mapping each one copies its picture and its content
     * intent. That is far too much work for the main thread of the SystemUI process, so
     * it runs on a background dispatcher and the result is published back on the main
     * one, where the flow's collectors live.
     */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        refresh()
        if (Log.isLoggable(TAG, Log.VERBOSE)) {
            Log.v(TAG, "connected — seeded ${NotificationFeed.flow.value.size} notifications")
        }
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
        NotificationFeed.clear()
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        // The scope belongs to this instance, so it goes when the listener does.
        scope.cancel()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val summary = sbn?.toSummary() ?: return
        NotificationFeed.upsert(summary)
        if (Log.isLoggable(TAG, Log.VERBOSE)) {
            Log.v(
                TAG,
                "posted key=${summary.key} title=${summary.title} " +
                    "feedSize=${NotificationFeed.flow.value.size}",
            )
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val key = sbn?.key ?: return
        NotificationFeed.remove(key)
        if (Log.isLoggable(TAG, Log.VERBOSE)) {
            Log.v(TAG, "removed key=$key feedSize=${NotificationFeed.flow.value.size}")
        }
    }

    /**
     * Read the system's notifications into the feed again.
     *
     * The feed is a mirror, and a mirror that was emptied -- by the panel's own "clear all",
     * or by a change made somewhere else -- keeps showing the old picture until the next
     * notification happens to be posted. Re-reading is the only way to be sure the panel shows
     * what the system holds.
     *
     * The query runs on the calling thread, so this is the path for the callers that are
     * not on the hot path: the listener's own connect, and the panel's "clear all". The
     * panel's open uses [refreshAsync] instead.
     */
    fun refresh() {
        NotificationFeed.replaceAll(readSummaries())
    }

    /**
     * Re-read the system's notifications into the feed, off the main thread.
     *
     * The panel opens with this, and opening the panel must not block: the query is a
     * binder transaction that answers with every posted notification, and mapping each
     * one copies its picture and its content intent. So the work runs on a background
     * dispatcher and the result is published on the main one, where the flow's collectors
     * live -- the panel already observes the flow, so the list arrives when it is ready.
     */
    private fun refreshAsync() {
        scope.launch {
            val seed = withContext(Dispatchers.IO) { readSummaries() }
            NotificationFeed.replaceAll(seed)
            // The panel is open, so what it now shows has been seen. Without this the
            // notifications that arrived while the panel was closed would count as unread
            // even though the user is looking at them.
            NotificationFeed.markAllSeen()
        }
    }

    /** The system's notifications, mapped into the feed's own summary shape. */
    private fun readSummaries(): List<SbnSummary> =
        activeNotifications?.map { it.toSummary() }.orEmpty()

    /**
     * Clear the notifications for real, and then show what is left.
     *
     * The panel's "clear all" used to empty the feed and nothing else: the notifications stayed
     * posted, so the stock shade kept listing them and the panel's list and the system's list
     * disagreed. Cancelling them through the listener binding is what makes both sides show the
     * same thing.
     *
     * The notifications the system will not let go of -- the ongoing ones, a foreground
     * service -- are left alone, exactly as the stock shade leaves them, and the feed is
     * re-read afterwards so the panel shows those and only those.
     */
    fun cancelAll() {
        val active = activeNotifications
        if (active == null) {
            // The listener is gone, so there is nothing to cancel and nothing to re-read.
            NotificationFeed.clear()
            return
        }
        val keys = active.filter { it.isDismissable() }.map { it.key }
        if (keys.isNotEmpty()) {
            cancelNotifications(keys.toTypedArray())
        }
        // The list now says what the system still holds, which is what the stock shade shows.
        refresh()
    }

    /** Whether the system will let this notification be dismissed. */
    private fun StatusBarNotification.isDismissable(): Boolean {
        val flags = notification.flags
        val blocking =
            Notification.FLAG_ONGOING_EVENT or
                Notification.FLAG_NO_CLEAR or
                Notification.FLAG_GROUP_SUMMARY
        return flags and blocking == 0
    }

    private fun StatusBarNotification.toSummary(): SbnSummary {
        val extras = notification.extras
        return SbnSummary(
            key = key,
            packageName = packageName,
            title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            body = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            postTime = postTime,
            largeIcon = notification.getLargeIcon(),
            contentIntent = notification.contentIntent,
        )
    }

    companion object {
        private const val TAG = "BdNotifMirror"

        /**
         * The running listener, or null when the service is not bound.
         *
         * A listener service is the only thing that can see other apps' notifications, so the
         * panel reaches the system through it rather than through `NotificationManager`, whose
         * `getActiveNotifications()` only ever answers for the calling package.
         */
        @Volatile private var instance: NotificationMirrorService? = null

        /**
         * Re-read the system's notifications into the feed.
         *
         * The re-read runs off the main thread and publishes on it, so the caller can
         * return straight away; see [refreshAsync].
         */
        fun resync() {
            instance?.refreshAsync()
        }

        /** Cancel the system's notifications, the way the stock shade's "clear all" does. */
        fun cancelAll() {
            val service = instance
            if (service == null) {
                // No listener: there is nothing to cancel, and the feed is all there is.
                NotificationFeed.clear()
            } else {
                service.cancelAll()
            }
        }
    }
}
