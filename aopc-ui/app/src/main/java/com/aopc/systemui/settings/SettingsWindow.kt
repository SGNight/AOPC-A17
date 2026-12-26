package com.aopc.systemui.settings

import android.annotation.SuppressLint
import android.content.Context
import android.view.Gravity
import android.view.WindowManager
import com.aopc.systemui.PluginComposeView
import com.aopc.systemui.R
import com.aopc.systemui.isRealOutsidePress
import com.aopc.systemui.PanelWindow
import com.aopc.systemui.taskbar.TaskbarState
import com.aopc.systemui.theme.AopcMaterialTheme

/**
 * The shell's settings panel.
 *
 * **It is a panel, not a page of the stock Settings app.** The shell lives in a floating
 * window that is rebuilt every time it is opened, so it cannot host an Activity, and a
 * desktop user wants the shell's own settings -- the dock's size, the accent, the tweaks
 * -- in one place rather than in three different apps.
 *
 * The window is a centred dialog with a wrapped size: the panel measures itself, so a
 * short list does not sit in a tall box and a long one (the tweaks) does not run off the
 * screen.
 */
class SettingsWindow(
    private val pluginContext: Context,
    private val hostContext: Context,
    private val state: TaskbarState,
) {
    private val host =
        PanelWindow(
            pluginContext,
            hostContext,
            widthPx = WindowManager.LayoutParams.WRAP_CONTENT,
            heightPx = WindowManager.LayoutParams.WRAP_CONTENT,
            gravity = Gravity.CENTER,
            // The dock owns the bottom of the screen, so the panel is moved up by half
            // the dock's height: centred, its bottom edge would otherwise reach half
            // the dock's height below the dock's top edge and sit on top of it. The
            // panel's own height is capped at the room above the dock (SettingsPanel).
            yProvider = {
                val dockPx =
                    state.contentHeightPx.takeIf { it > 0 }
                        ?: pluginContext.resources.getDimensionPixelSize(R.dimen.taskbar_window_height)
                -dockPx / 2
            },
        )

    @SuppressLint("ClickableViewAccessibility")
    fun toggle() =
        host.toggle { ctx ->
            PluginComposeView(ctx) {
                AopcMaterialTheme { SettingsPanel(state, pluginContext) { dismiss() } }
            }.apply {
                setOnTouchListener { _, event ->
                    // A click away closes the panel; a pointer gesture does not.
                    // See isRealOutsidePress.
                    if (isRealOutsidePress(event)) dismiss()
                    false
                }
            }
        }

    fun dismiss() = host.dismiss()
}
