// Copyright (C) 2026 The BoringDroid Project
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//      http://www.apache.org/licenses/LICENSE-2.0
package com.aopc.systemui.calendar

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import com.aopc.systemui.PanelWindow
import com.aopc.systemui.R
import com.aopc.systemui.dimDp
import com.aopc.systemui.dimPx
import com.aopc.systemui.isRealOutsidePress
import com.aopc.systemui.weldY

/**
 * Owns the boringdroid-managed calendar / clock overlay window, opened by tapping the taskbar
 * clock. Window lifecycle lives in [PanelWindow]; this class only builds the content and
 * owns the event [loader] (stopped via the host's dismissal hook).
 *
 * Mutual exclusion with the action center is enforced by the caller (`SystemUIOverlay`) — the
 * window itself does not know about its sibling.
 */
class CalendarClockWindow(
    private val pluginContext: Context,
    private val hostContext: Context,
    /** Live chrome scale; the weld below must use the same scale as the advertised inset. */
    private val densityScaleProvider: () -> Float = { 1f },
) {
    private var loader: CalendarEventLoader? = null
    private val resources = pluginContext.resources

    /**
     * The panel's own width, in px and in dp.
     *
     * The dp figure is what the pane scaffold's size class is taken from -- see dimDp in
     * PanelWindow.kt.
     */
    private val panelWidthPx = resources.dimPx(R.dimen.calendar_clock_window_width)
    private val panelWidthDp = resources.dimDp(R.dimen.calendar_clock_window_width)

    private val host =
        PanelWindow(
            pluginContext,
            hostContext,
            widthPx = panelWidthPx,
            heightPx = resources.getDimension(R.dimen.calendar_clock_window_height).toInt(),
            gravity = Gravity.BOTTOM or Gravity.END,
            // Welded to the dock, same as the action center -- see ActionCenterWindow.
            x = resources.getDimension(R.dimen.calendar_clock_window_margin_end).toInt(),
            yProvider = { weldY(resources, densityScaleProvider()) },
            onDismissed = {
                loader?.destroy()
                loader = null
            },
        )

    @SuppressLint("ClickableViewAccessibility")
    fun toggle() = host.toggle(::buildRoot)

    fun dismiss() = host.dismiss()

    private fun buildRoot(ctx: Context): View {
        val root = FrameLayout(ctx)
        root.id = R.id.calendar_clock_root
        val colorAttr = TypedValue()
        root.setBackgroundColor(
            if (ctx.theme.resolveAttribute(android.R.attr.colorPrimaryDark, colorAttr, true)) {
                colorAttr.data
            } else {
                Color.BLACK
            }
        )
        // The loader is built before the layout because the layout asks it for the month it
        // is showing: the query follows the month navigation, so every month the user walks
        // to has its own events. It used to be queried once, for the month the panel opened
        // on, and never again.
        val loader = CalendarEventLoader(hostContext).also { this.loader = it }
        val layout =
            CalendarClockLayout(ctx, panelWidthDp = panelWidthDp) { anchor ->
                val gridStart = CalendarGridHelpers.monthGridStart(anchor)
                val gridEnd = CalendarGridHelpers.monthGridEnd(gridStart)
                loader.loadRange(gridStart, gridEnd)
            }
        root.addView(
            layout,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        val cornerRadius =
            pluginContext.resources.getDimension(R.dimen.calendar_clock_corner_radius)
        root.outlineProvider =
            object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, cornerRadius)
                }
            }
        root.clipToOutline = true
        root.setOnTouchListener { _, event ->
            // A click away closes the panel; a pointer gesture does not. See isRealOutsidePress.
            if (isRealOutsidePress(event)) dismiss()
            false
        }
        return root
    }
}
