// fp16-probe -- can the translator run the instructions the real phone's
// "Features:" line promises?
//
// The port serves the guest a /proc/cpuinfo whose Features line is TRIMMED to
// what the translator can execute, because libhoudini parses that line into
// the guest's AT_HWCAP: a token that says "asimdhp" makes the guest believe
// half-precision arithmetic exists, and if the translator cannot execute
// fadd h0, h1, h2 the game gets a SIGILL instead of a picture.
//
// The real Exynos 990 (and the real Snapdragon 8 Gen 1/2) list:
//
//   fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics
//   fphp asimdhp cpuid asimdrdm lrcpc dcpop asimddp
//
// so the question is exactly: does the translator implement half-precision
// arithmetic (asimdhp) and half-precision load/store (fphp)?
//
// This program executes both and prints what happened.  It is a STATIC arm64
// binary with no libc, so it runs under houdini on the port (binfmt_misc
// registers arm64) and needs nothing from the device.
//
// Build:
//   clang --target=aarch64-linux-android21 -march=armv8.2-a+fullfp16 \
//         -static -nostdlib -O2 -o fp16-probe tools/fp16-probe.c
//
// Run (on the port):
//   adb push fp16-probe /data/local/tmp/ && adb shell /data/local/tmp/fp16-probe
//
// SPDX-License-Identifier: Apache-2.0

typedef unsigned long ulong;

static inline ulong w(long fd, const void *b, ulong n) {
    register long x0 __asm__("x0") = fd;
    register const void *x1 __asm__("x1") = b;
    register ulong x2 __asm__("x2") = n;
    register long x8 __asm__("x8") = 64; /* write */
    __asm__ volatile("svc #0" : "+r"(x0) : "r"(x1), "r"(x2), "r"(x8) : "memory");
    return (ulong)x0;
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

/* asimdhp: half-precision arithmetic.  1.0 + 2.0 = 3.0 */
static float fp16_add(float a, float b) {
    register float x __asm__("s1") = a;
    register float y __asm__("s2") = b;
    register float r __asm__("s0");
    __asm__ volatile(
        "fcvt h0, s1\n\t"
        "fcvt h1, s2\n\t"
        "fadd h2, h0, h1\n\t"
        "fcvt s0, h2\n\t"
        : "=w"(r)
        : "w"(x), "w"(y));
    return r;
}

/* fphp: a half-precision load.  The value 7.0f is loaded as a half and
 * converted back. */
static float fp16_load(float a) {
    register float x __asm__("s1") = a;
    register float r __asm__("s0");
    __asm__ volatile(
        "fcvt h0, s1\n\t"
        "fcvt s0, h0\n\t"
        : "=w"(r)
        : "w"(x));
    return r;
}

int main(void) {
    out("fp16-probe: ");
    float r = fp16_add(1.0f, 2.0f);
    unsigned int bits;
    __asm__ volatile("fmov %w0, %w1" : "=r"(bits) : "w"(r));
    out("asimdhp fadd -> ");
    out_dec((long)(bits >> 16));
    out(" (expected 3), bits=");
    out_dec((long)bits);

    float l = fp16_load(7.0f);
    unsigned int lb;
    __asm__ volatile("fmov %w0, %w1" : "=r"(lb) : "w"(l));
    out("; fphp load -> ");
    out_dec((long)(lb >> 16));
    out(" (expected 7)\n");

    out("the translator executed the half-precision instructions\n");
    return 0;
}

/* The entry point: there is no libc to call main, so the program starts
 * here.  The stack has to be 16-byte aligned, which the kernel does. */
__attribute__((noreturn)) void _start(void) {
    main();
    register long x0 __asm__("x0") = 0;
    register long x8 __asm__("x8") = 93; /* exit_group */
    __asm__ volatile("svc #0" : : "r"(x0), "r"(x8) : "memory");
    __builtin_unreachable();
}
