package com.aopc.keymapper

/**
 * The port's identity: the packages that carry it, and the identity itself.
 *
 * <p>The identity is two flat files, and they have two owners.
 *
 * <ul>
 *   <li>{@link #FILE} is the PLAYER's half: the packages that carry the identity, one
 *       package name per line. This app writes it, because the player turns the
 *       identity on and off for a game from that game's own page here.</li>
 *   <li>{@link #PROPS_FILE} is the PORT's half: the property table that an armed
 *       process answers from. It is read here and never written.</li>
 * </ul>
 *
 * <p>The split is what makes this app safe to write: it never carries the port's
 * property table in its hands, so it cannot lose it, and a writer that rewrites the
 * port's half cannot take the player's list away.
 *
 * <p>The framework reads the list at every fork, so the choice is in force at the next
 * launch of the game and not at the next reboot of the device: the identity is
 * delivered where the process is created, and a process that already exists cannot be
 * given one after the fact.
 *
 * <p>The list holds package names and nothing else. The framework keys on the name
 * the fork carries -- the package, plus ":remote" for a secondary process -- so a uid
 * has nothing to do here, and a game is named by its package.
 *
 * <p>There is one table of properties now: the port's. A game that needs a different
 * answer from the rest has nowhere to put it, because the framework reads one table
 * at every fork.
 *
 * <p>This class holds no Context and reaches no framework: it is the document and the
 * rules about it, so the host runner can check them without a device.
 */
internal class Identity private constructor(
    /** The packages that carry the identity, in the file's order. */
    private val mPackages: List<String>,

    /** The port's property table, read only. A null value is an absent property. */
    private val mProps: Map<String, String?>,
) {

    companion object {

        /**
         * The list this app owns and writes.
         *
         * <p>It is under /data/aopc/identity because that is the one place on the
         * device that the app may write through the control daemon, the framework may
         * read, and the player's own file manager may not.
         */
        const val FILE = "/data/aopc/identity/identity.apps"

        /**
         * The port's half: the property table.
         *
         * <p>It is READ, never written, by this app: the port's own writer owns it.
         */
        const val PROPS_FILE = "/data/aopc/identity/identity.env"

        /** The biggest document the app will read or write. */
        const val MAX_BYTES = 1_048_576

        /** The line every list starts with, so that the file says what it is. */
        const val HEADER = "# the packages that carry the identity"

        /** The property that names the model the games are told they are. */
        private const val PROP_MODEL = "ro.product.model"

        /** The property that names the brand. */
        private const val PROP_BRAND = "ro.product.brand"

        /**
         * Parses the list of packages.
         *
         * <p>The format is one package name per line. A line that starts with '#' is a
         * comment and a blank line is nothing; every other line must be a package
         * name, and a document that carries anything else is not a list and is
         * refused.
         *
         * @param text the list's text.
         * @param propsText the port's half, if the app has it: it is only used for the
         *   identity line, and a missing one is not an error.
         * @return the identity, or null when the text is not a list this app can use.
         */
        internal fun parse(text: String, propsText: String? = null): Identity? {
            val packages = ArrayList<String>()
            for (raw in text.split('\n')) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith('#')) {
                    continue
                }
                if (!isPackageName(line)) {
                    return null
                }
                if (!packages.contains(line)) {
                    packages.add(line)
                }
            }
            return Identity(packages, IdentityProfile.readTable(propsText ?: ""))
        }

        /**
         * A package name is a package name: letters, digits, dots and underscores.
         *
         * <p>It is the port's own rule -- the name goes into an exec argument there --
         * and it is Android's: a package name is nothing else.
         */
        internal fun isPackageName(name: String): Boolean {
            if (name.isEmpty()) {
                return false
            }
            for (c in name) {
                val digit = c in '0'..'9'
                val lower = c in 'a'..'z'
                val upper = c in 'A'..'Z'
                if (!digit && !lower && !upper && c != '.' && c != '_') {
                    return false
                }
            }
            return true
        }
    }

    /**
     * Whether the game carries the identity.
     *
     * <p>A game that is not on the list carries none of it: an app the list does not
     * name gets no hook and no changed behaviour of any kind.
     */
    internal fun enabled(pkg: String): Boolean {
        return mPackages.contains(pkg)
    }

    /**
     * The packages on the list, in the file's order.
     *
     * <p>The home page needs the whole list and not only one entry: it marks every app
     * that carries the identity, and the mark is the list itself.
     */
    internal fun packages(): List<String> {
        return ArrayList(mPackages)
    }

    /**
     * The list with the game's entry set.
     *
     * <p>The list is copied first. The caller holds the one it read, and a page that
     * shows the state of the file must not show a state the file does not have -- and
     * a write that failed must not have changed what the page says.
     *
     * <p>The other entries survive: the list is the port's own, and a switch that
     * dropped the other games would take their identity away with it.
     */
    internal fun withEnabled(pkg: String, enabled: Boolean): Identity {
        val packages = ArrayList(mPackages)
        if (enabled) {
            if (!packages.contains(pkg)) {
                packages.add(pkg)
            }
        } else {
            packages.remove(pkg)
        }
        return Identity(packages, mProps)
    }

    /** The list as the file's text. */
    internal fun text(): String {
        val out = StringBuilder()
        out.append(HEADER).append('\n')
        for (pkg in mPackages) {
            out.append(pkg).append('\n')
        }
        return out.toString()
    }

    /**
     * The identity the games are told, in one line.
     *
     * <p>It is read from the port's half, so the page cannot promise an identity the
     * table does not carry. An empty string means the table says nothing about the
     * identity at all.
     */
    internal fun identity(): String {
        val brand = mProps[PROP_BRAND] ?: ""
        val model = mProps[PROP_MODEL] ?: ""
        if (brand.isNotEmpty() && model.isNotEmpty()) {
            return "$brand $model"
        }
        return model
    }
}
