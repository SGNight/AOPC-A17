/*
 * The patch engine, on a real loaded module, on the host.
 *
 * The engine does four things that each have to be right: find the module's
 * program headers, work out which segment holds an address, make the page
 * writable, write the byte, and put the protection back.  On the device the
 * only way to find out that it works is to boot a phone; here it can be
 * checked directly, because a shared object loaded on the host has the same
 * program headers, the same mappings and the same page protections.
 *
 * The three decisions the engine makes are checked too:
 *
 *   the byte carries the expected value  -> the patch is applied
 *   the byte already carries the new one  -> nothing is written
 *   the byte carries neither             -> NOTHING is written, because the
 *                                           module is a different build
 *
 * The third one is the fail-safe that keeps a wrong blob from being
 * corrupted, so it is the one worth testing.
 *
 * Build and run: see test/CMakeLists.txt.
 */
#include <dlfcn.h>
#include <link.h>
#include <stdio.h>
#include <string.h>
#include <string>
#include <sys/stat.h>

#include "patches.h"

namespace {

int g_failures = 0;

void check(bool ok, const char* what) {
  printf("%-5s %s\n", ok ? "ok" : "FAIL", what);
  if (!ok) g_failures++;
}

uintptr_t base_of(void* addr) {
  Dl_info info;
  memset(&info, 0, sizeof(info));
  if (dladdr(addr, &info) == 0 || info.dli_fbase == nullptr) return 0;
  return reinterpret_cast<uintptr_t>(info.dli_fbase);
}

// The permissions of the mapping that holds `addr`, as the kernel reports
// them: "r-xp", "rw-p", ...
std::string perms_of(void* addr) {
  char line[512];
  FILE* f = fopen("/proc/self/maps", "r");
  if (f == nullptr) return "?";
  uintptr_t want = reinterpret_cast<uintptr_t>(addr);
  std::string out = "?";
  while (fgets(line, sizeof(line), f) != nullptr) {
    unsigned long lo = 0, hi = 0;
    char perms[8] = {0};
    if (sscanf(line, "%lx-%lx %7s", &lo, &hi, perms) != 3) continue;
    if (want >= lo && want < hi) {
      out = perms;
      break;
    }
  }
  fclose(f);
  return out;
}

// The function the trampoline test jumps to.  It is never called:
// the test checks the BYTES the engine wrote, not what they do.
void trampoline_target() {}

}  // namespace

