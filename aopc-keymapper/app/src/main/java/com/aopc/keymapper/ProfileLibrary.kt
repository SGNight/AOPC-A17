package com.aopc.keymapper

/*
 * The profiles the player has: the ones that ship with the app, and the ones they
 * made.
 *
 * **Where a profile lives.**  The built-in profiles travel as ASSETS, and they are
 * read whole: a property table that has been through aapt2 is not the table the
 * port's reader parses.  The player's own profiles live in the app's own files
 * directory, under "identities", and the built-ins are copied there once -- because
 * the daemon's APPLY verb reads a file inside the app's own directory, so the app
 * needs a copy of the table there to point it at.
 *
 * **The seeding never overwrites what the player has changed.**  A file the
 * player has changed is theirs: the seed copies a built-in that is not there yet,
 * and a built-in that is there and still is what the seed wrote is written again
 * -- so a built-in the app itself changed lands, and a built-in the player
 * changed stays.
 *
 * **The app never writes the port's own table.**  The daemon refuses that path
 * (the port's half is not the player's to write), and this library does not try:
 * it writes the player's own files, and the daemon installs what it reads.
 */

import android.content.Context
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets

/**
 * What an import did: how many identities it brought in, or why it did not.
 *
 * <p>The two are apart on purpose: a refused import carries no count, because
 * nothing was written.
 */
internal data class ImportOutcome(val count: Int, val reason: String?)

/**
 * The profiles the player has, and the rules about their files.
 */
internal class ProfileLibrary(private val context: Context) {

    companion object {
        /** The directory the profiles live in, under the app's own files. */
        private const val OWN_DIR = "identities"

        /** Where the built-in profiles travel: an asset, read whole. */
        private const val ASSET_DIR = "identities"

        /** The person's own storage, where an export goes. */
        internal const val USER_ROOT = "/storage/emulated/0/aopc"

        /** The file the whole set is exported to. */
        private const val EXPORT_NAME = "aopc-identities.env"
    }

