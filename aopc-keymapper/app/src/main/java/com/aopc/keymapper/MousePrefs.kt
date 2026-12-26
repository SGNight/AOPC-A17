package com.aopc.keymapper

import android.content.Context

/**
 * The mouse's own settings: the ones that belong to the mouse and not to the game.
 *
 * <p>The density is the mouse's and the inversion is the mouse's: the same mouse is in
 * every game, and a setting that had to be made again for each game would be a setting
 * that is wrong in the next one.
 *
 * <p>They live in the mapper's own preferences file, next to the density that was
 * already there, so the density the player chose survives the change.
 */
internal object MousePrefs {

    /** The mapper's own preferences file. */
    private const val PREFS = "games_manager"

    /** The density's key: the one that was already in use. */
    private const val KEY_DPI = "mouse_dpi"

    /** The inversion's key. */
    private const val KEY_INVERT = "mouse_invert"

    /** The mouse's density, as the user says it is. */
    fun dpi(context: Context): Int {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt(KEY_DPI, Sensitivity.DEFAULT_MOUSE_DPI)
    }

    /** Writes the mouse's density down. */
    fun setDpi(context: Context, dpi: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putInt(KEY_DPI, dpi).apply()
    }

    /**
     * Whether the mouse's movement is inverted.
     *
     * <p>It is off unless the player turns it on: a look that runs the way the mouse runs
     * is the right way round, and the switch is there for the mouse that does not, and for
     * the game that wants the other way round.
     */
    fun invert(context: Context): Boolean {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_INVERT, false)
    }

    /** Turns the inversion on or off. */
    fun setInvert(context: Context, invert: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_INVERT, invert).apply()
    }
}
