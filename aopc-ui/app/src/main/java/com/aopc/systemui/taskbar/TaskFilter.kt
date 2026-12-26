package com.aopc.systemui.taskbar

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.annotation.VisibleForTesting

/**
 * Task-filtering utility for the taskbar's running-app rail.
 *
 * Extracted from the historical AppStateLayout helper so the Compose-based taskbar and its unit
 * tests can share the predicate. Same behavior as the View-based implementation — just relocated to
 * a file whose lifetime is not tied to a RecyclerView.
 */
object TaskFilter {

    fun shouldIgnoreTopTask(context: Context?, componentName: ComponentName?): Boolean {
        if (componentName == null) {
            return true
        }
        val packageName = componentName.packageName
        if ("android" == packageName) return true
        if (isSpecialLauncherPackage(packageName)) return true
        if (context != null && packageName.startsWith(context.packageName)) return true
        if (context != null && isLauncherComponent(context, componentName)) return true
        // The launcher, by package.
        //
        // The home *component* is not enough. Launcher3 runs a second launcher on a secondary
        // display -- its `SecondaryDisplayLauncher`, in the SAME package, under the
        // SECONDARY_HOME category -- and that one is not the activity the HOME intent
        // resolves to. With a second monitor attached it showed up in the taskbar's
        // running-app rail as a "Quickstep" icon: the launcher, of all things, in the
        // list of running apps.
        if (context != null && isHomePackage(context, packageName)) return true
        if (packageName.startsWith("com.android.systemui")) return true
        return false
    }

    private fun isSpecialLauncherPackage(packageName: String?): Boolean {
        if ("com.farmerbb.taskbar" == packageName) return true
        if ("com.teslacoilsw.launcher" == packageName) return true
        // AOSP's launcher. It is also covered by the home-package rule below, but naming it
        // here keeps the rail free of it even on a device whose HOME intent resolves to
        // something else -- the launcher is never a running app the user wants to switch to.
        if ("com.android.launcher3" == packageName) return true
        return "ch.deletescape.lawnchair.plah" == packageName
    }

    /**
     * The launcher's own activity: the package and the component the HOME intent resolves to.
     *
     * Both come out of ONE resolution, so the component rule and the package rule can never
     * disagree about which app is the launcher.
     */
    private class HomeTarget(
        val packageName: String,
        val component: ComponentName,
    )

    /**
     * The cached resolution. The payload may be null when HOME resolves to nothing, so the
     * cache holds the *answer* and not just the answer's value: a device with no home app
     * would otherwise ask the package manager again on every single predicate check.
     */
    private class HomeResolution(val target: HomeTarget?)

    @Volatile private var homeResolution: HomeResolution? = null

    /**
     * The home activity, resolved once: the launcher the device actually uses.
     *
     * Only the RESOLVED home activity counts -- the one the HOME intent actually lands on --
     * not every package that publishes a HOME filter.
     *
     * AOSP Settings ships `com.android.settings/.FallbackHome`: a HOME activity the system
     * uses when the user's chosen home app cannot read the credential-encrypted storage.
     * It is a HOME filter, so it came back from a query for every HOME activity, and the
     * package rule then dropped EVERY Settings task from the running-app rail: the app ran,
     * its window was visible, and it had no icon in the taskbar. The launcher is the only
     * home app the rule is about, and the launcher is the package HOME resolves to.
     *
     * Read off the resolved home activity, so it follows the device's own launcher instead
     * of naming one. Cached, because the predicate runs for every task on every poll tick --
     * a binder round trip to the package manager, several times a second, for an answer that
     * cannot change between package events.
     *
     * `resolveActivity` with MATCH_DEFAULT_ONLY, not `queryIntentActivities`: the first
     * answers "which activity does HOME land on", the second answers "who publishes a HOME
     * filter" -- a different and much larger set.
     */
    private fun homeTarget(context: Context): HomeTarget? {
        homeResolution?.let { return it.target }
        val target =
            try {
                context.packageManager
                    .resolveActivity(
                        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                        PackageManager.MATCH_DEFAULT_ONLY,
                    )
                    ?.activityInfo
                    ?.let { info ->
                        HomeTarget(
                            packageName = info.packageName,
                            // `activityInfo.name` is the fully-qualified class name, which is
                            // the same form `RunningTaskInfo.topActivity.className` uses.
                            component = ComponentName(info.packageName, info.name),
                        )
                    }
            } catch (e: RuntimeException) {
                null
            }
        homeResolution = HomeResolution(target)
        return target
    }

    /**
     * Whether [componentName] is the resolved home component -- the launcher's own activity,
     * the one the HOME intent lands on.
     */
    @VisibleForTesting
    fun isLauncherComponent(context: Context, componentName: ComponentName?): Boolean {
        if (componentName == null) return false
        return homeTarget(context)?.component == componentName
    }

    /**
     * Whether [packageName] is the resolved home package -- the package the HOME intent lands
     * in, which is the launcher.
     */
    private fun isHomePackage(context: Context, packageName: String): Boolean =
        homeTarget(context)?.packageName == packageName

    /** Drop the cached home resolution; the next lookup re-resolves it. */
    fun invalidateHomeComponents() {
        homeResolution = null
    }
}
