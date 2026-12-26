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
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View

/**
 * The view of one control, drawn over the game.
 *
 * <p>What it looks like is decided by the control's type, by name -- and how it looks right
 * now is decided by the engine's answer, which arrives in the state blob. The app does not
 * decide whether a control is held.
 *
 * <p>It is an **indicator, not a touch target**: the play-mode window is
 * {@code FLAG_NOT_TOUCHABLE}, because it sits exactly where the engine injects its
 * touches, and a touchable one would eat the touch the engine just injected. The input
 * comes from the keyboard and the mouse, through the engine.
 *
 * <p>It is a plain {@link View} and not a Compose one. There are twenty-one of them over
 * a game, and each of them was a composition with its own recomposer and its own
 * lifecycle owner: the engine pushes up to sixty times a second, and every push was a
 * recomposition in twenty-one compositions. The ink is the overlay's own and not
 * Material's, because a control resting on a map is not a card on a surface, and the
 * framework's canvas draws it exactly as well as Compose's.
 */
internal class ControlView(
    context: Context,
    private val mBinding: MapDocument.Binding,
    private val mType: String,
    /** The four keys of a stick, or null for a control that is not a stick. */
    private val mStickKeys: List<MapDocument.Binding>?,
) : View(context) {

    /** The states the engine reports. */
    companion object {
        const val IDLE = 0
        const val PRESSED = 1
        const val HELD = 2
    }

    /**
     * How opaque the resting outline is, out of 255.
     *
     * <p>It was 160 of a light grey (220, 220, 220), which over a game's art read as a pale
     * white smudge rather than as a control: the owner called it "light white shadows" on
     * the keymapper. 110 was still a border and no longer a smudge, and 76 is **30%** --
     * which is where the owner asked for it: with no edit being made the overlay is an
     * indicator resting on the game's art, and it should be there to be read, not to be
     * looked at. A control that is pressed or held is drawn at full strength, so the
     * resting state is the only thing that is quiet.
     *
     * <p>It is the player's number now, and this is the default: the options card has a
     * slider for it, the way Panda's global panel does.
     */
    private var mIdleAlpha = 76

    /** The engine's answer for this control. */
    private var mState = IDLE

    /** The paint the ink is drawn with. It is reused, so a redraw allocates nothing. */
    private val mPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** The screen's density, so the widths are in dp and not in pixels. */
    private val mDensity = context.resources.displayMetrics.density

    /** The control, in the overlay's own ink. */
    override fun onDraw(canvas: Canvas) {
        when (mType) {
            "joystick" -> drawJoystick(canvas)
            "swipe" -> drawSwipe(canvas)
            "aim" -> drawAim(canvas)
            else -> drawRing(canvas)
        }
    }

    /**
     * The ring most controls are drawn as.
     *
     * <p>The state drives it: a press flashes it, a hold glows it.
     */
    private fun drawRing(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val color: Int
        val stroke: Float
        when (mState) {
            PRESSED -> {
                color = ink(220, 255, 235, 130)
                stroke = 4 * mDensity
            }

            HELD -> {
                color = ink(230, 130, 220, 255)
                stroke = 5 * mDensity
            }

            else -> {
                color = ink(mIdleAlpha, 220, 220, 220)
                stroke = 3 * mDensity
            }
        }
        stroke(color, stroke)
        canvas.drawOval(w * 0.2f, h * 0.2f, w * 0.8f, h * 0.8f, mPaint)
    }

    /**
     * The stick: the editor's double circle, drawn over the game.
     *
     * <p>It is the key the editor draws for the stick -- a disc inside a light ring, with one
     * tick per direction and a small circle in the middle -- and it is drawn that way because
     * the owner asked for the original: the overlay's own blue knob with four dots was neither
     * the editor's look nor Panda Mouse Pro's, and it sat on the game as a blue smear.
     *
     * <p>The blue is for the engaged state only. A stick that is being pushed says so in the
     * colour it has when it is not; at rest it is grey, like every other control.
     *
     * <p>The disc under the rings is a **dark** one. The editor's disc is a light surface,
     * which is right on the editor's dark background and wrong over a game: a pale wash under
     * the joystick is what the owner did not want. A shadow dims the art without covering it.
     *
     * <p>Which way the stick is pushed is not known here: a stick's four keys share one control
     * id, and the blob carries one state per control id, so the app is told that the stick is
     * engaged and not which of the four is down. The ticks come from the document, which knows
     * them.
     */
    private fun drawJoystick(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2f
        val cy = h / 2f
        val r = Math.min(w, h) / 2f - 2f
        val engaged = mState != IDLE

        // The disc the stick sits on: a shadow, not a wash.
        mPaint.style = Paint.Style.FILL
        mPaint.color = ink(if (engaged) 110 else mIdleAlpha, 0, 0, 0)
        canvas.drawCircle(cx, cy, r, mPaint)

        // The edge, the ticks and the small circle in the middle, all in the one ink.
        val color = if (engaged) {
            ink(230, 130, 220, 255)
        } else {
            ink(mIdleAlpha, 220, 220, 220)
        }
        val stroke = (if (engaged) 5 else 3) * mDensity
        stroke(color, stroke)
        canvas.drawCircle(cx, cy, r, mPaint)

        // One tick per direction, drawn where the stick pushes: the disc is four directions
        // and not one button. The marks are in the ink the circle already has, so the overlay
        // reads the same as the editor's board.
        val inner = r * 0.72f
        val outer = r * 0.94f
        for (dir in mStickKeys ?: emptyList()) {
            if (dir.dx == 0f && dir.dy == 0f) {
                continue
            }
            canvas.drawLine(cx + dir.dx * inner, cy + dir.dy * inner,
                    cx + dir.dx * outer, cy + dir.dy * outer, mPaint)
        }
        // The dead zone in the middle: the circle the engine never puts its touch in.
        canvas.drawCircle(cx, cy, Math.max(2f, r * MapDocument.STICK_DEAD_ZONE), mPaint)
    }

    /** The swipe: an arrow along the swipe's direction. */
    private fun drawSwipe(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val color = ink(if (mState == IDLE) mIdleAlpha else 230, 220, 220, 220)
        stroke(color, 3 * mDensity)
        canvas.drawLine(w / 2f, h / 2f, w / 2f + mBinding.dx * w, h / 2f + mBinding.dy * h, mPaint)
    }

    /** The aim: a small anchor, and the crosshair it drives. */
    private fun drawAim(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val color = ink(if (mState == IDLE) mIdleAlpha else 230, 220, 220, 220)
        stroke(color, 2 * mDensity)
        canvas.drawCircle(w / 2f, h / 2f, Math.min(w, h) * 0.15f, mPaint)
    }

    /** The paint, set to draw a stroke of the given width in the given ink. */
    private fun stroke(color: Int, width: Float) {
        mPaint.style = Paint.Style.STROKE
        mPaint.color = color
        mPaint.strokeWidth = width
    }

    /**
     * The overlay's own ink: an ARGB colour.
     *
     * <p>The canvas half has always made its colours this way, and it keeps making them
     * this way: these are not Material's roles and they are not the device's palette.
     */
    private fun ink(alpha: Int, red: Int, green: Int, blue: Int): Int {
        return Color.argb(alpha and 0xFF, red and 0xFF, green and 0xFF, blue and 0xFF)
    }

    /**
     * How opaque the resting outline is, in percent.
     *
     * <p>Zero is invisible and 100 is the same ink as a pressed control.
     */
    fun setIdleAlpha(percent: Int) {
        val alpha = Math.max(0, Math.min(100, percent)) * 255 / 100
        if (mIdleAlpha == alpha) {
            return
        }
        mIdleAlpha = alpha
        invalidate()
    }

    /** The control this view draws. */
    fun getControlId(): Int {
        return mBinding.controlId
    }

    /** The engine's answer for this control. */
    fun setControlState(state: Int) {
        if (mState == state) {
            return
        }
        mState = state
        invalidate()
    }
}
