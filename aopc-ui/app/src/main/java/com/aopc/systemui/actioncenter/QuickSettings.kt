// Copyright (C) 2026 The BoringDroid Project
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//      http://www.apache.org/licenses/LICENSE-2.0
package com.aopc.systemui.actioncenter

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Immutable snapshot of a quick-setting tile. Rendered by [ActionCenterLayout] and observed via
 * [QsTileStore]'s [StateFlow]s.
 *
 * The [contentDescription] convention — "<label> on" / "<label> off" — is the surface UiAutomator
 * addresses: `By.res(..., "qs_wifi").descContains("off")` is how external state changes are
 * validated without leaning on drawable identity.
 */
data class QsState(
    val label: String,
    val isOn: Boolean,
    /**
     * False for a tile that cannot currently act -- no hardware, or the stock tile reports
     * STATE_UNAVAILABLE (battery saver while plugged in). Rendered dimmed, never hidden, so the
     * fixed grid keeps its shape.
     */
    val isAvailable: Boolean = true,
) {
    val contentDescription: String
        get() = if (isOn) "$label on" else "$label off"
}

/**
 * Process-wide store of quick-settings state for the tiles still driven from this process.
 * Updated by [QsController] in response to system broadcasts; observed by the action center UI.
 *
 * Only DND lives here. Wi-Fi, Bluetooth, airplane, rotation and battery saver come from the real
 * stock tiles through [QsHostBridge] instead -- see [AopcQsBridge] on the SystemUI side for why a
 * reimplementation could not work. The grid addresses tiles by spec, so which source a given tile
 * reads from is a per-tile decision in [ActionCenterLayout.QsGrid] and not a layout concern.
 *
 * Kept parallel to [NotificationFeed] so the overlay can bind both without a binder hop. Receivers
 * live in the plugin process (uid 1000) alongside the UI, so no cross-process bridge is required.
 */
object QsTileStore {
    const val LABEL_DND = "dnd"
    const val LABEL_MUTE = "mute"

    private val _dnd = MutableStateFlow(QsState(LABEL_DND, false))
    val dnd: StateFlow<QsState> = _dnd.asStateFlow()

    private val _mute = MutableStateFlow(QsState(LABEL_MUTE, false))
    val mute: StateFlow<QsState> = _mute.asStateFlow()

    fun setDnd(isOn: Boolean) {
        _dnd.value = QsState(LABEL_DND, isOn)
    }

    fun setMute(isOn: Boolean) {
        _mute.value = QsState(LABEL_MUTE, isOn)
    }
}

/**
 * Binds [QsTileStore] to the relevant system broadcasts and seeds initial state. Instantiated with
 * the host SystemUI [Context] because the plugin context chain does not own the broadcast-receiver
 * registration and its lifetime is tied to the plugin's onCreate / onDestroy.
 *
 * The controller also exposes [toggleDnd] as its write-path. Views reach it via
 * [QsController.instance] — set in [start], cleared in [stop] — so the composable tile doesn't need
 * to be parameterized on the controller. Tiles driven by the stock QSTiles are not here at all;
 * they go through [QsHostBridge].
 */
class QsController(private val hostContext: Context) {
    private val notificationManager: NotificationManager? =
        hostContext.applicationContext.getSystemService(Context.NOTIFICATION_SERVICE)
            as? NotificationManager

    private val audioManager: AudioManager? =
        hostContext.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val receiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED -> {
                        val filter = notificationManager?.currentInterruptionFilter
                        QsTileStore.setDnd(
                            filter != null && filter != NotificationManager.INTERRUPTION_FILTER_ALL
                        )
                    }
                    // The music stream's mute, so a mute made anywhere else -- the taskbar's
                    // own sound button, a key chord -- moves the tile with it.
                    AudioManager.VOLUME_CHANGED_ACTION -> readMute()
                }
            }
        }

    fun start() {
        val filter =
            IntentFilter().apply {
                addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
                addAction(AudioManager.VOLUME_CHANGED_ACTION)
            }
        hostContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        seedState()
        instance = this
    }

    fun stop() {
        if (instance === this) instance = null
        try {
            hostContext.unregisterReceiver(receiver)
        } catch (e: IllegalArgumentException) {
            Log.e(TAG, "unregister without prior register", e)
        }
    }

    /**
     * Flip DND between "allow all" and "priority only". SystemUI holds
     * `ACCESS_NOTIFICATION_POLICY`, so the setter is callable directly.
     */
    fun toggleDnd() {
        val nm = notificationManager ?: return
        try {
            val now = nm.currentInterruptionFilter
            nm.setInterruptionFilter(
                if (now == NotificationManager.INTERRUPTION_FILTER_ALL) {
                    NotificationManager.INTERRUPTION_FILTER_PRIORITY
                } else {
                    NotificationManager.INTERRUPTION_FILTER_ALL
                }
            )
        } catch (e: SecurityException) {
            Log.e(TAG, "toggleDnd denied", e)
        }
    }

    /**
     * Mute or unmute the music stream.
     *
     * The same stream the taskbar's sound glyph reads, so the tray and this tile cannot
     * disagree. SystemUI holds MODIFY_AUDIO_SETTINGS, so the write is allowed.
     */
    fun toggleMute() {
        val am = audioManager ?: return
        val muted = am.isStreamMute(AudioManager.STREAM_MUSIC)
        am.setStreamMute(AudioManager.STREAM_MUSIC, !muted)
        QsTileStore.setMute(!muted)
    }

    /** Flip a radio the shell owns. */
    fun toggleLocal(spec: String) {
        when (spec) {
            QsTileStore.LABEL_DND -> toggleDnd()
            QsTileStore.LABEL_MUTE -> toggleMute()
        }
    }

    private fun readMute() {
        val am = audioManager ?: return
        QsTileStore.setMute(am.isStreamMute(AudioManager.STREAM_MUSIC))
    }

    private fun seedState() {
        notificationManager?.let {
            QsTileStore.setDnd(
                it.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
            )
        }
        readMute()
    }

    companion object {
        private const val TAG = "QsController"

        @Volatile
        var instance: QsController? = null
            private set
    }
}
