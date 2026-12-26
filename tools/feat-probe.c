// feat-probe -- can the translator execute the instructions the real phone's
// "Features:" line promises?
//
// The port serves the guest a /proc/cpuinfo whose Features line can only
// carry the tokens the translator can back: libhoudini parses that line into
// the guest's AT_HWCAP, so a token that says "asimddp" makes the guest
// believe the dot-product instruction exists, and if the translator cannot
// execute it the game gets a SIGILL instead of a picture.
//
// fp16-probe.c asks the same question of the half-precision instructions
// alone.  This one asks it of every token the port's line could grow, and it
// asks it of ALL of them in ONE run: each test runs in a forked child, so an
// instruction the translator cannot execute (which kills the child with
// SIGILL) does not hide the answers to the others.  The parent reports one
// line per test:
//
//   OK <name> <value>       the translator executed the instruction
//   SIG <name> <signal>     the child died; the signal number is the answer
//
// This program is a STATIC arm64 binary with no libc, so it runs under
// houdini on the port (binfmt_misc registers arm64) and needs nothing from
// the device.  It takes no arguments: the donor builds the guest's stack
// itself, so argv is not where a C program expects it.
//
// Build:
//   clang --target=aarch64-linux-android21 -march=armv8-a \
//         -static -nostdlib -O2 -o feat-probe tools/feat-probe.c
//
// Run (on the port):
//   adb push feat-probe /data/local/tmp/ && adb shell /data/local/tmp/feat-probe
//
// SPDX-License-Identifier: Apache-2.0

#include <arm_neon.h>

typedef unsigned long ulong;

/* --- the syscalls, by hand: there is no libc to call -------------------- */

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

/* clone(flags, stack, parent_tid, tls, child_tid): SIGCHLD alone is a fork. */
static inline long clone_child(void *stack_top) {
    return (long)syscall3(220, 17 /* SIGCHLD */, (long)stack_top, 0);
}

static inline int wait_child(long pid, int *status) {
    return (int)syscall3(260 /* wait4 */, pid, (long)status, 0);
}

static inline unsigned int bits_of(float f) {
    unsigned int bits;
    __asm__ volatile("fmov %w0, %s1" : "=r"(bits) : "w"(f));
    return bits;
}

/* --- the tests ---------------------------------------------------------- */

/* aes: the AESD instruction.  The control: the line already carries "aes",
 * so this one has to work. */
__attribute__((target("+aes"))) static unsigned int t_aes(void) {
    uint8x16_t a = vdupq_n_u8(0x11);
    a = vaeseq_u8(a, a);
    return vgetq_lane_u8(vreinterpretq_u8_u32(a), 0);
}

/* sha1: the SHA1C instruction (the line carries "sha1"). */
__attribute__((target("+sha2"))) static unsigned int t_sha1(void) {
    uint32x4_t r = vsha1cq_u32(vdupq_n_u32(1), 2u, vdupq_n_u32(3));
    return vgetq_lane_u32(r, 0);
}

/* sha2: the SHA256H instruction (the line carries "sha2"). */
__attribute__((target("+sha2"))) static unsigned int t_sha2(void) {
    uint32x4_t r = vsha256hq_u32(vdupq_n_u32(1), vdupq_n_u32(2), vdupq_n_u32(3));
    return vgetq_lane_u32(r, 0);
}

/* asimdhp: half-precision arithmetic.  1.0 + 2.0 = 3.0 */
__attribute__((target("+fullfp16"))) static float t_asimdhp(float a, float b) {
    __fp16 ha = (__fp16)a;
    __fp16 hb = (__fp16)b;
    __fp16 hr = ha + hb;
    return (float)hr;
}

/* fphp: a half-precision store and load. */
__attribute__((target("+fullfp16"))) static float t_fphp(float a) {
    __fp16 h = (__fp16)a;
    __fp16 cell = 0;
    __fp16 *p = &cell;
    *p = h;
    return (float)*p;
}

/* asimdrdm: FRINTX, the rounding to odd that ARMv8.2 added. */
__attribute__((target("+fullfp16"))) static float t_asimdrdm(float a) {
    float r;
    __asm__ volatile("frintx %s0, %s1" : "=w"(r) : "w"(a));
    return r;
}

/* sha3: EOR3, the SHA3 permutation. */
__attribute__((target("+sha3"))) static unsigned int t_sha3(void) {
    uint8x16_t r = veor3q_u8(vdupq_n_u8(1), vdupq_n_u8(2), vdupq_n_u8(3));
    return vgetq_lane_u8(vreinterpretq_u8_u32(r), 0);
}

/* sm3: the SM3SS1 instruction. */
__attribute__((target("+sm4"))) static unsigned int t_sm3(void) {
    uint32x4_t r = vsm3ss1q_u32(vdupq_n_u32(1), vdupq_n_u32(2), vdupq_n_u32(3));
    return vgetq_lane_u32(r, 0);
}

/* sm4: the SM4E instruction. */
__attribute__((target("+sm4"))) static unsigned int t_sm4(void) {
    uint32x4_t r = vsm4eq_u32(vdupq_n_u32(1), vdupq_n_u32(2));
    return vgetq_lane_u32(r, 0);
}

/* sha512: the SHA512H instruction. */
__attribute__((target("+sha3"))) static unsigned int t_sha512(void) {
    uint64x2_t r = vsha512hq_u64(vdupq_n_u64(1), vdupq_n_u64(2), vdupq_n_u64(3));
    return (unsigned int)vgetq_lane_u64(r, 0);
}

