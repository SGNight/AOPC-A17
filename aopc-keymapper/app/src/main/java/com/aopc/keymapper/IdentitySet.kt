package com.aopc.keymapper

/*
 * The whole set of identities as one document.
 *
 * <p>An identity is a property table (IdentityProfile's document) and a set of them is
 * a file with a block per identity:
 *
 * <pre>
 * # aopc identity library: 1
 * # identities: 2
 * #
 * @identity oneplus-hd1907
 * # name: oneplus-hd1907
 * ...
 * ro.product.model=HD1907
 *
 * @cpuinfo samsung-s22-ultra
 * Hardware : Qualcomm Technologies, Inc SM8450
 * </pre>
 *
 * <p>The import and the export are the WHOLE set and not one identity: a player who
 * moves a port's identities to another machine moves all of them, and a file that
 * carries one of them carries the set.
 *
 * <p>A file with no marker in it is one identity, the way the app used to write it, and
 * it still reads: the old export is a valid library of one.
 *
 * This class holds no Context and reaches no framework: it is the document and the
 * rules about it, so the host runner can check it without a device.
 */

/** One identity in the set: the profile, the document that carries it, and its cpuinfo. */
internal class SetIdentity(
    val profile: IdentityProfile,
    /** The document: the profile's own header and the property table under it. */
    val document: String,
    /** The guest cpuinfo the identity needs beside it, or nothing. */
    val cpuinfo: String?,
)

/** The whole set of identities, as one document. */
internal class IdentitySet private constructor(
    val identities: List<SetIdentity>,
) {
    companion object {
        /** The header line a library document carries. */
        const val FORMAT = "aopc identity library: 1"

        /** The two kinds of block a library carries. */
        private const val KIND_IDENTITY = "identity"

        /**
         * A block marker: the kind of block it starts, and the identity it names.
         *
         * <p>It is a line of its own: a property value that happens to say "@identity"
         * in the middle of a line is a value and not a marker.
         */
        private val MARKER = Regex("(?m)^@(identity|cpuinfo)[ \\t]+([^\\n]*)$")

        /**
         * The set as a document: every identity, and the cpuinfo that goes with it.
         *
         * <p>The identity blocks are the documents the app writes for one identity, so
         * a file written here and a file written for one identity read the same way.
         * The cpuinfo blocks come after them, one per identity that needs one.
         */
        internal fun document(
            profiles: List<IdentityProfile>,
            base: String,
            cpuinfo: Map<String, String>,
        ): String {
            val out = StringBuilder()
            out.append("# ").append(FORMAT).append('\n')
            out.append("# identities: ").append(profiles.size).append('\n')
            out.append("#\n")
            out.append("# Every identity this port can wear, in one file.  Each\n")
            out.append("# \"@identity\" block below is the document the app writes for\n")
            out.append("# one identity: its own header and the property table under it.\n")
            out.append("# An \"@cpuinfo\" block is the guest cpuinfo that an identity\n")
            out.append("# needs beside it.\n")
            out.append("#\n")
            for (profile in profiles) {
                out.append("@identity ").append(profile.name).append('\n')
                out.append(profile.document(profile.buildTable(base)))
                out.append('\n')
            }
            for (profile in profiles) {
                val text = cpuinfo[profile.name] ?: continue
                out.append("@cpuinfo ").append(profile.name).append('\n')
                out.append(text)
                if (!text.endsWith("\n")) {
                    out.append('\n')
                }
            }
            return out.toString()
        }

        /**
         * The set in a document: the identities it carries, and their cpuinfo.
         *
         * <p>Nothing comes back for a file that is not a library: a block that is not a
         * profile, a block whose marker names another identity than the one it
         * carries, and a file with no identity at all are all broken files.
         */
        internal fun parse(text: String): IdentitySet? {
            val markers = MARKER.findAll(text).toList()
            if (markers.isEmpty()) {
                // The old way of writing one identity: the whole file is the profile.
                val profile = IdentityProfile.parse(text) ?: return null
                return IdentitySet(listOf(SetIdentity(profile, text, null)))
            }
            val identities = ArrayList<SetIdentity>()
            val cpuinfo = LinkedHashMap<String, String>()
            for (index in markers.indices) {
                val marker = markers[index]
                val kind = marker.groupValues[1]
                val name = marker.groupValues[2].trim()
                if (name.isEmpty()) {
                    return null
                }
                // The block is the text between this marker and the next one, taken as
                // it is: a cpuinfo is a text file, and the line it ends with is part of
                // what it says.
                val start = marker.range.last + 1
                val end =
                    if (index + 1 < markers.size) markers[index + 1].range.first else text.length
                var body = text.substring(start, end)
                if (body.startsWith("\r\n")) {
                    body = body.substring(2)
                } else if (body.startsWith("\n")) {
                    body = body.substring(1)
                }
                if (kind == KIND_IDENTITY) {
                    val profile = IdentityProfile.parse(body) ?: return null
                    // The marker and the document have to name the same identity: a
                    // file that says one thing and means another is a broken file.
                    if (profile.name != name) {
                        return null
                    }
                    identities.add(SetIdentity(profile, body, null))
                } else {
                    cpuinfo[name] = body
                }
            }
            if (identities.isEmpty()) {
                return null
            }
            val out = identities.map {
                SetIdentity(it.profile, it.document, cpuinfo[it.profile.name])
            }
            return IdentitySet(out)
        }
    }
}
