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
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/**
 * The control sheet: one control's own settings, in the mapper's own window.
 *
 * <p>It is the editor's arrangement again: the editor's chrome ([EditorPanel]) has been
 * Compose in the mapper's window since 2026-11-16, and the sheet is the same idea applied to
 * the piece of chrome that was still hand-drawn.
 *
 * <p>The window is still the service's: a platform `Dialog`, raised with
 * `TYPE_APPLICATION_OVERLAY` **before** it is shown -- a `Dialog` from a Service needs an
 * overlay window type or it has no token, and Compose's own `Dialog` shows itself the moment
 * it is composed, with no window to re-type. So the `Dialog` stays a framework `Dialog` and
 * only its content is Compose.
 *
 * <p>The rows come from [OverlayModels.SheetPlan], so the sheet's structure is a model and
 * not an `if` chain in the service: the plan says which rows a control of this type shows,
 * and the composition draws what the plan says.
 *
 * <p>The state lives here and not in the composition, because the sheet is rebuilt on every
 * choice -- a picker dismisses it and opens it again -- and because "Match the mouse" writes
 * numbers into the sheet from outside.
 *
 * <p>This is the **root** of the composition: it provides the theme, and the content is
 * drawn in `ui/OverlaySheetContent.kt`. That is the arrangement the editor's chrome uses
 * too ([EditorPanel] here, `ui/EditorScreen.kt` there), and the reason for it is the lint: a
 * file that draws Material's tokens and hosts a composition at the same time has to carry the
 * theme itself, or Compose falls back to the light baseline and the panel goes pale.
 */
