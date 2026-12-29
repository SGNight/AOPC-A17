/*
 * The guest's cpuinfo path: the port's own name.
 *
 * The blob carries the path of the file the translator reads for the guest's
 * /proc/cpuinfo:
 *
 *     501406  "/system/etc/houdini/cpuinfo.arm64.txt"
 *
 * and "houdini" is the one word in the port's own image that says what the
 * device is: every app that lists /system/etc sees it, and the guest sees
 * it too.  The path is rewritten to the port's own directory, BYTE FOR
 * BYTE: seven characters, the same seven characters, so nothing around the
 * string moves and the string that follows it in .rodata (the translator's
 * second candidate, "/system/lib64/arm64/cpuinfo") is left exactly where it
 * is.
 *
 * The name has to be SEVEN bytes: a longer one shifts everything behind it
 * in .rodata, and the translator then reads a path that is neither the old
 * one nor the new one.
 */

#include <patches.h>

#include "groups.h"

namespace libnb {

namespace {

const PatchStringSite kGuestCpuinfoPathSites[] = {
    {0x00501412, "houdini", "aopccpu", "cpuinfo_path",
     "the guest cpuinfo path: 'houdini' -> 'aopccpu' (the port's own name)"},
};

}  // namespace

PatchStats ApplyGuestCpuinfoPath(const ModuleView& view) {
  return ApplyStringSites(view, kGuestCpuinfoPathSites,
                           sizeof(kGuestCpuinfoPathSites) / sizeof(kGuestCpuinfoPathSites[0]));
}

}  // namespace libnb
