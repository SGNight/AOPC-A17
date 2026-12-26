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
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.AbstractComposeView
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/**
 * The crosshair: a small cross in the middle of the screen, over the game.
 *
 * <p>It is the one thing a mouse-driven shooter needs that the port did not have: the cursor
 * goes away while the look is in force, so there is nothing left to aim with.
 *
 * <p>It is an indicator and never a touch target: the window it lives in is
 * {@code FLAG_NOT_TOUCHABLE}, like every other window of the overlay, because it sits
 * exactly where the engine injects its touches and a touchable one would eat them.
 *
 * <p>The drawing is Compose's: a canvas over the game's art.
 */
internal class CrosshairView(context: Context) : AbstractComposeView(context) {

    /** The distance from the centre to the tip of an arm, in pixels. */
    private var mArm by mutableStateOf(16f)

    /** The line's thickness, in pixels. */
    private var mStroke by mutableStateOf(3f)

    /** The owner the composition needs: a window of a Service has no Activity to give one. */
    private val owner = ComposeOwner()

    /** The composition is made when the window is on screen, and taken down with it. */
    override val shouldCreateCompositionOnAttachedToWindow: Boolean = true

    init {
        owner.resume()
        setViewTreeLifecycleOwner(owner)
        setViewTreeSavedStateRegistryOwner(owner)
    }

    /** The cross, in Compose. */
    @Composable
    override fun Content() {
        AopcTheme {
            CrosshairCanvas(arm = mArm, stroke = mStroke)
        }
    }

    /**
     * The cross's size, in percent of the screen's short side.
     *
     * <p>The size is the whole cross, tip to tip, and not the arm: a number the player
     * reads as "how big is the cross" is the number the slider should carry.
     */
    fun setSize(percent: Int, screenSpan: Int) {
        val span = Math.max(0f, Math.min(100f, percent.toFloat())) * screenSpan / 100f
        val arm = Math.max(2f, span / 2f)
        val stroke = Math.max(1f, span / 8f)
        if (arm == mArm && stroke == mStroke) {
            return
        }
        mArm = arm
        mStroke = stroke
    }
}
