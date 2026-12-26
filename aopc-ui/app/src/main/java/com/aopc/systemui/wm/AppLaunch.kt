package com.aopc.systemui.wm

import android.app.ActivityOptions
import android.app.WindowConfiguration
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemProperties
import android.util.Log
import java.io.File

/**
 * The desktop's one launch path, and the one place that decides how much of the display an
 * app is given.
 *
 * WHY A GAME IS LAUNCHED DIFFERENTLY
 *
 * The port's built-in panel is in FREEFORM -- `device/aopc/aopc/display_settings.xml` puts the
 * root task display area in `windowingMode="5"` -- so a plain `startActivity` puts the app into a
 * freeform window inside the "Desk" root task, and the app is given THAT window and not the
 * display.  Measured on the port on 2026-12-05, the same game launched two ways:
 *
 *     plain `am start`               -> Task{... #691 mode=freeform}   (a child of Desk)
 *     `am start --windowingMode 1`  -> Task{... #692 mode=fullscreen} (top level)
 *
 * A game measures its own screen.  Call of Duty asks the platform for the screen size and
 * whether the screen is "too large", so the window it is given is part of what it decides about
 * the device -- and a freeform window is a different device from the panel.
 *
 * So the windowing mode is set IN THE LAUNCH, through the ActivityOptions, and the task is
 * created fullscreen: the game never spends a frame in a freeform window, and there is no
 * after-the-fact windowing flip to race the game's own start-up.  The framework honours the
 * option on a desktop-first display -- the desktop-mode launch modifier reads the option first
 * ("ActivityOptions comes first",
 * `DesktopModeLaunchParamsModifier.getWindowingModeForDesktopFirstPolicy`) -- and this is the
 * same thing the port's own scripts do with `am start --windowingMode 1`.
 *
 * The taskbar's own flip (see `TaskFullscreenMonitor`) stays as the fallback for a task that was
 * not started by this path -- a relaunch from the recents, a game opened by another app.
 *
 * THE BARS ARE THE GAME'S OWN BUSINESS
 *
 * The system bars are hidden by the game's own request, not by a setting of ours: Call of Duty
 * calls `setSystemUiVisibility(5894)` (FULLSCREEN | HIDE_NAVIGATION | IMMERSIVE_STICKY and the
 * two layout flags) from its own activity.
 *
 * `Settings.Global.policy_control` ("immersive.full=*") is INERT on this tree, and the port's
 * scripts and the spoof module's daemon both still write it: the Android 17 framework has no
 * `PolicyControl` class any more -- the string is nowhere in `frameworks/base` outside
 * `Settings.java`, the window manager's observer for it ignores the change, and the built
 * `services.jar` carries no such class (measured 2026-12-05).  Nothing here writes it, and
 * nothing depends on it.
 */

/** The log tag. */
private const val TAG = "AppLaunch"

/**
 * The property that names the packages that must be fullscreen whatever they look like.
 *
 * Comma, space or tab separated.  It is the honest override for the build-artefact signals
 * below: an app that ships an engine library is counted as a game whether it is one or not.
 */
private const val FULLSCREEN_PACKAGES_PROP = "persist.aopc.fullscreen_packages"

/**
 * Package -> is it a game.  The answer cannot change for an installed package, so it is asked
 * once and remembered.
 */
private val gamePackages = HashMap<String, Boolean>()

/**
 * Whether [pkg] is launched fullscreen.
 *
 * Three signals, in this order:
 *
 *  1. the `persist.aopc.fullscreen_packages` override -- the list the player controls, so it
 *     comes first and it wins.
 *  2. a Unity split name (`split_UnityDataAssetPack.apk`, `split_UnityStreamingAssetsPack.apk`)
 *     -- free, `splitNames` is already in the cached `ApplicationInfo`.
 *  3. an engine marker in the extracted `nativeLibraryDir`: `libunity.so`/`libil2cpp.so` for
 *     Unity, `libUnreal.so`/`libUE4.so` for Unreal.
 *
 * The two build-artefact signals are the ones the shell already used to decide that a game task
 * has to be fullscreen, and they caught all four games and none of the three non-games on the
 * tested image.  They are build artefacts and not a contract: anything that merely ships an
 * engine library counts, so a port or an emulator using one would be misdetected.  The override
 * list is the answer to that.
 */
fun isGamePackage(context: Context, pkg: String): Boolean =
    gamePackages.getOrPut(pkg) { computeIsGamePackage(context, pkg) }

/** The packages on the override list. */
fun forcedFullscreenPackages(): Set<String> =
    SystemProperties.get(FULLSCREEN_PACKAGES_PROP, "")
        .split(',', ' ', '\t', ';')
        .filter { it.isNotBlank() }
        .toSet()

private fun computeIsGamePackage(context: Context, pkg: String): Boolean {
    if (pkg in forcedFullscreenPackages()) return true
    val info =
        try {
            context.packageManager.getApplicationInfo(pkg, 0)
        } catch (e: PackageManager.NameNotFoundException) {
            return false
        }
    val unitySplit = info.splitNames?.any { it.contains("Unity", ignoreCase = true) } == true
    val engineLib =
        info.nativeLibraryDir
            ?.let { File(it).list() }
            ?.any {
                it == "libunity.so" ||
                    it == "libil2cpp.so" ||
                    it == "libUnreal.so" ||
                    it == "libUE4.so"
            } == true
    return unitySplit || engineLib
}

/**
 * Start [intent] the way the desktop starts an app.
 *
 * A game is started fullscreen and gets the whole display; every other app is started in the
 * display's own mode, which is freeform, and lands in a window on the desktop.  That is the
 * desktop's shape, and it is why the two are told apart here rather than by the caller: the
 * drawer's grid and the dock's pinned icons both come through here, so a game cannot be
 * fullscreen from one of them and windowed from the other.
 *
 * Returns false when the launch was refused, so the caller can leave the drawer open instead of
 * dismissing it over a launch that never happened.
 */
fun launchFromDesktop(context: Context, intent: Intent, packageName: String): Boolean {
    val fullscreen = isGamePackage(context, packageName)
    val options =
        if (fullscreen) {
            ActivityOptions.makeBasic()
                .apply {
                    setLaunchWindowingMode(WindowConfiguration.WINDOWING_MODE_FULLSCREEN)
                }
                .toBundle()
        } else {
            null
        }
    val shape = if (fullscreen) "fullscreen" else "windowed"
    return try {
        context.startActivity(intent, options)
        Log.i(TAG, "launched $packageName ($shape)")
        true
    } catch (e: ActivityNotFoundException) {
        Log.w(TAG, "launch failed, activity gone: $packageName", e)
        false
    } catch (e: SecurityException) {
        Log.w(TAG, "launch denied: $packageName", e)
        false
    }
}
