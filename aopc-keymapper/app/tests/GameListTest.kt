package com.aopc.keymapper

import android.content.pm.ApplicationInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The apps the mapper offers: the ones that came with the port, the Google apps and the
 * port's own are not on the list.
 */
class GameListTest {

    /** An app the player put on the port. */
    private val userApp = 0

    /** An app that came with the port. */
    private val systemApp = ApplicationInfo.FLAG_SYSTEM

    /** An app that came with the port and was updated after it did. */
    private val updatedSystemApp =
        ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP

    /** A game the player installed is offered. */
    @Test
    fun aGameThePlayerInstalledIsOffered() {
        assertTrue(GameList.offers("com.gamedevltd.modernstrike", userApp))
        assertTrue(GameList.offers("com.rovio.baba", userApp))
        assertTrue(GameList.offers("is.xyz.mpv", userApp))
    }

    /** An app that came with the port is not a game the player put there. */
    @Test
    fun anAppThatCameWithThePortIsNotOffered() {
        assertFalse(GameList.offers("com.android.settings", systemApp))
        assertFalse(GameList.offers("com.android.chrome", systemApp))
    }

    /**
     * An app that was updated after it came with the port is still one that came with it.
     *
     * <p>It carries **both** flags, and the old rule kept it because it read the two flags
     * as if they were exclusive.
     */
    @Test
    fun anUpdatedSystemAppIsNotOffered() {
        assertFalse(GameList.offers("com.gamedevltd.modernstrike", updatedSystemApp))
        assertTrue(GameList.isSystem(updatedSystemApp))
    }

    /**
     * The Play Store IS offered: it is the app that decides what a device can install,
     * and its page here is where the identity is turned on for it.
     *
     * <p>It is offered whatever its flags say. It came with the port as a privileged app
     * and was updated with the Play-signed build, so it carries the flag that says "this
     * came with the port" -- and it is Google's own, and it does not carry the
     * `com.google.` prefix. The port claims x86_64, so the store offers x86_64 builds
     * and an arm64-only game is "not compatible with your device".
     */
    @Test
    fun thePlayStoreIsOffered() {
        assertTrue(GameList.offers("com.android.vending", userApp))
        assertTrue(GameList.offers("com.android.vending", systemApp))
        assertTrue(GameList.offers("com.android.vending", updatedSystemApp))
        // It is Google's own, and it is offered anyway.
        assertTrue(GameList.isGoogle("com.android.vending"))
    }

    /** The Google services and the Google apps are Google's. */
    @Test
    fun theGoogleAppsAreNotOffered() {
        assertFalse(GameList.offers("com.google.android.gms", userApp))
        assertFalse(GameList.offers("com.google.android.gsf", userApp))
        assertFalse(GameList.offers("com.google.android.youtube", userApp))
        assertFalse(GameList.offers("com.google.android.apps.photos", userApp))
        assertFalse(GameList.offers("com.android.chrome", userApp))
        assertFalse(GameList.offers("com.android.googlequicksearchbox", userApp))
    }

    /** The port's own apps are the port, not the player's games. */
    @Test
    fun thePortsOwnAppsAreNotOffered() {
        assertFalse(GameList.offers("com.aopc.keymapper", userApp))
        assertFalse(GameList.offers("com.aopc.keymapper.tests", userApp))
        assertFalse(GameList.offers("com.aopc.widgets", userApp))
        assertFalse(GameList.offers("com.aopc.launcher.overlay", userApp))
    }

    /**
     * A game that is not Google's and not the port's is offered, whatever it is called.
     *
     * <p>The rule is on the package, not on the name: a game with a "google" in its name and
     * a package of its own is still a game.
     */
    @Test
    fun aGameWithGoogleInItsNameIsStillOffered() {
        assertTrue(GameList.offers("com.example.googleman", userApp))
        assertTrue(GameList.offers("com.gog.game", userApp))
    }
}
