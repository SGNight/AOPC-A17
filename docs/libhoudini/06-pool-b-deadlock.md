# 06 — The pool-B workspace deadlock

**Status: root-caused.** The deadlock is a **capacity-1 contention**, not a
leak: the donor ships one pool-B workspace, and the workspace is only
returned when the guest thread that took it exits. A second guest thread
that needs a workspace spins in the raw `sched_yield` loop at `0x291C20`
forever.

The measurement pages are [04-measurement-addressing.md](04-measurement-addressing.md)
(read it first — the `.bss` is anonymous) and
[02-translation-pools.md](02-translation-pools.md) (the patch design).

## 1. The globals

All offsets are `libhoudini.so` vaddrs; read them with
[`tools/houdini_addr.py`](../../tools/houdini_addr.py), **never** `load_base +
vaddr` by hand ([04](04-measurement-addressing.md)).

| vaddr | meaning |
|---|---|
| `0x87AED8` | `poolA` — pool-A workspace **count** (the number of translator workers) |
| `0x87AEDC` | `poolB` — pool-B workspace **count** (the number of guest threads that can execute translated code at once) |
| `0x87AF50` | `poolBmap` — one bit per workspace, **set = available** |
| `0x87AF54` | full mask, `~(0xFFFFFFFF << poolB)` → `0x1` on the donor |
| `0x87AF58` | a copy of the count |
| `0x87AF48` | `poolBTable`; **154672** bytes per workspace (stride `0x25C30`) |
| `0x87AF60` | `poolATable`; same stride |
| `0x87AF68` | `poolAmap` — pool-A free bitmap |
| `0x87AF2C` | low dword = ring capacity (4), high dword (`0x87AF30`) = pending count |
| `0x87AF18` | contexts ring array; `0x87AF20` read, `0x87AF28` write |

**Both pools hold exactly ONE workspace on the donor** — `poolA = 1` and
`poolB = 1`. An earlier version of this page claimed pool A had "~89 slots";
that came from reading the workspace *stride* as a slot count and is wrong.

## 2. The lifecycle

```
init      0x291550   @0x291620   poolBmap = ~(0xFFFFFFFF << poolB) -> 0x1
acquire   0x291A70   @0x291C40   bsr highest set bit, cmpxchg it CLEAR,
                                 use poolBTable + 154672*idx
release   0x291450   @0x291540   0x2924C0(&poolBmap, idx) sets the bit
```

`0x291450` is the release; its only caller is `0xd2881`. The release picks
the pool from a **thread-role flag** at `ctx2+0x2DC`:

```
0x2914bf  cmp dword [r13 + 0x2dc], 0    ; r13 = ctx2
0x2914c7  je  0x29151e                  ; zero  -> pool B
          ...                            ; nonzero -> pool A
```

`ctx2+0x2DC` is set to **1** by the pool-A worker thread at its start
(`0x291D4C`, inside `fcn.00291CF0`, which the initialiser hands to
`pthread_create`) and to **0** when a context is created (`0x2A5301`). So the
flag says "this thread is a pool-A worker", and the release gives the
workspace back to the pool that thread's role implies. Measured live: a
healthy Candy Crush shows 3736 releases in 60 s, **all** of them decided
"pool A", matching the physical owner of the workspace in every case.

The index math is exact for any pool size: the release computes
`(ws - table) >> 4` and multiplies by `0xC179F2EB`, which is the modular
inverse of `0x25C30/16 = 9667` modulo 2^32.

## 3. Where the workspace is given back

The release chain, byte-verified:

```
0x291450  the release itself
  <- 0xd2881  (inside the wrapper at 0xd2730)
     <- 0xd2700
        <- 0x1a0520 / 0x1a0540   guest-thread exit handlers
        <- 0x291ff0             the pool-A worker's end-of-work path
```

**The guest thread returns its pool-B workspace when it exits.** It does not
return it when the translated block finishes. That is the whole problem: on
the donor, the single pool-B workspace is held for the entire life of the
first guest thread that executes translated code, so a *second* guest thread
that needs one has nowhere to get it.

## 4. What the deadlock looks like

When no bit is set, the acquire does not fail fast — it spins:

```
0x291C20  mov edi, 0x18
0x291C25  call 0x321B50      -> raw sched_yield, inside a while(1)
```

There is no timeout, no abort, no fallback. `poolBmap` is restored only by
the release, or reset only by `0x291550`, which runs **once per process**.
Once the single bit is lost, that process can never translate guest code
again, and a new process is the only reset.

