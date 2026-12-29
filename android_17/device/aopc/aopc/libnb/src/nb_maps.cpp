/*
 * nb_maps.cpp -- the maps the guest reads, without the host's x86 modules.
 *
 * WHAT THIS IS
 *
 * The port runs two architectures in one process: the host's x86_64 code
 * (the runtime, libc, the translator itself) and the guest's arm64 code (the
 * game).  A real phone has only the second one.  The anti-cheat walks
 * /proc/self/maps, asks every mapped file what architecture it is, and
 * calls the process x86 when too many of the answers are x86 -- on this
 * port 362 of them are, and they are the PORT's own libraries (measured:
 * docs/codm/92), so the verdict is UnknownX86.
 *
 * This file takes those mappings out of the maps the GUEST reads.  The
 * guest is the game and the anti-cheat; the host's own view of its maps is
 * not touched, and neither is the translator's.
 *
 * WHY IT IS HERE AND NOT IN THE KERNEL
 *
 * The kernel cannot tell the two readers apart: the guest's read of
 * /proc/self/maps and the translator's own read of /proc/<pid>/maps are the
 * same file, in the same task, under the same uid.  The translator needs
 * its own read -- it finds the host's libraries there and bridges the
 * guest's libc to them -- so a kernel filter that drops the x86 modules
 * takes the translator's read with it and the game dies inside libhoudini
 * (measured 2026-11-14: dead at t=2 s).
 *
 * The shim can tell them apart, but NOT by the path: the traced game
 * read its own maps under three names -- "/proc/self/maps",
 * "/proc/<pid>/maps" and "/proc/self/smaps" -- and the translator reads
 * the first-named-under-a-pid form itself.  What tells the two readers
 * apart is the CALL SITE: the translator's C library reads the maps at
 * one offset inside the translator's image, and the guest's calls come
 * through the translator's guest stubs, at any other offset.
 *
 * THE RULE
 *
 * A mapping is dropped when it is one the anti-cheat would count as an x86
 * module: a file whose ELF header says x86 (62) or i386 (3), or a path
 * that says "x86" in it (the port's ART keeps its caches under
 * .../dalvik-cache/x86_64/ and its oat under .../oat/x86_64/, and a
 * phone's say "arm64").
 *
 * Nothing is kept for the translator's sake.  The translator reads the
 * HOST's maps -- it opens "/proc/<pid>/maps", not "/proc/self/maps" --
 * so it finds its own libraries whatever the guest is told.  And the
 * translator's own image is an x86_64 ELF: the anti-cheat's first scan
 * counts every eligible module that is x86, and ONE hit is enough
 * (the library's own code, 0x28bec4: the machine 62 or 3 writes the
 * flag and the scan stops there).
 *
 * SPDX-License-Identifier: Apache-2.0
 */

#include "nb_maps.h"

#include <fcntl.h>
#include <unistd.h>

#include <cstdint>
#include <cstring>

#include <log.h>

// bionic exports this one: the zygote arms the fork of a listed package,
// and the flag says whether THIS process carries the identity.  It is a
// WEAK symbol on purpose -- an image whose libc does not have it gets no
// policy and no crash.
extern "C" __attribute__((weak)) bool aopc_identity_armed();

