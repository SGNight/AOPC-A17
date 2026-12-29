/*
 * The contract between the shim, the engine and the per-build patches.
 *
 * libnb is a shim: it loads the real native bridge, patches a few bytes of
 * it in memory, and then forwards every ART callback to it.  WHICH bytes are
 * patched depends on the bridge build, so the patches live in their own
 * files, under src/patches/<build>/, and this header is the contract
 * between the engine and those files.
 *
 * The shape of the tree:
 *
 *   include/patches.h              this contract
 *   src/patch_engine.cpp            the engine: it writes a site, and nothing else
 *   src/patches/<build>/             one file per patch, with what it does and why
 *   src/patches/<build>/build.cpp   the manifest: the build's id, and its patches
 *
 * A patch file holds a TABLE of sites and a function that applies it.  The
 * engine knows nothing about the translator; the patch file knows everything
 * about its own patch.  A new Intel build gets a new directory, and the old
 * one stays where it is.
 */

#ifndef LIBNB_PATCHES_H_
#define LIBNB_PATCHES_H_

#include <link.h>

#include <cstddef>
#include <cstdint>

// NOTE: nativebridge.h is NOT included here.  Nothing in this header needs
// it -- the patch table is plain data -- and it pulls in <jni.h>, which would
// drag the JNI headers into the host regression test as well.

namespace libnb {

// One byte to patch in the loaded bridge.
struct PatchSite {
  uint32_t vaddr;     // virtual address inside the bridge image
  uint8_t expect;     // the byte the UNPATCHED build has there
  uint8_t replace;    // the byte to write
  const char* name;   // short id, for the log
  const char* what;   // what the byte does, for the log
};

// One STRING to rewrite in the loaded bridge.
//
// The byte sites above cannot carry this.  A rewrite in the blob is a
// SEVEN byte string ("houdini") of which six bytes change, and six
// separate byte writes can land on five of the six -- which leaves a path
// that is neither the old name nor the new one, and the guest's cpuinfo
// is gone with no visible cause.
//
// A string site is compared as a WHOLE and written as a WHOLE: either the
// blob carries the old string and it becomes the new one, or nothing is
// written at all.  The two strings have to be the same length, or
// everything behind them in .rodata would move.
struct PatchStringSite {
  uint32_t vaddr;        // virtual address inside the bridge image
  const char* expect;    // the string the UNPATCHED build has there
  const char* replace;   // the string to write (the same length)
  const char* name;      // short id, for the log
  const char* what;      // what the string does, for the log
};

// One TRAMPOLINE: a body in the bridge whose replacement is a jump to a
// function whose address is only known at run time.
//
// The fixed-byte sites above cannot carry this: the replacement is an
// ABSOLUTE address (the shim and the translator are in the same process,
// that does not reach would send every guest syscall to a wild address).
struct TrampolineSite {
  uint32_t vaddr;            // virtual address inside the bridge image
  uint32_t expect_len;       // how many bytes the UNPATCHED build has there
  const unsigned char* expect;
  void* target;              // the function the trampoline jumps to
  const char* name;          // short id, for the log
  const char* what;          // what the body does, for the log
};

// A global in the bridge whose value proves a patch took effect.
// The engine reads it right after the module is loaded and logs it.
struct BridgeDiagnostic {
  uint32_t vaddr;
  const char* name;
  uint32_t expect_pre_init;  // the value it must have before initialize()
};

// What the engine did with one site.
enum class SiteResult {
  kApplied,   // the byte was written
  kAlready,   // the byte already carried the replacement
  kFailed,    // the byte carried neither -> wrong build, nothing written
};

// The counts of a run of sites.
struct PatchStats {
  int applied = 0;
  int already = 0;
  int failed = 0;

  void add(SiteResult r) {
    if (r == SiteResult::kApplied) {
      applied++;
    } else if (r == SiteResult::kAlready) {
      already++;
    } else {
      failed++;
    }
  }

  void merge(const PatchStats& other) {
    applied += other.applied;
    already += other.already;
    failed += other.failed;
  }
};

// The module being patched, found through dl_iterate_phdr().
//
// The FIELDS are copied out of the callback's argument, and the pointer to
// the argument is NOT kept: bionic's do_dl_iterate_phdr() builds its
// dl_phdr_info on its own stack frame, so the pointer is only valid while
// the callback runs.  Keeping it and reading it afterwards reads whatever
// the stack holds by then -- and that is what killed the zygote once.
// See include/nbtools/patchHex.h.
struct ModuleView {
  uintptr_t base = 0;
  bool found = false;
  uintptr_t addr = 0;                 // dlpi_addr: the load bias
  const ElfW(Phdr)* phdr = nullptr;   // dlpi_phdr
  size_t phnum = 0;                   // dlpi_phnum
};

// --- the engine ------------------------------------------------------------
//
// It knows nothing about the translator.  It takes a table of sites and a
// module, and it writes the sites whose byte is the one the table expects.

bool FindModuleView(void* base, ModuleView* view);

PatchStats ApplyByteSites(const ModuleView& view, const PatchSite* sites, size_t count);
PatchStats ApplyStringSites(const ModuleView& view, const PatchStringSite* sites, size_t count);
PatchStats ApplyTrampolineSites(const ModuleView& view, const TrampolineSite* sites, size_t count);

// Read the build's diagnostic globals and log them.
void LogBridgeDiagnostics(const ModuleView& view, const BridgeDiagnostic* diags, size_t count);

// --- the build -------------------------------------------------------------
//
// Implemented by src/patches/<build>/build.cpp: the build's id, its version,
// and the patches it carries, in the order they are applied.
void ApplyBuildPatches(void* base);
const char* BridgeBuildId();
const char* BridgeVersionString();

}  // namespace libnb

#endif  // LIBNB_PATCHES_H_
