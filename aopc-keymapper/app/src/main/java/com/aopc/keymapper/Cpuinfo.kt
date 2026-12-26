package com.aopc.keymapper

/*
 * The guest's cpuinfo, and the three lines of it the page shows.
 *
 * The guest's /proc/cpuinfo is the port's own file: the seed writes it and mounts
 * it over the image's copy at every boot, so the translator's guest answers with
 * it.  An identity whose SoC is not the port's own carries a cpuinfo of its own
 * beside it, and the daemon installs that one with the table.
 *
 * The file is long -- one block per core -- and the page wants three lines of it:
 * the Hardware line, which names the SoC, the number of processors, and the
 * Features line, which is the translator's own and never moves.
 *
 * It holds no Context and reaches no framework: it is the document and the
 * rules about it, so the host runner can check it without a device.
 */

/** The three lines of the guest's cpuinfo that the page shows. */
internal data class CpuinfoFacts(
    /** The Hardware line: the SoC the guest answers with. */
    val hardware: String,
    /** How many processors the file carries. */
    val processors: Int,
    /** The Features line: the translator's own, and the same in every one. */
    val features: String,
) {
    companion object {

        /**
         * The three lines out of the guest's cpuinfo, or nothing.
         *
         * <p>A file that is not a cpuinfo -- no processor block, no Hardware line
         * -- is not one, and it is not shown as half of one.
         */
        internal fun of(text: String): CpuinfoFacts? {
            var hardware = ""
            var processors = 0
            var features = ""
            for (raw in text.split('\n')) {
                val line = raw.trim()
                if (line.startsWith("processor")) {
                    processors++
                    continue
                }
                val colon = line.indexOf(':')
                if (colon <= 0) {
                    continue
                }
                val name = line.substring(0, colon).trim()
                val value = line.substring(colon + 1).trim()
                if (name == "Hardware" && hardware.isEmpty()) {
                    hardware = value
                } else if (name == "Features" && features.isEmpty()) {
                    features = value
                }
            }
            if (hardware.isEmpty() || processors == 0) {
                return null
            }
            return CpuinfoFacts(hardware, processors, features)
        }
    }
}