namespace libnb {
namespace {

// The syscall numbers, x86_64.
constexpr long kSysRead = 0;
constexpr long kSysOpen = 2;
constexpr long kSysOpenat = 257;
constexpr long kSysOpenat2 = 437;

// The ELF constants the shim reads out of a file's own header.
constexpr int kElfClass64 = 2;   // EI_CLASS: ELFCLASS64
constexpr uint32_t kPtLoad = 1;  // PT_LOAD
constexpr uint32_t kPfExec = 1;  // PF_X

// The machine types, as e_machine says them.
constexpr int kMachineX86 = 3;        // EM_386
constexpr int kMachineX86_64 = 62;    // EM_X86_64
constexpr int kMachineArm = 40;       // EM_ARM
constexpr int kMachineAarch64 = 183;  // EM_AARCH64
constexpr int kMachineNotElf = -2;    // a file that is not an ELF at all
constexpr int kMachineUnreadable = -1;  // a file that could not be read

// The translator's load bias.  The dispatcher hands the return address of
// the call site that made the syscall, and that address is inside the
// translator's image.
void* g_bridge_base = nullptr;

// The fds the guest has open for the maps, and whether each of them is the
// GUEST's own maps or the translator's.
//
// The table is BOUNDED, and that is the whole point of the "used" stamp:
// an fd number is handed out again as soon as the file behind it is
// closed, and the shim never sees the close (the translator's
// one-argument syscall body is not replaced).  So the table cannot grow
// for ever, and the entry that goes is the one that has not been read for
// the longest time.
//
// That is the difference between a policy that works and one that stops
// working silently: the guest's maps fd is read seventy times in a
// launch, and the fds of the files the app opened once are the ones that
// go.  A table that only ever grew would forget the guest's maps fd after
// sixteen other opens, and from then on the guest would read the host's
// x86 modules -- with no error anywhere.
struct MapsFd {
  int fd;
  bool guest;
  uint64_t used;  // when the fd was last seen
};
constexpr size_t kMaxMapsFds = 32;
MapsFd g_maps_fds[kMaxMapsFds];
uint64_t g_maps_clock = 0;

// What each mapped file is, cached.
//
// The answer is asked once per PATH, and the paths do not change while the
// process runs: the first read of the maps opens every file once, and the
// hundred reads after it are answered from here.
struct MachineEntry {
  uint64_t hash;
  int machine;        // 0 means "empty": no machine type is zero
  uint64_t exec_off;  // the file offset of the library's executable load
  bool has_exec;      // whether the file has an executable load at all
};
constexpr size_t kMachineCacheSize = 512;  // a power of two
MachineEntry g_machine_cache[kMachineCacheSize];

// How many of the guest's maps reads have been filtered, and how many
// lines the last one dropped.  The guest reads the maps seventy times in a
// launch, so the log says something once in a while and not once per read.
long g_maps_reads;
long g_maps_dropped_last;

// --- the small helpers ------------------------------------------------------

// Is this process one that carries the identity?  The zygote armed it, and
// the armed flag lives in this process's own libc.
bool Armed() {
  return aopc_identity_armed != nullptr && aopc_identity_armed();
}

uint64_t HashBytes(const char* data, size_t len) {
  uint64_t h = 1469598103934665603ULL;
  for (size_t i = 0; i < len; i++) {
    h ^= static_cast<unsigned char>(data[i]);
    h *= 1099511628211ULL;
  }
  return h ? h : 1;  // 0 is the empty slot
}

bool EndsWith(const char* path, size_t len, const char* suffix) {
  const size_t n = strlen(suffix);
  return len >= n && memcmp(path + len - n, suffix, n) == 0;
}

bool StartsWith(const char* path, size_t len, const char* prefix) {
  const size_t n = strlen(prefix);
  return len >= n && memcmp(path, prefix, n) == 0;
}

// The maps, by path.
//
// The file has more than one name, and the guest uses more than one of
// them: the traced game opened "/proc/self/maps" (nine times),
// "/proc/<pid>/maps" (its OWN pid, six times) and "/proc/self/smaps"
// (once).  "/proc/self/smaps" carries the same mappings as the maps, with
// more fields per line, so a walk of it finds the same modules.
bool IsMapsPath(const char* path) {
  const size_t len = strlen(path);
  if (!StartsWith(path, len, "/proc/")) return false;
  return EndsWith(path, len, "/maps") || EndsWith(path, len, "/smaps");
}

// Does this buffer hold the maps?
//
// The fd the guest opened the maps with is remembered, but the guest can
// CLOSE it -- and the shim never sees the close, because the translator's
// one-argument syscall body is not replaced -- so the number can be handed
// out again for something else entirely.  A read on that number is then
// somebody else's buffer, and rewriting it would move somebody else's bytes
// around.
//
// So the buffer is checked before it is touched: the maps start with an
// address range, and nothing else does.
bool LooksLikeMaps(const char* buf, long len) {
  if (len < 32) return false;
  int i = 0;
  // the start address
  while (i < len && buf[i] != ' ' && buf[i] != '-') {
    const char c = buf[i];
    if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'))) {
      return false;
    }
    i++;
  }
  if (i == 0 || i >= len || buf[i] != '-') return false;
  i++;
  // the end address
  int digits = 0;
  while (i < len && buf[i] != ' ') {
    const char c = buf[i];
    if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'))) {
      return false;
    }
    digits++;
    i++;
  }
  if (digits == 0) return false;
  // the permissions
  while (i < len && buf[i] == ' ') i++;
  int perms = 0;
  while (i < len && perms < 4) {
    const char c = buf[i];
    if (c != 'r' && c != 'w' && c != 'x' && c != '-' && c != 's' && c != 'p') return false;
    perms++;
    i++;
  }
  return perms == 4;
}

// The translator's own read of the maps, and the call site it makes.
//
// The two readers are told apart by WHERE the call comes from, not by
// what the file is called:
//
//   the translator's C library (libtcb.so, the one the host's own code
//   and the translator itself call through) reads the maps at THIS
//   offset inside the translator's image -- and it needs the host's own
//   libraries out of it, because the guest's libc is bridged to them;
//
//   the GUEST's own calls come through the translator's guest stubs, at
//   any other offset -- and the guest may ask for the very same file
//   under any of its names.
//
// So the path cannot be the discriminator: the traced game read its own
// maps as "/proc/self/maps", as "/proc/<pid>/maps" and as
// "/proc/self/smaps", and only the first of the three names was being
// filtered.  The call site is the discriminator.
constexpr unsigned long kTranslatorMapsSite = 0x2a5d37;

