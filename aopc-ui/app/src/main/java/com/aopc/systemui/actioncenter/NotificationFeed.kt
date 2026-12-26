// Copyright (C) 2026 The BoringDroid Project
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//      http://www.apache.org/licenses/LICENSE-2.0
package com.aopc.systemui.actioncenter

import android.app.PendingIntent
import android.graphics.drawable.Icon
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Immutable snapshot of a [StatusBarNotification], suitable for binding into the Compose-driven
 * action center UI. Held by [NotificationFeed].
 *
 * `key` matches [StatusBarNotification.getKey] and is used as the row identity: a re-post with the
 * same key replaces the existing entry.
 */
data class SbnSummary(
    val key: String,
    val packageName: String,
    val title: String?,
    val body: String?,
    val postTime: Long,
    /** The app's own picture for the notification, the one the stock shade shows on the right. */
    val largeIcon: Icon? = null,
    val contentIntent: PendingIntent?,
)

/**
 * Process-wide store of every [SbnSummary] currently posted to the system, mirrored from
 * [NotificationMirrorService]. The action center UI observes [flow] and re-renders on change.
 *
 * Holding this as an `object` rather than a bound-service interface lets the UI subscribe without
 * a binder hop: the mirror and the action center window are the same process, because AOPCUI is a
 * static library inside SystemUI.
 *
 * The list is sorted by post time, newest first, and is only ever touched on the main thread:
 * the listener delivers its callbacks there, and the panel reads and writes it there.
 */
object NotificationFeed {
    private val _flow = MutableStateFlow<List<SbnSummary>>(emptyList())

    /** Most-recent-first list of active notifications. */
    val flow: StateFlow<List<SbnSummary>> = _flow.asStateFlow()

    /**
     * Keys of the notifications the user has already looked at in the action center.
     *
     * The tray's bell shows the "unread" glyph while this set is missing something the feed
     * holds. Without it the glyph would mean "something is posted", which never clears on its
     * own: reading a notification does not dismiss it, so the bell would keep claiming to be
     * unread for as long as the notification existed.
     */
    private val seen = mutableSetOf<String>()
    private val _unreadCount = MutableStateFlow(0)

    /** How many posted notifications the user has not looked at yet. */
    val unreadCount: StateFlow<Int> = _unreadCount.asStateFlow()

    /**
     * How many entries of the feed the user has not looked at.
     *
     * A counter rather than a count over the whole list: the listener posts a notification
     * every few seconds, and each one used to copy the list, sort it and then walk it again
     * to work this number out, all on the main thread. The counter is adjusted as the list
     * changes instead, so a notification costs one scan and one copy.
     */
    private var unread = 0

    /** Replace the entire feed (used by the listener's initial sync). */
    fun replaceAll(items: List<SbnSummary>) {
        val sorted = items.sortedByDescending { it.postTime }
        // The whole list changed at once, so the count cannot be adjusted entry by entry:
        // it is recomputed here, once per re-read.
        unread = sorted.count { it.key !in seen }
        publish(sorted)
    }

    /** Insert or replace a single entry by [SbnSummary.key]. */
    fun upsert(item: SbnSummary) {
        val current = _flow.value
        val existing = current.indexOfFirst { it.key == item.key }
        val remaining =
            if (existing >= 0) current.toMutableList().apply { removeAt(existing) } else current
        // The feed is sorted by post time, newest first, so the new entry goes into the
        // first slot that holds an older one. Finding that slot is a scan; re-sorting the
        // whole list on every notification is an O(n log n) sort on the listener's main
        // thread, and the list has to be copied for the flow either way.
        val insertAt =
            remaining.indexOfFirst { it.postTime < item.postTime }.takeIf { it >= 0 }
                ?: remaining.size
        val next = remaining.toMutableList().apply { add(insertAt, item) }
        // A key the feed did not hold is a notification the user has not looked at, unless
        // the seen set already knows it. Replacing a key that is already in the feed does
        // not change the count: the key is either seen or it is not, either way.
        if (existing < 0 && item.key !in seen) unread++
        publish(next)
    }

    /** Remove an entry by key. No-op if not present. */
    fun remove(key: String) {
        val current = _flow.value
        if (current.none { it.key == key }) return
        // A notification the user had not looked at stops counting as unread; one they
        // had looked at was never counted.
        if (!seen.remove(key)) unread--
        publish(current.filterNot { it.key == key })
    }

    /** Drop every entry (listener disconnect / test reset). */
    fun clear() {
        seen.clear()
        unread = 0
        publish(emptyList())
    }

    /**
     * Mark everything currently posted as looked at. Called when the action center opens, so
     * the bell stops claiming to be unread once the user has actually seen the notifications.
     */
    fun markAllSeen() {
        seen.clear()
        seen.addAll(_flow.value.map { it.key })
        unread = 0
        publish(_flow.value)
    }

    private fun publish(items: List<SbnSummary>) {
        _flow.value = items
        _unreadCount.value = unread
    }
}
