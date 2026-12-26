package com.aopc.keymapper

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout

/**
 * The editor's canvas: the board the keys are dragged on, and the circles they are drawn as.
 *
 * <p>These were inner classes of the mapper's service, which made the service the owner of
 * the editor's drawing as well as of the mapper's lifecycle -- one file, two unrelated jobs,
 * and every change to the editor's picture meant a change to the service. They are their
 * own file now, and they ask the service for the things only the service knows: the screen
 * it is drawn on, the document it draws, and the two actions a drag can end in.
 */

/**
 * Drag to move, tap to open the action picker, in the coordinate space of its parent.
 *
 * <p>The board owns the drag rather than each button: a button that is being dragged is
 * repositioned in the model (normalised x/y) and the parent re-lays it out, so the saved
 * document and the picture cannot disagree.
 */
internal class EditorBoard(private val service: MapperService, context: Context) : FrameLayout(context) {
    private val mSlop = Dp.of(getContext(), 6)
    private var mTarget: View? = null
    private var mDownX = 0f
    private var mDownY = 0f
    private var mGrabX = 0f
    private var mGrabY = 0f
    private var mMoved = false
    /** True when the touch went down on the gear of the target control. */
    private var mOnGear = false
    /** True when the touch went down on the resize handle of the target control. */
    private var mOnResize = false
    /** True when the touch went down with the secondary mouse button down. */
    private var mOnSecondary = false
    /** Where the resize drag started, and the size the key had when it did. */
    private var mResizeStartX = 0f
    private var mResizeStartSize = 0f
    /** When the touch went down, so the up can tell a long press from a tap. */
    private var mDownTime = 0L

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (i in 0 until childCount) {
            val child = getChildAt(i)!!
            val binding = (child as BindingView).binding()
            val size = (child as BindingView).size()
            // Screen space, not board space: the engine injects at a fraction of the
            // display (GameKeyMapper: coord.x = fraction * mScreenW), so the board's own
            // offset is added and the fraction is taken of the display. The board is the
            // whole window at the origin, so the two are the same thing -- but this way
            // the picture and the touch cannot drift apart again.
            //
            // An Order's point is drawn at its own place, and not at the control's: the
            // points are the taps, and the control's home is where it was made.
            val cx = left + ((child as BindingView).placeX() * service.mScreenW).toInt()
            val cy = top + ((child as BindingView).placeY() * service.mScreenH).toInt()
            child.measure(View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY))
            child.layout(cx - size / 2, cy - size / 2, cx + size / 2, cy + size / 2)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        return when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mTarget = null
                mOnGear = false
                mOnResize = false
                mDownX = event.x
                mDownY = event.y
                mDownTime = event.eventTime
                mMoved = false
                // A right-click is a down whose button state says the secondary button
                // is down. The button *press* event never arrives: the mapper's windows
                // are not focusable, and the framework sends mouse button events to the
                // focused window.
                mOnSecondary = (event.buttonState and MotionEvent.BUTTON_SECONDARY) != 0
                for (i in childCount - 1 downTo 0) {
                    val child = getChildAt(i)!!
                    if (mDownX >= child.left && mDownX < child.right
                            && mDownY >= child.top && mDownY < child.bottom) {
                        mTarget = child
                        mGrabX = (child.left + child.right) / 2f - mDownX
                        mGrabY = (child.top + child.bottom) / 2f - mDownY
                        // The gear and the resize handle are part of the control, so the
                        // touch lands on the control's own bounds and they are found
                        // inside them.
                        mOnGear = (child as BindingView).gearHit(mDownX, mDownY)
                        mOnResize = (child as BindingView).resizeHandleHit(mDownX, mDownY)
                        if (mOnResize) {
                            mResizeStartX = event.rawX
                            mResizeStartSize =
                                    service.mDocument.sizeFor((child as BindingView).binding())
                        }
                        break
                    }
                }
                mTarget != null
            }
            MotionEvent.ACTION_MOVE -> {
                val target = mTarget
                if (target == null) {
                    return false
                }
                if (!mMoved && (Math.abs(event.x - mDownX) > mSlop
                        || Math.abs(event.y - mDownY) > mSlop)) {
                    mMoved = true
                }
                if (mOnResize) {
                    // The handle's drag is the key's own scale, clamped the way Panda's
                    // is: 0.5 to 2.0 of the key's own base. The base is the size the key
                    // had when the drag started, so the range is the key's own range and
                    // not the layout's.
                    val resizeTarget = (target as BindingView).binding()
                    val base = mResizeStartSize
                    // The drag is measured in the key's own size, in dp. Two things
                    // depend on that: the screen's density must not decide how far the
                    // key has to be dragged to grow, and the key's own size must not
                    // change under the drag -- it does, because the board lays out at
                    // the new size -- or the handle runs away from the finger.
                    val dragged = (event.rawX - mResizeStartX) / service.mDensity
                    val travel = dragged / Math.max(1f, base)
                    val scale = Math.max(0.5f, Math.min(2.0f, 1f + travel))
                    if ("joystick".equals(resizeTarget.type)) {
                        // The stick is one control: all four of its keys are written, so
                        // they cannot drift apart.
                        service.mDocument.setStickSize(resizeTarget.stick, Math.round(base * scale))
                        if (service.mBoard != null) {
                            service.mBoard!!.requestLayout()
                        }
                    } else {
                        service.setBindingSize(resizeTarget, Math.round(base * scale))
                    }
                    return true
                }
                if (mMoved && service.mScreenW > 0 && service.mScreenH > 0) {
                    val view = target as BindingView
                    val b = view.binding()
                    // The touch is in board coordinates; the document is in screen
                    // fractions, so the board's offset is added back before dividing. The
                    // grab offset keeps the circle under the finger where it was picked
                    // up, not snapped to the finger.
                    val x = clamp01((left + event.x + mGrabX) / service.mScreenW)
                    val y = clamp01((top + event.y + mGrabY) / service.mScreenH)
                    if ("joystick".equals(b.type)) {
                        // The stick is one control: **all four** of its keys move together.
                        //
                        // Moving only the one the finger grabbed is how a stick drifts
                        // apart: the editor draws the disc at the first key's place and
                        // the engine injects each key at its own, so the movement disc
                        // would sit in one place and push from another depending on which
                        // direction was pressed. The keys move by the same delta, so the
                        // stick keeps its shape.
                        val dx = x - b.x
                        val dy = y - b.y
                        for (key in service.mDocument.stickBindings(b.stick)) {
                            key.x = clamp01(key.x + dx)
                            key.y = clamp01(key.y + dy)
                        }
                    } else if (view.point() >= 0) {
                        // An Order's point: the drag writes the point and not the
                        // control. The control's own place is where it was made, and
                        // the points are the taps.
                        val points = b.points.toMutableList()
                        val index = view.point()
                        if (index < points.size) {
                            points[index] = points[index].copy(x = x, y = y)
                            b.points = points
                        }
                    } else {
                        b.x = x
                        b.y = y
                    }
                    requestLayout()
                }
                true
            }
            MotionEvent.ACTION_UP -> {
                val target = mTarget
                if (target != null && mOnResize) {
                    // The drag is over: the layout is written and pushed once, here, and
                    // not on every pixel of the drag.
                    service.saveAndPush()
                } else if (target != null && mMoved) {
                    // A control that was moved is written and pushed as well, and on
                    // the same rule: the move is one edit, and the engine has to answer
                    // to the new place now and not at the next launch.  Without this the
                    // board shows the control where it was put and the engine keeps
                    // injecting at the old place.
                    service.saveAndPush()
                } else if (target != null && !mMoved) {
                    val view = target as BindingView
                    val longPress = event.eventTime - mDownTime >= LONG_PRESS_MS
                    if (mOnSecondary || longPress) {
                        // The right-click -- or a long press, for a mouse with no second
                        // button -- opens this control's own sheet, where its size is one
                        // of the rows.
                        service.openControlSheet(view.binding())
                    } else if (mOnGear && service.mPanel != null) {
                        // The gear opens the sheet for this look.
                        service.mPanel!!.onLookGearTapped(view.binding())
                    } else {
                        // A plain tap opens the same sheet. There is one sheet for a
                        // control, and how it was opened does not change what it says.
                        service.openControlSheet(view.binding())
                    }
                }
                mTarget = null
                mOnGear = false
                mOnResize = false
                mOnSecondary = false
                true
            }
            MotionEvent.ACTION_CANCEL -> {
                mTarget = null
                mOnGear = false
                mOnResize = false
                mOnSecondary = false
                true
            }
            else -> {
                false
            }
        }
    }
}