// Is this call the translator's own read of the maps?
bool IsTranslatorMapsCall(unsigned long site) {
  return site == kTranslatorMapsSite;
}

// The path field of a maps line: the sixth field, running to the end of the
// line.  A path may hold spaces of its own ("/memfd:jit-cache (deleted)"
// is ONE path), so it runs to the end and not to the next space.
const char* LinePath(const char* line, size_t len, size_t* out_len) {
  size_t i = 0;
  int field = 0;
  while (i < len) {
    while (i < len && (line[i] == ' ' || line[i] == '\t')) i++;
    const size_t start = i;
    while (i < len && line[i] != ' ' && line[i] != '\t') i++;
    if (i == start) break;
    field++;
    if (field == 6) {
      size_t end = len;
      while (end > start && (line[end - 1] == ' ' || line[end - 1] == '\t')) end--;
      *out_len = end - start;
      return line + start;
    }
  }
  *out_len = 0;
  return nullptr;
}

// The machine type of an ELF header.
int MachineFromHeader(const unsigned char* header) {
  if (header[0] != 0x7f || header[1] != 'E' || header[2] != 'L' || header[3] != 'F') {
    return kMachineNotElf;
  }
  return static_cast<int>(header[18]) | (static_cast<int>(header[19]) << 8);
}

// The little-endian numbers in an ELF header.  Everything the port runs is
// little-endian, and a big-endian file would be a different architecture
// anyway.
uint16_t ReadU16(const unsigned char* p) {
  return static_cast<uint16_t>(p[0]) | (static_cast<uint16_t>(p[1]) << 8);
}

uint32_t ReadU32(const unsigned char* p) {
  return static_cast<uint32_t>(p[0]) | (static_cast<uint32_t>(p[1]) << 8) |
         (static_cast<uint32_t>(p[2]) << 16) | (static_cast<uint32_t>(p[3]) << 24);
}

uint64_t ReadU64(const unsigned char* p) {
  return static_cast<uint64_t>(ReadU32(p)) |
         (static_cast<uint64_t>(ReadU32(p + 4)) << 32);
}

// What the shim needs to know about a mapped file: what architecture it is,
// and where its executable load sits.
struct FileElf {
  int machine;        // e_machine; kMachineUnreadable or kMachineNotElf
  uint64_t exec_off;  // the file offset of the first executable PT_LOAD
  bool has_exec;      // whether the file has an executable load at all
};

// The ELF header of a file, and the load that carries its code.
//
// The header of a file is at its offset 0, and the first mapping of a file
// has offset 0 -- so the header could be read out of the PROCESS itself,
// with no file I/O.  That is not done here: the mapping's address is not
// known at this point (the line is not parsed into its fields), and the
// file is what the anti-cheat's own file reader opens.
//
// The program headers are read as well, because they are what says WHICH
// load holds the code: the translator maps the guest's libraries read-only
// (the guest's code is translated, and the arm64 bytes are never run), and
// the maps the guest reads have to carry the executable flag back on the
// load the file itself marks executable.
FileElf FileElfOf(const char* path, size_t len) {
  FileElf out = {kMachineUnreadable, 0, false};

  char buf[1024];
  if (len >= sizeof(buf)) return out;
  memcpy(buf, path, len);
  buf[len] = '\0';

  const int fd = open(buf, O_RDONLY | O_CLOEXEC);
  if (fd < 0) return out;

  unsigned char header[64];
  const ssize_t n = pread(fd, header, sizeof(header), 0);
  if (n != static_cast<ssize_t>(sizeof(header))) {
    close(fd);
    return out;
  }

  out.machine = MachineFromHeader(header);
  if (out.machine == kMachineNotElf) {
    close(fd);
    return out;
  }

  // The program headers, and the load that carries the code.
  if (header[4] == kElfClass64) {
    const uint64_t phoff = ReadU64(header + 32);
    const unsigned phentsize = ReadU16(header + 54);
    const unsigned phnum = ReadU16(header + 56);
    if (phentsize >= 56 && phnum > 0 && phnum <= 256) {
      unsigned char ph[56];
      for (unsigned i = 0; i < phnum; i++) {
        const off_t at = static_cast<off_t>(phoff) + static_cast<off_t>(i) * phentsize;
        if (pread(fd, ph, sizeof(ph), at) != static_cast<ssize_t>(sizeof(ph))) break;
        const uint32_t type = ReadU32(ph);
        const uint32_t flags = ReadU32(ph + 4);
        if (type == kPtLoad && (flags & kPfExec) != 0) {
          out.exec_off = ReadU64(ph + 8);
          out.has_exec = true;
          break;
        }
      }
    }
  }

  close(fd);
  return out;
}