class OverlaySheet(
    private val context: Context,
    private val listener: Listener,
    private val document: MapDocument,
    private val control: MapDocument.Binding,
    dpi: String,
) {

    /** What the sheet asks the mapper to do. */
    interface Listener {
        /** The sheet's close button was tapped: the sheet goes away. */
        fun onDismissTapped()

        /** A key was tapped: the key picker opens for this binding. */
        fun onKeyTapped(binding: MapDocument.Binding)

        /** The type was tapped: the type picker opens. */
        fun onTypeTapped(binding: MapDocument.Binding)

        /** The direction was tapped: the direction picker opens. */
        fun onDirectionTapped(binding: MapDocument.Binding)

        /** The recoil's rate was tapped: the number dialog opens for this binding. */
        fun onRecoilTapped(binding: MapDocument.Binding)

        /**
         * The second axis of an analog stick was tapped: the axis picker opens for
         * this binding.
         */
        fun onAxisYTapped(binding: MapDocument.Binding)

        /** The dead zone of an analog stick was tapped: the number dialog opens. */
        fun onDeadzoneTapped(binding: MapDocument.Binding)

        /** The modifier was tapped: the modifier picker opens. */
        fun onModifierTapped(binding: MapDocument.Binding)

        /** The mouse's density was tapped: the one number the framework does not know. */
        fun onDpiTapped()

        /** "Match the mouse": the sensitivity that matches the mouse's density. */
        fun onMatchTapped(binding: MapDocument.Binding)

        /**
         * The mouse's numbers are written down and the sheet is done.
         *
         * <p>The sliders write themselves when the finger comes off them, so the button
         * saves what is already saved and closes the sheet: it is the end of the editing,
         * said out loud, and a player who has changed the density and wants the sheet
         * gone has a way to say that.
         */
        fun onSaveTapped()

        /** The same key somewhere else on the screen. */
        fun onAnotherPlaceTapped(binding: MapDocument.Binding)

        /** The control's removal. */
        fun onDeleteTapped(binding: MapDocument.Binding)

        /**
         * One of the look's numbers moved.
         *
         * @param binding the control the number belongs to.
         * @param which the number: the horizontal, the vertical, the system, the pan area's
         *        width or its height.
         * @param position the slider's position: the model owns the arithmetic.
         * @param commit the user let go, so the change is worth saving.
         */
        fun onLookChanged(
            binding: MapDocument.Binding,
            which: Int,
            position: Int,
            commit: Boolean,
        )

        /** The key's size moved. */
        fun onSizeChanged(binding: MapDocument.Binding, position: Int, commit: Boolean)

        /** The control's interval moved. */
        fun onIntervalChanged(binding: MapDocument.Binding, position: Int, commit: Boolean)

        /** The Multiply's count of taps moved. */
        fun onMultiplyCountChanged(binding: MapDocument.Binding, position: Int, commit: Boolean)

        /** The Multiply's gap between its taps moved. */
        fun onMultiplyIntervalChanged(
            binding: MapDocument.Binding,
            position: Int,
            commit: Boolean,
        )

        /**
         * An Order's number of points changed: the player added a point or took one away.
         *
         * @param binding the control the points belong to.
         * @param count how many points the Order has now.
         */
        fun onOrderPointsChanged(binding: MapDocument.Binding, count: Int)

        /**
         * One of an Order's points waits a different length before it fires.
         *
         * @param binding the control the point belongs to.
         * @param index which point it is: the first is the zeroth.
         * @param delayMs the wait, in milliseconds.
         */
        fun onOrderPointDelayChanged(
            binding: MapDocument.Binding,
            index: Int,
            delayMs: Int,
        )
    }

    /** The rows the sheet shows, in the order it shows them. */
    private val plan: List<OverlayModels.SheetPlan.Row> = OverlayModels.SheetPlan.of(control.type)

    /**
     * The stick's four directions, each with the key that pushes it.
     *
     * <p>They are made when the sheet is drawn and not when the sheet is built: the
     * document is the truth about which key pushes which direction, and a row that was
     * made at construction keeps the key that was bound then.
     *
     * <p>Empty for anything that is not a movement control: a stick is four keys and each of
     * them has a row of its own, so the row says the direction and the key that pushes it.
     */
    private fun stickRows(): List<SheetKeyRow> {
        if (!"joystick".equals(control.type)) {
            return emptyList()
        }
        return document.stickBindings(control.stick).map {
            SheetKeyRow(SheetModel.directionName(it), KeyCatalog.display(it.key), it)
        }
    }

    /** The horizontal sensitivity, as the slider's position. */
    private var lookHorizontal by mutableStateOf(Sensitivity.position(control.sensX))

    /** The vertical sensitivity, as the slider's position. */
    private var lookVertical by mutableStateOf(Sensitivity.position(control.sensY))

    /** The system sensitivity, as the slider's position. */
    private var lookSystem by mutableStateOf(Sensitivity.systemPosition(control.sensSystem))

    /** The pan area's width, as the slider's position. */
    private var panWidth by mutableStateOf(SheetModel.panWidthPosition(control))

    /** The pan area's height, as the slider's position. */
    private var panHeight by mutableStateOf(SheetModel.panHeightPosition(control))

    /** The key's size, as the slider's position. */
    private var size by mutableStateOf(SheetModel.sizePosition(document, control))

    /** The control's interval, as the slider's position. */
    private var interval by mutableStateOf(SheetModel.intervalPosition(control))

    /** The Multiply's count of taps, as the slider's position. */
    private var multiplyCount by mutableStateOf(SheetModel.multiplyCountPosition(control))

    /** The Multiply's gap between its taps, as the slider's position. */
    private var multiplyInterval by mutableStateOf(SheetModel.multiplyIntervalPosition(control))

    /**
     * An Order's points, and the delay before each one.
     *
     * <p>They are the delays and not the places: a point is a place on the screen, and
     * the board is where places are. The sheet says how long each point waits, and the
     * board says where it is.
     */
    private var orderDelays by mutableStateOf(control.points.map { it.ms })

    /** The mouse's own density. */
    private var mouseDpi by mutableStateOf(dpi)

    /** The owner the composition needs: a window of a Service has no Activity to give one. */
    private val owner = ComposeOwner()

    /** The sheet's view. It is the dialog's content. */
    private val view = ComposeView(context)

    init {
        owner.resume()
        view.setViewTreeLifecycleOwner(owner)
        view.setViewTreeSavedStateRegistryOwner(owner)
        view.setContent {
            AopcTheme {
                SheetContent(
                    plan = plan,
                    control = control,
                    stickRows = stickRows(),
                    typeValue = control.type,
                    directionValue = SheetModel.directionName(control),
                    modifierValue = modifierValue(),
                    dpiValue = mouseDpi,
                    numbers = SheetNumbers(
                        lookHorizontal = lookHorizontal,
                        lookVertical = lookVertical,
                        lookSystem = lookSystem,
                        panWidth = panWidth,
                        panHeight = panHeight,
                        size = size,
                        interval = interval,
                        multiplyCount = multiplyCount,
                        multiplyInterval = multiplyInterval,
                        orderDelays = orderDelays,
                    ),
                    listener = listener,
                )
            }
        }
    }

    /** The sheet's view, for the dialog. */
    fun view(): ComposeView = view

    /**
     * The sheet is gone: the composition is taken down with it.
     *
     * <p>Every choice in the sheet dismisses it and opens it again, so this runs once per
     * choice: without it every one of them leaves a composition and its recomposer
     * behind, and the sheet is the one piece of the overlay the player opens over and
     * over.
     */
    fun destroy() {
        owner.destroy()
    }

    /**
     * The look's numbers, after "Match the mouse" wrote them into the document.
     *
     * <p>The button is in the sheet and it changes the sheet's own sliders, so the numbers
     * have to reach the composition from outside it.
     */
    fun setLook(horizontal: Int, vertical: Int) {
        lookHorizontal = horizontal
        lookVertical = vertical
    }

    /** The mouse's density, after the user said what it is. */
    fun setDpi(value: String) {
        mouseDpi = value
    }

    /** The modifier the control has now, or the word for "none". */
    private fun modifierValue(): String {
        return if (control.modifier.isEmpty()) context.getString(R.string.overlay_none)
                else KeyCatalog.display(control.modifier)
    }
}

/**
 * The sheet's numbers, as the sliders hold them.
 *
 * <p>They are positions and not values: the arithmetic is the model's ([SheetModel]), and
 * the position is what the player moves.
 */
data class SheetNumbers(
    val lookHorizontal: Int,
    val lookVertical: Int,
    val lookSystem: Int,
    val panWidth: Int,
    val panHeight: Int,
    val size: Int,
    val interval: Int,
    val multiplyCount: Int,
    val multiplyInterval: Int,
    /** An Order's points: the delay before each one, in the order the points are tapped. */
    val orderDelays: List<Int> = emptyList(),
)

/**
 * One key row of the sheet: a direction of a movement control and the key that pushes it.
 *
 * <p>The row carries the binding and not just the text, because the key it opens is the
 * binding's own: a stick's four directions are four bindings, and each of them is re-keyed
 * on its own.
 */
data class SheetKeyRow(
    /** What the row is called: the direction's name. */
    val label: String,
    /** The key the direction has now. */
    val value: String,
    /** The binding behind the row. */
    val binding: MapDocument.Binding,
)