/** The circle drawn in the editor and, in play mode, the whole tappable window. */
internal class BindingView(
    private val service: MapperService,
    context: Context,
    binding: MapDocument.Binding,
    editing: Boolean,
    /**
     * The Order's point this view stands for, or -1 when the view is the control.
     *
     * <p>An Order is drawn as its points, one circle each, and each of them is
     * dragged on its own. The control itself is not drawn: the points are the taps.
     */
    private val mPoint: Int = -1,
) :
    View(context) {

    private val mBinding = binding
    private val mFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mStroke = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mText = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mIcon = Paint(Paint.ANTI_ALIAS_FLAG)
    /** The gear on a look control, or null when the control is not a look. */
    private val mGear: Drawable?
    /** The resize handle on the key's lower right corner, in the editor only. */
    private val mResize: Drawable?

    init {
        // MD3 roles, not the MD2 greys and the MD2 blue this used to draw: the fill is a
        // surface container, the ring is the primary role, and the label is on-surface.
        //
        // The fill is a *dark* surface in both modes. The play-mode key sits over a running
        // game, and the on-surface role is a light colour, so a key filled with it was a
        // pale disc with a white ring on whatever the game was showing. The label stays
        // light, so it reads on the dark disc.
        mFill.setColor(if (editing)
            withAlpha(getContext().getColor(R.color.md3_surface_container_highest), 0xCC)
            else withAlpha(getContext().getColor(R.color.md3_surface_container_high), 0xCC))
        mStroke.setStyle(Paint.Style.STROKE)
        mStroke.setStrokeWidth(if (editing) 3f else 2f)
        mStroke.setColor(if (editing)
            getContext().getColor(R.color.md3_primary)
            else withAlpha(getContext().getColor(R.color.md3_on_surface_variant), 0xCC))
        mText.setColor(if (editing)
            getContext().getColor(R.color.md3_on_surface)
            else withAlpha(getContext().getColor(R.color.md3_on_surface), 0xE6))
        mText.setTextAlign(Paint.Align.CENTER)
        mText.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
        mIcon.setFilterBitmap(true)
        // The gear: one red gear at the upper right of a look control, and it opens the
        // aim sheet. The reference app's delete and expand buttons are not copied: delete
        // is a two-tap action here, and the expand button's job is the bounds, which are
        // the sight area and arrive with the macro plan. The gear is the editor's own
        // control, so it is not drawn on the windows that sit over a running game.
        val gear = if (editing && mPoint < 0
                && (MapDocument.TYPE_POV.equals(binding.type)
                        || MapDocument.TYPE_FREE_LOOK.equals(binding.type)))
            context.getDrawable(R.drawable.ic_gear)
            else null
        if (gear != null) {
            gear.setTint(getContext().getColor(R.color.md3_error))
        }
        mGear = gear
        // The resize handle: a small ring on the key's lower right corner, which drags
        // the key's own size. The handle takes the delete button's place -- the delete
        // is a row on the key's own sheet now, so the corner belongs to the handle.
        //
        // An Order's point has no handle: a point is a place a finger taps and not a
        // key, and its size is the size of the control's own key.
        mResize = if (editing && mPoint < 0) context.getDrawable(R.drawable.ic_resize) else null
        if (mResize != null) {
            mResize.setTint(withAlpha(getContext().getColor(R.color.md3_on_surface), 0xB3))
        }
    }

    fun binding(): MapDocument.Binding {
        return mBinding
    }

    /** The Order's point this view stands for, or -1 when it is the control. */
    fun point(): Int {
        return mPoint
    }

    /** Where the view is drawn: the point's own place, or the control's. */
    fun placeX(): Float {
        val p = point()
        return if (p >= 0) mBinding.points.getOrNull(p)?.x ?: mBinding.x else mBinding.x
    }

    /** Where the view is drawn: the point's own place, or the control's. */
    fun placeY(): Float {
        val p = point()
        return if (p >= 0) mBinding.points.getOrNull(p)?.y ?: mBinding.y else mBinding.y
    }

    /**
     * How big the view is drawn.
     *
     * <p>An Order's point is smaller than a key: it is a place a finger taps and not
     * a control the player presses and holds, and ten of them on a board have to be
     * told apart.
     */
    fun size(): Int {
        val p = point()
        if (p >= 0) {
            return Dp.of(getContext(), POINT_DP)
        }
        return service.buttonSize(mBinding)
    }

    /**
     * Whether the touch landed on the gear.
     *
     * <p>The point is in the parent's coordinates, like the child's own bounds. The gear
     * is in the upper right corner, because the lower right corner is XtMapper's delete
     * button.
     */
    fun gearHit(x: Float, y: Float): Boolean {
        if (mGear == null) {
            return false
        }
        // The target is Material's 48dp and the gear is drawn at 30dp: the target is
        // in the corner the gear sits in, and it reaches further left and further
        // down than the gear does.
        val size = Dp.of(getContext(), TOUCH_DP)
        return x >= right - size && x < right
                && y >= top && y < top + size
    }

    /**
     * Whether the touch landed on the resize handle.
     *
     * <p>The handle sits on the key's lower right corner, where the delete button
     * was: the delete is a row on the key's own sheet now, so the corner belongs to
     * the handle. The hit box is larger than the drawable, so a fingertip can find
     * it.
     */
    fun resizeHandleHit(x: Float, y: Float): Boolean {
        if (mResize == null) {
            return false
        }
        // The target is a 48dp circle around the handle's own centre, and the handle
        // itself is drawn at 26dp: the finger finds it, the key keeps its name.
        val r = Dp.of(getContext(), TOUCH_DP) * 0.5f
        val cx = right - Dp.of(getContext(), RESIZE_DP) * 0.5f
        val cy = bottom - Dp.of(getContext(), RESIZE_DP) * 0.5f
        return Math.abs(x - cx) <= r && Math.abs(y - cy) <= r
    }

    /**
     * The key, the way XtMapper draws it.
     *
     * <p>A round with the control's **button** centred on it in the title size. XtMapper puts
     * a delete button on the lower right corner; the port puts the **resize handle** there
     * and keeps the delete on the key's own sheet, where it cannot be hit by accident while
     * the key is being dragged around.
     *
     * <p>The round says the key the control is bound to -- "F", "MOUSE_LEFT" -- and not the
     * control's name: the board is where the keys are placed and the keys are read there,
     * and the player is pressing the key, not the control's name. A control with several
     * keys says its name instead, because it has no one button to show: a stick is four
     * keys and it says "Move".
     *
     * <p>The type is in the catalog's tile and in the binding's own sheet.
     */
    override fun onDraw(canvas: Canvas) {
        val r = Math.min(width, height) / 2f - 2
        val cx = width / 2f
        val cy = height / 2f
        canvas.drawCircle(cx, cy, r, mFill)
        canvas.drawCircle(cx, cy, r, mStroke)

        // Java's String.split("\n") drops the trailing empty strings and Kotlin's
        // keeps them, and an extra empty line would move the label down.
        //
        // An Order's point carries its number and not the control's name: the points
        // are the taps, and the number is what says which of them comes first.
        val lines = if (mPoint >= 0) {
            listOf((mPoint + 1).toString())
        } else {
            mBinding.boardLabel().split("\n").dropLastWhile { it.isEmpty() }
        }
        // Material's title size, shrunk when a name is too long for the round. The
        // name is the whole point of the key, and it is read at a glance over a game.
        var textSize = TypeScale.TITLE_LARGE_SP * resources.displayMetrics.scaledDensity
        mText.setTextSize(textSize)
        for (line in lines) {
            val width = mText.measureText(line)
            if (width > r * 1.7f) {
                textSize *= r * 1.7f / width
                mText.setTextSize(textSize)
            }
        }
        if ("joystick".equals(mBinding.type)) {
            // One tick per direction the stick pushes, drawn where it pushes: the disc
            // is four directions and not one button. The mark is in the stroke colour
            // the key already has, so it reads the same in the editor and over a game.
            // The dead zone in the middle: the circle the engine never puts its touch
            // in, drawn where it is.
            val tick = Math.max(2f, r * MapDocument.STICK_DEAD_ZONE)
            val inner = r * 0.72f
            val outer = r * 0.94f
            for (dir in service.mDocument.stickBindings(mBinding.stick)) {
                if (dir.dx == 0f && dir.dy == 0f) {
                    continue
                }
                canvas.drawLine(cx + dir.dx * inner, cy + dir.dy * inner,
                        cx + dir.dx * outer, cy + dir.dy * outer, mStroke)
            }
            canvas.drawCircle(cx, cy, tick, mStroke)
        }
        var y = cy + (lines.size - 1) * mText.getTextSize() * 0.55f
        for (line in lines) {
            canvas.drawText(line, cx,
                    y - (mText.descent() + mText.ascent()) / 2f, mText)
            y += mText.getTextSize() * 1.1f
        }
        if (mGear != null) {
            // The gear is in the upper right corner: it opens the look's own settings.
            // The lower right corner is the resize handle's.
            val size = Dp.of(getContext(), GEAR_DP)
            mGear.setBounds(width - size, 0, width, size)
            mGear.draw(canvas)
        }
        if (mResize != null) {
            // The resize handle on the lower right corner. It is the editor's own, so
            // it is not drawn over a running game.
            val size = Dp.of(getContext(), RESIZE_DP)
            mResize.setBounds(
                    (width - size * 0.9f).toInt(), (height - size * 0.9f).toInt(),
                    (width + size * 0.1f).toInt(), (height + size * 0.1f).toInt())
            mResize.draw(canvas)
        }
    }
}