// The cached answer for a path.
FileElf ElfCached(uint64_t hash, bool* found) {
  const FileElf none = {kMachineUnreadable, 0, false};
  const size_t slot = hash & (kMachineCacheSize - 1);
  for (size_t i = 0; i < kMachineCacheSize; i++) {
    const MachineEntry& e = g_machine_cache[(slot + i) & (kMachineCacheSize - 1)];
    if (e.machine == 0) {
      *found = false;
      return none;
    }
    if (e.hash == hash) {
      *found = true;
      return FileElf{e.machine, e.exec_off, e.has_exec};
    }
  }
  *found = false;
  return none;
}

void ElfCachePut(uint64_t hash, const FileElf& elf) {
  const size_t slot = hash & (kMachineCacheSize - 1);
  for (size_t i = 0; i < kMachineCacheSize; i++) {
    MachineEntry& e = g_machine_cache[(slot + i) & (kMachineCacheSize - 1)];
    if (e.machine == 0 || e.hash == hash) {
      e.hash = hash;
      e.machine = elf.machine;
      e.exec_off = elf.exec_off;
      e.has_exec = elf.has_exec;
      return;
    }
  }
}

// The ELF of a path, from the cache or from the file.
FileElf ElfOfPath(const char* path, size_t len) {
  const uint64_t hash = HashBytes(path, len);
  bool found = false;
  const FileElf cached = ElfCached(hash, &found);
  if (found) return cached;
  const FileElf elf = FileElfOf(path, len);
  ElfCachePut(hash, elf);
  return elf;
}

// --- the fds -----------------------------------------------------------------

void RememberFd(int fd, bool guest) {
  for (MapsFd& e : g_maps_fds) {
    if (e.fd == fd) {
      e.guest = guest;
      return;
    }
  }
  // An empty slot (fd 0 is stdin, and is never the maps).
  for (MapsFd& e : g_maps_fds) {
    if (e.fd == 0) {
      e.fd = fd;
      e.guest = guest;
      e.used = ++g_maps_clock;
      return;
    }
  }
  // The table is full: the entry that has not been used for the longest
  // time goes.
  MapsFd* oldest = &g_maps_fds[0];
  for (MapsFd& e : g_maps_fds) {
    if (e.used < oldest->used) oldest = &e;
  }
  oldest->fd = fd;
  oldest->guest = guest;
  oldest->used = ++g_maps_clock;
}

bool FdIsGuest(int fd) {
  for (MapsFd& e : g_maps_fds) {
    if (e.fd == fd) {
      e.used = ++g_maps_clock;
      return e.guest;
    }
  }
  return false;
}

// A read of the maps that is NOT the guest's: the translator's own.
//
// It is logged a few times and no more, because the SITE is the number
// that tells the two readers apart -- and because it is the one number a
// reader of this file would want to check against the one above.
void LogForeignMapsRead(unsigned long site, int fd) {
  static int logged = 0;
  if (logged >= 4) return;
  logged++;
  info_print("a maps read that is not the guest's: fd=%d site=0x%lx", fd, site);
}

// --- the decision ------------------------------------------------------------

// Would the anti-cheat count this mapping as an x86 module?
//
// The rule is the anti-cheat's own: the eligible set is the mappings whose
// path ends with ".so" or ".oat", or starts with "/data/" or "/dev/", and
// what is counted is the file's architecture.
bool IsX86Mapping(const char* path, size_t len) {
  // NOTHING is kept for the translator's sake.
  //
  // The translator finds its own libraries in the HOST's maps: it opens
  // "/proc/<pid>/maps" and reads that file, and that read is not the one
  // this file rewrites -- the guest opens "/proc/self/maps", and the two
  // are told apart by the path (see IsGuestMapsPath).  So the translator
  // still finds itself, whatever the guest sees.
  //
  // The translator's own image is an x86_64 ELF, and the anti-cheat's
  // scan 1 counts every eligible module that is x86 -- ONE is enough:
  // the flag goes up on the first hit (measured: the library's own code,
  // 0x28bec4: the machine 62 or 3 writes the flag and stops).
  //
  // A path that says "x86" is a tell on its own, whether or not the file
  // behind it is an ELF.
  for (size_t i = 0; i + 3 <= len; i++) {
    if (memcmp(path + i, "x86", 3) == 0) return true;
  }

  // The eligible set: a path that is not one of these is not a module the
  // anti-cheat counts, so it is not worth opening a file for.
  const bool eligible = EndsWith(path, len, ".so") || EndsWith(path, len, ".oat") ||
                        StartsWith(path, len, "/data/") || StartsWith(path, len, "/dev/");
  if (!eligible) return false;

  const int machine = ElfOfPath(path, len).machine;

  if (machine == kMachineUnreadable) {
    // Neither the file nor the name says what this is.  It is dropped: an
    // unreadable mapping is exactly where an x86 ELF can hide from a
    // file-based check, and the anti-cheat reads the header out of the
    // memory as well.
    return true;
  }
  if (machine == kMachineNotElf) {
    // A readable file that is not an ELF at all: certainly not an x86
    // module.
    return false;
  }
  if (machine == kMachineArm || machine == kMachineAarch64) {
    // The guest's own libraries: what a phone's maps are made of.
    return false;
  }
  return machine == kMachineX86_64 || machine == kMachineX86;
}

