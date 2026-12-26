package com.aopc.keymapper

import android.content.pm.ApplicationInfo

/*
 * Copyright (C) 2026 The Android-Portable Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

/**
 * The apps the mapper offers, and the ones it does not.
 *
 * <p>The list is a list of **games**, and the port is a phone's worth of software with two
 * games on it. Everything else that answers the launcher -- the settings app, the
 * calculator, the keyboard the player is typing with -- is not a game, and offering it
 * puts a row of tiles between the player and the game they came for.
 *
 * <p>The **Play Store** is the one exception, and it is here because of what it decides:
 * it is the app that says what a device can install, and it says that from the ABI list
 * it is told. The port claims x86_64, so the store offers x86_64 builds, and an
 * arm64-only game is "not compatible with your device". The store's own page here is
 * where the player turns the identity on for it, and the identity is the port's answer
 * to the question the store asks.
 *
 * <p>It breaks both rules below (it came with the port, and it is Google's), and both of
 * them are about the PLAYER's games. The store is not the player's game: it is the app
 * that brings them.
 *
 * <p>Three kinds of app are left out.
 *
 * <ul>
 *   <li>**The ones that came with the port.** The flag that says so is the system's own, and
 *       it is the only reliable answer to "did the user put this here". An app that was
 *       *updated* after it came with the port carries the flag as well, so it goes too.</li>
 *   <li>**The Google apps.** The Google services are Google's, not the player's, and they
 *       have no business being one of the player's games. The test is the package name:
 *       Google's own packages all carry the `com.google.` prefix, and the store, the
 *       browser and the search box are the three that do not.</li>
 *   <li>**The port's own.** The mapper, the widgets and the shell are the port, not the
 *       player's games.</li>
 * </ul>
 *
 * <p>The rule lives here and not in the activity that draws the list, because a rule that
 * lives in a composition is a rule nobody can check: this port has no Compose UI test
 * harness, so the list's own rule is plain Kotlin and the activity asks this.
 */
internal object GameList {

    /**
     * Whether the mapper offers an app.
     *
     * @param pkg the app's package.
     * @param flags the app's [ApplicationInfo.flags].
     */
    fun offers(pkg: String, flags: Int): Boolean {
        // The store is offered whatever the rules below say, and it is the only app
        // that is: see ALWAYS_OFFERED.
        if (pkg in ALWAYS_OFFERED) {
            return true
        }
        if (isSystem(flags)) {
            return false
        }
        if (isGoogle(pkg)) {
            return false
        }
        return !isOurs(pkg)
    }

    /**
     * Whether the app came with the port rather than with the player.
     *
     * <p>An app that was updated after it came with the port carries **both** flags: the
     * system one and the updated-system one. The old rule kept the updated ones, on the
     * grounds that an updated app is one the player has engaged with -- but an updated app
     * is still one that came with the port, and the port's own list is the thing this rule
     * is for.
     */
    fun isSystem(flags: Int): Boolean {
        return (flags and ApplicationInfo.FLAG_SYSTEM) != 0
    }

    /**
     * Whether the app is one of Google's.
     *
     * <p>Everything under `com.google.` is Google's: the services framework, the YouTube
     * app, the drive, the photos. The store, the browser and the search box are Google's
     * and do not carry the prefix, so they are named.
     *
     * <p>The store is Google's and it is offered anyway: being Google's is not why it is
     * left out of the list. That is what ALWAYS_OFFERED is for.
     */
    fun isGoogle(pkg: String): Boolean {
        if (pkg.startsWith(GOOGLE_PREFIX)) {
            return true
        }
        return pkg in NAMED_GOOGLE
    }

    /** Whether the app is one of the port's own. */
    fun isOurs(pkg: String): Boolean {
        return pkg.startsWith(OURS_PREFIX)
    }

    /** Google's own packages all carry this prefix. */
    private const val GOOGLE_PREFIX = "com.google."

    /** The port's own packages all carry this prefix. */
    private const val OURS_PREFIX = "com.aopc."

    /** Google's packages that do not carry the prefix. */
    private val NAMED_GOOGLE = setOf(
        // The store the games come from.
        "com.android.vending",
        // The browser, and the search box that comes with it.
        "com.android.chrome",
        "com.android.googlequicksearchbox",
    )

    /**
     * The apps that are offered whatever the rules above say.
     *
     * <p>The **Play Store**, and only it: it is the app that decides what a device can
     * install, and it decides that from the ABI list it is told. The port claims x86_64,
     * so the store offers x86_64 builds, and an arm64-only game is "not compatible with
     * your device".
     *
     * <p>It needs the exception twice over. It came with the port as a privileged app
     * and was updated with the Play-signed build, so it carries the flag that says "this
     * came with the port" -- and it is Google's own. Neither of those is a reason to
     * hide it here: its own page is where the player turns the identity on for it, and
     * the identity is the port's answer to the question the store asks.
     */
    private val ALWAYS_OFFERED = setOf("com.android.vending")
}
