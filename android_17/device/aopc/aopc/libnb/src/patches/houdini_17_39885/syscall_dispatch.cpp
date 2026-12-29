/*
 * The translator's syscall dispatcher: four bodies, four trampolines.
 *
 * libhoudini.so issues every syscall it makes -- the host's and the guest's
 * -- through a family of small bodies in the middle of its text.  There is
 * ONE BODY PER ARGUMENT COUNT, not one per syscall:
 *
 *   0x321bc0  push %rax; mov %rdi,%rax;              syscall   (0 args)
 *   0x321bd0  ... mov %rsi,%rdi                      syscall   (1 arg)
 *   0x321be0  ... mov %rdx,%rsi                      syscall   (2 args)
 *   0x321bf0  ... mov %rcx,%rdx                      syscall   (3 args)
 *   0x321c10  ... mov %r8,%r10                       syscall   (4 args)
 *
 * and the syscall NUMBER is the first argument, in %rdi, set by the caller.
 * The guest's own file opens arrive here and go straight to the kernel, so
 * they never reach libc and a libc hook cannot see them.
 *
 * The four bodies that matter are replaced with a trampoline to the
 * shim's own dispatcher (src/nb_dispatch.S), which asks the module -- if the
 * module registered a filter for this app -- before and after the syscall:
 *
 *   the four-argument body  the OPEN of the maps comes through it
 *   the three-argument body the READ of the maps comes through it, and
 *                          that is where the content is rewritten
 *   the two-argument body   access() and stat() come through it, and a
 *                          detector that asks whether a file exists
 *                          asks it that way
 *   the six-argument body   the guest's process_vm_readv() comes through it,
 *                          and that is the call the anti-cheat's own
 *                          emulator probe (the rule ss_c_a_e) makes to
 *                          read eight bytes of its own process
 *
 * Until 2026-12-05 the MODULE replaced these three bodies itself, in every
 * armed app, by scanning /proc/self/maps for their bytes and retrying for
 * two minutes until the translator appeared.  The shim already loads the
 * translator and knows its load base, so it does it by OFFSET, at load
 * time, before the guest's first instruction -- and the bytes the guest
 * sees in the translator point at the port's own layer instead of at the
 * module's.
 */

#include <patches.h>

#include "groups.h"

extern "C" void nb_dispatch4(void);
extern "C" void nb_dispatch3(void);
extern "C" void nb_dispatch2(void);
extern "C" void nb_dispatch6(void);

namespace libnb {

namespace {

// The bodies, byte for byte.  Each one occurs exactly once in the A17 blob
// (measured), and the patch refuses to write anything it cannot prove.
const unsigned char kDispatch2Bytes[14] = {
    0x50, 0x48, 0x89, 0xf8, 0x48, 0x89, 0xf7, 0x48,
    0x89, 0xd6, 0x0f, 0x05, 0x59, 0xc3,
};

const unsigned char kDispatch3Bytes[17] = {
    0x50, 0x48, 0x89, 0xf8, 0x48, 0x89, 0xf7, 0x48, 0x89, 0xd6,
    0x48, 0x89, 0xca, 0x0f, 0x05, 0x59, 0xc3,
};

const unsigned char kDispatch4Bytes[20] = {
    0x50, 0x48, 0x89, 0xf8, 0x48, 0x89, 0xf7, 0x48, 0x89, 0xd6,
    0x48, 0x89, 0xca, 0x4d, 0x89, 0xc2, 0x0f, 0x05, 0x59, 0xc3,
};

// The six-argument body, byte for byte (measured on the A17 blob, 2026-12-05):
//
//   321c50  50                 push %rax
//   321c51  4d 89 cb           mov %r9,%r11
//   321c54  48 89 f8           mov %rdi,%rax
//   321c57  48 89 f7           mov %rsi,%rdi
//   321c5a  48 89 d6           mov %rdx,%rsi
//   321c5d  4d 89 c2           mov %r8,%r10
//   321c60  4c 8b 4c 24 10     mov 0x10(%rsp),%r9
//   321c65  48 89 ca           mov %rcx,%rdx
//   321c68  4d 89 d8           mov %r11,%r8
//   321c6b  0f 05              syscall
//   321c6d  59                 pop %rcx
//   321c6e  c3                 ret
//
// The guest's process_vm_readv() arrives here -- it is the only one of
// the guest's calls with six arguments -- and it is the call the anti-cheat's
// own emulator probe (the rule ss_c_a_e) makes to read eight bytes of its
// own process.
const unsigned char kDispatch6Bytes[31] = {
    0x50, 0x4d, 0x89, 0xcb, 0x48, 0x89, 0xf8, 0x48,
    0x89, 0xf7, 0x48, 0x89, 0xd6, 0x4d, 0x89, 0xc2,
    0x4c, 0x8b, 0x4c, 0x24, 0x10, 0x48, 0x89, 0xca,
    0x4d, 0x89, 0xd8, 0x0f, 0x05, 0x59, 0xc3,
};

const TrampolineSite kSyscallDispatchSites[] = {
    {0x00321be0, 14, kDispatch2Bytes, reinterpret_cast<void*>(&nb_dispatch2),
     "dispatch2",
     "the two-argument syscall body: access() and stat() go through it"},
    {0x00321bf0, 17, kDispatch3Bytes, reinterpret_cast<void*>(&nb_dispatch3),
     "dispatch3",
     "the three-argument syscall body: the translator's own read of the maps"},
    {0x00321c10, 20, kDispatch4Bytes, reinterpret_cast<void*>(&nb_dispatch4),
     "dispatch4",
     "the four-argument syscall body: the guest's open() goes through it"},
    {0x00321c50, 31, kDispatch6Bytes, reinterpret_cast<void*>(&nb_dispatch6),
     "dispatch6",
     "the six-argument syscall body: the guest's process_vm_readv() goes through it"},
};

}  // namespace

PatchStats ApplySyscallDispatch(const ModuleView& view) {
  return ApplyTrampolineSites(view, kSyscallDispatchSites,
                               sizeof(kSyscallDispatchSites) / sizeof(kSyscallDispatchSites[0]));
}

}  // namespace libnb