This is why "restart the game and it gets further" works: it is not progress
being carried forward, it is a fresh pool. Nothing persists between app runs.

### Measured states

| | deadlocked | healthy & playable |
|---|---|---|
| `poolBmap` | `0x0` | `0x1` (donor) / `0x7` (pool B = 4) |
| CPU | 287–425 % | 104–141 jiffies/s (one core) |
| `sched_yield` / 8 s | ~403 000 | — |
| pixels changed / 5 s | 475 (noise) | 1 126 142 |
| ring counters | static | advancing |

`poolBmap` sampled **300 times** during healthy play: `1` every time. So the
steady state is healthy and the deadlock is an **event**, not slow exhaustion.

### `cnt` is not the signature — `poolBmap` is

`0x87AF30` (`cnt`) is the pending-request count and reaches `0` whenever all
four ring contexts are checked out, which is normal. Only `poolBmap=0x0`
accompanies a real freeze. Treating `cnt=0` as the stall signal produced a
wrong diagnosis once already.

### The mode counter

`0x67466C` is read as a mode counter (`cmp dword [0x67466C],2; jae` at
`0x445D12`) that selects the slow, ring-based path. It reads **1** in the
steady state and **2** when the ring consumer is active — including during a
deadlock, so it is not a fault indicator on its own.

## 5. It is not only Angry Birds: Candy Crush deadlocks the same way

`com.king.candycrushsaga` 1.339.0.2 is `arm64-v8a`, so it runs under houdini
like AB2, and it hits the *same* deadlock — measured on a fresh launch:

```
ADB_SERIAL=192.168.0.3:33445 python3 tools/poolprobe.py <pid>
  poolBmap -> 0x0   poolAmap -> 0x1   poolB=1  pendCnt=0  ctxCnt=0
  cpu_jiffies_per_sec=833
  DEADLOCK_SIGNATURE: poolBmap=0x0
```

A healthy instance of the same app, minutes earlier, read
`poolBmap=0x1 poolAmap=0x1 ctxCnt=3` at **104 jiffies/s** — i.e. the deadlock
is an *event*, not a property of the app.

## 6. The patch

[`tools/patch-houdini-pool.py`](../../tools/patch-houdini-pool.py) (donor-sha
guarded; refuses any input that is not the exact donor blob) applies:

| # | Change | Why |
|---|---|---|
| pool B count 1 → N | `0x291351`, `0x2917C6` | N guest threads must be able to hold a workspace at once |
| `--divisor-fix` | the ring divisor load at `0x291ABA` / `0x291B6A` becomes the constant `4` | the ring consumer must not divide by a capacity the initialiser has not written yet |
| `--wait-init` | the ring consumer's ring-empty wait (`0x291B42`) calls a guarded-init stub | the ring consumer is the thread that would otherwise run the initialiser, so it deadlocks against it |

All three are required. Enlarging pool B without the divisor fix dies with
`SIGFPE`; the divisor fix without the wait-init deadlocks on the empty ring;
the wait-init without the enlarged pool B fixes nothing.

### Why the divisor site is the place to hook

The ring consumer divides by the ring-capacity word, which the pool
initialiser writes. If the ring consumer wins that race the divisor is 0 and
the process dies with `SIGFPE / FPE_INTDIV` at `0x291AC0`.

Replacing the load with the constant `4` removes the crash but not the
deadlock: before the initialiser runs, the contexts ring is empty, so the
ring consumer spins in the ring-empty wait (`0x291B42`) and the thread that
would have initialised the pool never gets there — a hard deadlock.

So the **wait block** becomes a call to a 27-byte stub in the padding between
the two `LOAD` segments:

```
cmp byte [rip+disp32], 0    ; are the pools initialised?
jne .done
push rbx
mov rbx, rsp
and rsp, -16                ; the stub adds a call, so it realigns the stack
call 0x291550               ; initialise them (once)
mov rsp, rbx
pop rbx
.done:
ret
```

`0x87AED4` is the byte the initialiser sets to 1 on completion (`0x291761`),
so the initialiser runs **exactly once per process** — not once per wait
iteration, which is what serialises the translator and hangs the game on the
splash.

The stub lives at `0x63E8D8`, in the zero-filled padding between `LOAD0` and
`LOAD1`. `LOAD0`'s `p_filesz`/`p_memsz` are grown from `0x63E8D8` to
`0x63F000` so the stub is mapped; the new bytes stay inside the page
`LOAD0` already maps, so no new mapping and no alignment change.