/** The gear drawn at the upper right of a look control, in dp. */
private const val GEAR_DP = 30

/** The resize handle on the lower right corner of a key, in the editor, in dp. */
private const val RESIZE_DP = 26

/**
 * How big an Order's point is drawn, in dp.
 *
 * <p>It is smaller than a key: a point is a place a finger taps and not a control the
 * player presses and holds, and ten of them on one board have to be told apart.
 */
private const val POINT_DP = 56

/**
 * The touch target of the gear and of the resize handle, in dp.
 *
 * <p>Material's minimum is 48dp and the glyphs are smaller than that: the handle sits on a
 * control that has to stay visible, and a big handle would cover the key's own name. So the
 * target and the glyph are two numbers, and the target is the one a fingertip aims at.
 *
 * <p>The board is drawn over a running game, and a target that covers more of the game than
 * the glyph does can take a tap that belonged to the game. That is measured on the device,
 * not here.
 */
private const val TOUCH_DP = 48

/** A touch held this long on a key is a long press, and opens the key's own sheet. */
private const val LONG_PRESS_MS = 500L

/** A fraction of the screen, kept inside the screen. */
private fun clamp01(v: Float): Float {
    return if (v < 0.02f) 0.02f else Math.min(v, 0.98f)
}

/** The same colour at a different alpha: an MD3 state layer over a surface. */
private fun withAlpha(color: Int, alpha: Int): Int {
    return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
}
