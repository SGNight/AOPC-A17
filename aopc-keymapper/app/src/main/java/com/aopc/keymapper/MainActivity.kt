package com.aopc.keymapper

/*
 * The Games Manager's front door: the list of games, and the catalog's own actions.
 *
 * The screen is Compose (ui/LibraryScreen.kt); this file is the host and the plumbing: it
 * loads the installed games off the main thread, keeps the status lines, and hands the
 * screen plain data and callbacks.
 */

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.hardware.input.InputManagerGlobal
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.text.Collator
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Callable

class MainActivity : ComponentActivity() {

    private var games by mutableStateOf(emptyList<GameEntry>())
    private var mapperStatus by mutableStateOf(StatusLine("", StatusTone.IDLE))
    private var daemonStatus by mutableStateOf(StatusLine("", StatusTone.STOPPED))
    private var catalogState by mutableStateOf("")
    private var refreshing by mutableStateOf(false)

    /** True while the daemon is being restarted, so the button cannot be pressed twice. */
    private var restartingDaemon by mutableStateOf(false)

    /** The package the mapper is armed for, or empty. */
    private var armed by mutableStateOf("")

    /**
     * The packages that carry the port's identity: the apps the tile marks.
     *
     * <p>The mark is the list itself, read through the daemon: the app cannot read the
     * port's own directory itself, and the list is the port's.
     */
    private var spoofed by mutableStateOf(emptySet<String>())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            AopcTheme {
                LibraryScreen(
                    games = games,
                    armed = armed,
                    spoofed = spoofed,
                    mapperStatus = mapperStatus,
                    daemonStatus = daemonStatus,
                    catalogState = catalogState,
                    refreshing = refreshing,
                    restartingDaemon = restartingDaemon,
                    onRestartDaemon = { restartDaemon() },
                    onRefresh = { reloadGames() },
                    onFetch = { fetchCatalog() },
                    onImport = { pickCatalog() },
                    onReset = {
                        // Only the fetched copy goes; the shipped presets and the user's
                        // layouts stay.
                        Catalog.reset(this)
                        refreshCatalogState()
                    },
                    onDeviceManager = {
                        startActivity(Intent(this, DeviceManagerActivity::class.java))
                    },
                    onAbout = { showAbout() },
                    onOpen = { game ->
                        startActivity(
                            Intent(this, GameActivity::class.java)
                                .putExtra(GameActivity.EXTRA_PKG, game.pkg),
                        )
                    },
                )
            }
        }

        refreshStatus()
        reloadGames()
        loadSpoofed()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        // The identity list is read again: the mark on a tile is the list itself, and
        // the list can change from the port's own writer.
        loadSpoofed()
        // The list is re-read, because a game that was launched from here may have been given
        // a layout of its own in the meantime -- and "mapped" is that file's own existence.
        // Without this the tile sits in the not-mapped section until the player pulls to
        // refresh, and the launch that mapped the game looks like it did nothing.
        reloadGames()
    }

    /** The game's name, or its package if it is gone. Shared with the mapper service. */
    companion object {
        const val REQUEST_IMPORT = 1

        /**
         * How long the app waits for a restarted daemon to answer.
         *
         * <p>init stops the service and starts it again, and the new process has to bind
         * its socket before it can answer. Ten seconds is a slow start and not a long wait.
         */
        private const val DAEMON_WAIT_MS = 10_000L

        /** How long between two tries while waiting for the daemon. */
        private const val DAEMON_POLL_MS = 250L

        @JvmStatic
        fun gameLabel(context: Context, pkg: String): String {
            return try {
                context.packageManager.getApplicationInfo(pkg, 0)
                    .loadLabel(context.packageManager).toString()
            } catch (e: PackageManager.NameNotFoundException) {
                pkg
            }
        }
    }

    // ------------------------------------------------------------------ games --

    /**
     * Re-reads the installed-game list off the UI thread.
     *
     * The same path serves the first load and the pull-to-refresh: newly installed games only
     * show up here, and one load path is one place for the threading to be right.
     */
    private fun reloadGames() {
        if (refreshing) {
            return
        }
        refreshing = true
        Thread({
            val loaded = loadGames()
            runOnUiThread {
                refreshing = false
                games = loaded
            }
        }, "reload-games").start()
    }

    /**
     * Every app the mapper offers: one the player put on the port, has a launcher entry,
     * and is not one of the port's own or one of Google's.
     *
     * <p>The rule is [GameList]'s and not this method's, so it can be checked: a rule that
     * lives in the activity that draws the list is a rule nobody can test.
     */
    private fun loadGames(): List<GameEntry> {
        val pm = packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved: List<ResolveInfo> = pm.queryIntentActivities(launcher, 0)
        val profiles = Profiles(this)
        val out = ArrayList<GameEntry>(resolved.size)
        // One entry per package: queryIntentActivities answers once per **activity**,
        // and an app with two launcher activities is one game. The grid keys its items
        // by the package, so a second entry with the same package is a crash.
        val seen = HashSet<String>()
        for (info in resolved) {
            val pkg = info.activityInfo.packageName
            if (!seen.add(pkg)) {
                continue
            }
            try {
                val ai = pm.getApplicationInfo(pkg, 0)
                if (!GameList.offers(pkg, ai.flags)) {
                    continue
                }
            } catch (e: PackageManager.NameNotFoundException) {
                continue
            }
            val label = info.loadLabel(pm).toString()
            // Which profile is live decides which kind of layout the game is mapped
            // with, and the tile shows it: keyboard and mouse, or a gamepad.
            val profile = profiles.active(pkg)
            val kind = if (!profiles.hasLayout(pkg, profile)) {
                null
            } else if (Profiles.GAMEPAD == profile) {
                InputKind.GAMEPAD
            } else {
                InputKind.KEYS
            }
            out.add(GameEntry(label, pkg, info.loadIcon(pm), kind))
        }
        val collator = Collator.getInstance()
        out.sortWith { a, b -> collator.compare(a.label, b.label) }
        return out
    }

    // -------------------------------------------------------------- identity --

    /**
     * Reads the port's identity list, so the tiles can say which apps carry it.
     *
     * <p>It is read through the daemon, because the app cannot read the port's own
     * directory itself, and on a worker thread, because the socket has a deadline.
     */
    private fun loadSpoofed() {
        Thread({
            val bytes = ControlClient.read(Identity.FILE)
            val packages = if (bytes == null) {
                emptyList()
            } else {
                Identity.parse(String(bytes, Charsets.UTF_8))?.packages() ?: emptyList()
            }
            runOnUiThread {
                spoofed = packages.toSet()
            }
        }, "spoofed-load").start()
    }

    // ---------------------------------------------------------------- status --

    /**
     * The mapper's state: whether a game is armed, and how many touches went through.
     */
    private fun refreshStatus() {
        var armedPkg = ""
        // The status is the answer of one try and its catches, and nothing else: it used
        // to be a variable with a value of its own, and every path below overwrote it, so
        // the value was a line that said "idle" before the mapper had been asked.
        val status = try {
            val o = JSONObject(InputManagerGlobal.getInstance().gameKeyMapperStats)
            armedPkg = o.optString("armed", "")
            val injected = o.optLong("injected", 0)
            val dropped = o.optLong("dropped", 0)
            when {
                // Idle is amber: the mapper is there, with no game armed, and it is waiting.
                armedPkg.isEmpty() -> StatusLine(getString(R.string.status_mapper_idle), StatusTone.IDLE)
                // Armed but refusing: the injections are being turned down, and that is a
                // fault, not a state to be calm about.
                dropped > 0 -> StatusLine(getString(R.string.status_mapper_dropped, dropped), StatusTone.STOPPED)
                // Armed and injecting: green.
                else -> StatusLine(getString(R.string.status_mapper_armed, armedPkg, injected), StatusTone.RUNNING)
            }
        } catch (e: JSONException) {
            StatusLine(getString(R.string.status_mapper_unknown), StatusTone.STOPPED)
        } catch (e: RuntimeException) {
            StatusLine(getString(R.string.status_mapper_unknown), StatusTone.STOPPED)
        } catch (e: NoSuchMethodError) {
            StatusLine(getString(R.string.status_mapper_unknown), StatusTone.STOPPED)
        }
        armed = armedPkg
        mapperStatus = status
        refreshDaemonStatus()
        refreshCatalogState()
    }

    /**
     * Whether the daemon is there.
     *
     * <p>The daemon is asked on a worker thread: the socket has a deadline, and a
     * deadline on the UI thread is still a wait on the UI thread. The answer is put back
     * on the UI thread, because the state it goes into is Compose's.
     */
    private fun refreshDaemonStatus() {
        Thread({
            val up = ControlClient.daemonUp()
            runOnUiThread {
                daemonStatus = if (up) {
                    StatusLine(getString(R.string.status_daemon_running), StatusTone.RUNNING)
                } else {
                    StatusLine(getString(R.string.status_daemon_down), StatusTone.STOPPED)
                }
            }
        }, "daemon-status").start()
    }

    /**
     * Asks init to restart the port's control daemon, and waits for it to answer again.
     *
     * <p>The daemon is the half of the port that only root can be: it writes the runtime
     * drirc and the device's properties, and the app can do neither. A daemon that is not
     * answering is therefore not something the player can wait out, and it is not something
     * the app can repair on its own -- but init can, and init is told over `ctl.restart`.
     *
     * <p>The wait is here rather than left to the next status refresh because the answer is
     * the answer: the chip says "restarting" and then either "running" or "did not come
     * back", rather than saying "restarting" forever because nobody looked again.
     */
    private fun restartDaemon() {
        if (restartingDaemon) {
            return
        }
        restartingDaemon = true
        daemonStatus = StatusLine(getString(R.string.status_daemon_restarting), StatusTone.IDLE)
        Thread({
            val asked = ControlClient.restartDaemon()
            val up = asked && waitForDaemon()
            runOnUiThread {
                restartingDaemon = false
                daemonStatus = if (up) {
                    StatusLine(getString(R.string.status_daemon_running), StatusTone.RUNNING)
                } else {
                    StatusLine(getString(R.string.status_daemon_restart_failed), StatusTone.STOPPED)
                }
            }
        }, "daemon-restart").start()
    }

    /**
     * Waits for the daemon to answer again.
     *
     * <p>init stops the service and starts it again, and the new process has to bind its
     * socket before it can answer, so the answer is not there the instant the request is
     * made. A few seconds is the wait: long enough for a slow start, and short enough that
     * a daemon that is never coming back does not hold the screen.
     */
    private fun waitForDaemon(): Boolean {
        val deadline = SystemClock.elapsedRealtime() + DAEMON_WAIT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            if (ControlClient.daemonUp()) {
                return true
            }
            try {
                Thread.sleep(DAEMON_POLL_MS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        return false
    }

    /** Where the preset catalog came from. */
    private fun refreshCatalogState() {
        val at = Catalog.fetchedAt(this)
        catalogState = if (at == 0L) {
            getString(R.string.catalog_shipped)
        } else {
            val when0 = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                .format(Date(at))
            getString(R.string.catalog_fetched, when0)
        }
    }

    // --------------------------------------------------------------- catalog --

    private fun fetchCatalog() {
        val url = getString(R.string.catalog_url)
        catalogState = getString(R.string.catalog_fetching)
        catalogWork { Catalog.fetch(url) }
    }

    private fun importCatalog(uri: Uri) {
        catalogState = getString(R.string.catalog_importing)
        catalogWork {
            val input = contentResolver.openInputStream(uri)
                ?: throw IOException("no stream for $uri")
            val text = input.use { Catalog.readCatalog(it) }
            Catalog.validate(text)
            text
        }
    }

    /**
     * Reads, validates and stores a catalog off the UI thread.
     *
     * Exception is caught on purpose: the checked ones come from the read or the store, and the
     * unchecked ones would otherwise kill the process from a background thread instead of
     * showing a message.
     */
    private fun catalogWork(load: Callable<String>) {
        Thread({
            var error: String? = null
            try {
                Catalog.store(this, load.call())
            } catch (e: Exception) {
                error = e.message?.toString() ?: "unknown error"
            }
            val failure = error
            runOnUiThread {
                if (failure == null) {
                    refreshCatalogState()
                } else {
                    catalogState = getString(R.string.catalog_failed, failure)
                }
            }
        }, "catalog").start()
    }

    @Suppress("DEPRECATION")
    private fun pickCatalog() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/json")
        try {
            startActivityForResult(intent, REQUEST_IMPORT)
        } catch (e: android.content.ActivityNotFoundException) {
            catalogState = getString(
                R.string.catalog_failed,
                getString(R.string.catalog_no_picker),
            )
        }
    }

    @Deprecated("The framework's own result API; the port targets a platform that still has it.")
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_IMPORT && resultCode == RESULT_OK && data?.data != null) {
            importCatalog(data.data!!)
        }
    }

    private fun showAbout() {
        val version = try {
            packageManager.getPackageInfo(packageName, 0).versionName
        } catch (e: PackageManager.NameNotFoundException) {
            ""
        }
        // The about box is the app's own dialog, with Material 3 rows in the device's
        // colours. It is raised by an Activity, so it is an ordinary window and not an
        // overlay one.
        ComposeDialogs.message(
            this,
            title = getString(R.string.about_title),
            message = getString(R.string.about_text, version),
            overlay = false,
        )
    }
}