// The eligible set, and what is left in it that is x86.
//
// The anti-cheat's first scan walks the mappings, keeps the ones whose path
// ends with ".so" or ".oat", and asks each of them what architecture it
// is: the FIRST one that says x86 writes the flag (measured: the
// anti-cheat's own code, 0x28bec4).  So the question the port has to
// answer is not "how many lines were dropped" but "is any x86 module
// left in the guest's own view" -- and that is what this counts.
long g_maps_eligible;
long g_maps_eligible_x86;
long g_maps_reported_x86;

// The module the anti-cheat's walk cannot open.
//
// The walk opens every module it finds in the maps and counts the ones it
// cannot open, and its verdict byte is written when that count is ZERO:
// with every module readable, the device is an x86 PC the walk does not
// know, and the name it hands to the game is "UnknownX86" (measured
// 2026-12-18 on the port: three rounds, the verdict every time).
//
// So ONE module of the guest's own view is given a path that is not there.
// The mapping stays what it is -- the address, the perms and the bytes are
// the library's -- but the path the guest reads names a file that does not
// exist, and the walk's open of it fails with ENOENT.  The line still
// counts as a module, so the walk opens it and counts the failure: the
// count is one, and the verdict is gone.
//
// The counter is per walk: it is reset when the guest opens the maps, so
// every walk of the maps finds the same one.
long g_maps_reserved;

// The path the reserved module is given.
//
// It is under the port's own directory, which the game cannot see either
// (the path policy hides /system/etc from the packages on the app list),
// and it names a file that is not there.
//
// It has to be no longer than the path it replaces: the rewrite happens in
// the translator's own buffer, and the compaction only moves the lines
// forward.
constexpr char kReservedModule[] = "/system/etc/aopc.so";

// The perms and the file offset of a maps line.
//
// The line is "<start>-<end> <perms> <offset> <dev> <inode> <path>": the
// perms are the second field and the offset the third.
bool LinePermsAndOffset(const char* line, size_t len, char** perms, size_t* perms_len,
                         const char** offset, size_t* offset_len) {
  size_t i = 0;
  int field = 0;
  bool have_perms = false;
  while (i < len) {
    while (i < len && (line[i] == ' ' || line[i] == '\t')) i++;
    const size_t start = i;
    while (i < len && line[i] != ' ' && line[i] != '\t') i++;
    if (i == start) break;
    field++;
    if (field == 2) {
      *perms = const_cast<char*>(line + start);
      *perms_len = i - start;
      have_perms = true;
    } else if (field == 3) {
      *offset = line + start;
      *offset_len = i - start;
      return have_perms;
    }
  }
  return false;
}

// The anti-cheat's own scan, applied to one mapping.
//
// Its parser keeps the mappings that are READABLE and EXECUTABLE and carry
// a file path, and for every one of them it opens the file and asks the
// header what architecture it is.  The PATH's shape does not enter into it:
// a phone's app_process64 and a phone's libc.so are both modules to it.
// That is the whole difference between the two worlds here -- on a phone
// every module in that set is an arm64 ELF, and on this port two of them
// are the HOST's own executables (measured 2026-12-16: the game's own
// maps carry /system/bin/app_process64 and
// /apex/com.android.runtime/bin/linker64, both x86_64, both readable and
// executable, and neither of them a library -- so the filter that looked
// for ".so" never opened them and never asked what they were).
//
// Two answers are fatal here:
//
//   * a header that says x86 (62) or i386 (3): the scan's flag goes up on
//     the first hit and the scan stops there (the library's own code,
//     0x28bec4), so the anti-cheat's own answer becomes "this is x86";
//   * a file that is not an ELF at all: the scan's writer 2 sets the state
//     byte, and the state byte is what opens the route that carries the
//     name "UnknownX86" to the game.  The mapping of a package -- the APK
//     the native loader takes a library out of -- is one of those, and on
//     a phone it is not executable.
//
// So a mapping the anti-cheat counts has to be an arm64 ELF, and a mapping
// it does not count must stop carrying the executable flag.
//
// Returns true when the line has to be dropped: an x86 module must not
// reach the guest at all.
bool JudgeModule(char* line, size_t len, const char* path, size_t path_len) {
  char* perms = nullptr;
  size_t perms_len = 0;
  const char* offset = nullptr;
  size_t offset_len = 0;
  if (!LinePermsAndOffset(line, len, &perms, &perms_len, &offset, &offset_len)) return false;

  // The anti-cheat's eligible set: readable AND executable.
  if (perms_len != 4 || perms[0] != 'r' || perms[2] != 'x') return false;

  const int machine = ElfOfPath(path, path_len).machine;
  if (machine == kMachineX86_64 || machine == kMachineX86) return true;

  if (machine == kMachineNotElf) {
    // Not a module any more: the executable flag comes off, and the line
    // stays (a phone has the mapping too, without the flag).
    perms[2] = '-';
  }
  return false;
}

