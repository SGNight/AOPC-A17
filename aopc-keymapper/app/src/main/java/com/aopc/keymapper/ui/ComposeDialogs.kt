package com.aopc.keymapper

import android.app.AlertDialog
import android.app.Activity
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/**
 * The app's own dialogs, with Material 3 content in a platform window.
 *
 * <p>The window is the platform's `Dialog` and the content is Compose's. The reason is
 * the overlay window: a `Dialog` raised from a Service has to be typed as an overlay
 * window **before** it is shown, and Compose's own `Dialog` shows itself the moment it is
 * composed -- with no window to re-type. The control's sheet says the same thing.
 *
 * <p>**A service does not get the app's theme.** The manifest's `android:theme` is the
 * theme of the app's *activities*, and a service's context is the application's own
 * context, whose theme is the platform's default. The theme is therefore **named**
 * here instead of being resolved, and the rows are the app's own colours.
 *
 * <p>A dialog raised from a Service owns a [ComposeOwner] and takes it down with the
 * window: a composition that is left behind keeps its recomposer alive, and the mapper
 * raises these dialogs over and over while a game is played. A dialog raised by an
 * Activity uses the Activity's own owners, which follow its life.
 */
internal object ComposeDialogs {

    /** A list of choices: the player picks one and the dialog goes away. */
    fun list(
        context: Context,
        title: String,
        items: List<String>,
        overlay: Boolean = true,
        onPick: (Int) -> Unit,
    ): AlertDialog {
        var dialog: AlertDialog? = null
        val view = ComposeView(context)
        val owner = owner(view)
        view.setContent {
            AopcTheme {
                ListPickerContent(title, items) { which ->
                    onPick(which)
                    dialog?.dismiss()
                }
            }
        }
        dialog = build(context, view, owner, overlay)
        return dialog
    }

    /**
     * One number the player types.
     *
     * <p>The number is handed over as it stands and the rule about what a number means
     * stays with the caller: the two dialogs that ask for the mouse's density have one
     * rule between them, and it is not here.
     */
    fun number(
        context: Context,
        title: String,
        message: String,
        initial: String,
        overlay: Boolean = true,
        onConfirm: (String) -> Unit,
    ): AlertDialog {
        var dialog: AlertDialog? = null
        var text by mutableStateOf(initial)
        val view = ComposeView(context)
        val owner = owner(view)
        view.setContent {
            AopcTheme {
                NumberFieldContent(
                    title = title,
                    message = message,
                    value = text,
                    onValueChanged = { text = it },
                    onConfirm = {
                        onConfirm(text)
                        dialog?.dismiss()
                    },
                    onDismiss = { dialog?.dismiss() },
                )
            }
        }
        dialog = build(context, view, owner, overlay)
        return dialog
    }

    /** A message, and one button to close it. */
    fun message(
        context: Context,
        title: String,
        message: String,
        overlay: Boolean = true,
    ): AlertDialog {
        var dialog: AlertDialog? = null
        val view = ComposeView(context)
        val owner = owner(view)
        view.setContent {
            AopcTheme {
                MessageContent(title, message) { dialog?.dismiss() }
            }
        }
        dialog = build(context, view, owner, overlay)
        return dialog
    }

    /**
     * The owner the composition needs, when the window's own tree does not carry one.
     *
     * <p>An Activity's tree already has the owners Compose wants, and they follow the
     * Activity's life. A dialog raised from a Service has no such tree, so it gets an
     * owner of its own.
     */
    private fun owner(view: ComposeView): ComposeOwner? {
        if (view.context is Activity) {
            return null
        }
        val owner = ComposeOwner()
        owner.resume()
        view.setViewTreeLifecycleOwner(owner)
        view.setViewTreeSavedStateRegistryOwner(owner)
        return owner
    }

    /**
     * The window: the platform's own dialog.
     *
     * <p>The overlay type is set before the dialog is shown, because a `Dialog` raised from
     * a Service has no token of its own and the overlay type is what gives it one.
     */
    private fun build(
        context: Context,
        view: ComposeView,
        owner: ComposeOwner?,
        overlay: Boolean,
    ): AlertDialog {
        val dialog = AlertDialog.Builder(context, R.style.Theme_GamesManager_Dialog)
                .setView(view)
                .create()
        val window = dialog.window!!
        if (overlay) {
            window.setType(OverlayWindows.OVERLAY_TYPE)
        }
        if (owner != null) {
            // The owner goes on the DECOR VIEW as well as on the ComposeView, and that is
            // the whole difference between a dialog that opens and an app that dies.
            //
            // Compose resolves the window recomposer against the window's *content child* --
            // for an alert dialog that is the platform's own panel, the `parentPanel` -- and
            // it looks the owner up from there, walking up the tree. The ComposeView is a
            // DESCENDANT of that panel, so an owner set on the ComposeView alone is never
            // found, and the composition dies on the first attach with
            //
            //     IllegalStateException: ViewTreeLifecycleOwner not found from
            //     com.android.internal.widget.AlertDialogLayout{... android:id/parentPanel}
            //
            // The decor view is the panel's ancestor, so the walk finds the owner there.
            // It is put on before the dialog is shown, because the attach that kills the
            // app happens while the window goes up.
            window.decorView.setViewTreeLifecycleOwner(owner)
            window.decorView.setViewTreeSavedStateRegistryOwner(owner)
            dialog.setOnDismissListener { owner.destroy() }
        }
        dialog.show()
        return dialog
    }
}