    /**
     * Copies the built-in profiles into the app's own directory.
     *
     * <p>It runs when the page opens, and it copies what is not there yet.  A file
     * the player has changed is theirs and stays as it is -- and the way the seed
     * knows that is the MARKER: the copy of the built-in as the seed wrote it, and
     * a copy that no longer matches it is the player's.  So a built-in the app
     * itself changed lands on the next run, and a built-in the player changed
     * stays.
     */
    internal fun seedBuiltIns() {
        val dir = ownDir()
        if (!dir.isDirectory && !dir.mkdirs()) {
            return
        }
        for (asset in assetFiles()) {
            val target = File(dir, asset)
            val marker = File(dir, asset + ".builtin")
            if (target.exists()) {
                // The player's own copy: it is not what the seed wrote, so it is
                // left alone.  A copy from before the marker existed is the seed's
                // own -- there is nothing else it can be -- and it is refreshed.
                val pristine = if (marker.isFile) readText(marker) else null
                if (pristine != null && pristine != readText(target)) {
                    continue
                }
            }
            // The copy goes to a temporary name and is then renamed into place: a
            // process that is killed in the middle of the copy would leave a
            // half-written built-in where the profile was, and the seed never
            // writes over a file that is there -- so that built-in would be
            // broken for good, and the page would simply not show it.
            val tmp = File(dir, "." + asset + ".seed")
            try {
                context.assets.open(ASSET_DIR + "/" + asset).use { input ->
                    tmp.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
                if (tmp.renameTo(target)) {
                    // The marker: the copy as the seed wrote it.  A copy that no
                    // longer matches it is the player's own.
                    try {
                        target.copyTo(marker, overwrite = true)
                    } catch (e: IOException) {
                        marker.delete()
                    }
                } else {
                    tmp.delete()
                }
            } catch (e: IOException) {
                tmp.delete()
                // An asset that cannot be read is not seeded, and the page shows what
                // it has.  Nothing else is lost by that.
            }
        }
    }

    /** The profiles that ship with the app. */
    internal fun builtIns(): List<IdentityProfile> {
        val shipped = shippedNames()
        return load().filter { it.name in shipped }
    }

    /** The profiles the player made: the imported ones and the captured ones. */
    internal fun own(): List<IdentityProfile> {
        val shipped = shippedNames()
        return load().filter { it.name !in shipped }
    }

    /**
     * Writes a profile into the app's own directory.
     *
     * <p>This is the raw write: the table the player applies is written here, and
     * the daemon reads it.  A name that could not be a file name is refused.
     *
     * @return true when the file is there.
     */
    internal fun save(name: String, text: String): Boolean {
        if (!IdentityProfile.safeName(name)) {
            return false
        }
        val dir = ownDir()
        if (!dir.isDirectory && !dir.mkdirs()) {
            return false
        }
        return writeAtomic(File(dir, name + ".env"), text)
    }

    /**
     * The table an identity was applied with.
     *
     * <p>It is a file of its own and NOT the profile's own file.  The apply
     * writes the BUILT table -- the profile's facts made into a table -- and
     * the profile's file is the player's: for a profile that ships with the
     * app it is the seeded copy, and the seed refreshes that copy when the app
     * is updated.  A profile that the apply writes is frozen: the seed finds a
     * copy that is not the one it wrote, leaves it alone, and the page keeps
     * showing the facts of the day the identity was applied -- and a shipped
     * profile that was applied once would never see the app's own updates
     * again.
     *
     * <p>The name does not end in ".env" on purpose: the library reads every
     * ".env" in its directory as a profile, and this file is not one.
     */
    internal fun saveApplied(name: String, text: String): Boolean {
        if (!IdentityProfile.safeName(name)) {
            return false
        }
        val dir = ownDir()
        if (!dir.isDirectory && !dir.mkdirs()) {
            return false
        }
        return writeAtomic(File(dir, name + ".applied"), text)
    }

    /** Where the table an identity was applied with is written. */
    internal fun appliedPath(profile: IdentityProfile): String {
        return File(ownDir(), profile.name + ".applied").absolutePath
    }

    /**
     * Imports a whole library: every identity the file carries.
     *
     * <p>The file is checked identity by identity, with the model's own check -- the
     * same rules the offline validator uses -- and NOT ONE of them is written until
     * all of them have passed: a half-imported set is not a set.
     *
     * <p>The cpuinfo an identity needs comes with it, so an imported identity that
     * claims a SoC the guest's cpuinfo does not name is still a whole identity.
     *
     * @return how many identities the file carried in, or the reason it was refused.
     */
    internal fun importSet(text: String): ImportOutcome {
        val base = baseTable()
        if (base == null) {
            return ImportOutcome(0, "the port's own table could not be read")
        }
        val set = IdentitySet.parse(text)
        if (set == null) {
            return ImportOutcome(0, "the document is not an identity library")
        }
        for (identity in set.identities) {
            val problems = IdentityProfile.validate(identity.document, base)
            if (problems.isNotEmpty()) {
                return ImportOutcome(
                    0,
                    identity.profile.name + ": " + problems.joinToString("; "),
                )
            }
        }
        // Every file is written to a temporary name first and they are all
        // moved into place at the end.  A set that is half written is not a
        // set, and a failure halfway through the writing must leave the
        // library as it was: there is no way to remove an identity from the
        // page, so a half-imported set would be there for good.
        val staged = ArrayList<Pair<File, File>>()
        for (identity in set.identities) {
            val env = stage(identity.profile.name + ".env", identity.document)
            if (env == null) {
                staged.forEach { it.first.delete() }
                return ImportOutcome(0, "the file could not be written")
            }
            staged.add(env)
            val cpuinfo = identity.cpuinfo
            if (cpuinfo != null) {
                val cpu = stage(identity.profile.name + ".cpuinfo.txt", cpuinfo)
                if (cpu == null) {
                    staged.forEach { it.first.delete() }
                    return ImportOutcome(0, "the cpuinfo could not be written")
                }
                staged.add(cpu)
            }
        }
        for ((tmp, target) in staged) {
            if (!tmp.renameTo(target)) {
                staged.forEach { it.first.delete() }
                return ImportOutcome(0, "the file could not be written")
            }
        }
        return ImportOutcome(set.identities.size, null)
    }

    /**
     * A file waiting to be moved into place, and null when it could not be
     * written.
     *
     * The name it waits under is a hidden one next to the file it will
     * become, so the library does not see it: the library reads the files
     * that end in ".env", and this one does not.
     */
    private fun stage(name: String, text: String): Pair<File, File>? {
        val dir = ownDir()
        if (!dir.isDirectory && !dir.mkdirs()) {
            return null
        }
        val tmp = File(dir, "." + name + ".tmp")
        return try {
            tmp.writeText(text)
            Pair(tmp, File(dir, name))
        } catch (e: IOException) {
            tmp.delete()
            null
        }
    }

    /**
     * Exports the whole set into the person's own storage.
     *
     * <p>One file, with every identity in it and the cpuinfo that goes with it: the
     * set moves as a set.
     *
     * <p>The app cannot write there itself -- the emulated storage is closed to an
     * app without a storage permission, and this one has none -- so the export
     * goes through the daemon, which is root and which already makes that
     * directory.
     *
     * @return true when the file was written.
     */
    internal fun exportSet(profiles: List<IdentityProfile>, base: String): Boolean {
        if (profiles.isEmpty()) {
            return false
        }
        val cpuinfo = LinkedHashMap<String, String>()
        for (profile in profiles) {
            val file = File(ownDir(), profile.name + ".cpuinfo.txt")
            if (!file.isFile) {
                continue
            }
            try {
                cpuinfo[profile.name] = file.readText()
            } catch (e: IOException) {
                // An identity whose cpuinfo cannot be read goes out without it: the
                // export is the set of identities, and one unreadable file is not a
                // reason to lose the rest.
            }
        }
        val text = IdentitySet.document(profiles, base, cpuinfo)
        return ControlClient.write(
            USER_ROOT + "/" + EXPORT_NAME,
            text.toByteArray(StandardCharsets.UTF_8),
        )
    }

    /**
     * Writes a file in the app's own directory, whole or not at all.
     *
     * The text goes to a temporary name in the same directory and is then
     * renamed into place: a process that is killed in the middle of the write
     * leaves the temporary name behind and not a half file where the profile
     * was.  A half-written profile is not a profile -- it does not parse, so the
     * page does not show it -- and the one the daemon is pointed at is a table
     * with half of its lines.
     */
    private fun writeAtomic(file: File, text: String): Boolean {
        val tmp = File(file.parentFile, "." + file.name + ".tmp")
        return try {
            tmp.writeText(text)
            if (!tmp.renameTo(file)) {
                tmp.delete()
                false
            } else {
                true
            }
        } catch (e: IOException) {
            tmp.delete()
            false
        }
    }

    /**
     * The guest's cpuinfo an identity carries beside it.
     *
     * <p>It is the file the daemon installs when the identity is applied: the port's
     * own cpuinfo with the Hardware line's SoC changed.  It lives in the app's own
     * directory, so the app reads it itself and no daemon is asked.
     *
     * @return the cpuinfo's text, or null when the identity needs none.
     */
    internal fun cpuinfo(name: String): String? {
        if (!IdentityProfile.safeName(name)) {
            return null
        }
        val file = File(ownDir(), name + ".cpuinfo.txt")
        if (!file.isFile) {
            return null
        }
        return try {
            file.readText()
        } catch (e: IOException) {
            null
        }
    }

    /**
     * Copies one profile's cpuinfo to another profile's name.
     *
     * <p>A new identity of a device that is already a built-in has the same SoC and
     * so the same cpuinfo: the port's own file with the Hardware line's SoC changed,
     * and the device is the same one.  The copy is the whole of it -- the shape, the
     * core count and the Features line are the translator's and do not move.
     *
     * @return true when the file was copied.
     */
    internal fun copyCpuinfo(from: String, to: String): Boolean {
        if (!IdentityProfile.safeName(from) || !IdentityProfile.safeName(to)) {
            return false
        }
        val source = File(ownDir(), from + ".cpuinfo.txt")
        val target = File(ownDir(), to + ".cpuinfo.txt")
        if (!source.isFile) {
            // The device has no cpuinfo of its own, and does not need one.
            return false
        }
        return try {
            source.copyTo(target, overwrite = true)
            true
        } catch (e: IOException) {
            false
        }
    }

    /** The directory the profiles live in. */
    /** A file's text, or nothing when it cannot be read. */
    private fun readText(file: File): String? {
        return try {
            file.readText()
        } catch (e: IOException) {
            null
        }
    }

    /** The directory the profiles live in, under the app's own files. */
    private fun ownDir(): File = File(context.filesDir, OWN_DIR)

    /** The names the built-in profiles carry, without their extension. */
    private fun shippedNames(): Set<String> {
        val out = LinkedHashSet<String>()
        for (name in assetFiles()) {
            if (name.endsWith(".env")) {
                out.add(name.removeSuffix(".env"))
            }
        }
        return out
    }

    /** The built-in profiles' own files, as the assets carry them. */
    private fun assetFiles(): List<String> {
        val names = context.assets.list(ASSET_DIR) ?: return emptyList()
        return names.filter { it.endsWith(".env") || it.endsWith(".cpuinfo.txt") }.sorted()
    }

    /**
     * Every profile in the app's own directory.
     *
     * <p>The FILE's name is the profile's name: the file is what the daemon's path
     * rule is about, and a document that says a different name is not allowed to
     * rename the file it sits in.
     */
    private fun load(): List<IdentityProfile> {
        val out = ArrayList<IdentityProfile>()
        val files = ownDir().listFiles() ?: return out
        for (file in files) {
            if (!file.isFile || !file.name.endsWith(".env")) {
                continue
            }
            val text = try {
                file.readText()
            } catch (e: IOException) {
                continue
            }
            val parsed = IdentityProfile.parse(text) ?: continue
            val name = file.name.removeSuffix(".env")
            if (parsed.name == name) {
                out.add(parsed)
            } else {
                out.add(
                    IdentityProfile.fromFacts(
                        name,
                        parsed.title,
                        parsed.source,
                        parsed.needs,
                        parsed.facts,
                    ),
                )
            }
        }
        out.sortBy { it.name }
        return out
    }

    /** The port's own table, read through the daemon, or nothing. */
    private fun baseTable(): String? {
        val bytes = ControlClient.read(Identity.PROPS_FILE) ?: return null
        return String(bytes, StandardCharsets.UTF_8)
    }
}
