/*
 * The shared-ring translation path, made unreachable.
 *
 * For every translation request Houdini decides between translating INLINE
 * and handing the request to a shared "contexts ring", with one global
 * counter:
 *
 *     0x445d0b  83 3d 5a e9 22 00 02   cmp dword [0x67466c], 2
 *     0x445d12  0f 83 c6 09 00 00      jae 0x4466de   ; -> ring consumer
 *
 * The counter starts at 1.  Six direct stores and one INDIRECT writer (which
 * saves the counter's address in a struct field and stores through it later)
 * raise it to 2.  At 2, the 'jae' is taken and the request goes to the ring
 * consumer at 0x291a70.
 *
 * But the ring only exists after the pool initialiser at 0x291550 has run,
 * and the initialiser is only reached from the dispatcher at 0x472e10,
 * which only runs on the EIGHTH translation request of a context
 * (cmp ecx, 8 at 0x4464ce).  If the counter reaches 2 first, the guest
 * thread takes the ring path, there is no ring, and the process spins in the
 * ring-empty wait at 0x291b42 forever: THE GAME NEVER DRAWS A FIRST FRAME.
 *
 * The immediate of the 'cmp' is a sign-extended byte, so changing it from
 * 02 to ff compares against -1: 'jae' is then taken only when the counter is
 * >= 0xffffffff, i.e. never.  One byte, and it also covers the indirect
 * writer that a per-site patch cannot reach.
 *
 * Note that the counter itself still reads 2 in a healthy process -- what
 * matters is whether the ring PATH is taken, not what the counter says.
 */

#include <patches.h>

#include "groups.h"

namespace libnb {

namespace {

const PatchSite kRingPathSites[] = {
    {0x445d11, 0x02, 0xff, "ring_path_test",
     "shared-ring translation path made unreachable (compare against -1)"},
};

}  // namespace

PatchStats ApplyRingPath(const ModuleView& view) {
  return ApplyByteSites(view, kRingPathSites, sizeof(kRingPathSites) / sizeof(kRingPathSites[0]));
}

}  // namespace libnb
