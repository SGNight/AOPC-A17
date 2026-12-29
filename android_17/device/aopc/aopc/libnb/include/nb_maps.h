/*
 * The maps the GUEST reads.
 *
 * The port runs two architectures in one process: the host's x86_64 code
 * (the runtime, libc, the translator itself) and the guest's arm64 code
 * (the game).  A real phone has only the second one, and the anti-cheat
 * reads the difference out of /proc/self/maps: it walks the mappings, asks
 * every mapped file what architecture it is, and calls the process x86 when
 * too many of the answers are x86.
 *
 * The port's own libraries are x86_64, so on this port that walk finds 362
 * of them (measured: docs/codm/92) and the verdict is UnknownX86.
 *
 * The filter lives HERE, in the shim, and not in the kernel, because the
 * kernel cannot tell the two readers apart: the guest's read of
 * /proc/self/maps and the translator's own read of /proc/<pid>/maps are the
 * same file, in the same task, under the same uid.  The translator needs its
 * own read -- it finds the host's libraries there, and it bridges the
 * guest's libc to them -- so a kernel filter that drops the x86 modules
 * takes the translator's read with it and the game dies inside libhoudini
 * (measured 2026-11-14: the game is dead at t=2 s).
 *
 * The shim can tell them apart, but NOT by the path: the traced game
 * read its own maps under three names -- "/proc/self/maps",
 * "/proc/<pid>/maps" and "/proc/self/smaps" -- and the translator reads
 * the pid form itself.  What tells the two readers apart is the CALL
 * SITE: the translator's C library reads the maps at one offset inside
 * the translator's image, and the guest's calls come through the
 * translator's guest stubs, at any other offset.
 *
 * SPDX-License-Identifier: Apache-2.0
 */

#ifndef LIBNB_NB_MAPS_H_
#define LIBNB_NB_MAPS_H_

namespace libnb {

/* The translator's load bias.
 *
 * The dispatcher hands the filter and the after-hook the RETURN ADDRESS of
 * the call site that made the syscall, and that address is inside the
 * translator's image -- so the shim's own base turns it into an offset
 * that means the same thing in every process. */
void SetBridgeBase(void* base);

/* The after-hook's half: the syscall has been made, and its result is
 * known.
 *
 *   nr      the syscall number
 *   a1..a3  its first three arguments
 *   retaddr the return address of the call site that made it
 *   result  what the syscall returned
 *
 * Returns the value the caller sees.  It is the result itself, unless the
 * read was of the guest's own maps, in which case it is the length of the
 * maps the guest is given -- the maps without the host's x86 modules. */
long MapsAfter(long nr, long a1, long a2, long a3, long retaddr, long result);

}  // namespace libnb

#endif  // LIBNB_NB_MAPS_H_
