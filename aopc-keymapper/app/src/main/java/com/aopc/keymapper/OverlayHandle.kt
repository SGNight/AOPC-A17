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
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/**
 * The floating handle: the way back to a hidden overlay.
 *
 * <p>It is its own window, so it survives the removal of the one it hides, and it is
 * **touchable** -- it is the only way back, and a handle that could not be tapped would be
 * no handle at all -- so it eats a tap in the corner it sits in. It is small and in the
 * corner, and that is the trade.
 *
 * <p>It is a Compose view inside the mapper's own `WindowManager` window, like the bar and
 * the HUD: the window is the service's, this pane never touches the window manager, and
 * the service never touches the widgets. The tap comes back through [Listener].
 *
 * <p>This is the **root** of the composition: it provides the theme, and the content is
 * drawn in `ui/OverlayHandleContent.kt`. That is the arrangement the editor's chrome uses
 * too ([EditorPanel] here, `ui/EditorScreen.kt` there), and the reason for it is the lint: a
 * file that draws Material's tokens and hosts a composition at the same time has to carry
 * the theme itself, or Compose falls back to the light baseline and the panel goes pale.
 */
class OverlayHandle(
    private val context: Context,
    private val onTapped: () -> Unit,
) {

    /** The owner the composition needs: a window of a Service has no Activity to give one. */
    private val owner = ComposeOwner()

    /** The handle's view. It is the window's content. */
    private val view = ComposeView(context)

    init {
        owner.resume()
        view.setViewTreeLifecycleOwner(owner)
        view.setViewTreeSavedStateRegistryOwner(owner)
        view.setContent {
            AopcTheme {
                HandleContent(
                    icon = appIcon(),
                    description = context.getString(R.string.overlay_handle_desc),
                    onTapped = onTapped,
                )
            }
        }
    }

    /** The handle's view, for the window. */
    fun view(): ComposeView = view

    /**
     * The handle is gone: the composition is taken down with it.
     *
     * <p>The handle is shown and hidden over and over while a game is played, and without
     * this every hiding leaves a composition and its recomposer behind.
     */
    fun destroy() {
        owner.destroy()
    }

    /**
     * The app's own icon, at the size the handle shows it.
     *
     * <p>The icon is drawn as it is and not tinted: the handle says "this is the mapper"
     * and the mapper's icon is the one the player recognises from the launcher.
     */
    @Composable
    private fun appIcon(): ImageBitmap {
        val density = context.resources.displayMetrics.density
        val side = (40 * density).toInt()
        return remember {
            context.applicationInfo
                .loadIcon(context.packageManager)
                .toBitmap(side, side)
                .asImageBitmap()
        }
    }
}
