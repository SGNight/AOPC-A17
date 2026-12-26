package com.aopc.keymapper

/**
 * The driver's own conf: the per-package file that carries the GPU's three strings.
 *
 * <p>The driver takes the vendor, the renderer and the tail of the version from a
 * per-package conf, and the daemon copies the person's own directory into the one
 * the driver reads.  So the identity's GPU half is written there, for every package
 * that carries the identity -- and the game's own process reads it at its next start.
 *
 * <p>The version's NUMBER is not written: it is the driver's own, and forcing it is
 * what breaks the games that draw their own shaders.
 *
 * <p>It is plain Kotlin with no Android in it, so the harness carries it and the host
 * suite can check it without a device.  The rule it holds is the one that keeps the
 * table and the driver's own conf from disagreeing: the identity's three strings
 * replace the ones that are there, and every other option -- the player's own tuning
 * -- stays.
 */
internal object IdentityDric {

    /** The option that carries the vendor. */
    const val VENDOR = "force_gl_vendor"

    /** The option that carries the renderer. */
    const val RENDERER = "force_gl_renderer"

    /** The option that carries the tail of the version. */
    const val VERSION_SUFFIX = "force_gl_version_suffix"

    /** The three options the identity owns: the rest of the file is the player's. */
    private val OWNED = listOf(VENDOR, RENDERER, VERSION_SUFFIX)

    /**
     * One package's conf: the options that are the player's, and the identity's three.
     *
     * <p>The player's own options stay -- the GL version and the extension list are
     * the port's own tuning -- and the identity's three replace the ones that are
     * there.  That is what makes a revert whole: the port's own three go back into
     * the same file, and the game reads one conf either way.
     *
     * @param pkg the package the conf is for.
     * @param vendor the identity's vendor.
     * @param renderer the identity's renderer.
     * @param suffix the tail of the version; an empty one is not written at all.
     * @param existing the conf that is there now, or null when there is none.
     * @return the conf's text.
     */
    fun build(
        pkg: String,
        vendor: String,
        renderer: String,
        suffix: String,
        existing: String?,
    ): String {
        val out = StringBuilder()
        out.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        out.append("<driconf>\n  <device>\n")
        out.append("    <application name=\"").append(pkg)
            .append("\" executable=\"").append(pkg).append("\">\n")
        if (existing != null) {
            for (raw in existing.split('\n')) {
                val line = raw.trim()
                if (line.startsWith("<option") && !isOwned(line)) {
                    out.append("      ").append(line).append('\n')
                }
            }
        }
        out.append("      <option name=\"").append(VENDOR).append("\" value=\"")
            .append(escapeXml(vendor)).append("\" />\n")
        out.append("      <option name=\"").append(RENDERER).append("\" value=\"")
            .append(escapeXml(renderer)).append("\" />\n")
        if (suffix.isNotEmpty()) {
            out.append("      <option name=\"").append(VERSION_SUFFIX).append("\" value=\"")
                .append(escapeXml(suffix)).append("\" />\n")
        }
        out.append("    </application>\n  </device>\n</driconf>\n")
        return out.toString()
    }

    /** Whether an option line is one of the three the identity owns. */
    private fun isOwned(line: String): Boolean {
        for (name in OWNED) {
            if (line.contains(name)) {
                return true
            }
        }
        return false
    }

    /** The XML's own rules: an ampersand and a quote are not plain text. */
    fun escapeXml(value: String): String {
        return value.replace("&", "&amp;").replace("<", "&lt;")
            .replace(">", "&gt;").replace("\"", "&quot;")
    }
}
