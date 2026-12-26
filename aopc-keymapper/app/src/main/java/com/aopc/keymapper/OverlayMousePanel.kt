package com.aopc.keymapper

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

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/**
 * The mouse's sensitivity, in the mapper's own window over the game.
 *
 * <p>It is the bar's mouse button, and it is the panel that button opens. The sensitivity
 * used to live on a control's own sheet, and the sheet is in the editor -- so a player who
 * wanted to make the mouse faster had to open the editor, find the control, and open its
 * sheet, all of it over the game they were playing. The numbers are the mouse's own, and the
 * mouse is the one thing the bar is about.
 *
 * <p>The numbers live on a look control -- the POV first, then the free look, then the aim --
 * because that is where the engine reads them from. The panel edits every look the layout
 * has, so a layout with two POVs feels the same in both.
 *
 * <p>A layout with no look at all does not follow the mouse, and the panel says so and
 * offers the POV that makes it. It does not add one behind the player's back: a control
 * that appears on its own is a control the player did not ask for.
 *
 * <p>This is the **root** of the composition: it provides the theme, and the content is
 * drawn in `ui/OverlayMouseContent.kt`. That is the arrangement the editor's chrome and the
 * control's sheet use too, and the reason for it is the lint: a file that draws Material's
 * tokens and hosts a composition at the same time has to carry the theme itself, or Compose
 * falls back to the light baseline and the panel goes pale.
 */
class OverlayMousePanel(
    private val context: Context,
    private val listener: Listener,
    /** The look the panel edits, or null when the layout has none. */
    private val target: MapDocument.Binding?,
    dpi: String,
    /** Whether the mouse's movement is inverted: the player's own switch. */
    invert: Boolean,
) {

    /** What the panel asks the mapper to do. */
    interface Listener {
        /** The panel's close button was tapped: the panel goes away. */
        fun onDismissTapped()

        /** The mouse's density was tapped: the one number the framework does not know. */
        fun onDpiTapped()

        /** "Match the mouse": the sensitivity that matches the mouse's density. */
        fun onMatchTapped()

        /**
         * The mouse's numbers are written down and the panel is done.
         *
         * <p>The sliders write themselves when the finger comes off them, so the button
         * saves what is already saved and closes the panel.
         */
        fun onSaveTapped()

        /** The panel is gone and there is no look: add the POV that makes one. */
        fun onAddLookRequested()

        /**
         * One of the mouse's numbers moved.
         *
         * @param which the number: the horizontal, the vertical or the system.
         * @param position the slider's position: the model owns the arithmetic.
         * @param commit the user let go, so the change is worth saving.
         */
        fun onLookChanged(which: Int, position: Int, commit: Boolean)

        /**
         * The inversion switch was turned on or off.
         *
         * <p>It is the player's own switch and not a number of the layout: the same
         * mouse is in every game. The engine is told at once, so the look turns round
         * without the game being closed.
         */
        fun onInvertChanged(invert: Boolean)

        /**
         * The lock switch was turned on or off.
         *
         * <p>The lock is the engine's latch, and the middle mouse button is the usual
         * way to reach it. The switch is the other way: it presses the same binding,
         * so a mouse with no middle button -- a touchpad -- can bring the look on and
         * let the mouse's buttons reach the game.
         */
        fun onLockChanged(locked: Boolean)
    }

    /** The horizontal sensitivity, as the slider's position. */
    private var lookHorizontal by mutableStateOf(
        if (target == null) 0 else Sensitivity.position(target.sensX),
    )

    /** The vertical sensitivity, as the slider's position. */
    private var lookVertical by mutableStateOf(
        if (target == null) 0 else Sensitivity.position(target.sensY),
    )

    /** The system sensitivity, as the slider's position. */
    private var lookSystem by mutableStateOf(
        if (target == null) 0 else Sensitivity.systemPosition(target.sensSystem),
    )

    /** The mouse's own density. */
    private var mouseDpi by mutableStateOf(dpi)

    /** Whether the mouse's movement is inverted. */
    private var invertLook by mutableStateOf(invert)

    /**
     * Whether the mouse is locked in.
     *
     * <p>It is the engine's answer and not the switch's own state: the latch is
     * flipped by the engine, and the middle mouse button flips it too, so the switch
     * shows what the engine says and not what the player last asked for.
     */
    private var lockLook by mutableStateOf(false)

    /** The owner the composition needs: a window of a Service has no Activity to give one. */
    private val owner = ComposeOwner()

    /** The panel's view. It is the dialog's content. */
    private val view = ComposeView(context)

    init {
        owner.resume()
        view.setViewTreeLifecycleOwner(owner)
        view.setViewTreeSavedStateRegistryOwner(owner)
        view.setContent {
            AopcTheme {
                MousePanelContent(
                    hasLook = target != null,
                    dpiValue = mouseDpi,
                    numbers = MouseNumbers(
                        lookHorizontal = lookHorizontal,
                        lookVertical = lookVertical,
                        lookSystem = lookSystem,
                        invert = invertLook,
                        locked = lockLook,
                    ),
                    // The switch is the panel's own state as well: the listener writes
                    // it down and tells the engine, and the panel shows what the player
                    // turned on.
                    onInvertChanged = {
                        invertLook = it
                        listener.onInvertChanged(it)
                    },
                    // The switch shows what the player asked for at once, and the
                    // engine's answer corrects it: the press can be refused, and a
                    // latch that did not flip must not stay lit.
                    onLockChanged = {
                        lockLook = it
                        listener.onLockChanged(it)
                    },
                    listener = listener,
                )
            }
        }
    }

    /** The panel's view, for the dialog. */
    fun view(): ComposeView = view

    /**
     * The panel is gone: the composition is taken down with it.
     *
     * <p>Without this every opening leaves a composition and its recomposer behind, and the
     * panel is opened over and over while a game is played.
     */
    fun destroy() {
        owner.destroy()
    }

    /**
     * The look's numbers, after "Match the mouse" wrote them into the layout.
     *
     * <p>The button is in the panel and it changes the panel's own sliders, so the numbers
     * have to reach the composition from outside it.
     */
    fun setLook(horizontal: Int, vertical: Int, system: Int) {
        lookHorizontal = horizontal
        lookVertical = vertical
        lookSystem = system
    }

    /** The mouse's density, after the user said what it is. */
    fun setDpi(value: String) {
        mouseDpi = value
    }

    /**
     * The lock's state, as the engine reports it.
     *
     * <p>The latch is the engine's, and the middle mouse button flips it as well, so
     * the switch shows the engine's answer: the look is in force or it is not.
     */
    fun setLocked(locked: Boolean) {
        lockLook = locked
    }
}

/**
 * The mouse panel's numbers, as the sliders hold them.
 *
 * <p>They are positions and not values: the arithmetic is the model's ([Sensitivity]), and
 * the position is what the player moves.
 */
data class MouseNumbers(
    val lookHorizontal: Int,
    val lookVertical: Int,
    val lookSystem: Int,
    /** Whether the mouse's movement is inverted. */
    val invert: Boolean,
    /** Whether the mouse is locked in: the look is on and the mouse drives it. */
    val locked: Boolean,
)