### The addressing trap: RIP-relative, never absolute

**This is the one thing that must not be got wrong, and it cost a whole
bisect.**

`libhoudini.so` is a PIE: every segment is mapped at `bias + p_vaddr` with a
single, non-zero bias. The donor therefore reaches its globals with
**RIP-relative** addressing. At `0x29155F` — the initialiser's own "have the
pools been created?" test — the bytes are:

```
80 3d 6e 99 5e 00    cmp byte [rip+0x5e996e], 0    ; -> 0x87AED4
```

The displacement is relative to the address of the *next* instruction, so it
survives the load bias.

The first version of the guarded stub used the **absolute** SIB encoding
`80 3c 25 <disp32>` (`mod=00`, `rm=100`, SIB base=`101`), which is a genuine
32-bit absolute address. At runtime that address is not where the flag lives —
it is an unmapped page — so the stub read unmapped memory and the process
died with `SIGSEGV`, crash-looping every ~150 ms.

The tell is that the **historical v2 blob did not crash**: its wait block was
a bare `call 0x291550` with *no data reference at all*, so there was no
absolute address to get wrong. The stub has to read a flag, so it has to get
the addressing right.

The rule: **inside this blob, reach a global with `rip+disp32`, never with an
absolute address.** The patcher computes the displacement itself
(`INITED_FLAG - (STUB_VADDR + 7)`) and the result is checked with r2, which
resolves it back to `0x87AED4` — the same target as the donor's own check.

### The variants that do NOT work

| variant | result |
|---|---|
| **donor, pool B = 1** | Candy Crush fully drawn in 15 s; Bad Piggies deadlocks (`poolBmap=0x0`) |
| pool B = 4 alone | `SIGFPE / FPE_INTDIV` at `+0x291AC0` — the pre-init `div` on `cap == 0` |
| pool B = 4 + constant divisor | 98 % single-thread spin: the pool never comes up, so the ring-empty wait never ends |
| pool B = 4 + constant divisor + dispatcher threshold 8 → 1 | hangs on the King splash: the dispatcher (`0x472E10`) picks the inline or the ring path by its **return value**, so calling it on every request changes the translation strategy |
| pool B = 4 + constant divisor + wait-block calls the initialiser (`166995ac…`) | hangs on the King splash: the wait block calls `0x291550` on *every* iteration, so the global initialiser mutex serialises the whole translator |
| pool B = 4 + constant divisor + **absolute-address** guarded stub (`860b3339…`) | `SIGSEGV` crash loop — the stub read the flag at a non-relocated absolute address |
| **pool B = 4/16 + divisor fix + RIP-relative guarded stub** | pools come up (`inited=0x1`, `poolBmap=0x7`/`0x7fff`), **no deadlock** |

The last two are the reason the earlier "pool B > 1 is a regression" verdict
was wrong: both regressions were caused by *where* the initialiser was
called, and then by *how* the stub addressed the flag — not by the pool size.

### Measured A/B on the live device (Candy Crush)

> **CORRECTED 2026-10-28 — this table is evidence of nothing.** Every "patched"
> row below was taken on a blob whose app **never started translating**, so
> "pools healthy" only means "nothing had touched the pools yet". The real
> cause of "the game never draws" was the **translation-mode switch**, and
> these blobs were broken by it. See
> [07-translation-mode-switch.md](07-translation-mode-switch.md).

| blob | `poolBmap` | cpu | deadlock? | app |
|---|---|---|---|---|
| donor | `0x0` | **831** (8 cores) | **yes** | never drew |
| vY (pool B = 4) | `0x7` | 2 | no | alive, pools healthy — **but never drew** |
| vZ (pool B = 16) | `0x7fff` | 103 | no | alive, pools healthy — **but never drew** |

`deadlock_signature=0` and the ring counters advancing confirm the fix.
**Pool size is not the remaining blocker** — the pool-B fix removes the
deadlock and the app then hits a *second*, separate problem (see
[03-startup-timeout.md](03-startup-timeout.md)).

### The measurement that does count

With the translation-mode switch handled as well — `--pool-b 16
--no-ring-path`, 3 bytes from the donor — on the live device,
`clear=cache`, first try, no restarts:

