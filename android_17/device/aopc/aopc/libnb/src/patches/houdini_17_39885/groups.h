/*
 * The patches of THIS build, one function each.
 *
 * Every patch lives in its own file next to this one, with the analysis that
 * belongs to it: what the bytes do, what breaks without them, and what was
 * measured.  The manifest (build.cpp) says which of them this build carries
 * and in which order they are applied.
 *
 * A patch file holds a TABLE of sites and the function that applies it.  The
 * table is what tools/check-patches.py reads: it checks every site against
 * the blob that ships, so a new Intel build that moves a byte fails the
 * build instead of shipping a patch that lands in the wrong place.
 */

#ifndef LIBNB_PATCHES_GROUPS_H_
#define LIBNB_PATCHES_GROUPS_H_

#include <patches.h>

namespace libnb {

// The pool-B workspace count: 1 -> 16.
PatchStats ApplyPoolWorkspace(const ModuleView& view);

// The shared-ring translation path, made unreachable.
PatchStats ApplyRingPath(const ModuleView& view);

// The four "GenuineIntel" gates, one byte each.
PatchStats ApplyVendorGate(const ModuleView& view);

// The guest's cpuinfo path: the port's own name.
PatchStats ApplyGuestCpuinfoPath(const ModuleView& view);

// The companion's name.
PatchStats ApplyCompanionName(const ModuleView& view);

// The translator's syscall dispatcher: four bodies, four trampolines.
PatchStats ApplySyscallDispatch(const ModuleView& view);

}  // namespace libnb

#endif  // LIBNB_PATCHES_GROUPS_H_
