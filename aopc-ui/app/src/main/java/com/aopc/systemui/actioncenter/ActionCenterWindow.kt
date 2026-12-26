// Copyright (C) 2026 The BoringDroid Project
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//      http://www.apache.org/licenses/LICENSE-2.0
package com.aopc.systemui.actioncenter

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import com.aopc.systemui.PanelWindow
import com.aopc.systemui.R
import com.aopc.systemui.dimDp
import com.aopc.systemui.dimPx
import com.aopc.systemui.isRealOutsidePress
import com.aopc.systemui.weldY

/**
 * Owns the boringdroid-managed action-center overlay window. Window lifecycle lives in
 * [PanelWindow]; this class only builds the content (root frame + [ActionCenterLayout]
 * + rounded outline + outside-touch dismiss).
 */
class ActionCenterWindow(
    private val pluginContext: Context,
    private val hostContext: Context,
    /** Live chrome scale; the weld below must use the same scale as the advertised inset. */
    private val densityScaleProvider: () -> Float = { 1f },
) {
    private val resources = pluginContext.resources

    /**
     * The panel's own width, in px and in dp.
     *
     * The dp figure is what the pane scaffold's size class is taken from -- see dimDp in
     * PanelWindow.kt.
     */
    private val panelWidthPx = resources.dimPx(R.dimen.action_center_window_width)
    private val panelWidthDp = resources.dimDp(R.dimen.action_center_window_width)

    private val host =
        PanelWindow(
            pluginContext,
            hostContext,
            widthPx = panelWidthPx,
            heightPx = resources.getDimension(R.dimen.action_center_window_height).toInt(),
            gravity = Gravity.BOTTOM or Gravity.END,
            // Welded to the dock: Gravity.BOTTOM is computed relative to the
            // inset-adjusted bottom (above the TYPE_NAVIGATION_BAR taskbar), so WMS already
            // leaves room for the taskbar. weldY drops the panel onto the dock's top edge
            // with no dead band; a positive gap here floats it.
            x = resources.getDimension(R.dimen.action_center_window_margin_end).toInt(),
            yProvider = { weldY(resources, densityScaleProvider()) },
            // The Action Center has to be visible on the lock screen, and WMS hides every
            // window below the keyguard's own window (TYPE_NOTIFICATION_SHADE, layer 17)
            // while the keyguard is up. TYPE_APPLICATION_OVERLAY is layer 11, so it would
            // be hidden exactly when it is needed. TYPE_NAVIGATION_BAR_PANEL is layer 25 --
            // the same type the dock uses, and it is above the keyguard.
            windowType = WindowManager.LayoutParams.TYPE_NAVIGATION_BAR_PANEL,
            // The stock lock screen's pull-down opens this panel through the scene
            // framework's Action Center overlay. When the panel goes away, that overlay
            // has to go with it, or the next pull-down has nothing to open.
            onDismissed = { ActionCenterBridge.onWindowDismissed() },
        )

    @SuppressLint("ClickableViewAccessibility")
    fun toggle() = host.toggle(::buildRoot)

    /**
     * Open without closing if already open. [ActionCenterBridge] uses this rather than [toggle]
     * so several stock expand paths firing for one gesture cannot close the panel the first
     * one opened.
     */
    fun show() {
        if (!host.isShowing()) host.show(::buildRoot)
    }

    fun dismiss() = host.dismiss()

    /** Whether the panel's window is on screen. */
    fun isShowing(): Boolean = host.isShowing()

    private fun buildRoot(ctx: Context): View {
        // The panel is being built to be shown, so the user is about to see the notifications.
        // PanelWindow only calls this factory on the show path, which makes it the one place
        // that knows "the action center is open" without a second onShown callback.
        //
        // Ask for a re-read of the system's notifications: the list is a mirror of them,
        // and the mirror is stale whenever something else changed it -- the stock shade's
        // "clear all", or a notification that was dismissed while the panel was closed.
        // The re-read runs off the main thread and the feed's flow delivers the result,
        // so opening the panel does not wait for the system to answer.
        NotificationMirrorService.resync()
        // What the feed holds right now has been seen. The re-read marks the rest as
        // seen when it lands, so a notification that arrived while the panel was closed
        // is not left claiming to be unread.
        NotificationFeed.markAllSeen()
        val root = FrameLayout(ctx)
        root.id = R.id.action_center_root
        val colorAttr = TypedValue()
        root.setBackgroundColor(
            if (ctx.theme.resolveAttribute(android.R.attr.colorPrimaryDark, colorAttr, true)) {
                colorAttr.data
            } else {
                Color.BLACK
            }
        )
        val layout = ActionCenterLayout(ctx, panelWidthDp = panelWidthDp)
        root.addView(
            layout,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        val cornerRadius = pluginContext.resources.getDimension(R.dimen.action_center_corner_radius)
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
