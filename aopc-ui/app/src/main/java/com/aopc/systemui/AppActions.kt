package com.aopc.systemui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.input.InputManagerGlobal
import android.net.Uri
import android.provider.Settings
import android.util.Log
import androidx.compose.material3.Badge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.aopc.systemui.actioncenter.NotificationFeed

/**
 * App-level actions shared by the drawer tiles and the taskbar rail. One place so the
 * two menus cannot drift apart. The icon badges live here for the same reason: the
 * drawer and the taskbar show the same two indicators on the same icons.
 */

/** Fire-and-forget activity launch that never crashes the shell. */
private const val TAG = "AppActions"

fun Context.launchSafely(intent: Intent) {
    try {
        startActivity(intent)
    } catch (e: android.content.ActivityNotFoundException) {
        Log.w(TAG, "no handler for $intent", e)
    } catch (e: SecurityException) {
        Log.w(TAG, "launch denied for $intent", e)
    }
}

/** System uninstall flow (user confirms). Needs no permission. */
// Deprecated in API 29 in favour of PackageInstaller.uninstall(), which needs DELETE_PACKAGES and
// shows no confirmation UI -- the system dialog is the whole point here.
@Suppress("DEPRECATION")
fun Context.uninstallApp(packageName: String) {
    launchSafely(
        Intent(Intent.ACTION_UNINSTALL_PACKAGE, Uri.fromParts("package", packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )
}

/** System app-info screen. Needs no permission. */
fun Context.openAppInfo(packageName: String) {
    launchSafely(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )
}

/** The uid of an installed app, or -1 when the package is not there. */
private fun uidOf(context: Context, packageName: String): Int =
    try {
        context.packageManager.getApplicationInfo(packageName, 0).uid
    } catch (e: PackageManager.NameNotFoundException) {
        -1
    }

/**
 * Whether the app is blind to the mouse: it sees the tablet's touch screen and nothing else.
 *
 * The switch is a property per uid, so it is read by name and the uid is part of it.
 */
fun Context.isMouseHidden(packageName: String): Boolean {
    val uid = uidOf(this, packageName)
    return uid >= 0 && InputManagerGlobal.isInputHiddenForUid(uid)
}

/**
 * Hides the mouse from the app, or lets the app see it again.
 *
 * The switch is a property per uid and an app may not write a property, so the write goes
 * through the framework: system_server owns it and the dispatcher reads it.
 */
fun Context.setMouseHidden(packageName: String, hidden: Boolean) {
    val uid = uidOf(this, packageName)
    if (uid < 0) return
    try {
        InputManagerGlobal.getInstance().setInputHiddenForUid(uid, hidden)
    } catch (e: RuntimeException) {
        Log.w(TAG, "the framework refused the mouse lock for $packageName", e)
    }
}

/**
 * The unread dot on an app icon: Material 3's own badge with no content, which is the
 * library's dot.
 *
 * The dock's accent colour, not the library's error colour: the dot says "this app has
 * something waiting", not "this app has failed".
 *
 * One implementation for the drawer tiles and the taskbar rail, so the two halves of the
 * shell cannot drift into two different unread indicators.
 */
@Composable
fun NotificationDot(modifier: Modifier = Modifier) {
    Badge(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
    )
}

/**
 * How many windows an app has open, on the icon that represents it.
 *
 * Material 3's own badge: the number in the library's container, in the dock's accent
 * colour. Windows 11 shows a small stack of squares instead; a number is what a
 * mouse-only user can read without a tooltip, and the badge sits inside the icon's own
 * box, so it is not a separately clickable element and does not change the hit target.
 */
@Composable
fun WindowCountBadge(count: Int, modifier: Modifier = Modifier) {
    Badge(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
    ) {
        Text(text = count.toString(), style = MaterialTheme.typography.labelSmall)
    }
}

/**
 * Packages with a live notification, as a set for O(1) per-icon checks. One collector
 * shared by the drawer grid and the taskbar rail (per-icon collectors re-subscribe
 * per row and recompose everything on every post).
 */
@Composable
fun notifiedPackages(): Set<String> {
    val feed by NotificationFeed.flow.collectAsState()
    return remember(feed) { feed.map { it.packageName }.toSet() }
}
