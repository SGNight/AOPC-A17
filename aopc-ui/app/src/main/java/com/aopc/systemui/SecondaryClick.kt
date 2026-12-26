package com.aopc.systemui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput

/**
 * Right-click opens the same menu as a long press.
 *
 * Compose's own gestures do *not* ignore a secondary button press on Android. The tap
 * detector's down test (`TapGestureDetector.isChangedToDown`) only insists on the primary
 * button where `firstDownRefersToPrimaryMouseButtonOnly()` is true -- and on Android it is
 * false (`TapGestureDetector.android.kt`), unlike on Desktop. So a right-click is an ordinary
 * "down" for `combinedClickable`, the gesture completes on the release, and the app under the
 * pointer launches.
 *
 * The press is therefore consumed in the **Initial** pass, which runs from the outermost
 * modifier inwards: the clickable underneath sees a consumed change, its down test fails
 * (`changedToDown()` is `!isConsumed && ...`), and no tap starts. The Main pass runs the
 * other way -- the clickable first, this modifier last -- so consuming there is too late: the
 * gesture has already started by the time the press is consumed.
 *
 * The API to see the secondary button does exist in this snapshot --
 * `PointerButtons.isSecondaryPressed` in PointerEvent.kt, stable and not experimental -- so the
 * raw pointer stream is watched here.
 *
 * A mouse and a touchpad deliver the press the same way: inputflinger maps BTN_RIGHT to
 * AMOTION_EVENT_BUTTON_SECONDARY (CursorButtonAccumulator.cpp:88-93) and the pointer goes down
 * carrying that button state, which Compose reports as a Press event whose buttons hold
 * BUTTON_SECONDARY.
 *
 * Put this BEFORE the clickable in the modifier chain.
 */
@Composable
fun Modifier.onSecondaryClick(onSecondaryClick: () -> Unit): Modifier {
    // rememberUpdatedState, not a pointerInput key: the key would restart the gesture on every
    // recomposition and drop a right-click that lands mid-restart.
    val currentOnSecondaryClick by rememberUpdatedState(onSecondaryClick)
    return this.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                    event.changes.forEach { it.consume() }
                    currentOnSecondaryClick()
                }
            }
        }
    }
}
