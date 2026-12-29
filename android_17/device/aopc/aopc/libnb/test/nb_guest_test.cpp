// The port's guest path policy -- a HOST build.
//
//   cmake -S test -B /tmp/libnb-test
//   cmake --build /tmp/libnb-test
//   ctest --test-dir /tmp/libnb-test --output-on-failure
//
// What it guards: the translator's companion is renamed, and the guest must
// not be able to open it.  The filter answers ENOENT for the hidden name and
// "not handled" for everything else -- a filter that answered for the wrong
// calls would take the guest's own files with it.

#include <errno.h>
#include <stdio.h>
#include <string.h>

#include <nb_guest.h>

namespace {

int g_failures = 0;

void Check(const char* what, long got, long want) {
    if (got == want) {
        printf("ok   %s\n", what);
        return;
    }
    printf("FAIL %s: got %ld, wanted %ld\n", what, got, want);
    g_failures++;
}

}  // namespace

int main() {
    // The x86_64 syscall numbers, as the filter knows them.
    const long kOpen = 2;
    const long kStat = 4;
    const long kAccess = 21;
    const long kOpenat = 257;
    const long kNewfstatat = 262;
    const long kStatx = 332;

    const char* hidden = "/system/lib64/libdvb.so";

    // Every route the guest has to ask whether the file is there.
    Check("openat of the companion",
          nb_guest_filter_slot(kOpenat, -100, (long)hidden, 0, 0, 0), -ENOENT);
    Check("open of the companion",
          nb_guest_filter_slot(kOpen, (long)hidden, 0, 0, 0, 0), -ENOENT);
    Check("stat of the companion",
          nb_guest_filter_slot(kStat, (long)hidden, 0, 0, 0, 0), -ENOENT);
    Check("access of the companion",
          nb_guest_filter_slot(kAccess, (long)hidden, 0, 0, 0, 0), -ENOENT);
    Check("newfstatat of the companion",
          nb_guest_filter_slot(kNewfstatat, -100, (long)hidden, 0, 0, 0), -ENOENT);
    Check("statx of the companion",
          nb_guest_filter_slot(kStatx, -100, (long)hidden, 0, 0, 0), -ENOENT);

    // Another path to the same file is refused too.
    Check("openat of the companion by another directory",
          nb_guest_filter_slot(kOpenat, -100, (long)"/data/local/tmp/libdvb.so", 0, 0, 0),
          -ENOENT);

    // The old name is not the port's business: the file is gone, and the
    // kernel says so.
    Check("openat of the old name",
          nb_guest_filter_slot(kOpenat, -100, (long)"/system/lib64/libtcb.so", 0, 0, 0), -1);

    // Another file goes through plainly.
    Check("openat of libc.so",
          nb_guest_filter_slot(kOpenat, -100, (long)"/system/lib64/libc.so", 0, 0, 0), -1);

    // A name that only starts like the hidden one is another file.
    Check("openat of libdvb.so.1",
          nb_guest_filter_slot(kOpenat, -100, (long)"/system/lib64/libdvb.so.1", 0, 0, 0), -1);

    // A syscall without a path is not handled.
    Check("write", nb_guest_filter_slot(1, 0, 0, 0, 0, 0), -1);
    Check("mmap", nb_guest_filter_slot(9, 0, 0, 0, 0, 0), -1);

    // A POINTER THE KERNEL WOULD REFUSE.  The kernel answers a pointer it
    // cannot read with EFAULT, and it answers it WITHOUT a signal: an app
    // that calls open(0xdeadbeef) gets an error and lives.  A plain read
    // of that pointer in the filter would fault instead, and the app would
    // die -- the filter would turn the kernel's answer into a crash.
    Check("openat of a bad pointer",
          nb_guest_filter_slot(kOpenat, -100, (long)0xdeadbeefUL, 0, 0, 0), -1);
    Check("open of a bad pointer",
          nb_guest_filter_slot(kOpen, (long)0xdeadbeefUL, 0, 0, 0, 0), -1);
    Check("openat of a null pointer",
          nb_guest_filter_slot(kOpenat, -100, 0, 0, 0, 0), -1);

    // A PATH LONGER THAN THE WINDOW is not hidden: the safe way to be
    // wrong.  The file is found instead of the guest dying.
    char longpath[400];
    memset(longpath, 'x', sizeof(longpath) - 1);
    longpath[sizeof(longpath) - 1] = '\0';
    memcpy(longpath + sizeof(longpath) - 10, "libdvb.so", 9);
    Check("openat of a path longer than the window",
          nb_guest_filter_slot(kOpenat, -100, (long)longpath, 0, 0, 0), -1);

    if (g_failures != 0) {
        printf("%d check(s) failed\n", g_failures);
        return 1;
    }
    printf("all checks passed\n");
    return 0;
}
