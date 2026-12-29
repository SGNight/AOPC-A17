/*
 * The syscall dispatcher, on the host.
 *
 * WHAT IT GUARDS
 *
 * src/nb_dispatch.S replaces four of the translator's syscall bodies with a
 * trampoline to the shim's own dispatcher, and the dispatcher has three
 * jobs:
 *
 *   - it asks the filter BEFORE the syscall, and does not make the syscall
 *     at all when the filter answers;
 *   - it asks the after-hook AFTER it, and hands back what the after-hook
 *     says;
 *   - it leaves the registers the ORIGINAL body leaves, because the
 *     translator's caller was written for that body and reads them.
 *
 * The third one cannot be checked by reading the code: it is a set of
 * register values, and a wrong one is a translator that crashes somewhere
 * else, with nothing in the log that points here.  So the body is called
 * on the host and the registers are read back.
 *
 * The trampoline is the SAME thirteen bytes the patch engine writes:
 *
 *   50              push %rax
 *   48 B8 <tgt64>   movabs $tgt, %rax
 *   FF E0           jmp %rax
 *
 * so this covers the engine's bytes and the body they land on.
 *
 * The x86_64 syscall numbers are the same on the host and on the device
 * (both are Linux), so the test makes a real syscall.
 *
 * Build and run: see test/CMakeLists.txt.
 */
#include <errno.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <sys/mman.h>
#include <unistd.h>

#include <nb_guest.h>

extern "C" {
void nb_dispatch2(void);
void nb_dispatch3(void);
void nb_dispatch4(void);
void nb_dispatch6(void);
}

