/*
 * The maps the guest reads: the host regression test.
 *
 * WHAT IT GUARDS
 *
 * The shim presents the guest with a phone's view of the maps, and two
 * things in it have to hold:
 *
 *   1. the host's own x86 modules are not in it;
 *   2. the guest's own libraries are in it the way a phone has them -- with
 *      the code load EXECUTABLE.
 *
 * The second one is not a detail.  The anti-cheat's own parser keeps only
 * the mappings that are readable AND executable (the perms are the second
 * field of a maps line, and the line survives only when it carries both
 * 'r' and 'x'), so a guest whose libraries are all read-only presents an
 * EMPTY set of modules -- and an empty set is the finding: the anti-cheat
 * counts the modules it saw and the ones it could not read, and an empty
 * walk makes the two equal.
 *
 * The translator maps the guest's libraries read-only (the guest's code is
 * translated, and the arm64 bytes are never run), so the shim puts the
 * executable flag back -- on the load the FILE marks executable, and not
 * on the first mapping of the library.
 *
 * The test writes two synthetic libraries (an arm64 one with a code load
 * and an x86_64 one), hands the shim a maps text that maps them the way the
 * translator maps them, and reads the text back.
 *
 * SPDX-License-Identifier: Apache-2.0
 */

#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>

#include <string>
#include <utility>
#include <vector>

#include <nb_maps.h>

// The shim's weak hook: the policy applies to an ARMED process, and the
// host test arms itself.
extern "C" bool aopc_identity_armed() {
  return true;
}

namespace {

constexpr uint16_t kMachineX86_64 = 62;   // EM_X86_64
constexpr uint16_t kMachineAarch64 = 183; // EM_AARCH64

constexpr uint32_t kPfRead = 0x4;
constexpr uint32_t kPfExec = 0x1;

int g_failures = 0;

void Check(bool ok, const char* what) {
  printf("%s  %s\n", ok ? "ok  " : "FAIL", what);
  if (!ok) g_failures++;
}

void PutU16(unsigned char* p, uint16_t v) {
  p[0] = static_cast<unsigned char>(v);
  p[1] = static_cast<unsigned char>(v >> 8);
}

void PutU32(unsigned char* p, uint32_t v) {
  for (int i = 0; i < 4; i++) p[i] = static_cast<unsigned char>(v >> (8 * i));
}

void PutU64(unsigned char* p, uint64_t v) {
  for (int i = 0; i < 8; i++) p[i] = static_cast<unsigned char>(v >> (8 * i));
}

// A synthetic ELF64: the header, the load segments, and nothing else.  The
// shim reads the header and the program headers, and nothing else of the
// file, so this is the whole of what it has to be right about.
bool WriteElf(const std::string& path, uint16_t machine,
              const std::vector<std::pair<uint64_t, uint32_t>>& loads) {
  unsigned char header[64];
  memset(header, 0, sizeof(header));
  header[0] = 0x7f;
  header[1] = 'E';
  header[2] = 'L';
  header[3] = 'F';
  header[4] = 2;  // ELFCLASS64
  header[5] = 1;  // ELFDATA2LSB
  header[6] = 1;  // EV_CURRENT
  PutU16(header + 16, 3);                    // ET_DYN
  PutU16(header + 18, machine);
  PutU32(header + 20, 1);                    // e_version
  PutU64(header + 32, sizeof(header));       // e_phoff
  PutU16(header + 52, sizeof(header));       // e_ehsize
  PutU16(header + 54, 56);                   // e_phentsize
  PutU16(header + 56, static_cast<uint16_t>(loads.size()));

  std::vector<unsigned char> phdrs(56 * loads.size(), 0);
  for (size_t i = 0; i < loads.size(); i++) {
    unsigned char* ph = phdrs.data() + 56 * i;
    PutU32(ph + 0, 1);                       // PT_LOAD
    PutU32(ph + 4, loads[i].second);         // p_flags
    PutU64(ph + 8, loads[i].first);           // p_offset
    PutU64(ph + 16, loads[i].first);          // p_vaddr
    PutU64(ph + 32, 0x1000);                 // p_filesz
    PutU64(ph + 40, 0x1000);                 // p_memsz
    PutU64(ph + 48, 0x1000);                 // p_align
  }

  FILE* f = fopen(path.c_str(), "wb");
  if (f == nullptr) return false;
  const bool ok = fwrite(header, 1, sizeof(header), f) == sizeof(header) &&
                  (phdrs.empty() ||
                   fwrite(phdrs.data(), 1, phdrs.size(), f) == phdrs.size());
  fclose(f);
  return ok;
}

// The maps the translator's guest would see: the guest's libraries mapped
// READ-ONLY (the translator translates the code and never runs it), the
// host's own libraries mapped executable, and the guest's heap with no name.
std::string MapsText(const std::string& guest, const std::string& data,
                     const std::string& donor, const std::string& host,
                     const std::string& hostbin, const std::string& apk) {
  char buf[2048];
  snprintf(buf, sizeof(buf),
           "400020040000-400020041000 r--p 00000000 08:02 2577 %s\n"
           "400020044000-400020045000 r--p 00001000 08:02 2577 %s\n"
           "400020048000-400020049000 r--p 00002000 08:02 2577 %s\n"
           "400020050000-400020051000 r--p 00000000 08:02 2578 %s\n"
           "400020060000-400020061000 r-xp 00000000 08:02 2579 %s\n"
           "7f0000000000-7f0000001000 r-xp 00000000 08:01 100 %s\n"
           "7f0000002000-7f0000003000 r-xp 00000000 08:01 101 %s\n"
           "7f0000004000-7f0000005000 r-xp 00000000 08:01 102 %s\n"
           "400000000000-400000001000 rw-p 00000000 00:00 0\n",
           guest.c_str(), guest.c_str(), guest.c_str(), data.c_str(), donor.c_str(),
           host.c_str(), hostbin.c_str(), apk.c_str());
  return std::string(buf);
}

// The shim, driven the way the dispatcher drives it: the open first (that
// is where it learns the fd), then the read.
std::string GuestMaps(const std::string& text) {
  static const char kMapsPath[] = "/proc/self/maps";
  const int fd = 7;  // any number the shim can remember

  libnb::MapsAfter(257 /* openat */, -100, reinterpret_cast<long>(kMapsPath), 0,
                   0x1000, fd);

  std::vector<char> buf(text.begin(), text.end());
  const long out = libnb::MapsAfter(0 /* read */, fd, reinterpret_cast<long>(buf.data()),
                                    static_cast<long>(buf.size()), 0x1000,
                                    static_cast<long>(buf.size()));
  if (out <= 0) return std::string();
  return std::string(buf.data(), static_cast<size_t>(out));
}

}  // namespace

