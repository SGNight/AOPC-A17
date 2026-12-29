/*
 * The "GenuineIntel" gate: four bytes, and the port's AMD support.
 *
 * The translator compares the host CPU's vendor string against
 * "GenuineIntel" in FOUR places, and the binary contains no "AuthenticAMD"
 * at all -- not as a constant, not as a string.  There is no AMD branch and
 * no unknown-vendor branch: the blob knows one vendor.
 *
 * Each of the four sites is the same three comparisons:
 *
 *     cpuid                     ; leaf 0: EBX/ECX/EDX = the vendor string
 *     cmp  ebx, 0x756E6547      ; "Genu"
 *     jne  <mismatch>           ; <- one branch per register
 *     cmp  edx, 0x49656E69      ; "ineI"
 *     jne  <mismatch>
 *     cmp  ecx, 0x6C65746E      ; "ntel"
 *     jne  <mismatch>
 *
 * Three of the four sites sit behind a self-decaying counter whose
 * counter/threshold pair lives in .data, PRE-INITIALISED TO 10 -- so the
 * check runs on the very FIRST call (++counter > threshold is 11 > 10), not
 * eventually.  The fourth has an escape hatch (the vendor compares are
 * skipped when the caller's first argument is zero).
 *
 * On a non-Intel CPU the four sites fail like this:
 *
 *   - the CPU-feature library returns WITHOUT publishing its feature bitmap,
 *     so its caller -- and the two tier dispatchers above it -- spin forever.
 *     The translator never translates a block; it hangs at init.
 *   - the translation dispatcher reports an error and enters a trap that ends
 *     in a jump to itself.
 *   - the two pool initialisers report an error and return early, leaving the
 *     pools uninitialised.
 *
 * THE PATCH.  Each of the four checks sits behind a two-byte CONDITIONAL
 * branch that skips over it:
 *
 *     0x291d91  76 4a   jbe 0x291ddd   ; <- site 1's guard
 *     0x292b67  76 4a   jbe 0x292bb3   ; <- site 2's guard
 *     0x445ba3  76 4a   jbe 0x445bef   ; <- site 3's guard
 *     0x4947af  74 2a   je  0x4947db   ; <- site 4's guard
 *
 * and each guard's target is the very instruction the check FALLS THROUGH
 * to -- the same address the three 'jne's end at.  So the whole check is
 * skipped by making its guard unconditional: 0x76/0x74 -> 0xeb turns
 * 'jbe'/'je' into 'jmp', and the displacement is untouched, so the target
 * does not move.  ONE BYTE PER SITE, FOUR BYTES FOR THE WHOLE GATE.
 *
 * (The obvious patch -- zeroing the rel32 of the twelve 'jne's so each
 * becomes 'jnz $+0' -- is the same effect in 24 bytes, and it leaves the
 * check itself running.)
 *
 * What the skipped code does not touch:
 *   - 'cpuid' leaf 0 has no side effects, and at sites 1-3 its result is
 *     dead outside the check: the three registers are read only inside the
 *     check block.  Site 4's guard sits AFTER its cpuid, so only the three
 *     compares are skipped there and the max-leaf check above still runs.
 *   - the counter/threshold pair each guard keeps in .data
 *     (0x67bbac/0x67bbb0, 0x67bc00/0x67bc04, 0x674670/0x674674) is read and
 *     written only inside its own function, so a counter that is no longer
 *     reset changes nothing anybody can observe.
 *
 * On an Intel host the patch is INERT: the comparison already matches there,
 * so the check was never going to fail, and nothing outside the check reads
 * what it computes.  Nothing about an Intel run changes.  The patch exists
 * for the AMD APU case only.
 *
 * The alternatives were considered and rejected:
 *   - flipping 'jnz' to 'jz' inverts the sense: on INTEL the comparison IS
 *     equal, so 'jz' would be taken and the Intel host would take the
 *     mismatch path.  It breaks the port as it stands today.
 *   - NOPping the leading 0F leaves '85 <disp32>' behind, which decodes as
 *     'test eax, [rbp+disp32]' -- a memory read at an address nobody
 *     controls.  It can fault.
 *   - rewriting the 'cmp' immediates to "AuthenticAMD" makes the patch
 *     vendor-specific: it would work on AMD and break the port on Intel.
 *   - NOPping all six bytes of each 'jnz' is the same effect in 72 bytes
 *     instead of 4.
 *
 * The evidence, the census and the offline verification are in
 * docs/libhoudini/10-cpu-vendor-gate.md in the port's tree.
 */

#include <patches.h>

#include "groups.h"

namespace libnb {

namespace {

// vaddr, expect (unpatched), replace, name, what
//
// vnd_feat_guard is belt and braces: its caller passes zero, and the
// guard's own escape hatch (test ebp, ebp / je) skips the compares on
// that path, so those three compares are dead code today -- but the
// wrapper that passes one still exists, so the byte stays.
const PatchSite kVendorGateSites[] = {
    {0x00291d91, 0x76, 0xeb, "vnd_pool_guard",
     "GenuineIntel gate (pool init): the check is skipped"},
    {0x00292b67, 0x76, 0xeb, "vnd_cpu_guard",
     "GenuineIntel gate (per-CPU pool init): the check is skipped"},
    {0x00445ba3, 0x76, 0xeb, "vnd_disp_guard",
     "GenuineIntel gate (dispatcher): the check is skipped"},
    {0x004947af, 0x74, 0xeb, "vnd_feat_guard",
     "GenuineIntel gate (cpu feature library): the compares are skipped"},
};

}  // namespace

PatchStats ApplyVendorGate(const ModuleView& view) {
  return ApplyByteSites(view, kVendorGateSites,
                        sizeof(kVendorGateSites) / sizeof(kVendorGateSites[0]));
}

}  // namespace libnb
