// cpu-bench -- does the guest's BogoMIPS change how fast the port is?
//
// The port serves the guest a /proc/cpuinfo, and a guest (a game) may read
// the BogoMIPS line and scale its own settings by it.  That is the guest's
// NUMBER.  The port's SPEED is the host's: the kernel's scheduler reads the
// host's own /proc/cpuinfo, and the port's fake cpuinfo is served only to
// the armed processes.
//
// This program measures the wall time of a fixed, dependency-carrying
// arithmetic loop, so the two answers can be compared by running it twice:
// once with the port's own file and once with a file whose BogoMIPS line
// says something else.  It is a STATIC arm64 binary with no libc.
//
// Build:
//   clang --target=aarch64-linux-android21 -march=armv8-a \
//         -static -nostdlib -O2 -o cpu-bench tools/cpu-bench.c
//
// SPDX-License-Identifier: Apache-2.0

typedef unsigned long ulong;

static inline ulong syscall3(long nr, long a, long b, long c) {
    register long x0 __asm__("x0") = a;
    register long x1 __asm__("x1") = b;
    register long x2 __asm__("x2") = c;
    register long x8 __asm__("x8") = nr;
    __asm__ volatile("svc #0" : "+r"(x0) : "r"(x1), "r"(x2), "r"(x8) : "memory");
    return (ulong)x0;
}

static inline ulong w(long fd, const void *b, ulong n) {
    return syscall3(64, fd, (long)b, (long)n);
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

/* clock_gettime(CLOCK_MONOTONIC, ts) */
static ulong now_ns(void) {
    long ts[2] = { 0, 0 };
    syscall3(113 /* clock_gettime */, 1 /* CLOCK_MONOTONIC */, (long)ts, 0);
    return (ulong)ts[0] * 1000000000UL + (ulong)ts[1];
}

#define ROUNDS 2000000UL

void _start(void) {
    ulong t0 = now_ns();
    ulong x = 1;
    ulong i;
    for (i = 0; i < ROUNDS; i++) {
        /* a dependency chain, so the loop cannot be folded away */
        x = x * 6364136223846793005UL + 1442695040888963407UL;
        x ^= x >> 29;
    }
    ulong t1 = now_ns();
    out("ns: ");
    out_dec((long)(t1 - t0));
    out("\nx: ");
    out_dec((long)(x & 0xffff));
    out("\n");
    exit_now(0);
}
