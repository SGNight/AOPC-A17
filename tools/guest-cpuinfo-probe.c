// guest-cpuinfo-probe -- what does the GUEST see in /proc/cpuinfo?
//
// The donor has TWO ways to answer the guest's /proc/cpuinfo.  One of
// them (the parser, sub_2C19C0) reads the file as a TEMPLATE: it keeps the
// text before the first "processor\t: " plus the FIRST processor block, and
// replicates that one block once per ONLINE HOST CPU into a 16 KB buffer.
// The other (the fallback, sub_2B6460) serves the file VERBATIM.
//
// Measured on the port on 2026-12-25, the FALLBACK is the one that runs
// here: the guest sees the port's own file byte for byte (1557 bytes, eight
// processor blocks, the Hardware line present).  So this program answers
// "what does the guest actually get", not "what does the code say".
//
// This program is the only way to see the guest's own answer: it runs as an
// arm64 binary under the donor, so its open("/proc/cpuinfo") goes through
// the donor's hook and lands on the fake the guest is served.
//
// It prints the first bytes of the file, the number of "processor" lines and
// whether a Hardware line is in it.
//
// This program is a STATIC arm64 binary with no libc.
//
// Build:
//   clang --target=aarch64-linux-android21 -march=armv8-a \
//         -static -nostdlib -O2 -o guest-cpuinfo-probe tools/guest-cpuinfo-probe.c
//
// SPDX-License-Identifier: Apache-2.0

typedef unsigned long ulong;

static inline ulong syscall4(long nr, long a, long b, long c, long d) {
    register long x0 __asm__("x0") = a;
    register long x1 __asm__("x1") = b;
    register long x2 __asm__("x2") = c;
    register long x3 __asm__("x3") = d;
    register long x8 __asm__("x8") = nr;
    __asm__ volatile("svc #0"
                     : "+r"(x0)
                     : "r"(x1), "r"(x2), "r"(x3), "r"(x8)
                     : "memory");
    return (ulong)x0;
}

static inline ulong w(long fd, const void *b, ulong n) {
    return syscall4(64, fd, (long)b, (long)n, 0);
}

static inline void out(const char *s) {
    ulong n = 0;
    while (s[n]) n++;
    w(1, s, n);
}

static inline void out_dec(long v) {
    char b[24];
    int i = 0;
    unsigned long u = v < 0 ? (unsigned long)(-v) : (unsigned long)v;
    if (u == 0) b[i++] = '0';
    while (u) { b[i++] = (char)('0' + u % 10); u /= 10; }
    char o[24];
    int j = 0;
    while (i) o[j++] = b[--i];
    o[j] = 0;
    w(1, o, (ulong)j);
}

static inline void exit_now(int code) {
    register long x0 __asm__("x0") = code;
    register long x8 __asm__("x8") = 93; /* exit_group */
    __asm__ volatile("svc #0" : : "r"(x0), "r"(x8) : "memory");
    __builtin_unreachable();
}

#define BUFSZ 4096
static char buf[BUFSZ];

/* openat(AT_FDCWD, path, O_RDONLY, 0) */
static long open_read(const char *path) {
    return (long)syscall4(56, -100, (long)path, 0 /* O_RDONLY */, 0);
}

static long n_bytes;

static long count_tag(const char *tag) {
    long n = 0;
    long len = 0;
    while (tag[len]) len++;
    for (long i = 0; i + len <= n_bytes; i++) {
        long j = 0;
        while (j < len && buf[i + j] == tag[j]) j++;
        if (j == len) n++;
    }
    return n;
}

void _start(void) {
    const char *paths[3];
    paths[0] = "/proc/cpuinfo";
    paths[1] = "/proc/uptime";
    paths[2] = "/proc/self/cmdline";
    int i;
    for (i = 0; i < 3; i++) {
        long fd = open_read(paths[i]);
        out(paths[i]);
        out(" -> fd ");
        out_dec(fd);
        out("\n");
        if (fd < 0) continue;
        n_bytes = (long)syscall4(63, fd, (long)buf, BUFSZ, 0);
        syscall4(57, fd, 0, 0, 0);
        out("  bytes: ");
        out_dec(n_bytes);
        out("\n");
        if (i != 0) {
            long show = n_bytes < 120 ? n_bytes : 120;
            w(1, buf, (ulong)show);
            out("\n");
            continue;
        }
        out("  processors: ");
        out_dec(count_tag("processor"));
        out("\n  hardware: ");
        out(count_tag("Hardware") ? "yes" : "no");
        out("\n  --- first 320 bytes ---\n");
        long show = n_bytes < 320 ? n_bytes : 320;
        w(1, buf, (ulong)show);
        out("\n");
    }
    exit_now(0);
}