namespace {

int g_failures = 0;

void Check(bool ok, const char* what) {
  printf("%-5s %s\n", ok ? "ok" : "FAIL", what);
  if (!ok) g_failures++;
}

// What the hooks were asked.
long g_filter_calls = 0;
long g_after_calls = 0;
long g_filter_nr = -1;
long g_filter_a1 = -1;
long g_filter_a2 = -1;
long g_filter_a3 = -1;
long g_filter_a4 = -1;
unsigned long g_filter_retaddr = 0;
long g_after_nr = -1;
long g_after_result = -1;
unsigned long g_after_retaddr = 0;

// What the hooks answer.
long g_filter_answer = -1;  // -1 = "not handled: make the syscall plainly"
long g_after_delta = 0;     // what the after-hook adds to the result

long TestFilter(long nr, long a1, long a2, long a3, long a4, long retaddr) {
  (void)a4;
  g_filter_calls++;
  g_filter_nr = nr;
  g_filter_a1 = a1;
  g_filter_a2 = a2;
  g_filter_a3 = a3;
  g_filter_a4 = a4;
  g_filter_retaddr = static_cast<unsigned long>(retaddr);
  return g_filter_answer;
}

long TestAfter(long nr, long a1, long a2, long a3, long retaddr, long result) {
  (void)a1;
  (void)a2;
  (void)a3;
  (void)retaddr;
  g_after_calls++;
  g_after_nr = nr;
  g_after_result = result;
  g_after_retaddr = static_cast<unsigned long>(retaddr);
  return result + g_after_delta;
}

void ResetHooks() {
  g_filter_calls = 0;
  g_after_calls = 0;
  g_filter_answer = -1;
  g_after_delta = 0;
}

// The thirteen bytes the patch engine writes over a body.
void* MakeTrampoline(void* target) {
  void* page = mmap(nullptr, 4096, PROT_READ | PROT_WRITE | PROT_EXEC,
                     MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
  if (page == MAP_FAILED) return nullptr;
  unsigned char* p = static_cast<unsigned char*>(page);
  p[0] = 0x50;                      // push %rax
  p[1] = 0x48;
  p[2] = 0xB8;                      // movabs $target, %rax
  const uint64_t t = reinterpret_cast<uint64_t>(target);
  memcpy(p + 3, &t, sizeof(t));
  p[11] = 0xFF;
  p[12] = 0xE0;                     // jmp %rax
  return page;
}

// The registers the body leaves, read back.
//
// The arguments and the results go through memory, so the compiler cannot
// put an input in a register the assembly writes and cannot swap two
// results.
struct Call {
  long nr, a1, a2, a3, a4;
  long r10, r9;  // what the caller had in the two registers the bodies
                 // with fewer arguments leave alone
};

struct Regs {
  long rax, rcx, rdi, rsi, rdx, r8, r9, r10;
};

Regs CallThrough(void* tramp, const Call& in, long rax_in) {
  Regs out;
  memset(&out, 0, sizeof(out));
  asm volatile(
      "movq %[raxin], %%rax\n"
      "movq 0(%[in]), %%rdi\n"
      "movq 8(%[in]), %%rsi\n"
      "movq 16(%[in]), %%rdx\n"
      "movq 24(%[in]), %%rcx\n"
      "movq 32(%[in]), %%r8\n"
      "movq 40(%[in]), %%r10\n"
      "movq 48(%[in]), %%r9\n"
      "movq %[tramp], %%r11\n"
      "call *%%r11\n"
      "movq %%rax, 0(%[out])\n"
      "movq %%rcx, 8(%[out])\n"
      "movq %%rdi, 16(%[out])\n"
      "movq %%rsi, 24(%[out])\n"
      "movq %%rdx, 32(%[out])\n"
      "movq %%r8, 40(%[out])\n"
      "movq %%r9, 48(%[out])\n"
      "movq %%r10, 56(%[out])\n"
      :
      : [in] "r"(&in), [out] "r"(&out), [raxin] "r"(rax_in), [tramp] "r"(tramp)
      : "rax", "rcx", "rdx", "rsi", "rdi", "r8", "r9", "r10", "r11", "memory",
        "cc");
  return out;
}

// getpid: it takes no arguments, so it is a clean way to see that the
// syscall was made at all.
constexpr long kSysGetpid = 39;

}  // namespace

// The slots the dispatcher calls through.
extern "C" {
nb_guest_filter_fn nb_guest_filter_slot = TestFilter;
nb_guest_after_fn nb_guest_after_slot = TestAfter;
}

int main() {
  void* t2 = MakeTrampoline(reinterpret_cast<void*>(&nb_dispatch2));
  void* t3 = MakeTrampoline(reinterpret_cast<void*>(&nb_dispatch3));
  void* t4 = MakeTrampoline(reinterpret_cast<void*>(&nb_dispatch4));
  void* t6 = MakeTrampoline(reinterpret_cast<void*>(&nb_dispatch6));
  if (t2 == nullptr || t3 == nullptr || t4 == nullptr || t6 == nullptr) {
    printf("!! cannot make the trampolines\n");
    return 2;
  }

  // 1. The plain path: the filter says "not handled", the syscall is made,
  //    the after-hook sees the result, and the result comes back.
  {
    ResetHooks();
    const Call in = {kSysGetpid, 0, 0, 0, 0, 0x55, 0x66};
    const Regs r = CallThrough(t4, in, 0x1234);
    Check(g_filter_calls == 1, "the filter was asked once");
    Check(g_filter_nr == kSysGetpid, "the filter was told the syscall number");
    Check(g_after_calls == 1, "the after-hook was asked once");
    Check(g_after_nr == kSysGetpid, "the after-hook was told the syscall number");
    Check(g_after_result == static_cast<long>(getpid()),
          "the after-hook saw the result of the syscall");
    Check(r.rax == static_cast<long>(getpid()), "the result came back");
    Check(g_filter_retaddr != 0, "the filter was told the return address");
    Check(g_filter_retaddr == g_after_retaddr,
          "the filter and the after-hook saw the same call site");
  }

  // 2. The filter refuses: the syscall is NOT made, the after-hook is not
  //    asked, and the refusal is what the caller gets.
  {
    ResetHooks();
    g_filter_answer = -ENOENT;
    const Call in = {kSysGetpid, 0, 0, 0, 0, 0x55, 0x66};
    const Regs r = CallThrough(t4, in, 0);
    Check(r.rax == -ENOENT, "a refused call returns the refusal");
    Check(g_after_calls == 0, "a refused call never reaches the after-hook");
  }

  // 3. The filter answers with a value: that value is what the caller
  //    gets, and the syscall is not made either.
  {
    ResetHooks();
    g_filter_answer = 42;
    const Call in = {kSysGetpid, 0, 0, 0, 0, 0x55, 0x66};
    const Regs r = CallThrough(t4, in, 0);
    Check(r.rax == 42, "a value from the filter is returned as it is");
    Check(g_after_calls == 0, "a value from the filter skips the after-hook");
  }

  // 4. The after-hook may change the result.
  {
    ResetHooks();
    g_after_delta = 7;
    const Call in = {kSysGetpid, 0, 0, 0, 0, 0x55, 0x66};
    const Regs r = CallThrough(t4, in, 0);
    Check(r.rax == static_cast<long>(getpid()) + 7,
          "the after-hook's answer is what the caller gets");
  }

  // 5. THE REGISTERS THE ORIGINAL BODY LEAVES.
  //
  //    The four-argument body: rdi = argument 1, rsi = argument 2,
  //    rdx = argument 3, r10 = argument 4, r8 = argument 4 (untouched),
  //    r9 = untouched, and rcx = the caller's %rax.
  {
    ResetHooks();
    const Call in = {kSysGetpid, 0x11, 0x22, 0x33, 0x44, 0x55, 0x66};
    const Regs r = CallThrough(t4, in, 0x1234);
    Check(r.rdi == 0x11, "the four-argument body leaves argument 1 in %rdi");
    Check(r.rsi == 0x22, "the four-argument body leaves argument 2 in %rsi");
    Check(r.rdx == 0x33, "the four-argument body leaves argument 3 in %rdx");
    Check(r.r10 == 0x44, "the four-argument body leaves argument 4 in %r10");
    Check(r.r8 == 0x44, "the four-argument body leaves argument 4 in %r8");
    Check(r.r9 == 0x66, "the four-argument body leaves %r9 alone");
    Check(r.rcx == 0x1234, "the body leaves the caller's %rax in %rcx");
  }

  // 6. The two-argument body: the original body does not move %rdx, so it
  //    still holds argument 2 when the body is done.
  {
    ResetHooks();
    const Call in = {kSysGetpid, 0x11, 0x22, 0x33, 0x44, 0x55, 0x66};
    const Regs r = CallThrough(t2, in, 0x1234);
    Check(r.rdi == 0x11, "the two-argument body leaves argument 1 in %rdi");
    Check(r.rsi == 0x22, "the two-argument body leaves argument 2 in %rsi");
    Check(r.rdx == 0x22, "the two-argument body leaves argument 2 in %rdx");
    Check(r.r10 == 0x55, "the two-argument body leaves %r10 alone");
    Check(r.r8 == 0x44, "the two-argument body leaves %r8 alone");
    Check(r.rcx == 0x1234, "the body leaves the caller's %rax in %rcx");
  }

  // 7. The three-argument body: argument 3 is in %rdx.
  {
    ResetHooks();
    const Call in = {kSysGetpid, 0x11, 0x22, 0x33, 0x44, 0x55, 0x66};
    const Regs r = CallThrough(t3, in, 0x1234);
    Check(r.rdx == 0x33, "the three-argument body leaves argument 3 in %rdx");
    Check(r.r10 == 0x55, "the three-argument body leaves %r10 alone");
  }

  // 8. The six-argument body: the arguments are the same, and the sixth
  //    one comes from the stack.
  {
    ResetHooks();
    const Call in = {kSysGetpid, 0x11, 0x22, 0x33, 0x44, 0x55, 0x66};
    Regs r = CallThrough(t6, in, 0x1234);
    Check(r.r10 == 0x44, "the six-argument body leaves argument 4 in %r10");
    Check(r.rcx == 0x1234, "the body leaves the caller's %rax in %rcx");
  }

  if (g_failures != 0) {
    printf("%d check(s) failed\n", g_failures);
    return 1;
  }
  printf("all checks passed\n");
  return 0;
}