// Is this the file offset of the load the file marks executable?
//
// The mapping starts at the PAGE that holds the load's offset, so the two
// are compared page for page.  The port's kernel has 4 KB pages.
constexpr uint64_t kPageSize = 4096;

bool OffsetIs(const char* offset, size_t len, uint64_t want) {
  uint64_t got = 0;
  for (size_t i = 0; i < len; i++) {
    const char c = offset[i];
    uint64_t digit;
    if (c >= '0' && c <= '9') {
      digit = static_cast<uint64_t>(c - '0');
    } else if (c >= 'a' && c <= 'f') {
      digit = static_cast<uint64_t>(c - 'a' + 10);
    } else if (c >= 'A' && c <= 'F') {
      digit = static_cast<uint64_t>(c - 'A' + 10);
    } else {
      return false;
    }
    got = (got << 4) | digit;
  }
  return (got & ~(kPageSize - 1)) == (want & ~(kPageSize - 1));
}

// Is this mapping the one that starts at the file's offset 0?
//
// The mapping that starts at the file's offset 0 holds the file's ELF
// header, and the anti-cheat reads the 52 bytes at the mapping's start:
// an arm64 ELF header there is what its dice rolls on (measured on the
// port 2026-12-22: eight modules, 28 per cent; on a phone: none, 0 per
// cent).
//
// The offset in a maps line is hexadecimal, so "00000000" is the first
// page of the file and nothing else is.
bool OffsetIsZero(const char* offset, size_t len) {
  if (offset == nullptr || len == 0) return false;
  for (size_t i = 0; i < len; i++) {
    if (offset[i] != '0') return false;
  }
  return true;
}

// Put the executable flag back on the mapping that holds the guest's code.
//
// The translator maps the guest's libraries READ-ONLY: the guest's code is
// translated, and the arm64 bytes are never run.  A phone maps the same
// library's code load executable, and the anti-cheat reads the difference
// out of the maps: its own parser keeps only the mappings that are readable
// AND executable -- the perms are the second field of the line, and the
// line survives only when it carries both 'r' and 'x' (measured: the
// anti-cheat's own format string, "%zx-%zx %c%c%c%c %x %x:%x %u %s", and
// the two flags it keeps out of it).
//
// So the guest's code load is presented as executable, exactly as a phone
// presents it.  It is the load the FILE marks executable and not the first
// mapping of the library: the anti-cheat reads the 52 bytes of an ELF
// header at the mapping's start, and on a phone those bytes are the code.
//
// The guest's libraries are arm64 (the host's own are x86_64, and those are
// dropped), so a module the anti-cheat can see is an arm64 one.
bool MarkExecutable(char* line, size_t len, const char* path, size_t path_len) {
  char* perms = nullptr;
  size_t perms_len = 0;
  const char* offset = nullptr;
  size_t offset_len = 0;
  if (!LinePermsAndOffset(line, len, &perms, &perms_len, &offset, &offset_len)) return false;

  // Only a read-only mapping is given the flag back: a writable one is the
  // data, and a mapping that is already executable is left alone.
  if (perms_len != 4 || perms[0] != 'r' || perms[1] != '-' || perms[2] != '-' ||
      perms[3] != 'p') {
    return false;
  }

  const FileElf elf = ElfOfPath(path, path_len);
  if (elf.machine != kMachineArm && elf.machine != kMachineAarch64) return false;
  if (!elf.has_exec) return false;

  // The mapping that starts at the file's offset 0 is NOT this one: that
  // one holds the ELF header, and the anti-cheat reads the 52 bytes at
  // the mapping's start (see FixExecutableFlag).
  if (OffsetIsZero(offset, offset_len)) return false;

  if (!OffsetIs(offset, offset_len, elf.exec_off)) return false;

  perms[2] = 'x';
  return true;
}

// The executable flag of one mapping.
//
// It goes ON the load the FILE marks executable -- the translator maps
// the guest's libraries read-only (the guest's code is translated, and
// the arm64 bytes are never run), and a phone maps the same library's
// code load executable -- and it comes OFF the mapping that starts at
// the file's offset 0.
//
// THAT ONE IS THE POINT.  The port's donor guest libraries are 4 KB
// aligned and their code load starts inside the file's FIRST page
// (measured 2026-12-22: ld-android.so at 0x7c0, libsync.so at 0x400,
// libvndksupport.so at 0x300, libdl_android.so at 0x430), so the
// translator's own loader maps that page twice -- once read-only for the
// header and once EXECUTABLE for the code -- and the executable one
// starts with the header.  A phone's libraries are 16 KB aligned: their
// code has a page of its own, and the mapping that carries it does not
// start with the header.
//
// So the flag comes off there, whether the bridge put it there or the
// translator's loader did: the library is then not a module in the
// guest's view, and the dice has nothing to roll on.
bool FixExecutableFlag(char* line, size_t len, const char* path, size_t path_len) {
  char* perms = nullptr;
  size_t perms_len = 0;
  const char* offset = nullptr;
  size_t offset_len = 0;
  if (!LinePermsAndOffset(line, len, &perms, &perms_len, &offset, &offset_len)) return false;

  // The header's page: the flag comes off it, and nothing else is done
  // with this mapping.
  if (OffsetIsZero(offset, offset_len)) {
    if (perms_len == 4 && perms[2] == 'x') {
      perms[2] = '-';
      return true;
    }
    return false;
  }

  return MarkExecutable(line, len, path, path_len);
}

