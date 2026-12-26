package com.aopc.keymapper

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets

/**
 * The auto-add: a game that is launched and has no layout of its own gets one.
 *
 * <p>This file is deliberately free of {@code Context} and of the framework, like
 * {@code GamePalette}: the part that writes the layout has to be testable on a host JVM, and
 * a {@code Context} is the one thing a host JVM does not have.
 */

/**
 * Writes [content] to [target], unless the target is already there.
 *
 * <p>Written through a temporary file and renamed into place, the way the editor's own save
 * does: a half-written layout is a layout the engine cannot parse, and the player's work is
 * gone.
 *
 * <p>The file that is already there is never written over. A layout the player made, or one
 * the catalogue's own entry put there, is the game's own — the auto-add has nothing to add
 * to it, and overwriting it would throw the player's work away.
 *
 * @return true when it wrote one.
 */
internal fun writeLayoutIfUnmapped(target: File, content: String): Boolean {
    if (target.isFile) {
        return false
    }
    val dir = target.parentFile
    if (dir != null && !dir.exists() && !dir.mkdirs()) {
        return false
    }
    val tmp = File(target.path + ".tmp")
    try {
        FileOutputStream(tmp).use { out ->
            out.write(content.toByteArray(StandardCharsets.UTF_8))
            out.fd.sync()
        }
    } catch (e: IOException) {
        tmp.delete()
        return false
    }
    if (!tmp.renameTo(target)) {
        tmp.delete()
        return false
    }
    return true
}