| game | first-try load | `poolBmap` | `inited` | `modecnt` |
|---|---|---|---|---|
| Candy Crush `com.king.candycrushsaga` | **13.5 s** | `0xffff` | 1 | 2 |
| Bad Piggies `com.rovio.baba` | **21.3 s** | `0xffff` | 1 | 2 |

`poolBmap = 0xffff` is the real proof: all sixteen workspaces are **free**,
so no guest thread is holding one and none is waiting for one. The donor's
`poolBmap = 0x0` means the single workspace is taken and every further guest
thread spins on it.

Note that `modecnt` is 2 in the working build too: the counter is not what
matters, **whether the ring path is taken** is. `--no-ring-path` disables
the path without touching the counter.

## 7. The CPU signature: one core is healthy, eight cores is the deadlock

The most misread number on this port. "The game uses only one core" is the
**healthy** case; "all eight cores are at 100 %" is the deadlock.

| | healthy | deadlocked |
|---|---|---|
| shape | **one** thread at ~100 %, the other 111 at 0.0 % | **11** threads at ~12–13 % each, all state `R` |
| total | 104 jiffies/s (≈ 1 core) | 833 jiffies/s (≈ 8 cores) |
| user/sys split | — | ~50 / 50 |
| hot thread | `Game Thread` (tid 30382) at 100 % | `AudioTrack`, `usdk-observo-*`, `Filter0/1`, `Game Thread`, … all equal |
| simpleperf | — | **95.2 % in the kernel**, 4.8 % in `libhoudini.so` |
| context switches | — | ~24 000 **voluntary** switches in 3 s for one thread (≈ 8 kHz) |

**Why healthy is one core.** The guest is ARM64, translated by houdini's JIT
into ordinary x86-64 code that runs on one host thread. The game engine's main
loop is single-threaded by design, so the process shows exactly the shape a
native Android game shows on a phone: one thread pegged, everything else
asleep. Houdini is not limiting the parallelism — the app is not using any.

**Why the deadlock is eight cores.** The acquire spins on a **raw
`sched_yield`** inside a `while(1)`. A yield is a syscall, and the thread is
*runnable*, not blocked — so it is immediately rescheduled, burns a slice
doing nothing but syscalls, yields again, and the next thread in the storm
does the same. With 11 threads in the storm, the scheduler keeps all 8 CPUs
busy on work that accomplishes nothing: hence 95 % of the samples in the
kernel (syscall entry + `schedule` → `pick_task_fair` → `cpuacct_charge`),
a 50/50 user/sys split, and ~8 kHz of voluntary context switches per thread.

So the CPU meter is a **deadlock detector** here, not a performance metric:

```
1 core busy, one hot thread, no syscalls  ->  healthy
8 cores busy, many equal threads, syscalls ->  pool-B deadlock
```

## 8. Measurement traps on this path

* **A locked screen looks exactly like a hung app.** The activity is resumed
  but never draws, so `Fully drawn` never appears. A framework restart — which
  the houdini swap does — brings the keyguard back up.
  `tools/game-first-load.sh` now wakes the device, dismisses the keyguard and
  **fails loudly** if it is still showing.
* **The `.bss` is anonymous.** `load_base + vaddr` reads a different object's
  bytes and returns plausible garbage — that is how a whole wrong pool table
  was once believed. See [04](04-measurement-addressing.md).
* **`adb shell` + `od` truncates on NUL.** Always `adb exec-out dd` and unpack
  in Python; a healthy `0x1` bitmap read through `od` comes back as `0x0`.
* **An unreadable probe is a failure, never a pass.** `tools/poolprobe.py`
  exits 2 on any failure and the matrix script treats that as a failure.
* **`com.rovio.baba` is not Frida-attachable.** `frida.TimedOutError`
  waiting for stop; reproducible through both the Python API and objection.
  The instruments that do work are `/proc/<pid>/mem`, `debuggerd -b` and
  targeted binary patches.

## 9. What is *not* the cause

Measured, so it does not have to be re-litigated:

- **Not KernelSU, not the kernel.** The device's `sched_yield` costs 710 ns
  against 542 ns on an unpatched host — ~170 ns of overhead for a correct
  syscall. At ~88 000 syscalls/s that is ~1.5 % of one core. The kernel is
  not what turns one core into eight.
- **Not Mesa/ANV.** The GL stack renders the same game's menu and board
  correctly; the deadlock is in the translator's workspace pool, before any
  draw call matters.
- **Not a graphics-driver crash.** No tombstone, no ANR; the process is
  healthy apart from the spin.
