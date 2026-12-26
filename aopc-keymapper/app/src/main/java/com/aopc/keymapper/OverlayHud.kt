/*
 * Copyright (C) 2026 The Android Open-Portable Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.aopc.keymapper

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/**
 * The HUD: the game's frame rate and the network's rate, in a card of its own.
 *
 * <p>It is a window of its own and it is draggable. It takes touches, but only within its
 * own bounds: the window is NOT_TOUCH_MODAL, so a tap meant for the game outside the panel
 * still reaches the game.
 *
 * <p>The rows are the model's ([OverlayModels.HudRows]): the readouts the player asked for,
 * in the panel's own order, and a readout that is off is not there at all. The clock, the
 * battery and the layout that is live were taken off on 2026-11-17 -- they are the
 * *device's* state and not the game's, and they are noise where the frame rate and the
 * network's rate are the numbers a player wants.
 *
 * <p>The pane never touches the window manager: it reports the drag in pixels and the
 * service moves the window, because a `ComposeView` cannot move its own overlay window.
 *
 * <p>This is the **root** of the composition: it provides the theme, and the content is
 * drawn in `ui/OverlayHudContent.kt`. That is the arrangement the editor's chrome uses
 * too ([EditorPanel] here, `ui/EditorScreen.kt` there), and the reason for it is the lint: a
 * file that draws Material's tokens and hosts a composition at the same time has to carry the
 * theme itself, or Compose falls back to the light baseline and the panel goes pale.
 */
class OverlayHud(
    private val context: Context,
    private val onMoved: (Float, Float) -> Unit,
    private val onDragEnded: () -> Unit,
) {

    /** Which readouts the panel shows. */
    private var shownItems by mutableStateOf(setOf<String>())

    /** The frame rate, as the engine reports it. */
    private var frameRate by mutableStateOf(0f)

    /** The network rate. */
    private var networkRate by mutableStateOf("")

    /** The name of each readout. The service reads them from the resources; this does too. */
    private val labels: Map<String, String> = mapOf(
        OverlayModels.HudRows.ITEM_FPS to context.getString(R.string.hud_fps),
        OverlayModels.HudRows.ITEM_NETWORK to context.getString(R.string.hud_network),
    )

    /** The owner the composition needs: a window of a Service has no Activity to give one. */
    private val owner = ComposeOwner()

    /** The panel's view. It is the window's content. */
    private val view = ComposeView(context)

    init {
        owner.resume()
        view.setViewTreeLifecycleOwner(owner)
        view.setViewTreeSavedStateRegistryOwner(owner)
        view.setContent {
            AopcTheme {
                // The rows are remembered, and not made on every composition: the panel
                // is composed again whenever a readout changes, and the list is made out
                // of the readouts that changed and not out of the frame.
                //
                // `remember` keeps the list for as long as the three things it is made
                // of -- the readouts the player asked for, their names and their values
                // -- are the same.
                val rows = remember(shownItems, labels, frameRate, networkRate) {
                    OverlayModels.HudRows.of(
                        shownItems,
                        labels,
                        OverlayModels.HudRows.Values(fps = frameRate, network = networkRate),
                    )
                }
                HudContent(
                    rows = rows,
                    onMoved = onMoved,
                    onDragEnded = onDragEnded,
                )
            }
        }
    }

    /** The panel's view, for the window. */
    fun view(): ComposeView = view

    /**
     * The panel is gone: the composition is taken down with it.
     *
     * <p>Without this every teardown leaves a composition and its recomposer behind, and
     * the panel is built again the next time the HUD is shown.
     */
    fun destroy() {
        owner.destroy()
    }

    /** Which of the readouts the panel shows. */
    fun setShown(items: Set<String>) {
        // A **copy**, and not the set itself: the caller mutates its own set in place when
        // the player flips a switch in the editor, and a state that holds the same object
        // as its old value sees no change -- so the card would keep the row the player
        // just turned off.
        shownItems = items.toSet()
    }

    /** The frame rate, as the engine reports it. */
    fun setFps(value: Float) {
        frameRate = value
    }

    /** The network rate, as KB/s or MB/s. */
    fun setNetwork(rate: String) {
        networkRate = rate
    }
}
