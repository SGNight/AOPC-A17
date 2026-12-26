package com.aopc.keymapper

/*
 * The Device Manager's host: the page that shows the port's identity and changes it.
 *
 * The screen is Compose (ui/DeviceManagerScreen.kt); this file is the plumbing: it
 * reads the port's own table through the daemon, keeps the profiles, and does the
 * work off the UI thread the way MainActivity does.
 *
 * The app never writes the port's own table.  It writes a file in its own directory
 * and asks the daemon to install it, and the daemon merges the port's own hygiene
 * into whatever it reads.  That is the whole boundary, and it is the daemon's.
 */

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.IOException

/**
 * The page that shows the port's identity and changes it.
 */
class DeviceManagerActivity : ComponentActivity() {

    /** The identities the player has, by name. */
    private var profiles by mutableStateOf(emptyMap<String, IdentityProfile>())

    /** The names that ship with the app: the origins the page says. */
    private var shipped by mutableStateOf(emptySet<String>())

    /** The one the page shows. */
    private var selected by mutableStateOf("")

    /** The port's own table, read through the daemon: the base every table is built on. */
    private var base by mutableStateOf("")

    /** The guest's cpuinfo each identity carries, by name. */
    private var cpuinfos by mutableStateOf(emptyMap<String, CpuinfoFacts?>())

    /** What the page says, and the page says it once. */
    private var message by mutableStateOf<String?>(null)

