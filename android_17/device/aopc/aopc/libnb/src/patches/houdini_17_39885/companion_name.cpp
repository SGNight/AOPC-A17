/*
 * The companion's name: "libtcb.so" -> "libdvb.so".
 *
 * The donor loads its companion at init: it calls android_dlopen_ext()
 * with the path "<dir>/<name>", the name being this very string, and the
 * donor's own private namespace (libhoudini.so+0x2acfe4).  The name is
 * also used a second time, in a comparison against the donor's own table
 * of loaded images -- so the file on disk has to carry the same name, or
 * the two stops agreeing.
 *
 * "libtcb.so" is a name the anti-cheat's own rule set knows.  The donor's
 * own string is patched to a name that is in no rule set, and the file in
 * the tree is installed under that name.
 *
 * The string is at 0x500761, in .rodata, right after the "%s/%s" format
 * the path builder uses (0x50075b).
 *
 * The name has to be NINE bytes: the donor's string is nine bytes long,
 * and a tenth one shifts everything behind it in .rodata.  Measured
 * 2026-12-22: with a ten-byte name the donor opened
 * "/system/lib64/libuuidso" and every ARM process died with the
 * donor's own trap, Fatal error (ID:0x0190017f).
 */

#include <patches.h>

#include "groups.h"

namespace libnb {

namespace {

const PatchStringSite kCompanionNameSites[] = {
    {0x00500761, "libtcb.so", "libdvb.so", "companion_name",
     "the companion's name: 'libtcb.so' -> 'libdvb.so'"},
};

}  // namespace

PatchStats ApplyCompanionName(const ModuleView& view) {
  return ApplyStringSites(view, kCompanionNameSites,
                           sizeof(kCompanionNameSites) / sizeof(kCompanionNameSites[0]));
}

}  // namespace libnb