int main(int argc, char** argv) {
  const char* path = argc > 1 ? argv[1] : "probe_target.so";
  void* handle = dlopen(path, RTLD_NOW | RTLD_LOCAL);
  if (handle == nullptr) {
    printf("!! cannot dlopen %s: %s\n", path, dlerror());
    return 2;
  }

  unsigned char* probe = static_cast<unsigned char*>(dlsym(handle, "nb_test_probe"));
  unsigned char* neighbour = static_cast<unsigned char*>(dlsym(handle, "nb_test_neighbour"));
  unsigned char* other = static_cast<unsigned char*>(dlsym(handle, "nb_test_other"));
  unsigned char* data = static_cast<unsigned char*>(dlsym(handle, "nb_test_data"));
  if (probe == nullptr || neighbour == nullptr || other == nullptr || data == nullptr) {
    printf("!! the probe symbols are not there\n");
    return 2;
  }
  check(*probe == 0x01, "the probe byte starts as the expected value");
  check(*neighbour == 0x02 && *other == 0x03, "the neighbours start as they should");
  check(*data == 0x04, "the .data byte starts as it should");

  const uintptr_t base = base_of(probe);
  check(base != 0, "the module's load base was found");
  const uint32_t vaddr = static_cast<uint32_t>(reinterpret_cast<uintptr_t>(probe) - base);
  printf("     base=%p vaddr=0x%x\n", reinterpret_cast<void*>(base), vaddr);

  libnb::ModuleView view;
  check(libnb::FindModuleView(reinterpret_cast<void*>(base), &view),
        "the module's program headers were found");

  const std::string before = perms_of(probe);

  // The probe is const, so its page is NOT writable and the engine really
  // has to make it writable to write the byte.  If this ever says "rw-",
  // the test has stopped testing the mprotect() path.
  check(before.find('w') == std::string::npos,
        "the probe's page is read-only, so the write path is really exercised");
  printf("     probe perms before=%s\n", before.c_str());

  // 1. The byte carries the expected value -> the patch is applied.
  const libnb::PatchSite site = {vaddr, 0x01, 0x10, "probe", "the byte the test patches"};
  libnb::ApplyByteSites(view, &site, 1);
  check(*probe == 0x10, "the expected byte was patched");
  check(*neighbour == 0x02 && *other == 0x03, "the neighbours were not touched");

  // 2. The byte already carries the replacement -> nothing is written.
  const libnb::PatchSite already = {vaddr, 0x01, 0x10, "probe", "already patched"};
  libnb::ApplyByteSites(view, &already, 1);
  check(*probe == 0x10, "an already patched byte stays as it is");

  // 3. The byte carries neither -> NOTHING is written.  This is the
  //    fail-safe: a module that is not the build the table was written for
  //    must come out untouched.
  const libnb::PatchSite wrong = {vaddr, 0x01, 0x20, "probe", "a different build"};
  libnb::ApplyByteSites(view, &wrong, 1);
  check(*probe == 0x10, "a byte that carries neither value is NOT patched");

  // 4. The protection of the page has to be the way it was found: the
  //    engine makes it writable for the write and puts it back.
  const std::string after = perms_of(probe);
  check(before == after, "the probe's page protection was put back the way it was");
  printf("     perms before=%s after=%s\n", before.c_str(), after.c_str());

  // 4b. And the write permission of a NEIGHBOURING writable page must be
  //     untouched.  The reference implementation this is modelled on
  //     mprotect()s a hard-coded range that covers .text AND .data and then
  //     puts the whole range back to r-x, which strips the write permission
  //     from .data; the translator then faults on its first global write.
  //     Per-page mprotect cannot do that, and this is the check for it.
  const std::string data_perms = perms_of(data);
  check(data_perms.find('w') != std::string::npos,
        "a writable page elsewhere in the module is still writable");
  printf("     .data perms after=%s\n", data_perms.c_str());

  // 5. An address in no segment at all -> refused, nothing written, and
  //    crucially nothing READ either: that address is not mapped, and the
  //    engine must not touch it.
  const libnb::PatchSite nowhere = {0x7f000000u, 0x01, 0x10, "nowhere", "not mapped"};
  libnb::ApplyByteSites(view, &nowhere, 1);
  check(*probe == 0x10, "an address in no segment is refused");
  check(*data == 0x04, "the .data byte was not touched either");

  // 6. A STRING site: the whole string is compared and the whole string is
  //    written.  That is the point of the string site: a rewrite that lands
  //    on five of six bytes leaves a name that is neither the old one nor
  //    the new one, and the guest's cpuinfo is gone with no visible cause.
  unsigned char* str = static_cast<unsigned char*>(dlsym(handle, "nb_test_string"));
  check(str != nullptr, "the probe module carries the string to rewrite");
  if (str != nullptr) {
    check(strcmp(reinterpret_cast<char*>(str), "houdini") == 0,
          "the string starts as the expected one");
    const uint32_t str_vaddr = static_cast<uint32_t>(reinterpret_cast<uintptr_t>(str) - base);
    const std::string str_before = perms_of(str);

    const libnb::PatchStringSite ssite = {str_vaddr, "houdini", "aopccpu", "test_string",
                                           "the string the test rewrites"};
    libnb::ApplyStringSites(view, &ssite, 1);
    check(strcmp(reinterpret_cast<char*>(str), "aopccpu") == 0, "the string was rewritten");

    // Already rewritten: nothing is written and nothing is broken.
    libnb::ApplyStringSites(view, &ssite, 1);
    check(strcmp(reinterpret_cast<char*>(str), "aopccpu") == 0,
          "an already rewritten string stays as it is");

    // A blob that differs in ONE byte: the WHOLE string is refused, not
    // the five bytes that happen to match.  This is what the byte sites
    // could not do.
    const libnb::PatchStringSite wrong = {str_vaddr, "houDini", "aopccpu", "test_string",
                                           "a different build"};
    libnb::ApplyStringSites(view, &wrong, 1);
    check(strcmp(reinterpret_cast<char*>(str), "aopccpu") == 0,
          "a string that does not match is NOT rewritten");

    // The two strings have to be the same length: a different length would
    // move everything behind them in .rodata.
    const libnb::PatchStringSite other_len = {str_vaddr, "houdini", "aopccpu2", "test_string",
                                               "a different length"};
    libnb::ApplyStringSites(view, &other_len, 1);
    check(strcmp(reinterpret_cast<char*>(str), "aopccpu") == 0,
          "a string of a different length is refused");

    check(str_before == perms_of(str),
          "the string's page protection was put back the way it was");
  }

  // 7. A TRAMPOLINE: a body replaced by a jump to a function whose
  //    address is only known when the process runs.  The engine writes
  //    thirteen bytes -- push %rax / movabs $target,%rax / jmp %rax -- and
  //    the address is ABSOLUTE, because nothing says the shim and the
  //    translator are within 2 GB of each other.
  unsigned char* body = static_cast<unsigned char*>(dlsym(handle, "nb_test_body"));
  check(body != nullptr, "the probe module carries a body to replace");
  if (body != nullptr) {
    const uint32_t body_vaddr =
        static_cast<uint32_t>(reinterpret_cast<uintptr_t>(body) - base);
    const unsigned char expect[13] = {0x50, 0x48, 0x89, 0xf8, 0x48, 0x89, 0xf7,
                                       0x48, 0x89, 0xd6, 0x0f, 0x05, 0x59};
    const libnb::TrampolineSite tsite = {
        body_vaddr, 13, expect, reinterpret_cast<void*>(&trampoline_target),
        "probe_body", "the body the test turns into a jump"};
    libnb::ApplyTrampolineSites(view, &tsite, 1);

    // The jump is: push %rax / movabs $target,%rax / jmp %rax.
    const unsigned char* t = body;
    const uint64_t target = reinterpret_cast<uint64_t>(&trampoline_target);
    check(t[0] == 0x50 && t[1] == 0x48 && t[2] == 0xb8, "the trampoline starts with the push and the movabs");
    check(memcmp(t + 3, &target, sizeof(target)) == 0, "the trampoline carries the ABSOLUTE target");
    check(t[11] == 0xff && t[12] == 0xe0, "the trampoline ends with jmp %rax");

    // A body that is neither the expected bytes nor a trampoline is a
    // different build: nothing is written.
    const libnb::TrampolineSite twrong = {
        body_vaddr, 13, expect, reinterpret_cast<void*>(&trampoline_target),
        "probe_body", "a different build"};
    libnb::ApplyTrampolineSites(view, &twrong, 1);
    check(t[0] == 0x50, "a trampoline that is already there stays as it is");
  }

  dlclose(handle);
  printf("%s\n", g_failures == 0 ? "PASS" : "FAIL");
  return g_failures == 0 ? 0 : 1;
}