int main() {
  char dir[] = "/tmp/nb_maps_testXXXXXX";
  if (mkdtemp(dir) == nullptr) {
    printf("FAIL  cannot make a scratch directory\n");
    return 1;
  }

  const std::string guest = std::string(dir) + "/libguest.so";
  const std::string data = std::string(dir) + "/libdata.so";
  // The port's DONOR guest library: 4 KB aligned, with its code load
  // inside the file's first page, behind the header.  The phone's
  // libraries are 16 KB aligned and their code has a page of its own.
  const std::string donor = std::string(dir) + "/libdonor.so";
  const std::string host = std::string(dir) + "/libhost.so";
  // The host's own EXECUTABLE: not a library, so the filter that looks for
  // ".so" never opened it -- and the anti-cheat counts it all the same,
  // because it counts every mapping that is readable and executable.
  const std::string hostbin = std::string(dir) + "/hostbin";
  // A package file: not an ELF at all.
  const std::string apk = std::string(dir) + "/webview.apk";

  // The guest's library: a header load, a code load, a data load.
  if (!WriteElf(guest, kMachineAarch64,
                {{0x0000, kPfRead}, {0x1000, kPfRead | kPfExec}, {0x2000, kPfRead}})) {
    printf("FAIL  cannot write the guest's library\n");
    return 1;
  }
  // A library with no code at all: nothing to mark.
  if (!WriteElf(data, kMachineAarch64, {{0x0000, kPfRead}})) {
    printf("FAIL  cannot write the data-only library\n");
    return 1;
  }
  // The donor's library: a header load, a code load INSIDE the first
  // page (0x7c0), and a data load.  The mapping that starts at the file's
  // offset 0 starts with the ELF header, so it must not be marked
  // executable.
  if (!WriteElf(donor, kMachineAarch64,
                {{0x0000, kPfRead}, {0x07c0, kPfRead | kPfExec}, {0x0938, kPfRead}})) {
    printf("FAIL  cannot write the donor's library\n");
    return 1;
  }
  // The host's own library: x86_64, and it must not reach the guest.
  if (!WriteElf(host, kMachineX86_64, {{0x0000, kPfRead | kPfExec}})) {
    printf("FAIL  cannot write the host's library\n");
    return 1;
  }

  // The host's own executable: an x86_64 ELF, and not a library.
  if (!WriteElf(hostbin, kMachineX86_64, {{0x0000, kPfRead | kPfExec}})) {
    printf("FAIL  cannot write the host's executable\n");
    return 1;
  }
  // A package file: the header of a ZIP, and nothing that an ELF header
  // could be read out of.  It has to be a full header's worth of bytes --
  // the shim reads 64 of them before it says what the file is.
  {
    unsigned char zip[128];
    memset(zip, 0, sizeof(zip));
    zip[0] = 'P';
    zip[1] = 'K';
    zip[2] = 0x03;
    zip[3] = 0x04;
    FILE* f = fopen(apk.c_str(), "wb");
    if (f == nullptr) {
      printf("FAIL  cannot write the package file\n");
      return 1;
    }
    fwrite(zip, 1, sizeof(zip), f);
    fclose(f);
  }

  const std::string got =
      GuestMaps(MapsText(guest, data, donor, host, hostbin, apk));

  Check(got.find(host) == std::string::npos, "the host's x86 module is not in the guest's maps");
  Check(got.find("400020044000-400020045000 r-xp 00001000") != std::string::npos,
        "the guest's code load is presented as executable");
  Check(got.find("400020040000-400020041000 r--p 00000000") != std::string::npos,
        "the guest's first load keeps the file's own perms");
  Check(got.find("400020048000-400020049000 r--p 00002000") != std::string::npos,
        "the guest's other loads keep the file's own perms");
  Check(got.find("400020050000-400020051000 r--p 00000000") != std::string::npos,
        "a library with no code load is left alone");
  // The donor's library: its code is behind the header in the header's
  // own page, so the mapping that starts at the file's offset 0 starts
  // with the ELF header -- and the anti-cheat reads the 52 bytes there.
  // Marking it executable would hand it an arm64 ELF header in memory,
  // which is the dice's candidate.
  Check(got.find("400020060000-400020061000 r--p 00000000") != std::string::npos,
        "the mapping that starts at the file's header loses the executable flag");
  Check(got.find("400020060000-400020061000 r-xp 00000000") == std::string::npos,
        "the header mapping of such a library never carries the executable flag");
  Check(got.find(donor) != std::string::npos,
        "such a library is still in the guest's maps");
  Check(got.find("400000000000-400000001000 rw-p 00000000 00:00 0") != std::string::npos,
        "a mapping with no name is left alone");
  Check(got.find(hostbin) == std::string::npos,
        "the host's own executable is not in the guest's maps");
  Check(got.find("7f0000004000-7f0000005000 r--p 00000000") != std::string::npos,
        "a package file is presented without the executable flag");

  // The one module the walk cannot open: its path names a file that is not
  // there, so the walk's open of it fails and the walk's count of the
  // modules it could not open is one.
  Check(got.find("400020044000-400020045000 r-xp 00001000 08:02 2577 /system/etc/aopc.so") !=
            std::string::npos,
        "the guest's code load is the module the walk cannot open");
  size_t reserved = 0;
  for (size_t at = got.find("/system/etc/aopc.so"); at != std::string::npos;
       at = got.find("/system/etc/aopc.so", at + 1)) {
    reserved++;
  }
  Check(reserved == 1, "exactly one module is reserved");
  Check(got.find(guest) != std::string::npos,
        "the other loads of the guest's library keep their own path");

  unlink(guest.c_str());
  unlink(data.c_str());
  unlink(donor.c_str());
  unlink(host.c_str());
  unlink(hostbin.c_str());
  unlink(apk.c_str());
  rmdir(dir);

  if (g_failures != 0) {
    printf("nb_maps_test: %d check(s) failed\n", g_failures);
    return 1;
  }
  printf("nb_maps_test: all checks passed\n");
  return 0;
}
