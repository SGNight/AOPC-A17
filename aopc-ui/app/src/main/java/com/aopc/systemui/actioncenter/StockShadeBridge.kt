// Copyright (C) 2026 The BoringDroid Project
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//      http://www.apache.org/licenses/LICENSE-2.0
package com.aopc.systemui.actioncenter

/**
 * Bridge to the stock top bar, implemented SystemUI-side against the real
 * `StatusBarWindowController`.
 *
 * The shell cannot hold the status bar window controller: AOPCUIShared compiles against
 * `com.android.systemui_api`, not SystemUI's own classes, and SystemUI depends on AOPCUIShared,
 * so the dependency only runs one way. The SystemUI-side adapter is created by Dagger and the
 * settings panel by the overlay, so they never see each other's instances -- the same static
 * holder the other bridges use.
 */
interface StockShadeBridge {
    /**
     * Create the stock top bar window, or take it away again.
     *
     * A no-op when the bridge has not attached yet, which is a normal race at first start: the
     * setting is persisted either way, so the next boot picks it up.
     */
    fun setEnabled(enabled: Boolean)

    companion object {
        private val ref = StaticRef<StockShadeBridge>()

        /** Called by the SystemUI-side adapter once the host is available. */
        fun attach(b: StockShadeBridge) = ref.attach(b)

        /** The bridge, or null when SystemUI has not published one yet. */
        fun get(): StockShadeBridge? = ref.get()
    }
}
