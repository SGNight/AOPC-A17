package com.aopc.keymapper

import android.app.AlertDialog
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/**
 * The key picker: the physical key that drives a control.
 *
 * <p>It is one list and a field, and not a category and then a list. The platform knows
 * several hundred keys, and they are spread over eleven categories -- so the player picks a
 * category, and then has to find the key inside it, and the key they wanted was in the other
 * category. The field is the whole answer to that: the player types two letters and the
 * list narrows to the keys that carry them.
 *
 * <p>The categories are still there, as the headings of the list, so the player can read
 * where a key belongs when they are looking for one and not for another.
 *
 * <p>The match is on a part of the name and not on the whole of it: "pad" finds the DPAD
 * keys and "mouse" finds the mouse's own, and neither is at the start of the name.
 *
 * <p>The list and the field are Compose, in Material 3: the drawing lives in
 * `ui/KeyPickerContent.kt` and this file is the **root** of the composition, the way the
 * editor's chrome and the mouse's panel are.
 *
 * <p>The window is still the platform's own `Dialog`, raised with
 * `TYPE_APPLICATION_OVERLAY`: it is shown over a game, and a `Dialog` from a Service needs
 * an overlay window type or it has no token.
 */
internal class KeyPicker(
    private val context: Context,
    /** The name of a category, by its id. */
    private val titleOf: (String) -> String,
    /** The player chose a key. */
    private val onPick: (String) -> Unit,
    /**
     * The categories to show, or null for all of them.
     *
     * <p>An analog stick's second axis is an axis and not a key, so the picker that
     * chooses it shows the gamepad's axes and nothing else: a list of four hundred
     * keys, of which twelve are the answer, is a list the player has to search.
     */
    private val categories: Set<String>? = null,
) {

    /** One row of the list: a heading, or a key. */
    class Row(
        /** The key, or null when the row is a heading. */
        val key: String?,
        /** What the row says. */
        val label: String,
    )

    /** Every row, in the order the picker lists them. */
    private val rows: List<Row> = buildRows()

    /** What the player has typed. */
    private var query by mutableStateOf("")

    /** The rows that are shown now: the ones that match what the player typed. */
    private var shown by mutableStateOf(rows)

    /** The owner the composition needs: a window of a Service has no Activity to give one. */
    private val owner = ComposeOwner()

    /** The picker's view. It is the dialog's content. */
    private val view = ComposeView(context)

    /** The dialog, while it is on screen. */
    private var dialog: AlertDialog? = null

    init {
        owner.resume()
        view.setViewTreeLifecycleOwner(owner)
        view.setViewTreeSavedStateRegistryOwner(owner)
        view.setContent {
            AopcTheme {
                KeyPickerContent(
                    rows = shown,
                    query = query,
                    onQueryChanged = { filter(it) },
                    onPick = { pick(it) },
                )
            }
        }
    }

    /**
     * Every row: the categories in the picker's own order, and the keys of each category in
     * the platform's order.
     */
    private fun buildRows(): List<Row> {
        val groups = KeyCatalog.groups()
        val out = ArrayList<Row>()
        for (id in KeyCatalog.CATEGORIES) {
            if (categories != null && !categories.contains(id)) {
                continue
            }
            val keys = groups[id] ?: continue
            if (keys.isEmpty()) {
                continue
            }
            out.add(Row(null, titleOf(id)))
            for (key in keys) {
                out.add(Row(key, KeyCatalog.display(key)))
            }
        }
        return out
    }

    /**
     * The rows that match what the player typed.
     *
     * <p>A heading is kept when one of the keys under it matches, and it is dropped when
     * none of them do: a heading with nothing under it is a heading about nothing.
     */
    private fun filter(text: String) {
        query = text
        val needle = text.trim()
        if (needle.isEmpty()) {
            shown = rows
            return
        }
        val out = ArrayList<Row>()
        var heading: Row? = null
        for (row in rows) {
            if (row.key == null) {
                heading = row
                continue
            }
            if (!matches(row.label, needle)) {
                continue
            }
            if (heading != null) {
                out.add(heading)
                heading = null
            }
            out.add(row)
        }
        shown = out
    }

    /** Whether a key's name carries what the player typed. */
    private fun matches(label: String, needle: String): Boolean {
        return label.lowercase().contains(needle.lowercase())
    }

    /**
     * The player chose a key.
     *
     * <p>The picker is a modal window over the game, so it goes away as soon as a key is
     * picked: a dialog that stays takes every touch away from the game underneath it, and
     * it outlives the editor.
     */
    private fun pick(key: String) {
        dismiss()
        onPick(key)
    }

    /** Shows the picker. */
    fun show() {
        val built = AlertDialog.Builder(context, R.style.Theme_GamesManager_Dialog)
                .setView(view)
                .create()
        dialog = built
        val window = built.window!!
        window.setType(OverlayWindows.OVERLAY_TYPE)
        // The owner goes on the decor view as well as on the ComposeView, and the reason is
        // the same as in ComposeDialogs: Compose looks the owner up from the window's
        // content child -- the platform's own `parentPanel` -- and walks up from there. The
        // ComposeView is below that panel, so an owner on the ComposeView alone is never
        // found, and the picker dies on the first attach with "ViewTreeLifecycleOwner not
        // found from ...parentPanel". The decor view is the panel's ancestor, so the walk
        // finds it there, and it is put on before the dialog is shown.
        window.decorView.setViewTreeLifecycleOwner(owner)
        window.decorView.setViewTreeSavedStateRegistryOwner(owner)
        built.show()
    }

    /** Takes the picker away, composition and all. */
    private fun dismiss() {
        dialog?.dismiss()
        dialog = null
        owner.destroy()
    }
}
