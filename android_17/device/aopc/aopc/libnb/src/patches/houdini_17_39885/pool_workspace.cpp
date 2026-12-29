/*
 * The pool-B workspace count: 1 -> 16.
 *
 * Houdini translates guest code in a *workspace* taken from a free-list
 * bitmap.  Pool A holds the translator's worker threads; pool B holds the
 * workspaces that GUEST THREADS execute translated code in.
 *
 * The stock blob ships pool B = 1, hard-coded as the immediate of two
 * "movl $1, pool_b_count(%rip)" instructions:
 *
 *     0x291351  c7 05 81 9b 5e 00 01 00 00 00   movl $1, 0x87aedc
 *     0x2917c6  c7 05 0c 97 5e 00 01 00 00 00   movl $1, 0x87aedc
 *
 * A guest thread returns its workspace only when the THREAD EXITS, not when
 * the translated block finishes.  With one workspace, the second guest thread
 * that needs one spins forever in the raw sched_yield loop at 0x291c20: no
 * timeout, no abort, no fallback.  The app freezes with every core at 100 %
 * and only a new process clears it.
 *
 * Changing the immediate from 1 to 16 gives sixteen guest threads a
 * workspace each.  The free bitmap is a single u32, so 16 is well inside
 * the limit of 31.
 *
 * Two sites, because the count is written in two places: the reset path and
 * the gate function that initialises the pool.
 */

#include <patches.h>

#include "groups.h"

namespace libnb {

namespace {

const PatchSite kPoolWorkspaceSites[] = {
    {0x291357, 0x01, 0x10, "pool_b_reset",
     "pool-B workspace count 1 -> 16 (the reset path)"},
    {0x2917cc, 0x01, 0x10, "pool_b_init",
     "pool-B workspace count 1 -> 16 (the gate function)"},
};

}  // namespace

PatchStats ApplyPoolWorkspace(const ModuleView& view) {
  return ApplyByteSites(view, kPoolWorkspaceSites,
                        sizeof(kPoolWorkspaceSites) / sizeof(kPoolWorkspaceSites[0]));
}

}  // namespace libnb
