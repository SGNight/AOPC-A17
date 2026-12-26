package com.aopc.keymapper

import android.content.Context
import android.content.pm.ApplicationInfo
import android.util.Log

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.HashSet

/**
 * The preset catalog: one JSON document holding a key map per package and slot.
 *
 * <pre>
 * { "version": 1,
 *   "layouts": { "&lt;package&gt;": { "desktop": {"bindings": [...]}, "gamepad": {...} },
 *                "default":   { "desktop": {"bindings": [...]}, "gamepad": {...} } } }
 * </pre>
 *
 * <p>Every install ships a copy in {@code res/raw/keymaps.json}; fetching or importing replaces a
 * second copy in {@code files/keymaps.json}, and a per-game layout the user saved under
 * {@code files/maps/} still wins over both. A catalog is searched for the game's own entry and
 * then for {@code "default"}, so a game with no entry of its own still gets a working profile.
 *
 * <p>The fetched copy is untrusted input: it is validated whole before it replaces the previous
 * one, which is kept when the download or the validation fails.
 */
internal class Catalog private constructor(
    private val mFetched: JSONObject?,
    private val mShipped: JSONObject?,
    /** The packages on this device: a game's own entry is only used when it is installed. */
    private val mInstalled: Set<String>,
) {

    companion object {

        /** File name of the fetched copy; not a path, so it cannot escape the files directory. */
        const val FILE = "keymaps.json"

        private const val TAG = AopcLog.TAG
        private const val DEFAULT = "default"
        // Kotlin has no "<<" operator -- a shift is an infix function, and a function call
        // is not a compile-time constant, so the number is written out.
        private const val MAX_BYTES = 1_048_576
        private const val TIMEOUT_MS = 10_000

        internal fun load(context: Context): Catalog {
            return Catalog(
                parseQuietly(readFile(cached(context))),
                parseQuietly(readShipped(context)),
                installedPackages(context),
            )
        }

        /** When the fetched copy was stored, or 0 while the shipped copy is the only one. */
        internal fun fetchedAt(context: Context): Long {
            val file = cached(context)
            return if (file.isFile) file.lastModified() else 0
        }

        /** Downloads and validates a catalog, without storing it. */
        internal fun fetch(url: String): String {
            // URI rather than the deprecated URL(String) constructor; URI.create rejects a bad URL
            // with IllegalArgumentException, which the caller reports like any other failure.
            val parsed: URL = URI.create(url).toURL()
            val scheme = parsed.protocol
            if (scheme != "https" && scheme != "http") {
                // openConnection() would hand back a non-HTTP connection and the cast would throw.
                throw IOException("not an http(s) URL: " + url)
            }
            val connection = parsed.openConnection() as HttpURLConnection
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.setRequestProperty("User-Agent", "GamesManager")
            try {
                val code = connection.responseCode
                if (code != HttpURLConnection.HTTP_OK) {
                    throw IOException("HTTP " + code)
                }
                return connection.inputStream.use { input ->
                    val text = readCatalog(input)
                    validate(text)
                    text
                }
            } finally {
                connection.disconnect()
            }
        }

        /** Reads a catalog from a stream, refusing anything larger than the cap. */
        internal fun readCatalog(input: InputStream): String {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) {
                    break
                }
                out.write(buf, 0, n)
                if (out.size() > MAX_BYTES) {
                    throw IOException("catalog larger than " + (MAX_BYTES shr 10) + " KiB")
                }
            }
            return String(out.toByteArray(), StandardCharsets.UTF_8)
        }

        /**
         * Rejects a catalog the engine could not use, so a bad download can never eat the good copy.
         * The size cap is enforced by {@link #readCatalog}, which is how every caller reads the text.
         *
         * @throws IllegalArgumentException naming the first broken entry
         */
        internal fun validate(json: String) {
            val root: JSONObject
            try {
                root = JSONObject(json)
            } catch (e: JSONException) {
                throw IllegalArgumentException("not JSON: " + e.message)
            }
            val layouts = root.optJSONObject("layouts")
            if (layouts == null) {
                throw IllegalArgumentException("missing \"layouts\" object")
            }
            val pkgs = layouts.keys()
            while (pkgs.hasNext()) {
                val pkg = pkgs.next()
                val game = layouts.optJSONObject(pkg)
                if (game == null) {
                    throw IllegalArgumentException("layouts." + pkg + " is not an object")
                }
                val slots = game.keys()
                while (slots.hasNext()) {
                    val slot = slots.next()
                    if (slot == "palette") {
                        // The game's own controls. A palette is a trust boundary too: an entry
                        // can name a key the engine refuses, or a type it has no meaning for, and
                        // the entry would be a tile that does nothing.
                        val palette = game.optJSONArray("palette")
                        if (palette == null) {
                            throw IllegalArgumentException(
                                "layouts." + pkg + ".palette is not an array",
                            )
                        }
                        val problems = GamePalette.overrideProblems(palette)
                        if (problems.isNotEmpty()) {
                            throw IllegalArgumentException(
                                "layouts." + pkg + ".palette: " + problems[0],
                            )
                        }
                        continue
                    }
                    val doc = game.optJSONObject(slot)
                    if (doc == null || doc.opt("bindings") !is JSONArray) {
                        throw IllegalArgumentException(
                            "layouts." + pkg + "." + slot + " needs a \"bindings\" array",
                        )
                    }
                    // The layout's own types are a trust boundary too: a type the engine does
                    // not know would run as the engine's number zero, which is "tap".
                    val bindings = doc.opt("bindings") as JSONArray
                    for (i in 0 until bindings.length()) {
                        val binding = bindings.optJSONObject(i)
                        if (binding == null) {
                            continue
                        }
                        val type = binding.optString("type", "tap")
                        if (MapDocument.typeCode(type) < 0) {
                            throw IllegalArgumentException(
                                "layouts." + pkg + "." + slot +
                                    " has a binding of type \"" + type + "\", which is not a type",
                            )
                        }
                    }
                }
            }
        }

        /** Replaces the fetched copy atomically, once it is known to be valid. */
        internal fun store(context: Context, json: String) {
            val tmp = File(context.filesDir, FILE + ".tmp")
            FileOutputStream(tmp).use { out ->
                out.write(json.toByteArray(StandardCharsets.UTF_8))
                out.fd.sync()
            }
            if (!tmp.renameTo(cached(context))) {
                tmp.delete()
                throw IOException("cannot replace " + FILE)
            }
        }

        /** Drops the fetched copy; the shipped presets and the user's layouts are untouched. */
        internal fun reset(context: Context) {
            cached(context).delete()
        }

        private fun cached(context: Context): File {
            return File(context.filesDir, FILE)
        }

        /**
         * The packages on this device.
         *
         * <p>The list is taken once, when the catalogue is loaded: a catalogue is loaded per game
         * session, and a game cannot be installed and started in the same breath.
         */
        private fun installedPackages(context: Context): Set<String> {
            val out = HashSet<String>()
            val apps: List<ApplicationInfo> =
                context.packageManager.getInstalledApplications(0)
            for (info in apps) {
                out.add(info.packageName)
            }
            return out
        }

        private fun lookup(catalog: JSONObject?, pkg: String, profile: String): String? {
            if (catalog == null) {
                return null
            }
            val layouts = catalog.optJSONObject("layouts")
            val game = layouts?.optJSONObject(pkg)
            val doc = game?.optJSONObject(profile)
            return doc?.toString()
        }

        /** The palette array of one package, or null when the catalog has none. */
        private fun lookupPalette(catalog: JSONObject?, pkg: String): JSONArray? {
            if (catalog == null) {
                return null
            }
            val layouts = catalog.optJSONObject("layouts")
            val game = layouts?.optJSONObject(pkg)
            return game?.optJSONArray("palette")
        }

        private fun parseQuietly(json: String?): JSONObject? {
            if (json == null) {
                return null
            }
            return try {
                JSONObject(json)
            } catch (e: JSONException) {
                Log.w(TAG, "ignoring unreadable catalog: " + e.message)
                null
            }
        }

        private fun readShipped(context: Context): String? {
            return try {
                context.resources.openRawResource(R.raw.keymaps).use { readCatalog(it) }
            } catch (e: IOException) {
                // A missing or broken shipped catalog is a build error; no presets still works.
                Log.w(TAG, "no shipped catalog: " + e.message)
                null
            }
        }

        private fun readFile(file: File): String? {
            if (!file.isFile) {
                return null
            }
            return try {
                FileInputStream(file).use { readCatalog(it) }
            } catch (e: IOException) {
                Log.w(TAG, "unreadable fetched catalog: " + e.message)
                null
            }
        }
    }

    /**
     * The key map document for one slot, or null when neither catalog has it.
     *
     * <p>A game's own entry is only used when the game is on this device: a catalogue may
     * carry entries for many games -- the port's own presets, and the ones a fetched
     * catalogue adds -- and an entry for a game that is not installed is a config for a game
     * the player cannot start.
     */
    internal fun document(pkg: String, profile: String): String? {
        var doc: String? = null
        if (isInstalled(pkg)) {
            doc = lookup(mFetched, pkg, profile)
            if (doc == null) {
                doc = lookup(mShipped, pkg, profile)
            }
        }
        if (doc == null) {
            doc = lookup(mFetched, DEFAULT, profile)
        }
        if (doc == null) {
            doc = lookup(mShipped, DEFAULT, profile)
        }
        return doc
    }

    /**
     * Whether the catalog carries an entry of its own for this package.
     *
     * <p>The default entry is not one: it stands in for every package that has no entry of
     * its own, so it cannot say that a game is mapped. Only the package's own entry can --
     * and only when the package is on this device.
     */
    internal fun hasDocument(pkg: String, profile: String): Boolean {
        if (!isInstalled(pkg)) {
            return false
        }
        return lookup(mFetched, pkg, profile) != null || lookup(mShipped, pkg, profile) != null
    }

    /**
     * The per-game control overrides, or an empty array when no catalog has any.
     *
     * <p>The palette sits under the game's own entry, next to its slots: it is the game's
     * list of controls, not a layout, so it does not change with the profile. A game that
     * is not on this device has no controls of its own here.
     */
    internal fun palette(pkg: String): JSONArray {
        var array: JSONArray? = null
        if (isInstalled(pkg)) {
            array = lookupPalette(mFetched, pkg)
            if (array == null) {
                array = lookupPalette(mShipped, pkg)
            }
        }
        if (array == null) {
            array = lookupPalette(mFetched, DEFAULT)
        }
        if (array == null) {
            array = lookupPalette(mShipped, DEFAULT)
        }
        return array ?: JSONArray()
    }

    /**
     * Whether the game is on this device.
     *
     * <p>The catalogue is allowed to carry entries for games this device does not have --
     * that is how a preset for a game the player is about to install travels with the port --
     * but such an entry is a config for a game that cannot be started, so it is not served.
     */
    private fun isInstalled(pkg: String): Boolean {
        return mInstalled.contains(pkg)
    }
}
