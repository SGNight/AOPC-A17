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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/**
 * The mapper's bar: the floating card over the game with the mapper's actions on it.
 *
 * <p>It is a Compose view inside the mapper's own `WindowManager` window, and it is the
 * editor's arrangement again: the editor's chrome ([EditorPanel]) has been Compose in the
 * mapper's window since 2026-11-16, and the bar is the same idea applied to the piece of
 * chrome that was still hand-drawn.
 *
 * <p>The window is the service's: this pane never touches the window manager, and the
 * service never touches the widgets. The service pushes the engine's answers in
 * ([setStatus], [setEnabled]) and the pane calls back through [Listener].
 *
 * <p>The state lives here and not in the composition, so it survives the bar being taken
 * down and put back -- which is what happens every time the overlay is hidden and shown
 * again.
 *
 * <p>This is the **root** of the composition: it provides the theme, and the content is
 * drawn in `ui/OverlayChrome.kt`. That is the arrangement the editor's chrome uses too
 * ([EditorPanel] here, `ui/EditorScreen.kt` there), and the reason for it is the lint: a
 * file that draws Material's tokens and hosts a composition at the same time has to carry
 * the theme itself, or Compose falls back to the light baseline and the panel goes pale.
 */
class OverlayBar(private val context: Context, private val listener: Listener) {

    /** What the bar asks the mapper to do. */
    interface Listener {
        /** The mouse was tapped: the mouse's sensitivity opens. */
        fun onMouseTapped()

        /** The pencil was tapped: the editor opens. */
        fun onKeysTapped()

        /** The eye was tapped: the overlay hides. */
        fun onHideTapped()

        /** The cross was tapped: the mapper closes. */
        fun onCloseTapped()

        /** The status was tapped: the controls over the game come and go. */
        fun onStatusTapped()

        /** The switch was flipped: the mapping goes on or off. */
        fun onEnabledChanged(enabled: Boolean)
    }

    /** What the bar says: the engine's answer, or that it is off. */
    private var statusText by mutableStateOf("")

    /**
     * The dot's colour: the mapper's state in one colour.
     *
     * <p>It starts at the "not mapping anything" colour and not at transparent: the engine
     * is what says what the dot means, and until it has said, the mapper is armed for
     * nothing. A dot that is invisible says the mapper is not there at all.
     */
    private var dotColor by mutableStateOf(
        Color(context.getColor(R.color.md3_on_surface_variant)),
    )

    /** Whether the mapping is on. The engine is the truth about it. */
    private var mappingEnabled by mutableStateOf(true)

    /** The owner the composition needs: a window of a Service has no Activity to give one. */
    private val owner = ComposeOwner()

    /** The bar's view. It is the window's content. */
    private val view = ComposeView(context)

    init {
        owner.resume()
        view.setViewTreeLifecycleOwner(owner)
        view.setViewTreeSavedStateRegistryOwner(owner)
        view.setContent {
            AopcTheme {
                BarContent(
                    statusText = statusText,
                    dotColor = dotColor,
                    enabled = mappingEnabled,
                    icon = appIcon(),
                    switchDescription = context.getString(R.string.overlay_switch),
                    listener = listener,
                )
            }
        }
    }

    /** The bar's view, for the window. */
    fun view(): ComposeView = view

    /**
     * The bar is gone: the composition is taken down with it.
     *
     * <p>Without this every teardown leaves a composition and its recomposer behind, and
     * the bar is built again the next time the mapper is armed.
     */
    fun destroy() {
        owner.destroy()
    }

    /**
     * The engine's answer: what the bar says, and the colour of the dot beside it.
     *
     * @param dot the dot's colour, as the platform's ARGB int.
     */
    fun setStatus(text: String, dot: Int) {
        statusText = text
        dotColor = Color(dot)
    }

    /**
     * The engine's answer: whether the mapping is on.
     *
     * <p>This is a write and not a round trip. Compose's `Switch` calls `onCheckedChange`
     * only when the player flips it, so the engine's answer cannot echo back into
     * `setMapperEnabled` -- which is what the framework's `Switch` needed a guard for.
     */
    fun setEnabled(value: Boolean) {
        mappingEnabled = value
    }

    /** The app's own icon, at the size the bar shows it. */
    @Composable
    private fun appIcon(): ImageBitmap {
        val density = context.resources.displayMetrics.density
        val side = (24 * density).toInt()
        return remember {
            context.applicationInfo
                .loadIcon(context.packageManager)
                .toBitmap(side, side)
                .asImageBitmap()
        }
    }
}
