package com.aopc.keymapper

import android.content.Context
import android.content.SharedPreferences

import org.json.JSONArray

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets

/**
 * The two input profiles a game can have, and which one is live.
 *
 * <p>A profile is just a key map document: the JSON the app stores and the preset catalog ships.
 * The engine never sees that JSON: it reads the layout as a flat list of numbers, which the app
 * builds from the document when it pushes it.
 * Slot 1 is for keyboard, mouse and touchpad -- a touchpad is a mouse at the framework level, so
 * it needs no slot of its own -- and slot 2 for a gamepad. A document the user made wins; until
 * the layout editor writes one, the preset catalog supplies the slot, from its entry for the game
 * or from its {@code "default"} entry, so both slots work from the first launch.
 *
 * <p>The chosen slot is a scalar, so it lives in SharedPreferences. Documents are files under
 * {@code files/maps/<package>/}, where the editor will also keep its screenshot backdrop.
 */
internal class Profiles(context: Context) {

    companion object {

        /** Slot names; also the document file names and the storage keys. */
        const val DESKTOP = "desktop"
        const val GAMEPAD = "gamepad"

        /**
         * The biggest layout the app reads or writes.
         *
         * <p>The catalogue's own reader has the same cap. A layout is the player's own
         * file: it can be truncated, half-written or hand-edited, and a file that is
         * read whole is a launch that dies with an OutOfMemoryError instead of with a
         * message.
         */
        const val MAX_BYTES = 1024 * 1024
    }

    private val mPrefs: SharedPreferences
    private val mMaps: File
    private val mCatalog: Catalog

    init {
        mPrefs = context.getSharedPreferences("profiles", Context.MODE_PRIVATE)
        mMaps = File(context.filesDir, "maps")
        mCatalog = Catalog.load(context)
    }

    /** The slot last chosen for {@code pkg}; desktop if nothing was chosen yet. */
    internal fun active(pkg: String): String {
        return if (GAMEPAD == mPrefs.getString(pkg + "/active", null)) GAMEPAD else DESKTOP
    }

    internal fun setActive(pkg: String, profile: String) {
        mPrefs.edit().putString(pkg + "/active", profile).apply()
    }

    /**
     * Whether this game should start full screen.
     *
     * <p>Per game, not global: a game that needs a window and a game that needs the whole
     * screen can both be remembered. The default for a game with no stored value is
     * fullscreen -- the port's own rule is that a game must be fullscreen for two runs to be
     * comparable.
     */
    internal fun fullscreen(pkg: String): Boolean {
        return mPrefs.getBoolean(pkg + "/fullscreen", true)
    }

    internal fun setFullscreen(pkg: String, fullscreen: Boolean) {
        mPrefs.edit().putBoolean(pkg + "/fullscreen", fullscreen).apply()
    }

    /**
     * Whether this game's data is erased before it is launched.
     *
     * <p>Off unless the player turns it on. Erasing a game's data is destructive and
     * slow -- the game downloads its assets again -- so it is the player's choice, and
     * it is remembered per game, like the profile and the window.
     */
    internal fun cleanData(pkg: String): Boolean {
        return mPrefs.getBoolean(pkg + "/cleanData", false)
    }

    internal fun setCleanData(pkg: String, clean: Boolean) {
        mPrefs.edit().putBoolean(pkg + "/cleanData", clean).apply()
    }

    /** The user's document for {@code pkg} in {@code profile}, or the catalog's preset. */
    internal fun document(pkg: String, profile: String): String {
        return try {
            read(FileInputStream(documentFile(pkg, profile)))
        } catch (e: IOException) {
            // No user document yet: the catalog's preset for the slot stands in.
            val preset = mCatalog.document(pkg, profile)
            preset ?: ""
        }
    }

    /**
     * Whether this game has a layout of its own.
     *
     * <p>The catalog's default layout stands in for every game that has no entry of its own,
     * so "has a document" is true of all of them and says nothing about any of them. A game
     * is mapped when the player has made it one -- the user's own file -- or when the
     * catalog carries an entry for that package.
     */
    internal fun hasLayout(pkg: String, profile: String): Boolean {
        return documentFile(pkg, profile).isFile || mCatalog.hasDocument(pkg, profile)
    }

    /**
     * Where the editor writes a layout.
     *
     * <p>The editor writes this file, and the app reads it back the next time the game starts:
     * a layout the user made wins over the catalog's preset.
     */
    internal fun documentFile(pkg: String, profile: String): File {
        return File(File(mMaps, pkg), profile + ".json")
    }

    /**
     * Gives this game a layout of its own, so the player has it mapped.
     *
     * <p>The file is what makes a game mapped -- `hasLayout` is the file's own existence --
     * so there is no membership list to add the game to.
     *
     * <p>The file holds **the document the game already had**: the catalogue's document for
     * this slot -- the game's own entry, or the default that stands in for every game
     * without one. That is the whole point of writing it down. `document()` prefers the
     * player's own file over the catalogue's, so a file written over a good preset would
     * replace it -- and an empty file would replace eight working controls with none. A slot
     * the catalogue has nothing for gets an empty layout, and that is the case the feature
     * is really about: the player fills it in afterwards.
     *
     * <p>A game that is already mapped is left alone. A layout of its own, or an entry of
     * its own in the catalogue, is not the auto-add's to replace.
     *
     * @return true when it wrote a layout.
     */
    internal fun ensureLayout(pkg: String, profile: String): Boolean {
        if (hasLayout(pkg, profile)) {
            return false
        }
        // The catalogue's own answer, and not `document()`: that one prefers the player's
        // own file, and this is called before the file is there. Reading it after the write
        // would copy the file into itself.
        val preset = mCatalog.document(pkg, profile) ?: MapDocument().toJson()
        return writeLayoutIfUnmapped(documentFile(pkg, profile), preset)
    }

    /**
     * The game's own control overrides, or an empty array when the catalog has none.
     *
     * <p>The palette sits under the game's entry in the catalog, so it is the same for both
     * profiles: it is the game's list of controls, not a layout.
     */
    internal fun palette(pkg: String): JSONArray {
        return mCatalog.palette(pkg)
    }

    /** Reads the player's own file, refusing anything larger than the cap. */
    private fun read(input: InputStream): String {
        input.use { stream ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            while (true) {
                val n = stream.read(buf)
                if (n <= 0) {
                    break
                }
                out.write(buf, 0, n)
                if (out.size() > MAX_BYTES) {
                    // The file is not a layout.  The reader above it catches this
                    // and the catalogue's preset stands in, which is what happens
                    // for a layout that cannot be read at all.
                    throw IOException("the layout is larger than " + (MAX_BYTES shr 10) + " KiB")
                }
            }
            return String(out.toByteArray(), StandardCharsets.UTF_8)
        }
    }
}
