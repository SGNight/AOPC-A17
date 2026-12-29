/*
 * The guest-call interception: the hook slots and the registration.
 *
 * The slots are what the translator's dispatcher calls through (see
 * src/nb_dispatch.S).  They start out pointing at the defaults below, so the
 * dispatcher's indirect call is never to a null address: in a process where
 * no module registered anything -- every process on the port that is not an
 * armed game -- every syscall goes straight to the kernel, exactly as it
 * did before the dispatcher was replaced.
 *
 * SPDX-License-Identifier: Apache-2.0
 */

#include <nb_guest.h>

#include <errno.h>
#include <string.h>
#include <sys/uio.h>
#include <unistd.h>

#include <log.h>
#include <nb_maps.h>

namespace {

/* The default filter: the port's own guest path policy.
 *
 * The translator's COMPANION -- the file libhoudini.so dlopen()s at init --
 * is renamed and installed under the new name (the donor's own string is
 * patched in memory; see src/patches/houdini_17_39885/companion_name.cpp).  The
 * guest must
 * not find it: the file is an x86-64 ELF that carries Intel's and Houdini's
 * own build strings, and one open of it tells the anti-cheat what the
 * device is.
 *
 * WHY NOT THE KERNEL'S PATH POLICY
 *
 * The kernel's policy is keyed on the process's own command line, and the
 * donor loads the companion INSIDE the app process: android_dlopen_ext() with
 * the absolute path "<dir>/<name>" and the donor's own private namespace
 * (libhoudini.so+0x2acfe4).  A rule for that path would therefore refuse the
 * TRANSLATOR's own load, and every game dies in the fork child on the
 * donor's own trap (measured 2026-12-08: the SIGSEGV at 0x348fc0 with the
 * file moved aside).
 *
 * WHY THIS LAYER CAN
 *
 * The dispatcher's bodies carry the guest's syscalls, and the donor's load is
 * NOT one of them: it is the HOST's bionic opening the file, straight to the
 * kernel, and it never crosses the translator's dispatcher.  So refusing the
 * path here costs the translator nothing -- the same argument the maps policy
 * makes (include/nb_maps.h), for the same reason.
 *
 * The answer is ENOENT and not EACCES: to the guest the file must not exist.
 */

/* The files the guest must not see, by base name.
 *
 * The name is the one the tree ships the companion under, and the one the
 * donor's own string now carries.  The base name is matched and not the
 * whole path, so a path that reaches the file another way is refused too. */
const char* const kGuestHiddenNames[] = {
    "libdvb.so",
};

/* The syscalls that carry a path, and where the path is.
 *
 * The x86_64 numbers.  The path is the FIRST argument for the un-suffixed
 * calls and the SECOND for the *at() ones. */
enum : long {
    kSysOpen = 2,
    kSysStat = 4,
    kSysAccess = 21,
    kSysReadlink = 89,
    kSysOpenat = 257,
    kSysNewfstatat = 262,
    kSysReadlinkat = 267,
    kSysFaccessat = 269,
    kSysStatx = 332,
    kSysFaccessat2 = 439,
};

/* How much of the path the filter reads.
 *
 * A path longer than this is not hidden, which is the safe way to be
 * wrong: the file is found instead of the app dying.  The companion's own
 * path is 24 characters. */
constexpr size_t kPathWindow = 256;

/* Read the guest's path without faulting.
 *
 * The filter runs BEFORE the syscall, and the kernel answers a pointer it
 * cannot read with EFAULT -- and it answers it WITHOUT a signal: an app
 * that calls open(0xdeadbeef) gets an error and lives.  A plain read of
 * that pointer here would fault instead, and the app would die: the filter
 * would turn the kernel's answer into a crash.
 *
 * process_vm_readv on SELF asks the kernel the same question the kernel's
 * own copy_from_user asks -- is this range readable -- and answers EFAULT
 * rather than a signal.  The cost is one syscall per path-carrying call.
 *
 * The bytes that come back are the path as it is in the guest's memory,
 * and the path has to END inside the window: a string that runs past it
 * is a string the kernel would have refused anyway. */
bool ReadGuestPath(const char* path, char* out, size_t cap) {
    if (path == nullptr || cap == 0) return false;

    iovec local{};
    local.iov_base = out;
    local.iov_len = cap;
    iovec remote{};
    remote.iov_base = const_cast<char*>(path);
    remote.iov_len = cap;

    const ssize_t n = process_vm_readv(getpid(), &local, 1, &remote, 1, 0);
    if (n <= 0) return false;
    return memchr(out, '\0', static_cast<size_t>(n)) != nullptr;
}

/* Is this path one of the files the guest must not see?
 *
 * The comparison runs against the COPY that was read safely, never against
 * the guest's own pointer: the copy is the same bytes, and reading the
 * guest's memory a second time would fault on a pointer the kernel would
 * have answered with EFAULT. */
bool PathIsHidden(const char* path) {
    if (path == nullptr) return false;
    char buf[kPathWindow];
    if (!ReadGuestPath(path, buf, sizeof(buf))) return false;
    size_t len = strlen(buf);
    for (const char* name : kGuestHiddenNames) {
        size_t n = strlen(name);
        if (len < n) continue;
        const char* tail = buf + len - n;
        if (strcmp(tail, name) != 0) continue;
        /* the name has to be a whole component: "/x/libdvb.so" is the file,
         * "/x/libdvb.so.1" is another one */
        if (tail == buf || tail[-1] == '/') return true;
    }
    return false;
}

/* The default filter: the port's own guest path policy.
 *
 * It answers for the calls that ask whether a file is there -- the open, the
 * stat, the access -- and for nothing else: every other syscall is "not
 * handled", and the dispatcher makes it plainly. */
long nb_port_guest_filter(long nr, long a1, long a2, long a3, long a4, long retaddr) {
    (void)a3;
    (void)a4;
    (void)retaddr;

    const char* path = nullptr;
    switch (nr) {
        case kSysOpen:
        case kSysStat:
        case kSysAccess:
        case kSysReadlink:
            path = reinterpret_cast<const char*>(a1);
            break;
        case kSysOpenat:
        case kSysNewfstatat:
        case kSysReadlinkat:
        case kSysFaccessat:
        case kSysStatx:
        case kSysFaccessat2:
            path = reinterpret_cast<const char*>(a2);
            break;
        default:
            return -1; /* not handled: make the syscall plainly */
    }

    if (PathIsHidden(path)) {
        return -ENOENT;
    }
    return -1;
}

/* The default after-hook: the port's own policy.
 *
 * The policy is the maps one: the guest's own maps is handed to the guest
 * without the host's x86 modules, so the anti-cheat's walk of the mappings
 * finds the arm64 libraries of a phone and nothing else.  The translator's
 * own read is not touched -- it is the one that finds the host's libraries
 * the guest's libc is bridged to.
 *
 * A module that registers its own hooks REPLACES this one: the contract is
 * that the shim asks the module for the policy, and the module knows the
 * app's profile.  With no module registered the port's own policy is what
 * every process gets, and the processes that are not games are not armed
 * and are not touched either. */
long nb_no_after(long nr, long a1, long a2, long a3, long retaddr, long result) {
  return libnb::MapsAfter(nr, a1, a2, a3, retaddr, result);
}

}  // namespace

extern "C" {

nb_guest_filter_fn nb_guest_filter_slot = nb_port_guest_filter;
nb_guest_after_fn nb_guest_after_slot = nb_no_after;

__attribute__((visibility("default")))
void nb_register_guest_hooks(nb_guest_filter_fn filter, nb_guest_after_fn after) {
  nb_guest_filter_slot = filter != nullptr ? filter : nb_port_guest_filter;
  nb_guest_after_slot = after != nullptr ? after : nb_no_after;
  info_print("guest hooks registered: filter=%p after=%p",
             reinterpret_cast<void*>(nb_guest_filter_slot),
             reinterpret_cast<void*>(nb_guest_after_slot));
}

}  // extern "C"