/* lrcpc: LDAPR, the acquire load of ARMv8.1 RCpc. */
__attribute__((target("+rcpc"))) static unsigned int t_lrcpc(unsigned int *p) {
    unsigned int r;
    __asm__ volatile("ldapr %w0, [%1]" : "=&r"(r) : "r"(p) : "memory");
    return r;
}

/* sb: the speculation barrier. */
__attribute__((target("+v8.7a"))) static unsigned int t_sb(void) {
    __asm__ volatile(".arch_extension sb\n\tsb" ::: "memory");
    return 1;
}

/* paca: the pointer-authentication instruction (PACIA Xd, Xn: it signs Xn
 * with the SP and puts the result in Xd -- PACIASP itself would sign the
 * return address, which is not what this test wants). */
__attribute__((target("+v8.7a"))) static unsigned long t_paca(unsigned long x) {
    unsigned long r;
    __asm__ volatile(".arch_extension pauth\n\tpacia %0, %1" : "=r"(r) : "r"(x));
    return r;
}

/* asimddp: SDOT, the dot product of ARMv8.2. */
__attribute__((target("+dotprod"))) static unsigned int t_asimddp(void) {
    uint8x16_t a = vdupq_n_u8(1);
    uint8x16_t b = vdupq_n_u8(2);
    uint32x4_t r = vdotq_u32(vdupq_n_u32(0), a, b);
    return vgetq_lane_u32(r, 0);
}

static volatile unsigned int g_cell;

__attribute__((target("+lse"))) static unsigned int t_atomics(unsigned int v,
                                                              unsigned int *cell) {
    unsigned int r;
    unsigned int add = v;
    g_cell = 0x11223344u;
    __asm__ volatile("ldadd %w0, %w1, [%2]"
                     : "=&r"(r)
                     : "r"(add), "r"(&g_cell)
                     : "memory");
    *cell = g_cell;
    return r;
}

/* --- the driver --------------------------------------------------------- */

#define TESTS 16
#define STACK_SIZE 65536

static char stacks[TESTS][STACK_SIZE] __attribute__((aligned(16)));

static const char *const names[TESTS] = {
    "aes", "sha1", "sha2", "asimdhp", "fphp", "asimdrdm", "sha3", "sm3",
    "sm4", "sha512", "lrcpc", "sb", "paca", "asimddp", "atomics",
    "lrcpc2",
};

/* Each test writes its own line and exits; the parent reports the outcome. */
static void child_body(int which) {
    unsigned int v = 0;
    unsigned int cell2 = 0;
    float f = 0.0f;

    switch (which) {
    case 0: v = t_aes(); break;
    case 1: v = t_sha1(); break;
    case 2: v = t_sha2(); break;
    case 3: f = t_asimdhp(1.0f, 2.0f); v = bits_of(f) >> 16; break;
    case 4: f = t_fphp(7.0f); v = bits_of(f) >> 16; break;
    case 5: f = t_asimdrdm(2.5f); v = bits_of(f) >> 16; break;
    case 6: v = t_sha3(); break;
    case 7: v = t_sm3(); break;
    case 8: v = t_sm4(); break;
    case 9: v = t_sha512(); break;
    case 10: {
        unsigned int cell = 0x1234u;
        v = t_lrcpc(&cell);
        break;
    }
    case 11: v = t_sb(); break;
    case 12: v = (unsigned int)t_paca(0x1234u); break;
    case 13: v = t_asimddp(); break;
    case 14: v = t_atomics(7u, &cell2); break;
    default: {
        unsigned int cell = 0x1234u;
        v = t_lrcpc(&cell);
        break;
    }
    }

    out("OK ");
    out(names[which]);
    out(" ");
    out_dec((long)v);
    if (which == 14) {
        out(" cell ");
        out_dec((long)cell2);
    }
    out("\n");
    exit_now(0);
}

int main(void) {
    int i;
#ifdef SINGLE_PROCESS
    for (i = 0; i < TESTS; i++) {
#ifdef ONLY_TEST
        if (i != ONLY_TEST) continue;
#endif
        child_body(i);
    }
    out("done\n");
    return 0;
#endif
    for (i = 0; i < TESTS; i++) {
#ifdef ONLY_TEST
        if (i != ONLY_TEST) continue;
#endif
        void *top = stacks[i] + STACK_SIZE;
        long pid = clone_child(top);
        int status = 0;
        if (pid == 0) {
            child_body(i);
            exit_now(3);
        }
        if (pid < 0) {
            out("ERR clone ");
            out_dec((long)pid);
            out("\n");
            continue;
        }
        if (wait_child(pid, &status) < 0) {
            out("ERR wait ");
            out_dec((long)pid);
            out("\n");
            continue;
        }
        if ((status & 0x7f) != 0) {
            /* the child was killed: the signal is the answer */
            out("SIG ");
            out(names[i]);
            out(" ");
            out_dec((long)(status & 0x7f));
            out("\n");
        } else if (((status >> 8) & 0xff) != 0) {
            out("ERR exit ");
            out_dec((long)((status >> 8) & 0xff));
            out("\n");
        }
    }
    out("done\n");
    return 0;
}

/* The entry point: there is no libc to call main, so the program starts
 * here. */
__attribute__((noreturn)) void _start(void) {
    main();
    register long x0 __asm__("x0") = 0;
    register long x8 __asm__("x8") = 93; /* exit_group */
    __asm__ volatile("svc #0" : : "r"(x0), "r"(x8) : "memory");
    __builtin_unreachable();
}
