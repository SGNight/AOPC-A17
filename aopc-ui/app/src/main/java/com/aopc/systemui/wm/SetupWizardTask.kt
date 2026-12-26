package com.aopc.systemui.wm

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log

/**
 * The setup wizard, resolved the way the framework resolves it.
 *
 * The framework launches exactly one setup wizard -- the package with ACTION_MAIN and
 * CATEGORY_SETUP_WIZARD -- and the port's own wizard is that package. The shell asks the
 * same question the framework asks, by the category and not by a name, so the rule follows
 * the device's own answer and does not go stale when the package changes.
 *
 * WHY THE WIZARD IS THE ONE WINDOW THE USER CANNOT CLOSE
 *
 * The wizard owns the screen before the lock screen on a fresh install, and the person
 * setting the device up must not be able to close it. So its task gets the whole display
 * and no caption: no title bar, no close button, nothing to click that would take it
 * away. Every other window on the desktop is a window the user may close.
 */
object SetupWizardTask {

    private const val TAG = "SetupWizardTask"

    /** The resolved component; null when the device has no setup wizard. */
    @Volatile private var cached: ComponentName? = null

    /** Whether the answer above has been asked for yet. */
    @Volatile private var resolved = false

    /**
     * The setup wizard's component, or null when the device has none.
     *
     * Cached, because the caption and the fullscreen rule both ask on every focus change
     * and a package manager query each time is a binder round trip several times a
     * second. Dropped by [invalidate] when a package is installed or removed.
     */
    fun component(context: Context): ComponentName? {
        if (resolved) return cached
        synchronized(this) {
            if (resolved) return cached
            val target =
                try {
                    context.packageManager
                        .queryIntentActivities(
                            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_SETUP_WIZARD),
                            PackageManager.MATCH_DEFAULT_ONLY,
                        )
                        .firstOrNull()
                        ?.let { info ->
                            ComponentName(info.activityInfo.packageName, info.activityInfo.name)
                        }
                } catch (e: RuntimeException) {
                    Log.w(TAG, "the setup wizard could not be resolved", e)
                    null
                }
            if (target != null) {
                Log.i(TAG, "the setup wizard is $target")
            }
            cached = target
            resolved = true
            return target
        }
    }

    /** Whether this component is the setup wizard's own. */
    fun isSetupWizard(context: Context, component: ComponentName?): Boolean {
        if (component == null) return false
        val target = component(context) ?: return false
        return target.packageName == component.packageName &&
            target.className == component.className
    }

    /** Whether this package is the setup wizard's package. */
    fun isSetupWizardPackage(context: Context, packageName: String?): Boolean {
        if (packageName == null) return false
        val target = component(context) ?: return false
        return target.packageName == packageName
    }

    /** Drop the cached answer: a package was installed or removed. */
    fun invalidate() {
        synchronized(this) {
            cached = null
            resolved = false
        }
    }
}
