package com.aopc.systemui

/**
 * The key the drawer's grid gives an app.
 *
 * A LazyVerticalGrid throws IllegalStateException ("Key ... was already used") when two
 * items carry the same key, and that crash kills SystemUI: the taskbar, the drawer and the
 * window caption go with it, and every later drawer open repeats it.
 *
 * The component name identifies an app exactly, so it is the key when there is one.
 * Without it the key carries the PACKAGE name with the label: a label alone is not unique
 * -- two apps can share one -- but a package name is unique per installed app, so the
 * fallback cannot collide.
 *
 * Pure on purpose, with no Android imports: the rule is checked offline, without a device
 * and without a build, by tools/check-aopc-rules.sh.
 */
object AppGridKey {
    fun of(componentName: String?, packageName: String, label: String): String =
        componentName?.takeIf { it.isNotBlank() } ?: packageName + "#" + label
}
