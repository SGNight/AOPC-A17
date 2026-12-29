/*
 * The patch engine.
 *
 * It writes a handful of bytes into the already-mapped native bridge, and it
 * refuses to write any of them unless the byte it found is exactly the one
 * the unpatched build has there.  See include/nbtools/patchHex.h for why the
 * addressing and the mprotect() have to be done the way they are.
 *
 * The engine knows NOTHING about the translator: it takes a table of sites
 * and a module and writes the sites.  What a site MEANS lives in the file
 * of the patch it belongs to, under src/patches/<build>/.
 */

#include <cerrno>
#include <cstring>

#include <dlfcn.h>
#include <sys/mman.h>
#include <unistd.h>

#include <log.h>
#include <nbtools/patchHex.h>
#include <patches.h>

namespace libnb {

namespace {

uintptr_t PageSize() {
  static const uintptr_t kPage = static_cast<uintptr_t>(sysconf(_SC_PAGESIZE));
  return kPage;
}

uintptr_t PageDown(uintptr_t v, uintptr_t page) {
  return v & ~(page - 1);
}

// Write `len` bytes at `vaddr` and put the page's protection back.
//
// The page is made writable for the write and put back the way it was
// found, and the bytes are read back AFTER that: a write that is not
// visible in the mapping is not a patch, and the read-back is also the
// proof that the page really was writable.
//
// Returns false when the write did not happen or did not stick.
bool WriteBytes(const ModuleView& view, const ElfW(Phdr)* ph, uint32_t vaddr,
                const unsigned char* bytes, uint32_t len, const char* name) {
  uint8_t* addr = reinterpret_cast<uint8_t*>(view.base + vaddr);
  const uintptr_t page = PageSize();
  uintptr_t page_start = PageDown(reinterpret_cast<uintptr_t>(addr), page);

  // The protection that is put back is the PAGE's own, not the segment's.
  //
  // The segment's flags are what the ELF says the segment is, and the
  // page's are what the kernel did with it: a page that holds the end of
  // one segment and the start of the next carries the permissions of the
  // mapping it belongs to, which is not always the segment's.  Restoring
  // the segment's flags can therefore leave a page more open than it was
  // found -- or, on a future blob, less.
  int orig = PageProt(page_start);
  if (orig < 0) orig = ProtOf(ph->p_flags);
  const int want = orig | PROT_WRITE;

  if (want != orig && mprotect(reinterpret_cast<void*>(page_start), page, want) != 0) {
    error_print("%s: mprotect(%p, %lu, %d) failed: %s", name,
                reinterpret_cast<void*>(page_start), static_cast<unsigned long>(page), want,
                strerror(errno));
    return false;
  }

  memcpy(addr, bytes, len);

  if (want != orig) mprotect(reinterpret_cast<void*>(page_start), page, orig);

  if (memcmp(addr, bytes, len) != 0) {
    error_print("%s: vaddr 0x%x does not read back as the bytes that were written", name, vaddr);
    return false;
  }
  return true;
}

// The trampoline: thirteen bytes that turn a body into a jump to a function
// whose address is only known when the process runs.
//
//   50              push %rax
//   48 B8 <tgt64>   movabs $tgt, %rax
//   FF E0           jmp %rax
//
// The `push %rax` keeps the caller's %rax: the original body pushed it too
// and popped it into %rcx, and the dispatcher has to leave %rcx holding
// what the body would have.
//
// The jump is ABSOLUTE.  The shim and the translator are both in this
// process, but nothing says they are within 2 GB of each other, and a
// relative jump that does not reach would send every guest syscall to a
// wild address.
void WriteTrampoline(void* target, unsigned char* out) {
  out[0] = 0x50;
  out[1] = 0x48;
  out[2] = 0xB8;
  const uint64_t t = reinterpret_cast<uint64_t>(target);
  memcpy(out + 3, &t, sizeof(t));
  out[11] = 0xFF;
  out[12] = 0xE0;
}

}  // namespace

bool FindModuleView(void* base, ModuleView* view) {
  view->base = reinterpret_cast<uintptr_t>(base);
  view->found = false;
  view->addr = 0;
  view->phdr = nullptr;
  view->phnum = 0;
  return dl_iterate_phdr(FindModule, view) != 0 && view->found && view->phdr != nullptr;
}

PatchStats ApplyByteSites(const ModuleView& view, const PatchSite* sites, size_t count) {
  PatchStats stats;
  for (size_t i = 0; i < count; i++) {
    const PatchSite& s = sites[i];
    const ElfW(Phdr)* ph = SegmentFor(view, s.vaddr);
    if (ph == nullptr) {
      // Nothing here is mapped, so there is no address to write to and --
      // more importantly -- no address to READ either.  The read-back below
      // used to run over every site in the table, including this one, and
      // dereferenced base+vaddr: a wild read, and a SIGSEGV inside the
      // zygote's Runtime::Init.  That is the same class of failure as the
      // dl_iterate_phdr bug: a shim that kills the zygote does not look
      // like a crash in the shim, it looks like a device that boot-loops.
      error_print("%s: vaddr 0x%x is in no loaded segment -- not patching", s.name, s.vaddr);
      stats.add(SiteResult::kFailed);
      continue;
    }

    uint8_t* addr = reinterpret_cast<uint8_t*>(view.base + s.vaddr);
    const uint8_t cur = *addr;
    if (cur == s.replace) {
      stats.add(SiteResult::kAlready);
      info_print("%-14s already patched (0x%02x) at vaddr 0x%x -- %s", s.name, cur, s.vaddr, s.what);
      continue;
    }
    if (cur != s.expect) {
      stats.add(SiteResult::kFailed);
      error_print("%-14s byte at vaddr 0x%x is 0x%02x, expected 0x%02x -- wrong build, "
                  "not patching (%s)",
                  s.name, s.vaddr, cur, s.expect, s.what);
      continue;
    }

    const unsigned char bytes[1] = {s.replace};
    if (!WriteBytes(view, ph, s.vaddr, bytes, 1, s.name)) {
      stats.add(SiteResult::kFailed);
      continue;
    }
    stats.add(SiteResult::kApplied);
    info_print("%-14s 0x%02x -> 0x%02x at vaddr 0x%x -- %s", s.name, cur, s.replace, s.vaddr,
               s.what);
  }
  return stats;
}

// The strings: the same engine, for the rewrites that are more than one
// byte.
//
// A string is compared as a WHOLE and written as a WHOLE.  That is the
// whole point of the site: six separate byte writes can land on five of
// the six, and a path that is neither the old name nor the new one is
// worse than either -- the guest's cpuinfo is simply gone.
PatchStats ApplyStringSites(const ModuleView& view, const PatchStringSite* sites, size_t count) {
  PatchStats stats;
  for (size_t i = 0; i < count; i++) {
    const PatchStringSite& s = sites[i];
    const size_t len = strlen(s.expect);

    // The two strings have to be the same length: a different length would
    // move everything behind them in .rodata.
    if (len == 0 || strlen(s.replace) != len) {
      error_print("%s: '%s' and '%s' are not the same length -- the table is wrong", s.name,
                  s.expect, s.replace);
      stats.add(SiteResult::kFailed);
      continue;
    }

    const ElfW(Phdr)* ph = SegmentFor(view, s.vaddr);
    if (ph == nullptr) {
      error_print("%s: vaddr 0x%x is in no loaded segment -- not rewriting", s.name, s.vaddr);
      stats.add(SiteResult::kFailed);
      continue;
    }
    // The string has to be inside the segment: a string that runs past the
    // end of the mapping would be read past it, and the read below is a
    // wild read if the address is not mapped.
    if (s.vaddr + len > ph->p_vaddr + ph->p_memsz) {
      error_print("%s: the string at vaddr 0x%x runs past the end of its segment -- "
                  "not rewriting", s.name, s.vaddr);
      stats.add(SiteResult::kFailed);
      continue;
    }

    const unsigned char* addr = reinterpret_cast<const unsigned char*>(view.base + s.vaddr);
    if (memcmp(addr, s.replace, len) == 0) {
      stats.add(SiteResult::kAlready);
      info_print("%-14s already rewritten at vaddr 0x%x -- %s", s.name, s.vaddr, s.what);
      continue;
    }
    if (memcmp(addr, s.expect, len) != 0) {
      stats.add(SiteResult::kFailed);
      error_print("%-14s vaddr 0x%x does not hold '%s' -- wrong build, not rewriting (%s)",
                  s.name, s.vaddr, s.expect, s.what);
      continue;
    }

    if (!WriteBytes(view, ph, s.vaddr, reinterpret_cast<const unsigned char*>(s.replace),
                    static_cast<uint32_t>(len), s.name)) {
      stats.add(SiteResult::kFailed);
      continue;
    }
    stats.add(SiteResult::kApplied);
    info_print("%-14s '%s' -> '%s' at vaddr 0x%x -- %s", s.name, s.expect, s.replace, s.vaddr,
               s.what);
  }
  return stats;
}

// The trampolines: the same engine, for the bodies whose replacement is a
// jump to an address that is only known when the process runs.
PatchStats ApplyTrampolineSites(const ModuleView& view, const TrampolineSite* sites,
                                 size_t count) {
  PatchStats stats;
  for (size_t i = 0; i < count; i++) {
    const TrampolineSite& s = sites[i];
    const ElfW(Phdr)* ph = SegmentFor(view, s.vaddr);
    if (ph == nullptr) {
      error_print("%s: vaddr 0x%x is in no loaded segment -- not patching", s.name, s.vaddr);
      stats.add(SiteResult::kFailed);
      continue;
    }

    uint8_t* addr = reinterpret_cast<uint8_t*>(view.base + s.vaddr);
    unsigned char tramp[13];
    WriteTrampoline(s.target, tramp);

    // The body must be the one this build has.  A body that is neither the
    // expected bytes nor the trampoline means the build is not the one the
    // table was written for, and a jump into the wrong place is a wild
    // jump -- so nothing is written.
    if (memcmp(addr, s.expect, s.expect_len) != 0) {
      if (memcmp(addr, tramp, sizeof(tramp)) == 0) {
        stats.add(SiteResult::kAlready);
        info_print("%-14s already patched at vaddr 0x%x -- %s", s.name, s.vaddr, s.what);
      } else {
        stats.add(SiteResult::kFailed);
        error_print("%-14s the bytes at vaddr 0x%x are not the ones this build has "
                    "-- wrong build, not patching (%s)",
                    s.name, s.vaddr, s.what);
      }
      continue;
    }

    if (!WriteBytes(view, ph, s.vaddr, tramp, sizeof(tramp), s.name)) {
      stats.add(SiteResult::kFailed);
      continue;
    }
    stats.add(SiteResult::kApplied);
    info_print("%-14s vaddr 0x%x now jumps to %p -- %s", s.name, s.vaddr, s.target, s.what);
  }
  return stats;
}

void LogBridgeDiagnostics(const ModuleView& view, const BridgeDiagnostic* diags, size_t count) {
  for (size_t i = 0; i < count; i++) {
    uint32_t value = 0;
    if (!ReadGlobal(view, diags[i].vaddr, &value)) {
      warn_print("%s: vaddr 0x%x is not a readable global -- skipped", diags[i].name,
                 diags[i].vaddr);
      continue;
    }
    if (value == diags[i].expect_pre_init) {
      info_print("%-14s = 0x%x (expected before initialize: 0x%x)", diags[i].name, value,
                 diags[i].expect_pre_init);
    } else {
      warn_print("%-14s = 0x%x, expected 0x%x before initialize -- the bridge already "
                 "initialised its pools BEFORE the patch was applied, so the patched byte "
                 "never governed the pool size",
                 diags[i].name, value, diags[i].expect_pre_init);
    }
  }
}

}  // namespace libnb