// Is this line a module the anti-cheat's walk would open?
//
// The walk's rule (measured, the anti-cheat's own code): a mapping that is
// readable and executable, with a path that names a library -- it ends in
// ".so" or ".oat" -- and that is not under /dev/ and not under /data/.
//
// What is left in the guest's view is the port's own arm64 runtime, and
// every one of those files opens, which is the whole of the problem.
bool IsWalkModule(const char* line, size_t len, const char* path, size_t path_len) {
  char* perms = nullptr;
  size_t perms_len = 0;
  const char* offset = nullptr;
  size_t offset_len = 0;
  if (!LinePermsAndOffset(line, len, &perms, &perms_len, &offset, &offset_len)) return false;
  if (perms_len != 4 || perms[0] != 'r' || perms[2] != 'x') return false;
  if (!EndsWith(path, path_len, ".so") && !EndsWith(path, path_len, ".oat")) return false;
  if (StartsWith(path, path_len, "/dev/")) return false;
  // The package's own libraries are not modules.
  for (size_t i = 0; i + 6 <= path_len; i++) {
    if (memcmp(path + i, "/data/", 6) == 0) return false;
  }
  return true;
}

// The maps without the x86 modules.
//
// The lines that are dropped are dropped WHOLE, with their newline: the
// kernel's seq_file hands out whole records, so every read ends at a line
// boundary, and a chunk whose last line is cut in half is a chunk the
// parser cannot use.
//
// The result is SHORTER than the buffer, and that is safe: the bytes that
// were dropped are exactly the ones the next read must not see again,
// because the kernel's offset has already moved past them.
long CompactMaps(char* buf, long len, long* dropped, long* kept, long* marked) {
  long out = 0;
  long i = 0;
  while (i < len) {
    long eol = i;
    while (eol < len && buf[eol] != '\n') eol++;
    const long line_len = eol - i;
    char* line = buf + i;

    bool drop = false;
    size_t plen = 0;
    const char* path = LinePath(line, static_cast<size_t>(line_len), &plen);
    if (path != nullptr) {
      // The libraries the anti-cheat would count as x86 modules.
      drop = IsX86Mapping(path, plen);
      if (!drop) {
        // And the rest of what it counts: every mapping that is readable
        // and executable, whatever its path says.  An x86 one does not
        // reach the guest; a file that is not an ELF stops being a module.
        drop = JudgeModule(line, static_cast<size_t>(line_len), path, plen);
      }
    }

    if (drop) {
      (*dropped)++;
    } else {
      // The executable flag: on the guest's own code load, and off the
      // mapping that starts at the file's header.
      if (path != nullptr &&
          FixExecutableFlag(line, static_cast<size_t>(line_len), path, plen)) {
        (*marked)++;
      }

      // What the guest's own view still holds: the anti-cheat's first
      // scan counts these, and the FIRST x86 module among them writes the
      // flag.  It is counted HERE, where the line is already parsed and
      // where the walk's own rule is applied -- there was a second copy of
      // that rule in this file, and the two did not agree.
      const bool walk_module =
          path != nullptr && IsWalkModule(line, static_cast<size_t>(line_len), path, plen);
      if (walk_module) {
        g_maps_eligible++;
        const int machine = ElfOfPath(path, plen).machine;
        if (machine == kMachineX86_64 || machine == kMachineX86) g_maps_eligible_x86++;
      }

      // The one module the walk cannot open: one line per walk.
      long head = 0;
      bool reserved = false;
      if (g_maps_reserved == 0 && walk_module &&
          plen >= sizeof(kReservedModule) - 1) {
        head = static_cast<long>(path - line);
        reserved = true;
        g_maps_reserved = 1;
      }

      if (reserved) {
        // The head of the line, the reserved path, and the newline.  The
        // line is shorter than it was, so the compaction still moves every
        // line forward and the buffer is never overrun.
        memmove(buf + out, line, static_cast<size_t>(head));
        memmove(buf + out + head, kReservedModule, sizeof(kReservedModule) - 1);
        out += head + static_cast<long>(sizeof(kReservedModule) - 1);
        if (eol < len) buf[out++] = '\n';
      } else {
        // The line AND its newline, moved together: writing the newline
        // separately could put one byte past the end of the buffer when every
        // line is kept.
        //
        // memmove, not memcpy: the destination is in front of the source and
        // the two overlap whenever a line was dropped.
        const long n = line_len + (eol < len ? 1 : 0);
        memmove(buf + out, line, static_cast<size_t>(n));
        out += n;
      }
      (*kept)++;
    }
    i = eol + 1;
  }
  return out;
}

}  // namespace

