package com.aopc.keymapper

/*
 * A device's own facts, and the identity table they are rendered into.
 *
 * A profile is the port's own table with one device's values in it -- the same
 * flat file the port's reader parses, with a header of "#" comments it skips.
 * So the facts here are the device's names and the build layer, and the table
 * is the port's table with those names moved.
 *
 * The builder here is the SAME rule as the Python generator
 * (aopc-keymapper/tools/make-identity-profile.py) and as the offline validator
 * (aopc-keymapper/tools/check-identities.py): one rule in three languages, and
 * the host suite checks this one against the profile that is checked in, so
 * the two cannot drift apart without a test failing.
 *
 * This class holds no Context and reaches no framework: it is the document and
 * the rules about it, so the host runner can check them without a device.
 */

import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** A device's own facts: the names the page edits, and the build layer. */
internal data class IdentityFacts(
    val brand: String = "",
    val manufacturer: String = "",
    val model: String = "",
    val device: String = "",
    val product: String = "",
    val board: String = "",
    val platform: String = "",
    val hardware: String = "",
    val socManufacturer: String = "",
    val socModel: String = "",
    /**
     * The SoC's name in the two names a phone carries it in
     * (ro.chipname and ro.hardware.chipname): "SM8550".
     */
    val chipName: String = "",
    /** The GPU's name: the value a phone carries in ro.hardware.egl (adreno, mali). */
    val gpu: String = "",
    /** The GPU's own model ("Adreno 730"): a phone carries it in no property. */
    val gpuModel: String = "",
    /** The OpenGL vendor the app is told ("Qualcomm"): the GPU's own name. */
    val glVendor: String = "",
    /** The OpenGL renderer the app is told ("Adreno (TM) 730"): the GPU's own name. */
    val glRenderer: String = "",
    /** The tail of the GL version ("V@0610.0 (GIT@5e2a3c1)"): the driver's own. */
    val glVersionSuffix: String = "",
    val displaySeries: String = "",
    val android: String = "",
    val sdk: String = "",
    val buildId: String = "",
    val incremental: String = "",
    val buildHost: String = "",
    val securityPatch: String = "",
    val characteristics: String = "",
    val buildDate: String = "",
    val buildDateUtc: String = "",
    /** Whether the device's own release was an official one. */
    val officialRelease: Boolean = false,
)

/** One row of the page: the name, the property it is, and whether it moves. */
internal data class IdentityRow(
    val label: String,
    val property: String,
    val value: String,
    val editable: Boolean,
)

/** A device the new identity picks from. */
internal class DeviceEntry(
    val name: String,
    val title: String,
    val facts: IdentityFacts,
)

