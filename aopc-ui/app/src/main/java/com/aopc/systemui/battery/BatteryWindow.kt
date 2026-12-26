// Copyright (C) 2026 The BoringDroid Project
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//      http://www.apache.org/licenses/LICENSE-2.0
package com.aopc.systemui.battery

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
import com.aopc.systemui.isRealOutsidePress
import com.aopc.systemui.taskbar.TaskbarState
import com.aopc.systemui.weldY

/**
 * Battery detail panel, opened by tapping the taskbar tray's battery readout.
 *
 * Deliberately a window of its own rather than another section of the Action Center: the tray
 * button sits on the far side of the dock from the notification bell, and a panel anchored under
 * the clock keeps the two from competing for the same corner. Lifecycle lives in [PanelWindow],
 * exactly as for the calendar and action-center panels.
 *
 * Mutually exclusive with those siblings is enforced by `SystemUIOverlay`, not here.
 */
class BatteryWindow(
    private val pluginContext: Context,
    private val hostContext: Context,
    private val state: TaskbarState,
) {
    private val resources = pluginContext.resources
    private val host =
        PanelWindow(
            pluginContext,
            hostContext,
            widthPx = resources.getDimension(R.dimen.battery_window_width).toInt(),
            // Height wraps: the row count is fixed, but wrapping avoids clipping the last row if
            // a value ever grows to two lines.
            heightPx = resources.getDimension(R.dimen.battery_window_height).toInt(),
            gravity = Gravity.BOTTOM or Gravity.END,
            x = resources.getDimension(R.dimen.battery_window_margin_end).toInt(),
            // Welded to the dock, same as the action center -- see ActionCenterWindow.
            yProvider = { weldY(resources, state.densityScale.value) },
        )

    @SuppressLint("ClickableViewAccessibility")
    fun toggle() = host.toggle(::buildRoot)

    fun dismiss() = host.dismiss()

    private fun buildRoot(ctx: Context): View {
        val root = FrameLayout(ctx)
        root.id = R.id.battery_root
        val colorAttr = TypedValue()
        root.setBackgroundColor(
            if (ctx.theme.resolveAttribute(android.R.attr.colorPrimaryDark, colorAttr, true)) {
                colorAttr.data
            } else {
                Color.BLACK
            }
        )
        val layout = BatteryLayout(ctx, state)
        root.addView(
            layout,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        val cornerRadius = resources.getDimension(R.dimen.battery_window_corner_radius)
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