    /** True while the daemon is being asked, so the buttons cannot be pressed twice. */
    private var busy by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            AopcTheme {
                DeviceManagerScreen(
                    entries = entries(),
                    selected = selected,
                    catalogue = DeviceCatalog.entries(),
                    platform = getString(
                        R.string.dm_platform,
                        IdentityProfile.PLATFORM_RELEASE,
                        IdentityProfile.PLATFORM_SDK,
                    ),
                    message = message,
                    busy = busy,
                    onSelect = { name -> selected = name },
                    onEdit = { property, value -> edit(property, value) },
                    onImport = { pickProfile() },
                    onExport = { export() },
                    onNew = { entry -> makeNew(entry) },
                    onApply = { apply() },
                    onRevert = { revert() },
                    onMessageShown = { message = null },
                    onBack = { finish() },
                )
            }
        }

        load()
    }

    /** The identities the page shows, in the order they are offered. */
    private fun entries(): List<IdentityEntry> {
        return profiles.values.map { profile ->
            IdentityEntry(
                name = profile.name,
                title = profile.title,
                origin = originOf(profile),
                rows = profile.rows(),
                needs = profile.needs,
                gpuModel = profile.facts.gpuModel,
                glVendor = profile.facts.glVendor,
                glRenderer = profile.facts.glRenderer,
                glVersionSuffix = profile.facts.glVersionSuffix,
                cpuinfo = cpuinfos[profile.name],
            )
        }
    }

    /**
     * Where an identity came from.
     *
     * <p>The two the app made say so themselves -- the capture and the new identity
     * carry their own source -- and the rest is the library's answer: a name that
     * ships with the app is a built-in, and everything else is the player's.
     */
    private fun originOf(profile: IdentityProfile): String {
        if (profile.source == IdentityProfile.SOURCE_CAPTURED) {
            return IdentityOrigin.CAPTURED
        }
        if (profile.source == IdentityProfile.SOURCE_NEW) {
            return IdentityOrigin.NEW
        }
        if (profile.source == IdentityProfile.SOURCE_DEFAULT) {
            return IdentityOrigin.DEFAULT
        }
        return if (profile.name in shipped) IdentityOrigin.BUILT_IN else IdentityOrigin.OWN
    }

    // --------------------------------------------------------------- default --

    /**
     * The port's own identity, read out of the port's own table.
     *
     * <p>The same identity is built twice -- once when the page opens and once when the
     * revert puts it back -- and a table read in two places is a table read two ways.
     */
    private fun defaultIdentity(entry: DeviceEntry, table: String): IdentityProfile? {
        return IdentityProfile.fromTable(
            entry.name,
            entry.title,
            IdentityProfile.SOURCE_DEFAULT,
            table,
            entry.facts.gpuModel,
            entry.facts.glVendor,
            entry.facts.glRenderer,
            entry.facts.glVersionSuffix,
        )
    }

    // ------------------------------------------------------------------ load --

    /**
     * Seeds the built-ins, reads the library and reads the port's own table.
     *
     * <p>All of it is off the UI thread: the daemon's socket has a deadline, and a
     * deadline on the UI thread is still a wait on the UI thread.
     */
    private fun load() {
        busy = true
        Thread({
            val library = ProfileLibrary(this)
            library.seedBuiltIns()
            val builtIns = library.builtIns()
            val own = library.own()
            val bytes = ControlClient.read(Identity.PROPS_FILE)
            val table = if (bytes == null) "" else String(bytes, Charsets.UTF_8)
            val all = LinkedHashMap<String, IdentityProfile>()
            // The default comes first: the port's own identity is the one the revert
            // puts back, and it is not a file in the app's own directory -- it is
            // the port's own table, read here.
            val entry = DeviceCatalog.defaultEntry()
            val port = defaultIdentity(entry, table)
            if (port != null) {
                all[port.name] = port
            }
            for (profile in builtIns) {
                // A file with the default's name is a COPY of it, and the
                // default is read live from the port's own table -- so the live
                // one wins, and the copy does not sit on top of it.
                if (profile.name == entry.name) {
                    continue
                }
                all[profile.name] = profile
            }
            for (profile in own) {
                if (profile.name == entry.name) {
                    continue
                }
                all[profile.name] = profile
            }
            // The cpuinfo each identity carries: it is the file the daemon installs
            // with the table, and the page shows the three lines of it.
            val facts = LinkedHashMap<String, CpuinfoFacts?>()
            for (name in all.keys) {
                facts[name] = cpuinfoFacts(library, name)
            }
            runOnUiThread {
                base = table
                cpuinfos = facts
                shipped = builtIns.map { it.name }.toSet()
                profiles = all
                if (selected !in all) {
                    selected = all.keys.firstOrNull() ?: ""
                }
                busy = false
            }
        }, "device-manager-load").start()
    }

    // ------------------------------------------------------------------ edit --

    /**
     * One of the nine names changed.
     *
     * <p>The change is in the profile and not in a table: the table is built from the
     * profile when it is applied, and the fingerprint is recomputed with it.
     *
     * <p>An empty value is refused.  The table keeps the port's own value for an
     * empty one, so the page would show a name that is not the name that gets
     * installed -- and a fingerprint with a hole in it is not a fingerprint.
     */
    private fun edit(property: String, value: String) {
        if (value.isEmpty()) {
            return
        }
        val profile = profiles[selected] ?: return
        val updated = profile.withFact(property, value)
        if (updated === profile) {
            // A derived name: the fingerprint is a function of the others.
            return
        }
        profiles = profiles + (profile.name to updated)
    }

    // --------------------------------------------------------------- import --

    /** The import: a file the player picked. */
    private fun pickProfile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
        try {
            startActivityForResult(intent, REQUEST_IMPORT)
        } catch (e: android.content.ActivityNotFoundException) {
            message = getString(R.string.dm_import_refused, getString(R.string.catalog_no_picker))
        }
    }

    @Deprecated("The framework's own result API; the port targets a platform that still has it.")
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_IMPORT && resultCode == RESULT_OK && data?.data != null) {
            importIdentities(data.data!!)
        }
    }

    /**
     * The import itself: the whole set the file carries, checked by the library and
     * by the port's own rules.
     *
     * <p>Nothing is written when it is refused, and the reason is said out loud.
     */
    private fun importIdentities(uri: Uri) {
        busy = true
        Thread({
            var reason: String? = null
            var count = 0
            try {
                val input = contentResolver.openInputStream(uri)
                    ?: throw IOException("the file could not be read")
                val text = input.use { it.readBytes().toString(Charsets.UTF_8) }
                val outcome = ProfileLibrary(this).importSet(text)
                reason = outcome.reason
                count = outcome.count
            } catch (e: Exception) {
                reason = e.message ?: "the file could not be read"
            }
            val failure = reason
            runOnUiThread {
                busy = false
                if (failure == null) {
                    message = getString(R.string.dm_imported_set, count)
                    load()
                } else {
                    message = getString(R.string.dm_import_refused, failure)
                }
            }
        }, "device-manager-import").start()
    }

    // ---------------------------------------------------------------- export --

    /** The export: the whole set, as one file in the player's own storage. */
    private fun export() {
        val all = profiles.values.toList()
        if (all.isEmpty()) {
            return
        }
        busy = true
        Thread({
            var ok = false
            try {
                ok = ProfileLibrary(this).exportSet(all, base)
            } catch (e: Exception) {
                ok = false
            }
            val count = all.size
            runOnUiThread {
                busy = false
                message = if (ok) {
                    getString(R.string.dm_exported_set, count)
                } else {
                    getString(R.string.dm_export_failed)
                }
            }
        }, "device-manager-export").start()
    }

    // ------------------------------------------------------------------ new --

    /**
     * A brand new identity: the device's own names, on a build layer that never was.
     *
     * <p>The cpuinfo of the device comes with it when the device already has one:
     * the same device, the same SoC, and the cpuinfo is the port's own file with
     * the Hardware line's SoC changed.
     */
    private fun makeNew(entryName: String) {
        val entry = DeviceCatalog.entries().firstOrNull { it.name == entryName } ?: return
        busy = true
        Thread({
            var failure: String? = null
            val portSoc = IdentityProfile.readTable(base)["ro.soc.model"] ?: ""
            val profile = IdentityProfile.fresh(entry, nowSeconds(), portSoc)
            try {
                val library = ProfileLibrary(this)
                val document = profile.document(profile.buildTable(base))
                if (!library.save(profile.name, document)) {
                    failure = "the file could not be written"
                } else {
                    library.copyCpuinfo(entry.name, profile.name)
                }
            } catch (e: Exception) {
                failure = e.message ?: "the identity could not be made"
            }
            val made = profile
            val facts = if (failure == null) {
                cpuinfoFacts(ProfileLibrary(this), made.name)
            } else {
                null
            }
            val reason = failure
            runOnUiThread {
                busy = false
                if (reason != null) {
                    message = getString(R.string.dm_new_failed, reason)
                    return@runOnUiThread
                }
                profiles = profiles + (made.name to made)
                cpuinfos = cpuinfos + (made.name to facts)
                selected = made.name
                message = getString(R.string.dm_new_made, made.title)
            }
        }, "device-manager-new").start()
    }

    // ----------------------------------------------------------------- apply --

    /**
     * The apply: the table is built, written into the app's own directory, and the
     * daemon is asked to install it.
     *
     * <p>The property table needs nothing afterwards -- it is read again before
     * every app is started -- so the page does not say "reboot to be safe".  What it
     * does say is what the daemon said, and what the identity still needs.
     */
    private fun apply() {
        val profile = profiles[selected] ?: return
        busy = true
        Thread({
            var reply: ControlReply? = null
            var failure: String? = null
            try {
                val library = ProfileLibrary(this)
                val document = profile.document(profile.buildTable(base))
                // The table goes into a file of its own: the profile's own file
                // is the player's, and the seed refreshes a shipped copy of it
                // when the app is updated.  An apply that wrote it would freeze
                // the shipped profile at the facts of that day.
                if (!library.saveApplied(profile.name, document)) {
                    failure = "the file could not be written"
                } else {
                    reply = ControlClient.apply(library.appliedPath(profile))
                    // The GPU's half of the identity: the driver takes the vendor,
                    // the renderer and the version's tail from a per-package conf,
                    // and the identity says which GPU it is.
                    if (reply.ok) {
                        installGpuStrings(profile)
                    }
                }
            } catch (e: Exception) {
                failure = e.message ?: "the identity could not be applied"
            }
            val answer = reply
            val reason = failure
            runOnUiThread {
                busy = false
                if (answer == null) {
                    message = getString(R.string.dm_refused, reason ?: "")
                    return@runOnUiThread
                }
                if (!answer.ok) {
                    message = if (answer.message.isEmpty()) {
                        // The daemon did not answer at all: there is no reason to
                        // give, and "the daemon refused: " with nothing after it is
                        // not a sentence.
                        getString(R.string.dm_daemon_down)
                    } else {
                        getString(R.string.dm_refused, answer.message)
                    }
                    return@runOnUiThread
                }
                message = when {
                    // The cpuinfo was installed with it: it is the boot's file, and it
                    // is in force after the next reboot.
                    answer.message.contains("cpuinfo installed") ->
                        getString(R.string.dm_applied_cpuinfo)
                    // The identity needs a cpuinfo of its own and the guest's is still
                    // the port's: the table and the guest do not agree yet, and the
                    // page says so rather than claiming a finished job.
                    profile.needs == "cpuinfo" ->
                        getString(R.string.dm_applied_needs_cpuinfo)
                    else -> getString(R.string.dm_applied)
                }
            }
        }, "device-manager-apply").start()
    }

    /**
     * The identity's GPU, in the driver's own conf.
     *
     * <p>The driver takes the vendor, the renderer and the tail of the version
     * from a per-package conf, and the daemon copies the person's own directory
     * into the one the driver reads.  So the identity's GPU half is written
     * there, for every package that carries the identity -- and the game's own
     * process reads it at its next start.
     *
     * <p>The version's NUMBER is not written: it is the driver's own, and forcing
     * it is what breaks the games that draw their own shaders.
     */
    private fun installGpuStrings(profile: IdentityProfile) {
        if (profile.facts.glRenderer.isEmpty()) {
            return
        }
        val bytes = ControlClient.read(Identity.FILE) ?: return
        val identity = Identity.parse(String(bytes, Charsets.UTF_8)) ?: return
        for (pkg in identity.packages()) {
            val path = ProfileLibrary.USER_ROOT + "/" + pkg + ".conf"
            val existing = ControlClient.read(path)?.let { String(it, Charsets.UTF_8) }
            val conf = IdentityDric.build(
                pkg,
                profile.facts.glVendor,
                profile.facts.glRenderer,
                profile.facts.glVersionSuffix,
                existing,
            )
            ControlClient.write(path, conf.toByteArray(Charsets.UTF_8))
        }
    }

    /**
     * The revert: the port's own table back.
     *
     * <p>The table and the guest's cpuinfo are the daemon's half, and the GPU's
     * three strings are the app's: they live in the per-package conf the driver
     * reads.  So a revert that only gave the table back would leave the game
     * reading the other identity's renderer -- the table says "a Galaxy Tab S9
     * Ultra" and the driver's own conf says "an Adreno 660", which is exactly the
     * disagreement the port exists to remove.  The default's three go back with
     * the table.
     */
    private fun revert() {
        busy = true
        Thread({
            val reply = ControlClient.revert()
            // The port's own table is back, so it is read again: the default on the
            // page is the port's own table as it is now, and not as it was.
            val bytes = if (reply.ok) ControlClient.read(Identity.PROPS_FILE) else null
            val table = if (bytes == null) "" else String(bytes, Charsets.UTF_8)
            val port = if (reply.ok) {
                defaultIdentity(DeviceCatalog.defaultEntry(), table)
            } else {
                null
            }
            if (port != null) {
                // The GPU's half goes back with the table.
                installGpuStrings(port)
            }
            runOnUiThread {
                busy = false
                if (reply.ok) {
                    if (port != null) {
                        profiles = profiles + (port.name to port)
                        selected = port.name
                    }
                    message = getString(R.string.dm_reverted)
                } else if (reply.message.isEmpty()) {
                    getString(R.string.dm_daemon_down)
                } else {
                    getString(R.string.dm_refused, reply.message)
                }
            }
        }, "device-manager-revert").start()
    }

    /** The file's own name, as the storage picker knows it. */
    private fun displayName(uri: Uri): String? {
        return try {
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val column = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (column < 0 || !cursor.moveToFirst()) {
                    null
                } else {
                    cursor.getString(column)
                }
            }
        } catch (e: Exception) {
            // A provider that does not answer the query: the URI's own last segment
            // is the next best name.
            null
        }
    }

    /**
     * The guest's cpuinfo an identity carries, as the three lines the page shows.
     *
     * <p>It is the file beside the identity's table, in the app's own directory: the
     * daemon reads it when the identity is applied and installs it as the boot's own.
     */
    private fun cpuinfoFacts(library: ProfileLibrary, name: String): CpuinfoFacts? {
        val text = library.cpuinfo(name) ?: return null
        return CpuinfoFacts.of(text)
    }

    /** The moment, in seconds: the new identity's build layer is dated by it. */
    private fun nowSeconds(): Long {
        return System.currentTimeMillis() / 1000L
    }

    companion object {
        /** The request code of the import's file picker. */
        private const val REQUEST_IMPORT = 1
    }
}
