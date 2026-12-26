package com.aopc.systemui.wm

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * Put an app on the desktop.
 *
 * The desktop is Launcher3's workspace: the wallpaper the user sees behind the
 * shell, with the app icons on it. The launcher owns it, so the shell cannot put
 * an icon there by itself -- it asks, over a broadcast, and the launcher's own
 * patch does the work (see patches/android/packages/apps/Launcher3/).
 *
 * WHY A BROADCAST AND NOT AN API
 *
 * The framework's own "pin to home screen" is [android.content.pm.ShortcutManager
 * .requestPinShortcut], and the caller has to be the app that OWNS the shortcut.
 * SystemUI is not the app being pinned, so it cannot use it; the legacy
 * LauncherApps.requestPinShortcut is gone from this tree. The launcher is the only
 * party that may write into its own workspace, and a broadcast is the one channel
 * SystemUI and the launcher already share (the launcher sends the Win key the
 * other way, see the launcher's 0005 patch).
 *
 * ORDERED, and the launcher checks the sender
 *
 * The broadcast is ordered, and the launcher registers its receiver FOR the
 * INTERNAL_SYSTEM_WINDOW permission, so only an app that holds it (SystemUI)
 * can reach the receiver at all. The action alone is not a guard: any app can
 * send an action. This tree's BroadcastReceiver has no getSendingUid(), so the
 * permission is the guard.
 *
 * The result code comes back to [resultReceiver]: RESULT_OK when the launcher
 * ACCEPTED the request, RESULT_CANCELED when it refused it. The icon is bound
 * asynchronously, so RESULT_OK does not mean the icon is on the desktop yet --
 * it means the launcher took the request. Nothing waits for it -- the shell has
 * already gone back to the desktop by then -- but it is the only answer the
 * shell can get, so it is logged.
 */
object DesktopPin {

    /** The action the launcher's receiver listens for. The launcher hardcodes the same string. */
    const val ACTION = "com.aopc.systemui.action.ADD_TO_DESKTOP"

    /** The launcher: the port's home app. */
    private const val LAUNCHER_PACKAGE = "com.android.launcher3"

    private const val TAG = "DesktopPin"

    /**
     * The result comes back on the main thread: the receiver is a BroadcastReceiver
     * and the ordered broadcast's result is delivered through a Handler.
     */
    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * Asks the launcher to put [packageName] on the desktop.
     *
     * No drop point: the launcher puts the icon on the first free cell of the
     * current page. The pointer's position is not sent, because the launcher
     * does not use it -- a parameter nobody reads is a lie about what the
     * protocol does.
     */
    fun request(context: Context, packageName: String) {
        val intent =
            Intent(ACTION)
                .setPackage(LAUNCHER_PACKAGE)
                .putExtra(EXTRA_PACKAGE, packageName)
        try {
            context.sendOrderedBroadcast(
                intent,
                null,
                resultReceiver,
                mainHandler,
                Activity.RESULT_CANCELED,
                null,
                null,
            )
        } catch (e: Exception) {
            // A broadcast can be refused (the launcher is gone, the sending context is
            // dead). The shell must not die for it: the app simply does not land.
            Log.w(TAG, "cannot ask the launcher to pin $packageName", e)
        }
    }

    /** The package to pin. */
    const val EXTRA_PACKAGE = "package"

    /**
     * The launcher's answer. It arrives on the main thread and says only whether the
     * request was accepted -- the shell has nothing else to do with it.
     *
     * The result code of an ordered broadcast is read with the receiver's own
     * [BroadcastReceiver.getResultCode]: the three-argument onReceive that used to
     * carry it is gone from this tree, and onReceiveResult with it.
     */
    private val resultReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent?) {
                if (resultCode == Activity.RESULT_OK) {
                    Log.i(TAG, "the launcher accepted the desktop pin")
                } else {
                    Log.w(TAG, "the launcher refused the desktop pin")
                }
            }
        }
}
