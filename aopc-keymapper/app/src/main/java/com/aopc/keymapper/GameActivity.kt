package com.aopc.keymapper

/*
 * One game: how it starts, what the mapper will do for it, and the editor that changes
 * that.
 *
 * The screen is Compose (ui/GameScreen.kt); this file is the host and the plumbing. The
 * launch path gives the game a layout of its own, stages the profile for the engine, arms
 * the engine for the package, and starts the on-screen mapper before the game, so its
 * window is already up when the game's first frame draws.
 *
 * A game that is ALREADY RUNNING is not closed and not started again: the mapping goes
 * into the running game, the overlay comes up over it and the game's task is brought to
 * the front. A launch that closed the game would throw away the run that was already there
 * -- its progress, its download, and the identity it was forked with. The identity is the
 * one thing a running game cannot be given, because it is delivered at the fork; the port's
 * own writer owns that case, and closes a package that enters the identity list while it
 * runs.
 */

import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.WindowConfiguration
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.input.InputManagerGlobal
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.Log
import android.view.Display
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

class GameActivity : ComponentActivity() {

    companion object {
        const val EXTRA_PKG = "pkg"

        /**
         * How long the launch button waits for the game before it gives up on the spinner.
         *
         * Modern Strike needed 25 seconds to draw its first frame on this port, so the
         * window is generous; it is here so that a launch that never happens does not leave
         * the button spinning forever.
         */
        const val LAUNCH_TIMEOUT_MS = 60_000L

        /**
         * The document's controls, one row each.
         *
         * A stick is one control: its four keys push one finger around and the board draws
         * them as one circle. The list would otherwise say "Move" four times over.
         *
         * The icon name comes from the catalog when the control has one, so the page shows the
         * fire as the fire and not as the icon of every control that is held.
         */
        fun controlList(
            bindings: List<MapDocument.Binding>,
            moveName: String,
            icons: Map<String, String>,
        ): List<ControlEntry> {
            val out = ArrayList<ControlEntry>()
            val sticks = HashSet<Int>()
            for (b in bindings) {
                if ("joystick" == b.type) {
                    if (!sticks.add(b.stick)) {
                        continue
                    }
                    val name = if (b.name.isNotEmpty()) b.name else moveName
                    out.add(ControlEntry(name, b.type, icons[name] ?: ""))
                } else {
                    val name = b.displayName()
                    out.add(ControlEntry(name, b.type, icons[name] ?: icons[b.key] ?: ""))
                }
            }
            return out
        }
    }

    private var pkg = ""
    private var profiles: Profiles? = null
    private var label = ""
    private var icon: android.graphics.drawable.Drawable? = null

    /** The profile the segmented button has selected. */
    private var profile by mutableStateOf(Profiles.DESKTOP)
    private var fullscreenOn by mutableStateOf(true)
    /**
     * Whether the game's own data is erased before the game is launched.
     *
     * Off unless the player turns it on: erasing a game's data is destructive -- the
     * game downloads its assets again -- so it is the player's choice, and it is
     * remembered per game.
     */
    private var cleanDataOn by mutableStateOf(false)
    private var controls by mutableStateOf(emptyList<ControlEntry>())
    /** Whether the controls are this game's own, and not the catalog's default layout. */
    private var ownLayout by mutableStateOf(false)
    private var status by mutableStateOf("")

    /**
     * Why the last push was refused, in the player's words.
     *
     * <p>The push sets the status line itself, but the launch reads the reason again: the
     * game starts without the mapping, and the line has to say both things at once.
     */
    private var pushFailure = ""


    /* --- The identity: whether this game carries the port's own ---------------- */

    /**
     * Whether the game carries the identity.
     *
     * <p>This is the framework's half of the game's identity. The graphics card below is
     * the other half -- the GPU -- and that one is the drirc's to give.
     */
    private var identityOn by mutableStateOf(false)