internal class IdentityProfile private constructor(
    val name: String,
    val title: String,
    val source: String,
    val needs: String,
    val facts: IdentityFacts,
) {

    companion object {
        /**
         * The port's own platform.
         *
         * A profile cannot claim another Android: Build.VERSION.SDK_INT and
         * Build.VERSION.RELEASE are the framework's own, and the table cannot
         * write them (frameworks/base patch 0025 says so in its own comment).
         * So the version names of every profile are the port's.
         */
        const val PLATFORM_RELEASE = "17"
        const val PLATFORM_SDK = "37"

        /** The property system's own limit on a value (bionic's system_properties.h). */
        const val VALUE_MAX = 92

        /** The reader's own limit on a table (system/core/init/property_service.cpp). */
        const val TABLE_MAX = 262144

        /** The prefix a property that must NOT exist carries. */
        private const val ABSENT = "absent."

        /** The source of a profile that was captured off a phone. */
        const val SOURCE_CAPTURED = "captured off a phone"

        /** The source of a profile that was made here, out of the catalogue. */
        const val SOURCE_NEW = "a new identity, made on the port"

        /**
         * The source of the port's own identity: the default the page lists first.
         *
         * <p>It is not a file in the app's own directory -- it is the port's own
         * table, read through the daemon -- and it is the one the revert puts back.
         */
        const val SOURCE_DEFAULT = "the port's own identity"

        /** The name of the default: the port's own identity. */
        const val DEFAULT_NAME = "samsung-sm-x910"

        /** The build type and the tags every profile claims. */
        private const val BUILD_TYPE = "user"
        private const val BUILD_TAGS = "release-keys"

        /** The names a profile must never carry, whatever the device is. */
        private val FORBIDDEN = listOf(
            // The platform's codename list is the platform's: an image that claims to
            // be a release platform does not boot with its own APEXes.
            "ro.build.version.all_codenames",
            // The device's language is the owner's to choose.
            "ro.product.locale",
        )

        /**
         * The partitions that carry their own build layer.
         *
         * A phone builds one fingerprint and copies it into every partition, and
         * the port's own table does the same, so a profile does too.
         */
        private val PARTITIONS = listOf(
            "", "odm.", "product.", "system.", "system_ext.", "vendor.", "vendor_dlkm.",
        )

        /**
         * The names a profile is allowed to change.
         *
         * Everything else in the port's own table is the port's: the carrier, the crypto
         * state, the ABI list, the ART variants, the platform's own extensions, and
         * every "absent." entry.  This is the same set the Python generator and the
         * offline validator use, and the three of them have to agree.
         */
        internal val DEVICE_NAMES: Set<String> = setOf(
            "ro.product.model",
            "ro.product.name",
            "ro.product.device",
            "ro.product.brand",
            "ro.product.manufacturer",
            "ro.product.board",
            "ro.product.odm.device",
            "ro.product.odm.name",
            "ro.product.product.device",
            "ro.product.product.name",
            "ro.product.system.brand",
            "ro.product.system.device",
            "ro.product.system.manufacturer",
            "ro.product.system.model",
            "ro.product.system.name",
            "ro.product.system_ext.device",
            "ro.product.system_ext.name",
            "ro.product.vendor.device",
            "ro.product.vendor.name",
            "ro.product.vendor_dlkm.device",
            "ro.product.vendor_dlkm.name",
            "ro.hardware",
            "ro.boot.hardware",
            "ro.hardware.egl",
            "ro.hardware.vulkan",
            "ro.board.platform",
            "ro.soc.manufacturer",
            "ro.soc.model",
            "ro.display.series",
            "ro.build.characteristics",
            "ro.build.id",
            "ro.build.version.release",
            "ro.build.version.sdk",
            "ro.build.version.release_or_codename",
            "ro.build.version.release_or_preview_display",
            "ro.build.version.security_patch",
            // The incremental is a property of its own, and a device's table has
            // to carry the DEVICE's: a table that leaves the port's own here
            // answers the game with the port's build number.
            "ro.build.version.incremental",
            "ro.build.date",
            "ro.build.date.utc",
            "ro.build.fingerprint",
            "ro.build.description",
            "ro.build.display.id",
            "ro.build.flavor",
            "ro.build.host",
            "ro.build.product",
            "ro.build.tags",
            "ro.build.type",
            "ro.build.official.release",
            "ro.vendor.build.security_patch",
            "ro.odm.build.fingerprint",
            "ro.odm.build.date",
            "ro.odm.build.date.utc",
            "ro.odm.build.version.incremental",
            "ro.product.build.fingerprint",
            "ro.product.build.date",
            "ro.product.build.date.utc",
            "ro.product.build.version.incremental",
            "ro.system.build.fingerprint",
            "ro.system.build.date",
            "ro.system.build.date.utc",
            "ro.system.build.version.incremental",
            "ro.system_ext.build.fingerprint",
            "ro.system_ext.build.date",
            "ro.system_ext.build.date.utc",
            "ro.system_ext.build.version.incremental",
            "ro.vendor.build.fingerprint",
            "ro.vendor.build.date",
            "ro.vendor.build.date.utc",
            "ro.vendor.build.version.incremental",
            "ro.vendor_dlkm.build.fingerprint",
            "ro.vendor_dlkm.build.date",
            "ro.vendor_dlkm.build.date.utc",
            "ro.vendor_dlkm.build.version.incremental",
        )

        /**
         * A profile out of a document.
         *
         * The header carries the name, the title, the source and what the profile
         * needs beside it; the body is the flat table the port's reader parses.  A
         * document that does not parse is refused, and so is one whose name could
         * not be a file name.
         */
        internal fun parse(text: String): IdentityProfile? {
            if (text.length > TABLE_MAX) {
                return null
            }
            val header = HashMap<String, String>()
            val table = LinkedHashMap<String, String?>()
            for (raw in text.split('\n')) {
                val line = raw.trim()
                if (line.isEmpty()) {
                    continue
                }
                if (line.startsWith("#")) {
                    val body = line.substring(1).trim()
                    val colon = body.indexOf(':')
                    if (colon > 0) {
                        header[body.substring(0, colon).trim()] =
                            body.substring(colon + 1).trim()
                    }
                    continue
                }
                if (line.startsWith(ABSENT)) {
                    val name = line.substring(ABSENT.length)
                    if (name.isEmpty() || table.containsKey(name)) {
                        return null
                    }
                    table[name] = null
                    continue
                }
                val equals = line.indexOf('=')
                if (equals <= 0) {
                    return null
                }
                val name = line.substring(0, equals)
                if (table.containsKey(name)) {
                    return null
                }
                table[name] = line.substring(equals + 1)
            }
            if (table.isEmpty()) {
                return null
            }
            val name = header["name"] ?: return null
            if (!safeName(name)) {
                return null
            }
            val facts = IdentityFacts(
                brand = table["ro.product.brand"] ?: "",
                manufacturer = table["ro.product.manufacturer"] ?: "",
                model = table["ro.product.model"] ?: "",
                device = table["ro.product.device"] ?: "",
                product = table["ro.product.name"] ?: "",
                board = table["ro.product.board"] ?: "",
                platform = table["ro.board.platform"] ?: "",
                hardware = table["ro.hardware"] ?: "",
                gpu = table["ro.hardware.egl"] ?: table["ro.hardware.vulkan"] ?: "",
                gpuModel = header["gpu"] ?: "",
                glVendor = header["gl vendor"] ?: "",
                glRenderer = header["gl renderer"] ?: "",
                glVersionSuffix = header["gl version suffix"] ?: "",
                socManufacturer = table["ro.soc.manufacturer"] ?: "",
                socModel = table["ro.soc.model"] ?: "",
                chipName = table["ro.chipname"] ?: "",
                displaySeries = table["ro.display.series"] ?: "",
                android = table["ro.build.version.release"] ?: "",
                sdk = table["ro.build.version.sdk"] ?: "",
                buildId = table["ro.build.id"] ?: "",
                incremental = incrementalOf(table["ro.build.fingerprint"] ?: ""),
                buildHost = table["ro.build.host"] ?: "",
                securityPatch = table["ro.build.version.security_patch"] ?: "",
                characteristics = table["ro.build.characteristics"] ?: "",
                buildDate = table["ro.build.date"] ?: "",
                buildDateUtc = table["ro.build.date.utc"] ?: "",
                officialRelease = table["ro.build.official.release"] == "true",
            )
            return IdentityProfile(
                name,
                header["title"] ?: name,
                header["source"] ?: "",
                header["needs"] ?: "none",
                facts,
            )
        }

        /**
         * The app's own import check.
         *
         * It is the offline validator's rules: the table parses, every value is one
         * the property layer can hold, the port's own hygiene is whole, nothing but
         * the device's names moved, the version is the port's own platform, and
         * nothing leaks.  The reasons come back, so the page can say why a file was
         * refused instead of just refusing it.
         */
        internal fun validate(text: String, base: String): List<String> {
            val problems = ArrayList<String>()
            if (text.length > TABLE_MAX) {
                problems.add("the table is " + text.length + " bytes and the reader takes " + TABLE_MAX)
            }
            val table = LinkedHashMap<String, String?>()
            var number = 0
            for (raw in text.split('\n')) {
                number++
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) {
                    continue
                }
                if (line.startsWith(ABSENT)) {
                    val name = line.substring(ABSENT.length)
                    if (name.isEmpty()) {
                        problems.add("line $number: absent. with no name")
                        continue
                    }
                    if (table.containsKey(name)) {
                        problems.add("line $number: $name is there twice")
                        continue
                    }
                    table[name] = null
                    continue
                }
                val equals = line.indexOf('=')
                if (equals <= 0) {
                    problems.add("line $number: $line is not a property")
                    continue
                }
                val name = line.substring(0, equals)
                val value = line.substring(equals + 1)
                if (table.containsKey(name)) {
                    problems.add("line $number: $name is there twice")
                    continue
                }
                if (value.length >= VALUE_MAX) {
                    problems.add(
                        "line $number: $name is " + value.length +
                            " bytes long and the property layer cuts at " + VALUE_MAX,
                    )
                }
                if (value.isEmpty()) {
                    // An empty value is not a name.  The table keeps the port's
                    // own value for one, so the page would show a name that is not
                    // the name that gets installed.
                    problems.add("line $number: $name is empty")
                }
                table[name] = value
            }
            if (table.isEmpty()) {
                problems.add("the table carries nothing")
            }

            val baseTable = readTable(base)

            // The port's own hygiene, exactly.  These entries are what hide the x86
            // tells, the port's own services and the adb bookkeeping from an armed
            // app, and a profile that dropped one would hand a game a better view of
            // the port than the port's own table gives it.
            val baseAbsent = baseTable.filterValues { it == null }.keys
            val tableAbsent = table.filterValues { it == null }.keys
            for (missing in baseAbsent - tableAbsent) {
                problems.add(
                    "$missing is not declared absent: the port's own table hides it " +
                        "and a profile must hide it too",
                )
            }
            for (extra in tableAbsent - baseAbsent) {
                problems.add(
                    "$extra is declared absent and the port's own table does not: " +
                        "a profile does not change the hygiene",
                )
            }

            // Nothing but the device's own names moves.
            for (name in table.keys) {
                if (name in DEVICE_NAMES) {
                    continue
                }
                if (!baseTable.containsKey(name)) {
                    problems.add("$name is in the profile and not in the port's own table")
                }
            }
            for (name in baseTable.keys) {
                if (name in DEVICE_NAMES) {
                    continue
                }
                if (!table.containsKey(name)) {
                    problems.add("$name is in the port's own table and not in the profile")
                } else if (baseTable[name] != table[name]) {
                    problems.add("$name changed and it is the port's own")
                }
            }

            // The platform's own version.
            val release = table["ro.build.version.release"]
            if (release != PLATFORM_RELEASE) {
                problems.add(
                    "the profile claims Android " + (release ?: "nothing") +
                        " and the port's platform is " + PLATFORM_RELEASE +
                        ": Build.VERSION.RELEASE is the framework's own and the " +
                        "table cannot write it",
                )
            }
            val sdk = table["ro.build.version.sdk"]
            if (sdk != PLATFORM_SDK) {
                problems.add(
                    "the profile claims sdk " + (sdk ?: "nothing") +
                        " and the port's platform is " + PLATFORM_SDK,
                )
            }

            // Nothing leaks.
            for (name in FORBIDDEN) {
                if (table.containsKey(name)) {
                    problems.add(name + " is in the profile and it must not be")
                }
            }

            // The brand is the vendor's own spelling: samsung is lower case,
            // OnePlus and Xiaomi are not, and the fingerprint carries it as it is.
            val brand = table["ro.product.brand"] ?: ""
            if (brand.isEmpty()) {
                problems.add("the brand is empty and a fingerprint needs one")
            } else if (brand.contains("/")) {
                problems.add("the brand is $brand and a fingerprint's brand is one name")
            }
            return problems
        }

        /** The one way to make a profile out of facts. */
        internal fun fromFacts(
            name: String,
            title: String,
            source: String,
            needs: String,
            facts: IdentityFacts,
        ): IdentityProfile = IdentityProfile(name, title, source, needs, facts)

        /**
         * The port's own table, as an identity: the default the page lists first.
         *
         * <p>The port's own table is the identity the port claims right now, so it
         * is the default: the revert puts it back, and the page shows it first.  It
         * is read from the daemon and never written here.
         *
         * <p>The build id is the one its own display id names: the port's table does
         * not carry the build id -- the port's table and the image's build id are the
         * same string today -- and the fingerprint cannot be derived without it.
         */
        internal fun fromTable(
            name: String,
            title: String,
            source: String,
            table: String,
            gpuModel: String = "",
            glVendor: String = "",
            glRenderer: String = "",
            glVersionSuffix: String = "",
        ): IdentityProfile? {
            val props = readTable(table)
            if (props.isEmpty()) {
                return null
            }
            val facts = IdentityFacts(
                brand = props["ro.product.brand"] ?: "",
                manufacturer = props["ro.product.manufacturer"] ?: "",
                model = props["ro.product.model"] ?: "",
                device = props["ro.product.device"] ?: "",
                product = props["ro.product.name"] ?: "",
                board = props["ro.product.board"] ?: "",
                platform = props["ro.board.platform"] ?: "",
                hardware = props["ro.hardware"] ?: "",
                gpu = props["ro.hardware.egl"] ?: props["ro.hardware.vulkan"] ?: "",
                gpuModel = gpuModel,
                glVendor = glVendor,
                glRenderer = glRenderer,
                glVersionSuffix = glVersionSuffix,
                socManufacturer = props["ro.soc.manufacturer"] ?: "",
                socModel = props["ro.soc.model"] ?: "",
                chipName = props["ro.chipname"] ?: "",
                displaySeries = props["ro.display.series"] ?: "",
                android = props["ro.build.version.release"] ?: PLATFORM_RELEASE,
                sdk = props["ro.build.version.sdk"] ?: PLATFORM_SDK,
                buildId = props["ro.build.id"] ?: props["ro.build.display.id"] ?: "",
                incremental = incrementalOf(props["ro.build.fingerprint"] ?: ""),
                buildHost = props["ro.build.host"] ?: "",
                securityPatch = props["ro.build.version.security_patch"] ?: "",
                characteristics = props["ro.build.characteristics"] ?: "",
                buildDate = props["ro.build.date"] ?: "",
                buildDateUtc = props["ro.build.date.utc"] ?: "",
                officialRelease = props["ro.build.official.release"] == "true",
            )
            return IdentityProfile(name, title, source, "none", facts)
        }

        /**
         * A brand new identity: the entry's own names, on a build layer that never
         * was on a shelf.
         *
         * The build id is new, the incremental is new, and the dates are the moment
         * passed in -- they have to agree with each other, because the validator
         * checks that they do.  The version stays the port's own.
         *
         * The profile needs a cpuinfo of its own when the device's SoC is not the
         * port's guest cpuinfo's SoC: the guest's cpuinfo is the port's own file and
         * it names one SoC.
         */
        internal fun fresh(
            entry: DeviceEntry,
            whenSeconds: Long,
            portHardware: String,
        ): IdentityProfile {
            val millis = whenSeconds * 1000L
            val buildId = "AP1A." + stamp(millis, "yyMMdd") + "." +
                String.format(Locale.US, "%03d", Math.floorMod(whenSeconds, 1000L))
            val incremental = freshIncremental(entry.name, whenSeconds, entry.facts.incremental)
            val needs = if (socMatches(entry.facts.socModel, portHardware)) "none" else "cpuinfo"
            val facts = entry.facts.copy(
                android = PLATFORM_RELEASE,
                sdk = PLATFORM_SDK,
                buildId = buildId,
                incremental = incremental,
                buildDate = stamp(millis, "EEE MMM dd HH:mm:ss 'UTC' yyyy"),
                buildDateUtc = whenSeconds.toString(),
            )
            return IdentityProfile(
                entry.name + "-" + incremental,
                entry.title,
                SOURCE_NEW,
                needs,
                facts,
            )
        }

        /**
         * A name that can be a file name.
         *
         * The name becomes a file name under the app's own directory and a file name
         * under the player's own storage, and the daemon refuses a path it cannot
         * write -- so the rule is here, in one place, and it is checked.
         */
        internal fun safeName(name: String): Boolean {
            if (name.isEmpty() || name.length > 64) {
                return false
            }
            for (character in name) {
                val allowed = character in 'a'..'z' || character in '0'..'9' || character == '-'
                if (!allowed) {
                    return false
                }
            }
            return true
        }

        /** The table, as a map: a null value is a property that must not exist. */
        internal fun readTable(text: String): Map<String, String?> {
            val out = LinkedHashMap<String, String?>()
            for (raw in text.split('\n')) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) {
                    continue
                }
                if (line.startsWith(ABSENT)) {
                    out[line.substring(ABSENT.length)] = null
                    continue
                }
                val equals = line.indexOf('=')
                if (equals <= 0) {
                    continue
                }
                out[line.substring(0, equals)] = line.substring(equals + 1)
            }
            return out
        }

        /** The incremental, which is not a property of its own: it is in the fingerprint. */
        private fun incrementalOf(fingerprint: String): String {
            val parts = fingerprint.split('/')
            if (parts.size < 5) {
                return ""
            }
            return parts[4].substringBefore(':')
        }

        /** A date, in the shape the validator reads it back. */
        private fun stamp(millis: Long, pattern: String): String {
            val formatter = SimpleDateFormat(pattern, Locale.US)
            formatter.timeZone = TimeZone.getTimeZone("UTC")
            return formatter.format(Date(millis))
        }

        /**
         * An incremental that never was on a shelf: ten hex characters, made out of
         * the name and the moment, and not the one the entry carries.
         */
        private fun freshIncremental(name: String, whenSeconds: Long, avoid: String): String {
            var salt = 0
            while (true) {
                val seed = "$name:$whenSeconds:$salt"
                val digest = MessageDigest.getInstance("SHA-256")
                    .digest(seed.toByteArray(Charsets.UTF_8))
                val out = StringBuilder()
                for (index in 0 until 5) {
                    out.append(
                        String.format(Locale.US, "%02x", digest[index].toInt() and 0xff),
                    )
                }
                val value = out.toString()
                if (value != avoid) {
                    return value
                }
                salt++
            }
        }

        /**
         * Whether the port's own guest cpuinfo already names this device's SoC.
         *
         * The SoC's model without its vendor suffix is the part that has to match:
         * the port's own table says "SM8550-AC" and the port's own cpuinfo says
         * "Qualcomm Technologies, Inc SM8550", and that is the same silicon -- a
         * profile built on it needs no cpuinfo of its own.
         */
        private fun socMatches(model: String, portHardware: String): Boolean {
            val family = model.substringBefore('-')
            return family.isNotEmpty() && portHardware.contains(family)
        }
    }

    /**
     * The twelve rows the page shows, in the order it shows them.
     *
     * Eleven of them are typed, and the twelfth is derived from three of the others
     * -- so it is shown and not typed, because a typed fingerprint would be a way to
     * make the table and the names disagree.
     */
    internal fun rows(): List<IdentityRow> = listOf(
        IdentityRow("brand", "ro.product.brand", facts.brand, true),
        IdentityRow("manufacturer", "ro.product.manufacturer", facts.manufacturer, true),
        IdentityRow("model", "ro.product.model", facts.model, true),
        IdentityRow("device", "ro.product.device", facts.device, true),
        IdentityRow("product", "ro.product.name", facts.product, true),
        IdentityRow("board", "ro.product.board", facts.board, true),
        IdentityRow("platform", "ro.board.platform", facts.platform, true),
        IdentityRow("soc", "ro.soc.model", facts.socModel, true),
        // The SoC's own name: a phone carries it in ro.chipname and in
        // ro.hardware.chipname, and the port answered neither.
        IdentityRow("chip", "ro.chipname", facts.chipName, true),
        IdentityRow("gpu", "ro.hardware.egl", facts.gpu, true),
        IdentityRow("name", "ro.display.series", facts.displaySeries, true),
        // The fingerprint the TABLE will carry, and not the one the facts make:
        // a name that is empty leaves the port's own fingerprint in the table, and
        // a fingerprint with a hole in it is not a fingerprint.
        IdentityRow("fingerprint", "ro.build.fingerprint", fingerprintOrEmpty(), false),
    )

    /** The fingerprint: the brand, the product and the device, and the build layer. */
    internal fun fingerprint(): String = String.format(
        Locale.US,
        "%s/%s/%s:%s/%s/%s:%s/%s",
        facts.brand,
        facts.product,
        facts.device,
        facts.android,
        facts.buildId,
        facts.incremental,
        BUILD_TYPE,
        BUILD_TAGS,
    )

    /**
     * A copy with one fact changed.
     *
     * The fingerprint is refused: it is derived, and a typed one would be a way to
     * make the table and the names disagree.
     */
    internal fun withFact(property: String, value: String): IdentityProfile {
        val updated = when (property) {
            "ro.product.brand" -> facts.copy(brand = value)
            "ro.product.manufacturer" -> facts.copy(manufacturer = value)
            "ro.product.model" -> facts.copy(model = value)
            "ro.product.device" -> facts.copy(device = value)
            "ro.product.name" -> facts.copy(product = value)
            "ro.product.board" -> facts.copy(board = value)
            "ro.board.platform" -> facts.copy(platform = value)
            "ro.soc.model" -> facts.copy(socModel = value)
            "ro.chipname" -> facts.copy(chipName = value)
            "ro.hardware.egl" -> facts.copy(gpu = value)
            "ro.display.series" -> facts.copy(displaySeries = value)
            else -> return this
        }
        return IdentityProfile(name, title, source, needs, updated)
    }

    /**
     * The profile as a document: its own header, and the table under it.
     *
     * <p>The header is the shape the shipped profiles have, so a profile the app
     * writes and a profile that ships read the same way.
     */
    internal fun document(table: String): String {
        val header = StringBuilder()
        header.append("# aopc identity profile: 1\n")
        header.append("# name: ").append(name).append('\n')
        header.append("# title: ").append(title).append('\n')
        header.append("# android: ").append(facts.android).append(" (sdk ").append(facts.sdk).append(")\n")
        header.append("# soc: ").append(facts.socManufacturer).append(' ').append(facts.socModel).append('\n')
        if (facts.gpuModel.isNotEmpty()) {
            header.append("# gpu: ").append(facts.gpuModel).append('\n')
        }
        if (facts.glVendor.isNotEmpty()) {
            header.append("# gl vendor: ").append(facts.glVendor).append('\n')
        }
        if (facts.glRenderer.isNotEmpty()) {
            header.append("# gl renderer: ").append(facts.glRenderer).append('\n')
        }
        if (facts.glVersionSuffix.isNotEmpty()) {
            header.append("# gl version suffix: ").append(facts.glVersionSuffix).append('\n')
        }
        header.append("# fingerprint: ").append(fingerprint()).append('\n')
        header.append("# needs: ").append(needs).append('\n')
        header.append("#\n")
        header.append("# The port's own table with this device's values in it.  Every\n")
        header.append("# \"absent.\" entry below is the port's own hygiene and it stays:\n")
        header.append("# those are the properties that must NOT exist for an armed app,\n")
        header.append("# and they are what hides the port from the games.\n")
        header.append("#\n")
        header.append("# source: ").append(source).append('\n')
        header.append('\n')
        return header.toString() + table
    }

    /**
     * The table: the port's own table with this device's names in it.
     *
     * The shape is the generator's shape -- the properties sorted by name, one per
     * line, and "absent." for the ones that must not exist -- so the reader parses
     * it and the validator checks it.
     */
    internal fun buildTable(base: String): String {
        val props = LinkedHashMap<String, String?>()
        props.putAll(readTable(base))
        val f = facts
        val fingerprint = fingerprintOrEmpty()
        // The build layer's own names are made of the PRODUCT name and the
        // DEVICE codename, and not of the model code: a phone's ro.build.description
        // and ro.build.flavor start with the product ("gts9uwifixx-user"), and
        // ro.build.product is the codename ("gts9uwifi").  The model code is a name
        // and not a build name, so a description made of it ("SM-X910-user") is a
        // value no phone ever answered -- and it is how the mapper used to overwrite
        // the port's own table with the wrong shape of the same device.
        val description = if (f.product.isEmpty()) {
            ""
        } else {
            String.format(
                Locale.US,
                "%s-%s %s %s %s %s",
                f.product,
                BUILD_TYPE,
                f.android,
                f.buildId,
                f.incremental,
                BUILD_TAGS,
            )
        }
        val flavor = if (f.product.isEmpty()) "" else String.format(Locale.US, "%s-%s", f.product, BUILD_TYPE)

        // The device itself.
        props.putIfNotEmpty("ro.product.model", f.model)
        props.putIfNotEmpty("ro.product.name", f.product)
        props.putIfNotEmpty("ro.product.device", f.device)
        props.putIfNotEmpty("ro.product.brand", f.brand)
        props.putIfNotEmpty("ro.product.manufacturer", f.manufacturer)
        props.putIfNotEmpty("ro.product.board", f.board)
        props.putIfNotEmpty("ro.product.odm.device", f.device)
        props.putIfNotEmpty("ro.product.odm.name", f.product)
        props.putIfNotEmpty("ro.product.product.device", f.device)
        props.putIfNotEmpty("ro.product.product.name", f.product)
        props.putIfNotEmpty("ro.product.system.brand", f.brand)
        props.putIfNotEmpty("ro.product.system.device", f.device)
        props.putIfNotEmpty("ro.product.system.manufacturer", f.manufacturer)
        props.putIfNotEmpty("ro.product.system.model", f.model)
        props.putIfNotEmpty("ro.product.system.name", f.product)
        props.putIfNotEmpty("ro.product.system_ext.device", f.device)
        props.putIfNotEmpty("ro.product.system_ext.name", f.product)
        props.putIfNotEmpty("ro.product.vendor.device", f.device)
        props.putIfNotEmpty("ro.product.vendor.name", f.product)
        props.putIfNotEmpty("ro.product.vendor_dlkm.device", f.device)
        props.putIfNotEmpty("ro.product.vendor_dlkm.name", f.product)

        // The platform the device claims to run.
        props.putIfNotEmpty("ro.hardware", f.hardware)
        props.putIfNotEmpty("ro.boot.hardware", f.hardware)
        props.putIfNotEmpty("ro.hardware.egl", f.gpu)
        props.putIfNotEmpty("ro.hardware.vulkan", f.gpu)
        props.putIfNotEmpty("ro.board.platform", f.platform)
        props.putIfNotEmpty("ro.soc.manufacturer", f.socManufacturer)
        props.putIfNotEmpty("ro.soc.model", f.socModel)
        // The SoC's own name, in the two names a phone carries it in.
        props.putIfNotEmpty("ro.chipname", f.chipName)
        props.putIfNotEmpty("ro.hardware.chipname", f.chipName)
        props.putIfNotEmpty("ro.display.series", f.displaySeries)
        props.putIfNotEmpty("ro.build.characteristics", f.characteristics)

        // The build layer.  The version names are the port's platform.
        props.putIfNotEmpty("ro.build.version.release", f.android)
        props.putIfNotEmpty("ro.build.version.sdk", f.sdk)
        props.putIfNotEmpty("ro.build.version.release_or_codename", f.android)
        props.putIfNotEmpty("ro.build.version.release_or_preview_display", f.android)
        props.putIfNotEmpty("ro.build.version.security_patch", f.securityPatch)
        props.putIfNotEmpty("ro.build.date", f.buildDate)
        props.putIfNotEmpty("ro.build.date.utc", f.buildDateUtc)
        props.putIfNotEmpty("ro.build.fingerprint", fingerprint)
        props.putIfNotEmpty("ro.build.description", description)
        props.putIfNotEmpty("ro.build.display.id", f.buildId)
        props.putIfNotEmpty("ro.build.flavor", flavor)
        props.putIfNotEmpty("ro.build.host", f.buildHost)
        props.putIfNotEmpty("ro.build.product", f.device)
        props.putIfNotEmpty("ro.build.tags", BUILD_TAGS)
        props.putIfNotEmpty("ro.build.type", BUILD_TYPE)
        // The build id is not in the port's own table: the port's table and the
        // image's build id are the same string today, so the table never had to
        // carry it.  A profile claims a different device, and a build id left out
        // of the table is the IMAGE's build id -- the port's own, and a leak.
        props.putIfNotEmpty("ro.build.id", f.buildId)

        // Every partition carries the same build.
        //
        // The INCREMENTAL is one of them: the port's own table carries it, and a
        // profile that left the port's own there would answer the game with the
        // port's build number while its fingerprint named the device's.
        for (part in PARTITIONS) {
            val prefix = "ro." + part + "build."
            props.putIfNotEmpty(prefix + "fingerprint", fingerprint)
            props.putIfNotEmpty(prefix + "date", f.buildDate)
            props.putIfNotEmpty(prefix + "date.utc", f.buildDateUtc)
            props.putIfNotEmpty(prefix + "version.incremental", f.incremental)
        }
        props.putIfNotEmpty("ro.vendor.build.security_patch", f.securityPatch)

        if (f.officialRelease) {
            props["ro.build.official.release"] = "true"
        }

        return props.entries
            .sortedBy { it.key }
            .joinToString("\n") { (name, value) ->
                if (value == null) ABSENT + name else name + "=" + value
            } + "\n"
    }

    /**
     * The fingerprint, or nothing when a part of it is missing.
     *
     * A fingerprint with a hole in it is not a fingerprint: it is a name that says
     * the phone's model is empty, and an empty name is a tell of its own.
     */
    private fun fingerprintOrEmpty(): String {
        val f = facts
        if (f.brand.isEmpty() || f.product.isEmpty() || f.device.isEmpty() ||
            f.android.isEmpty() || f.buildId.isEmpty() || f.incremental.isEmpty()
        ) {
            return ""
        }
        return fingerprint()
    }
}

/**
 * A fact that is empty does not overwrite the port's own value.
 *
 * A capture that could not read a phone's hardware writes nothing, and the port's
 * own hardware stays: an empty "ro.hardware" would be a lie of its own, and the
 * port's value is the truth.
 */
private fun MutableMap<String, String?>.putIfNotEmpty(name: String, value: String) {
    if (value.isNotEmpty()) {
        this[name] = value
    }
}