void SetBridgeBase(void* base) {
  g_bridge_base = base;
}

long MapsAfter(long nr, long a1, long a2, long a3, long retaddr, long result) {
  if (!Armed()) return result;

  // The offset of the call site inside the translator, for the log.  It is
  // the only thing that tells two call sites of the same body apart, and
  // the log is where the port's own measurement of that lives.
  const unsigned long addr = static_cast<unsigned long>(retaddr);
  const unsigned long site =
      (g_bridge_base != nullptr && addr > reinterpret_cast<unsigned long>(g_bridge_base))
          ? addr - reinterpret_cast<unsigned long>(g_bridge_base)
          : 0;

  // The open: it is where the fd is learned.  The filter runs BEFORE the
  // syscall, so it cannot know which fd the open returned.
  if (nr == kSysOpenat || nr == kSysOpenat2 || nr == kSysOpen) {
    const char* path = (nr == kSysOpen) ? reinterpret_cast<const char*>(a1)
                                        : reinterpret_cast<const char*>(a2);
    if (path == nullptr) return result;
    // The pointer comes from the translator.  A bad one would take the
    // fault here, where the kernel would have answered EFAULT.
    const unsigned long p = reinterpret_cast<unsigned long>(path);
    if (p < 0x10000UL || p >= 0x0000800000000000UL) return result;

    if (!IsMapsPath(path)) return result;
    const bool guest = !IsTranslatorMapsCall(site);
    // Log it ONCE.  The maps are opened over and over -- five times in a
    // hundred milliseconds in a busy app -- and this line is the evidence
    // that the policy is live, not a heartbeat.
    static bool logged = false;
    if (!logged) {
      logged = true;
      info_print("the maps open: site=0x%lx path=%s guest=%d", site, path, guest ? 1 : 0);
    }
    if (result >= 0) RememberFd(static_cast<int>(result), guest);
    if (guest) {
      // A new walk of the maps starts here: the counts below belong to it.
      g_maps_eligible = 0;
      g_maps_eligible_x86 = 0;
      g_maps_reported_x86 = 0;
      g_maps_reserved = 0;
    }
    return result;
  }

  // The read: the maps come out of the kernel here, and the rewrite has to
  // happen HERE -- in the translator's own buffer, after the kernel filled
  // it.  A copy of the maps served from a file of our own would be cut at
  // the translator's 4096-byte boundary, in the middle of a line, and the
  // parser never comes back from it (measured 2026-11-14: 100 % CPU inside
  // libhoudini at +0x2a62ba).
  if (nr == kSysRead && result > 0) {
    char* buf = reinterpret_cast<char*>(a2);
    if (buf == nullptr) return result;
    if (!LooksLikeMaps(buf, result)) return result;

    if (!FdIsGuest(static_cast<int>(a1))) {
      // The translator's own read of the maps.  It has to reach the kernel
      // untouched: it is the read that finds the host's own libraries, and
      // a filtered file sends the translator's parser into a loop.
      LogForeignMapsRead(site, static_cast<int>(a1));
      return result;
    }

    long dropped = 0;
    long kept = 0;
    long marked = 0;
    long out = CompactMaps(buf, result, &dropped, &kept, &marked);

    // A chunk that is all x86 would hand over nothing, and a read of zero is
    // the end of the file: the next chunk is fetched here instead, until
    // there is something to hand over or the file ends.
    while (out == 0) {
      const ssize_t n = read(static_cast<int>(a1), buf, static_cast<size_t>(a3));
      if (n <= 0) break;
      dropped = 0;
      kept = 0;
      marked = 0;
      out = CompactMaps(buf, n, &dropped, &kept, &marked);
    }

    g_maps_reads++;
    g_maps_dropped_last = dropped;

    // What the guest's own view still holds: the anti-cheat's first scan
    // counts these, and the FIRST x86 module among them writes the flag.
    // The counters were filled in by the compaction itself.
    if (g_maps_eligible_x86 > g_maps_reported_x86) {
      g_maps_reported_x86 = g_maps_eligible_x86;
      info_print("the guest's maps STILL hold an x86 module: %ld of %ld eligible "
                 "module(s) are x86 (site=0x%lx)",
                 g_maps_eligible_x86, g_maps_eligible, site);
    }

    if (g_maps_reads <= 3 || (g_maps_reads % 64) == 0) {
      info_print("the maps the guest reads: %ld line(s) kept, %ld x86 line(s) dropped, "
                 "%ld arm64 line(s) with the executable flag fixed (read %ld of %ld byte(s), site=0x%lx)",
                 kept, dropped, marked, out, result, site);
    }
    return out;
  }

  return result;
}

}  // namespace libnb