    /**
     * Whether the list has been read.
     *
     * <p>The switch cannot be touched before it has been read: a switch that shows a state
     * nobody has read is a guess, and turning it on would write the game's entry over a
     * file the page has not looked at.
     */
    private var identityLoaded by mutableStateOf(false)

    /**
     * Whether there is a list at all.
     *
     * <p>Without one there is no identity to give: the page says so instead of offering a
     * switch that could not work.
     */
    private var identityAvailable by mutableStateOf(false)


    /**
     * The daemon's thread: one task at a time, in the order they were asked for.
     *
     * <p>The drirc's files are read and written through the daemon, and every one of
     * those calls is a socket with a deadline. The work is off the UI thread because a
     * UI thread that waits for a daemon is a page that cannot be used; and it is on
     * **one** thread because the order matters: a load that started earlier must not
     * land after a load that started later, or the page shows the older values and the
     * player's next save writes them back.
     */
    private val drircWorker: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "aopc-worker")
    }

    /**
     * Whether the game is coming up.
     *
     * The game takes its time to start -- Modern Strike needed 25 seconds on this port --
     * and the launch button used to sit there doing nothing, which reads as a dead button.
     * While this is set the button shows a spinner instead of its play arrow.
     *
     * It is cleared when the page comes back to the front (the game went away, or the
     * player came back to it) and by a timeout, so a launch that never happens does not
     * leave the button spinning forever.
     */
    private var launching by mutableStateOf(false)

    /** The runnable that gives up on a launch that never arrives. */
    private val launchTimeout = Runnable { launching = false }

    /** The main looper's handler: the spinner is a view, and views are changed on it. */
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pkg = intent.getStringExtra(EXTRA_PKG) ?: ""
        val p = Profiles(this)
        profiles = p
        try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            // The list's rule is the rule for the page as well.
            //
            // The page is another way into the mapper: it arms a mapping and it launches the
            // game, so a page for an app the list does not offer is a way to map an app the
            // player was never offered. The rule lives in [GameList] because that is where
            // it can be checked; this is where it is applied.
            if (!GameList.offers(pkg, info.flags)) {
                finish()
                return
            }
            label = info.loadLabel(packageManager).toString()
            icon = info.loadIcon(packageManager)
        } catch (e: PackageManager.NameNotFoundException) {
            finish()
            return
        }

        profile = if (Profiles.GAMEPAD == p.active(pkg)) Profiles.GAMEPAD else Profiles.DESKTOP
        fullscreenOn = p.fullscreen(pkg)
        cleanDataOn = p.cleanData(pkg)
        reloadControls()
        loadIdentity()

        setContent {
            AopcTheme {
                GameScreen(
                    title = label,
                    icon = icon,
                    profile = profile,
                    fullscreen = fullscreenOn,
                    cleanData = cleanDataOn,
                    allowlist = allowlistLine(),
                    controls = controls,
                    ownLayout = ownLayout,
                    status = status,
                    launching = launching,
                    identityOn = identityOn,
                    identityLoaded = identityLoaded,
                    identityAvailable = identityAvailable,
                    onIdentityChange = { setIdentity(it) },
                    onProfile = { selectProfile(it) },
                    onFullscreen = { setFullscreen(it) },
                    onCleanDataChange = { setCleanData(it) },
                    onLaunch = { launchGame() },
                    onAddKeymapping = { addKeymapping() },
                    onEdit = { openEditor() },
                    onRemove = { removeMapping() },
                    onBack = { goBack() },
                )
            }
        }
    }

    /**
     * The page is back in front: the launch button is a launch button again.
     *
     * The spinner belongs to the launch that is under way, and this page is in front again
     * when that launch is over -- the game came and went, or the player came back to it.
     */
    override fun onResume() {
        super.onResume()
        launching = false
        handler.removeCallbacks(launchTimeout)
        // The launch may have given the game a layout of its own, so the controls are read
        // again: the list this page shows is the one the launch left behind, not the one
        // it knew before the game was in front.
        reloadControls()
        // The list is asked for again for the same reason, and one more: it is the file
        // another copy of this app may have written. A page that showed a switch from
        // before the game was in front would offer a state the file does not have.
        loadIdentity()
    }


    /**
     * The page is gone: the daemon's thread goes with it.
     *
     * <p>The shutdown lets the work that is already in the queue finish -- a save that
     * is half done is worse than one that is late -- and refuses anything new. The
     * thread is a daemon's thread either way: it does not keep the process alive.
     */
    override fun onDestroy() {
        drircWorker.shutdown()
        super.onDestroy()
    }

    /**
     * Reads the identity list and puts this game's switch on the page.
     *
     * <p>The list is read through the daemon, because the app cannot read the port's own
     * directory itself: the mount is closed to an app without a storage permission, and
     * this one has none. It is read on the daemon's thread, like the drirc's files: every
     * one of those calls is a socket with a deadline.
     */
    private fun loadIdentity() {
        onWorker("identity-load") { readIdentity() }
    }

    /** The body of the load: the list is read and the switch is set from it. */
    private fun readIdentity() {
        val bytes = ControlClient.read(Identity.FILE)
        // The port's half is read too, and only for the identity line the page shows.
        // It is never written from here: the port's own writer owns it.
        val propsBytes = ControlClient.read(Identity.PROPS_FILE)
        val config = if (bytes == null) {
            null
        } else {
            Identity.parse(
                String(bytes, Charsets.UTF_8),
                propsBytes?.let { String(it, Charsets.UTF_8) },
            )
        }
        // The switch shows what the framework will do, and that is what the list says:
        // the game is on the list or it is not. There is nothing to repair here -- the
        // framework keys on the package name, which the fork already carries.
        val enabled = config?.enabled(pkg) ?: false
        val identity = config?.identity() ?: ""
        postToPage {
            identityOn = enabled
            // The list is there or it is not: without one there is no identity to
            // give.
            identityAvailable = config != null
            identityLoaded = true
        }
    }

    /**
     * Turns the identity on or off for this game.
     *
     * <p>The list is read, the game's own entry is set and the list is written back. It
     * is the list and not the whole identity: the property table is the port's half, and
     * a write from here would carry a copy of it that the port's own writer has since
     * changed.
     *
     * <p>A game that enters the list while it is running is closed by the daemon, which
     * owns the list: it was forked before the list named it, so it was running unarmed.
     */
    private fun setIdentity(next: Boolean) {
        onWorker("identity-write") { writeIdentity(next) }
    }

    /** The body of the write: read, change one entry, write the whole thing back. */
    private fun writeIdentity(next: Boolean) {
        val bytes = ControlClient.read(Identity.FILE)
        val config = if (bytes == null) {
            null
        } else {
            Identity.parse(String(bytes, Charsets.UTF_8))
        }
        if (config == null) {
            // There is no list to change: a file written here would be a list the
            // framework cannot read.
            say(getString(R.string.game_identity_missing))
            return
        }
        val updated = config.withEnabled(pkg, next)
        val written = ControlClient.write(Identity.FILE, updated.text().toByteArray(Charsets.UTF_8))
        if (!written) {
            say(getString(R.string.identity_not_saved, "the daemon did not write the file"))
            // The page must show the file's state and not the state that was asked for:
            // the write did not happen.
            readIdentity()
            return
        }
        postToPage {
            identityOn = next
            say(getString(if (next) R.string.identity_saved_on else R.string.identity_saved_off))
        }
    }

    /**
     * Runs the work on the daemon's thread.
     *
     * <p>The daemon's calls are the slow ones, and every one of them is a socket with a
     * deadline. The deadline is on the socket and not on the caller's thread, but the
     * caller's thread is the UI thread at every call site, and a UI thread that waits
     * for a daemon is a page that cannot be used.
     *
     * <p>There is **one** thread and not one per call, because the order is part of the
     * answer: the loads, the saves and the clears go in the order they were asked for,
     * so an older load cannot land after a newer one and leave the page showing values
     * the file does not hold.
     */
    private fun onWorker(what: String, work: () -> Unit) {
        try {
            drircWorker.execute {
                try {
                    work()
                } catch (e: Exception) {
                    // A task that throws must not take the thread with it: the queue
                    // behind it is the page's own work.
                    Log.w(AopcLog.TAG, "the drirc's " + what + " failed: " + e.message)
                }
            }
        } catch (e: RejectedExecutionException) {
            // The page is gone and the thread with it: there is nothing left to do the
            // work for.
            Log.w(AopcLog.TAG, "the drirc's " + what + " was refused: the page is gone")
        }
    }

    /**
     * Says a line on the page.
     *
     * <p>The line is set on the UI thread, and the UI thread is where the page is
     * drawn: a line set from a worker would land in the page a frame later at best.
     */
    private fun say(line: String) {
        postToPage { status = line }
    }

    /**
     * Runs the work on the UI thread, if the page is still there.
     *
     * <p>The daemon may answer after the page has gone, and a line set on a page that
     * is not there is a line nobody reads -- and the page it would keep alive is a page
     * that is already closed.
     */
    private fun postToPage(work: () -> Unit) {
        runOnUiThread {
            if (isFinishing || isDestroyed) {
                return@runOnUiThread
            }
            work()
        }
    }

    /** The game's controls, as the page shows them. */
    private fun reloadControls() {
        val p = profiles ?: return
        val document = MapDocument.parse(p.document(pkg, profile))
        controls = controlList(document.bindings, getString(R.string.binding_move), paletteIcons())
        // The catalog's default layout stands in for every game with no layout of its own, so
        // the page has to say which of the two the player is looking at.
        ownLayout = p.hasLayout(pkg, profile)
    }

    /**
     * The icon each control names, by its name and by its key.
     *
     * The catalog is the authority on what a control is called and what it looks like, and it
     * is read from the same shipped file the editor's palette reads. The game's own controls
     * are read on top of it, so a control the game brings -- a fourth skill, a gadget -- shows
     * the icon the catalogue gave it and not the icon of every other control of its type.
     */
    private fun paletteIcons(): Map<String, String> {
        val out = HashMap<String, String>()
        try {
            val json = resources.openRawResource(R.raw.gamepalette)
                .bufferedReader().use { it.readText() }
            for (c in GamePalette.parse(json)) {
                if (c.icon.isNotEmpty()) {
                    out[c.name] = c.icon
                    if (c.key.isNotEmpty()) {
                        out[c.key] = c.icon
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(AopcLog.TAG, "the shipped palette does not parse: " + e.message)
        }
        val own = profiles?.palette(pkg)
        if (own != null) {
            for (c in GamePalette.merge(emptyList(), own)) {
                if (c.icon.isNotEmpty()) {
                    out[c.name] = c.icon
                }
            }
        }
        return out
    }

    private fun selectProfile(next: String) {
        profile = next
        profiles?.setActive(pkg, next)
        // Stages the map for Launch; it cannot be live here, onResume disarmed mapping.
        push(next)
        reloadControls()
    }

    private fun setFullscreen(next: Boolean) {
        fullscreenOn = next
        profiles?.setFullscreen(pkg, next)
    }

    /**
     * Turns the clean-data control on or off for this game.
     *
     * It is off by default and it stays off until the player turns it on: the next
     * launch of the game starts with the game's own files erased.
     */
    private fun setCleanData(next: Boolean) {
        cleanDataOn = next
        profiles?.setCleanData(pkg, next)
    }

    /** Back to the game list. */
    private fun goBack() {
        val back = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        startActivity(back)
        finish()
    }

    /**
     * The packages the port's fullscreen allowlist already contains.
     *
     * The array is a framework resource, and the port's device overlay reaches it as a runtime
     * resource overlay, so this reads the merged value -- the overlay's items and the
     * framework's own.
     */
    private fun fullscreenAllowlist(): Array<String> {
        return try {
            android.content.res.Resources.getSystem().getStringArray(
                com.android.internal.R.array.config_desktopLaunchInFullscreenPackages,
            )
        } catch (e: RuntimeException) {
            emptyArray()
        }
    }

    /** What the allowlist says about this game. */
    private fun allowlistLine(): String {
        val list = fullscreenAllowlist()
        return if (pkg in list) {
            getString(R.string.fullscreen_everywhere)
        } else {
            getString(R.string.fullscreen_allowlist_hint, TextUtils.join(", ", list))
        }
    }

    // ---------------------------------------------------------------- launch --

    /**
     * The player asked for the game to be mapped: it gets a layout of its own, with the
     * catalogue's own controls in it, and it joins the key-mapped section.
     *
     * <p>This is the same write the launch does, and it is the same guard: a layout the
     * player made, or one the catalogue's own entry put there, is never written over. The
     * difference is that this one does not start the game -- the player asked for the
     * mapping, and the button they pressed says so.
     */
    private fun addKeymapping() {
        val p = profiles ?: return
        val wrote = p.ensureLayout(pkg, profile)
        // The button is the game's own state now, and the button reads it: the launch
        // button is the yellow one until the layout is there, and the launch button after.
        ownLayout = p.hasLayout(pkg, profile)
        status = getString(
            if (wrote) R.string.mapping_added else R.string.mapping_add_failed,
        )
    }

    private fun launchGame() {
        // The launcher entry is what says the game is startable, and it is what the
        // launch starts. It is looked up first, so a game whose entry has just vanished
        // is refused before it is given a layout.
        val intent = packageManager.getLaunchIntentForPackage(pkg)
        if (intent == null) {
            status = getString(R.string.no_launcher)
            return
        }
        profiles?.setActive(pkg, profile)
        // The game is mapped from now on: a game the player launches gets a layout of its
        // own, so it joins the key-mapped section. An empty layout maps nothing, and the
        // player fills it in afterwards.
        profiles?.ensureLayout(pkg, profile)

        // The game's own data goes first, when the player asked for it.
        //
        // The erase is the port's own daemon's (it is root; the app cannot hold
        // CLEAR_APP_USER_DATA -- see clearDataThenLaunch), and it takes its time: a
        // game's files are many gigabytes, and a game that starts while the erase is
        // still going on is a game that starts on half-erased files. So the launch
        // waits for the daemon's answer.
        if (cleanDataOn) {
            clearDataThenLaunch(intent)
            return
        }
        armAndStart(intent)
    }

    /**
     * Arms the mapper for this game and puts the game in front of the player.
     *
     * <p>A game that is ALREADY RUNNING is not closed and not started again. The
     * mapping goes into the running game, the overlay comes up over it and the game
     * is brought to the front: the player pressed the button to play, and a launch
     * that closes the game and starts it again throws away the run that was already
     * there -- its progress, its download, and the identity it was forked with.
     *
     * <p>The identity is the one thing a running game cannot be given: it is
     * delivered at the fork. The port's own writer owns that case -- the daemon
     * closes a game that enters the identity list while it is running -- so the
     * identity is in force at the next launch and the mapping is in force now.
     */
    private fun armAndStart(intent: Intent) {
        // The task list is the app's own rule for "the game is running": the same rule
        // the mapper's service uses to tell a closed game from a game that was only
        // switched away from.
        val running = RunningTasks.forPackage(pkg)

        val pushed = push(profile)
        if (pushed == PushResult.REFUSED) {
            // The push said why. The game starts anyway: the button is the way to the
            // game, and a button that starts nothing leaves the player with the page
            // and no game. The mapping is NOT armed -- the framework kept the map it
            // had, and arming over that would run the wrong bindings.
            startWithoutMapping(intent, pushFailure, running)
            return
        }
        // The mapper is armed and the overlay comes up in both cases below, so the
        // on-screen mapper is up before the game's first frame draws.
        val armed = arm(pkg)
        if (armed != null) {
            // The arm said why. The game starts anyway, for the same reason.
            startWithoutMapping(intent, armed, running)
            return
        }
        // The overlay failing does not abandon the launch, but it is worth saying so, and
        // its message is the one that stays: the player asked for the mapper and did not
        // get it.
        val overlayUp = startOverlay(pkg, profile)
        if (overlayUp) {
            // The line has to say which of the two it is. "The mapping is on" over a
            // map that maps nothing is the lie this change exists to avoid.
            status = getString(
                when {
                    running.isNotEmpty() -> R.string.game_mapping_injected
                    pushed == PushResult.PUSHED_EMPTY -> R.string.game_mapping_on_empty
                    else -> R.string.mapping_enabled
                },
                profileName(profile),
            )
        }
        if (running.isNotEmpty()) {
            // The game is already running: the mapping is in it and the overlay is up.
            // It is brought to the front, and it is NOT started again.
            bringToFront(running.first().taskId)
            return
        }
        showLaunchSpinner()
        startGame(intent)
    }

    /**
     * Brings the game's own task to the front, without starting it again.
     *
     * <p>This is a move, not a start: the task is the game's own and it is already
     * running. REORDER_TASKS is the permission that allows it, and the app holds it.
     */
    private fun bringToFront(taskId: Int) {
        try {
            getSystemService(ActivityManager::class.java)?.moveTaskToFront(taskId, 0)
        } catch (e: RuntimeException) {
            // The framework refused the move. The game is still running and still
            // mapped; the player switches to it by hand.
            Log.w(AopcLog.TAG, "the game's task did not come to the front: " + e.message)
        }
    }

    /**
     * Erases the game's own data, and launches the game when the erase is done.
     *
     * <p>The erase is the **daemon's**, not the app's. CLEAR_APP_USER_DATA is
     * signature|installer: the app is signed with the platform key, so the signature
     * half is satisfied, but the installer half belongs to the store that installed the
     * app, and the app is not its own installer. The device says so -- the permission
     * is in the package's *requested* list and not in the one it *holds* -- so the app
     * asks for no permission it does not have, and the daemon (root) runs `pm clear`.
     *
     * <p>The daemon waits for the erase to finish and answers when it is done, so the
     * game is started on files that are already gone. The client's deadline for it is
     * ten minutes: erasing a game's data is deleting what it downloaded.
     */
    private fun clearDataThenLaunch(intent: Intent) {
        status = getString(R.string.game_clearing_data)
        onWorker("clear-data") {
            val cleared = ControlClient.clear(pkg)
            postToPage {
                if (cleared) {
                    status = getString(R.string.game_data_cleared)
                    armAndStart(intent)
                } else {
                    status = getString(R.string.game_data_clear_failed)
                }
            }
        }
    }

    /**
     * The launch button shows a spinner from here on.
     *
     * <p>The timeout is the way out if the game never comes: a spinner that never stops
     * is worse than no spinner.
     */
    private fun showLaunchSpinner() {
        launching = true
        handler.removeCallbacks(launchTimeout)
        handler.postDelayed(launchTimeout, LAUNCH_TIMEOUT_MS)
    }

    /**
     * Arms the engine for this game.
     *
     * <p>A framework that refuses to arm the mapper does not stop the game from starting:
     * the mapper would run over a game that is not there, so it is not armed, and the
     * launch says why.
     *
     * @return null when the engine is armed, or the reason it refused, in words.
     */
    private fun arm(pkg: String): String? {
        try {
            InputManagerGlobal.getInstance().setGameKeyMapperActivePackage(pkg)
        } catch (e: RuntimeException) {
            return getString(R.string.framework_error, e.message.toString())
        } catch (e: NoSuchMethodError) {
            return getString(R.string.framework_error, e.message.toString())
        }
        return null
    }

    /**
     * Starts the game without the mapping, and says why the mapping is not on.
     *
     * <p>The button is the way to the game. A refused layout is a fact about the mapper and
     * not about the game, and a button that starts nothing is a dead button: the player is
     * left with the page, the reason, and no game. So the game starts and the line says
     * both things at once.
     *
     * <p>What does not happen here is the arming, and that is the point: the framework kept
     * the map it had, and arming over that would run the wrong bindings.
     */
    private fun startWithoutMapping(
        intent: Intent,
        reason: String,
        running: List<ActivityManager.RunningTaskInfo>,
    ) {
        if (running.isNotEmpty()) {
            // The game is already running and it is NOT started again: it is brought to
            // the front, and the line says that the mapping is not on.
            bringToFront(running.first().taskId)
            status = getString(R.string.game_running_unmapped, reason)
            return
        }
        status = getString(R.string.game_started_unmapped, reason)
        showLaunchSpinner()
        startGame(intent)
    }

    /**
     * Starts the on-screen mapper: handle, editor and the tappable keys.
     *
     * <p>The overlay failing does not abandon the launch: the game still starts, as it did
     * before, and the player can bring the mapper back from the game's own page.
     *
     * @return true when the overlay came up.
     */
    private fun startOverlay(pkg: String, profile: String): Boolean {
        try {
            // The mapper is a foreground service that owns overlay windows, so two of them
            // would fight over the same windows. The old one is stopped first and a new one
            // is started: that is the fail-safe for a mapper left behind by an earlier game,
            // by a failed launch, or by a crash.
            stopService(Intent(this, MapperService::class.java))
            startForegroundService(
                Intent(this, MapperService::class.java)
                    .putExtra(MapperService.EXTRA_PKG, pkg)
                    .putExtra(MapperService.EXTRA_PROFILE, profile),
            )
        } catch (e: RuntimeException) {
            status = getString(R.string.framework_error, e.message.toString())
            return false
        } catch (e: NoSuchMethodError) {
            status = getString(R.string.framework_error, e.message.toString())
            return false
        }
        return true
    }

    /**
     * Starts the game.
     *
     * <p>Desktop mode puts every launch in a freeform window: the new task is created in the
     * display area the caller sits in, and that area is one of the freeform "desks". Asking
     * for fullscreen is not enough on its own -- the desk wins and the game comes up in a
     * small window (measured 2026-10-28 on the HP device). Pinning the launch to the
     * default display area takes the task out of the desk.
     */
    private fun startGame(intent: Intent) {
        try {
            if (fullscreenOn) {
                val options = ActivityOptions.makeBasic()
                options.setLaunchWindowingMode(WindowConfiguration.WINDOWING_MODE_FULLSCREEN)
                options.setLaunchDisplayId(Display.DEFAULT_DISPLAY)
                startActivity(intent, options.toBundle())
            } else {
                startActivity(intent)
            }
        } catch (e: ActivityNotFoundException) {
            // The launcher entry vanished between the lookup above and this call. Mapping is
            // already armed, so drop it rather than leave it filtering with the game not in
            // front.
            disarm()
            status = getString(R.string.no_launcher)
            launching = false
        } catch (e: SecurityException) {
            disarm()
            status = getString(R.string.no_launcher)
            launching = false
        }
    }

    /**
     * Opens the editor for this game without starting the game.
     *
     * The editor is a window of the mapper's own, so the mapper is what has to be running.
     * The editor-only flag tells it to open the editor and to leave the strip and the
     * play-mode keys alone: there is no game in front for them to sit over.
     */
    private fun openEditor() {
        try {
            stopService(Intent(this, MapperService::class.java))
            startForegroundService(
                Intent(this, MapperService::class.java)
                    .putExtra(MapperService.EXTRA_PKG, pkg)
                    .putExtra(MapperService.EXTRA_PROFILE, profile)
                    .putExtra(MapperService.EXTRA_EDITOR, true),
            )
        } catch (e: RuntimeException) {
            status = getString(R.string.framework_error, e.message.toString())
        }
    }

    /** Removes the user's layout for this game. The catalog's preset takes over. */
    private fun removeMapping() {
        val p = profiles ?: return
        p.documentFile(pkg, Profiles.DESKTOP).delete()
        p.documentFile(pkg, Profiles.GAMEPAD).delete()
        reloadControls()
        status = getString(R.string.game_mapping_removed)
    }

    /** Stages the profile's document for this game. Twice the same document is a harmless reset. */
    private fun push(next: String): PushResult {
        val p = profiles ?: return refuse(getString(R.string.no_preset))
        val document = p.document(pkg, next)
        if (!layoutIsPushable(document)) {
            // A document that does not exist is refused: there is nothing to push, and
            // "Mapping on" over no map would be a lie. A document that maps nothing is not
            // refused: the player launched a game that has no keys yet, and the mapper is
            // armed over an empty map.
            return refuse(getString(R.string.no_preset))
        }
        val parsed = MapDocument.parse(document)
        // The document was read into a document of its own, and a radius is a fraction of
        // the screen's short side: without the screen the document keeps its guess, and
        // the map the editor pushes is not the map the service pushes.
        MapperService.screenOf(this)?.let {
            parsed.applyScreen(it.width.toFloat(), it.height.toFloat(), it.density)
            // The same default the service uses: the look starts at the speed that makes
            // the touch travel the same physical distance as the mouse.
            val dpi = MousePrefs.dpi(this)
            parsed.applyDefaultSensitivity(
                Sensitivity.physical(it.xDpi, dpi),
                Sensitivity.physical(it.yDpi, dpi),
            )
        }
        // The inversion is the player's own switch, and it is applied where the layout
        // is written for the engine: the file keeps the sensitivity the player tuned.
        parsed.invertLook = MousePrefs.invert(this)
        try {
            // The engine is native and reads the layout as a flat list of numbers.
            if (!InputManagerGlobal.getInstance().setGameKeyMap(pkg, parsed.toSpec())) {
                // The framework kept the map it had, so arming would run the wrong bindings.
                return refuse(getString(R.string.map_rejected))
            }
        } catch (e: SecurityException) {
            // The call is behind the platform signature. A copy signed with a developer's
            // key -- a store copy -- is refused here, and that is not a bug to work around.
            return refuse(getString(R.string.framework_not_signed))
        } catch (e: RuntimeException) {
            return refuse(getString(R.string.framework_error, e.message.toString()))
        } catch (e: NoSuchMethodError) {
            return refuse(getString(R.string.framework_error, e.message.toString()))
        }
        // The push worked. Whether it maps anything is a separate thing, and the page says
        // which of the two it is: a game the player has not mapped yet is mapped, over an
        // empty map.
        return if (parsed.bindings.isEmpty()) PushResult.PUSHED_EMPTY else PushResult.PUSHED
    }

    /**
     * Says why the push was refused, in the player's words, and refuses it.
     *
     * <p>The reason is kept as well as shown: the launch starts the game without the
     * mapping, and the line has to carry both halves of that.
     */
    private fun refuse(reason: String): PushResult {
        pushFailure = reason
        status = reason
        return PushResult.REFUSED
    }

    /** Stops mapping. Returns false when the framework refused, after saying so. */
    private fun disarm(): Boolean {
        return try {
            InputManagerGlobal.getInstance().setGameKeyMapperActivePackage("")
            true
        } catch (e: RuntimeException) {
            status = getString(R.string.framework_error, e.message.toString())
            false
        } catch (e: NoSuchMethodError) {
            status = getString(R.string.framework_error, e.message.toString())
            false
        }
    }

    private fun profileName(next: String): String {
        return getString(
            if (Profiles.GAMEPAD == next) R.string.profile_gamepad else R.string.profile_desktop,
        )
    }
}
