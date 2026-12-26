package com.aopc.systemui

import android.util.Log
import android.view.MotionEvent

/**
 * Whether an `ACTION_OUTSIDE` is a press somewhere else on the screen.
 *
 * The panels that float over the desktop (the app drawer, the Action Center, the calendar,
 * the battery, the taskbar's own settings) are windows with `FLAG_WATCH_OUTSIDE_TOUCH`, so
 * the framework hands them an `ACTION_OUTSIDE` when a press lands outside them. That is how
 * "a click away closes it" works, and it is what these panels want.
 *
 * A pointer gesture is not a press, though. The touchpad's gestures -- a two-finger scroll, a
 * three- or four-finger swipe, a pinch -- reach the apps as a *synthetic* touch, and the
 * framework turns the first touch of such a gesture into an `ACTION_OUTSIDE` for every window
 * above the one under the pointer. A gesture therefore closed the panels exactly like a click
 * did, even though the user had not clicked anything.
 *
 * The state that made it visible: a two-finger scroll leaves the input stack with a fling
 * that may still be running, and the *next* touch of the pad is turned into a synthetic
 * touch -- a DOWN and a CANCEL -- to stop that fling. The user only rested a finger on the
 * pad; no click happened; and the app drawer was gone. Tapping first cleared the stale
 * fling, which is why a tap made the problem disappear.
 *
 * Those synthetic touches carry `FLAG_NO_FOCUS_CHANGE`, which the framework sets for exactly
 * those three gesture classifications and for nothing else, so the flag is the marker. A real
 * press -- a mouse click, a tap on the pad, a finger on a screen -- does not carry it, and
 * still closes the panel.
 */
fun isRealOutsidePress(event: MotionEvent): Boolean {
    if (event.action != MotionEvent.ACTION_OUTSIDE) return false
    if ((event.flags and MotionEvent.FLAG_NO_FOCUS_CHANGE) != 0) {
        Log.i(TAG, "the outside touch came from a pointer gesture, not from a press")
        return false
    }
    return true
}

private const val TAG = "AopcUiOutsideTouch"
