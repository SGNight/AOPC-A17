/*
 * The manifest of this build: Intel Houdini 17.0.0_z.39885.g
 * (the translator shipped in the Android 17 GoogleBook image,
 *  build id 2747b95bd407148e139ca403d595f9f954561741).
 *
 * This is the build that ships in Android 17 (GoogleBook).  Its addresses are
 * NOT the ones in the upstream test_libnb project -- that one carries tables
 * for houdini 11/12/13/14, and every byte in a houdini image moves between
 * releases, so a table from another build must never be reused here.
 *
 * The manifest says WHICH patches this build carries and in which order they
 * are applied.  Each patch lives in its own file next to this one, with the
 * analysis that belongs to it.
 *
 * The Intel blob itself ships UNMODIFIED: every patch is applied here, in
 * memory, at load time.
 */

#include <log.h>
#include <nbtools/patchHex.h>
#include <patches.h>

#include "groups.h"

namespace libnb {

namespace {

// The pool-B count itself, 0x87aedc.  It lives in .bss, so it reads 0 until
// the pool initialiser runs.  If it already reads 1 here, the pool was
// sized by the UNPATCHED code before we got to patch it, and the patched
// byte never governed the pool size -- which would show up later as a
// pool-B deadlock.
const BridgeDiagnostic kHoudini17Diagnostics[] = {
    {0x87aedc, "pool_b_count", 0},
};

}  // namespace

void ApplyBuildPatches(void* base) {
  ModuleView view;
  if (!FindModuleView(base, &view)) {
    error_print("no program headers for the bridge at %p -- nothing patched", base);
    return;
  }

  const std::string want_id = BridgeBuildId();
  const std::string have_id = ModuleBuildId(view);
  if (!have_id.empty()) {
    if (!want_id.empty() && want_id != have_id) {
      warn_print("bridge build id %s, patch table is for %s -- the byte checks decide",
                 have_id.c_str(), want_id.c_str());
    } else {
      info_print("bridge build id %s (%s)", have_id.c_str(), BridgeVersionString());
    }
  }

  PatchStats bytes;
  PatchStats strings;
  PatchStats trampolines;

  bytes.merge(ApplyPoolWorkspace(view));
  bytes.merge(ApplyRingPath(view));
  bytes.merge(ApplyVendorGate(view));
  strings.merge(ApplyGuestCpuinfoPath(view));
  strings.merge(ApplyCompanionName(view));
  trampolines.merge(ApplySyscallDispatch(view));

  info_print("patch summary: %d applied, %d already present, %d failed, %d/%d verified live",
             bytes.applied, bytes.already, bytes.failed, bytes.applied + bytes.already,
             bytes.applied + bytes.already);
  info_print("string summary: %d applied, %d already present, %d failed", strings.applied,
             strings.already, strings.failed);
  info_print("trampoline summary: %d applied, %d already present, %d failed", trampolines.applied,
             trampolines.already, trampolines.failed);

  LogBridgeDiagnostics(view, kHoudini17Diagnostics,
                       sizeof(kHoudini17Diagnostics) / sizeof(kHoudini17Diagnostics[0]));
}

const char* BridgeBuildId() {
  return "2747b95bd407148e139ca403d595f9f954561741";
}

const char* BridgeVersionString() {
  return "Intel Houdini 17.0.0_z.39885.g";
}

}  // namespace libnb
