# 08 — How the fix was found: the instruments and the method

**This page is the "how", for whoever picks the libhoudini work up next.**
[07-translation-mode-switch.md](07-translation-mode-switch.md) is the "what"
(the root cause and the patch); this one is the instruments, the order they
were used in, and the traps that cost the most time.

Everything below was done on real hardware — `192.168.0.3:33445`, a
Lenovo ThinkPad with an Intel iGPU and an AMD GPU, running Android 17 with
the x86_64 port — not in QEMU. The port's QEMU image has no GPU stack that
can run these apps, so every measurement here is a hardware measurement.

---

## 1. The instruments

| tool | what it does | what it proved |
|---|---|---|
| `tools/houdini-swap.sh` | bind-mounts a blob over `/system/lib64/libhoudini.so`, restarts the framework, then **verifies the bytes zygote actually has mapped** | without the framework restart, every A/B result is a lie: apps are forked from zygote and inherit zygote's mapping |
| `tools/poolprobe.py` | reads the pool and ring globals out of `/proc/<pid>/mem` | the whole diagnosis rested on four numbers: `inited`, `ringCap`, `modecnt`, `poolBmap` |
| `tools/houdini_addr.py` | resolves a `libhoudini.so` **vaddr** to its runtime address from `/proc/<pid>/maps` plus the ELF program headers | the globals live in `.bss`, an anonymous mapping; `load_base + vaddr` reads a *different object's* bytes and returns plausible garbage — that produced a whole wrong pool table that was believed for days |
| `tools/game-first-load.sh` | the acceptance instrument: one first try, then a verdict of DRAWN+ALIVE / NEVER-DREW / DREW-THEN-DEADLOCK / KEYGUARD, with `clear=none\|cache\|data` | "the app started" and "the app drew" are different questions; only Android's own `Fully drawn` marker plus a liveness check is evidence |
| `tools/game-repeat-load.sh` | repeats the first try N times and summarises the verdicts | a single run is not a result; the cold-start flakiness only showed up in the repetitions |
| `tools/houdini-progress.sh` | samples RSS and the contexts-ring read pointer | tells "translating" from "stuck" |
| `tools/houdini-thread-dump.sh` | `debuggerd -b <pid>` for every native thread | where the main thread actually is |
| `tools/frida/houdini-mode-trace.js` | Frida: hooks the pool initialiser, the dispatcher, the ring consumer, the mode check and the six mode-2 stores — the stores located at runtime with `Memory.scan()` | proved the counter is raised ~300 ms into the app's life, and where |
| `tools/frida/houdini-mode-pin.js` | Frida: forces the mode counter to a value read from the device | **the control experiment**: forcing the counter to 2 breaks the *unmodified donor* exactly the way the patched blobs broke |
| `tools/patch-houdini-pool.py` | the patcher (`--pool-b N`, `--no-ring-path`, `--mode-pin N`) | refuses to write unless every site still holds the exact expected bytes |
| `tools/apply-houdini-patch.sh` | regenerates the shipped blob from the donor behind a donor-sha256 guard | reproducibility |

The Frida side of this is written up in [../../18-frida.md](../18-frida.md),
including the local quirks (spawning is unavailable, the attach has to be
early, `frida-server` dies on every framework restart, and the SIGSEGV in
the tombstone is a Frida artefact).

---

## 2. The order that actually worked

1. **Find a symptom that can be counted.** "The game hangs" is not
   measurable. "Android never logged `Fully drawn`" is. Every tool above
   exists to turn a vibe into a number.
2. **Get the live state of the thing you suspect.** `poolprobe.py` and the
   address resolver gave `inited=0 ringCap=0 modecnt=2` for a broken app
   and `inited=1 ringCap=4 modecnt=1` for a working one. That single
   difference was the whole search space.
3. **Bisect the patch, one byte at a time.** `pool-b only` / `divisor
   only` / `wait-init only` / combinations. This is what killed the
   `--divisor-fix` and `--wait-init` hypotheses — they were not fixes, they
   were new bugs.
4. **Find the switch in the binary.** Once the state difference was known
   (`modecnt`), a scan of every RIP-relative reference to that address
   found the switch at `0x445D0B` and the six writers.
5. **Prove causation, do not argue it.** Force the counter to 2 in the
   *unmodified donor*. If that reproduces the failure, the counter is the
   cause. This step is the one that turned "probably" into "proven", and it
   cost one Frida script and five minutes.
6. **Then, and only then, patch.** And patch at the *test*, not at the
   writers, because one of the writers is indirect.

---

## 3. The traps, in the order they bit

### 3.1 The stale cache

`clear=none` made **every** blob look equally broken, because the first
aborted run left a poisoned cache. The donor only ever drew in ~8 s with
`clear=cache`. Every A/B since has used `clear=cache`, and the acceptance
matrix also runs `clear=data` (a full `pm clear`, i.e. a genuine first-ever
run). **Always compare like-for-like on the cache state.**

### 3.2 The framework restart

Apps are forked from zygote and inherit zygote's mapping of
`libhoudini.so`. Swapping the file on disk does nothing until the
framework restarts. `tools/houdini-swap.sh` does the restart *and* verifies
the bytes zygote has mapped, and it prints them — that printout is the only
proof the A/B is real.

### 3.3 `am start` right after a framework restart

Returns `-92` (`START_CLASS_NOT_FOUND`) because the package manager has not
republished the activity yet. The app never launches, so the test measures
nothing. Wait for `cmd package resolve-activity` to resolve again and retry.

### 3.4 The keyguard

A locked screen looks exactly like a hang. `input keyevent KEYCODE_WAKEUP`
plus `wm dismiss-keyguard` before every measurement.

### 3.5 The `.bss` addressing trap

The pool globals are in `.bss`, which is an **anonymous** mapping — the
file offset is not the runtime address. Reading `load_base + vaddr` gives
you the bytes of some other object and they look plausible. `tools/houdini_addr.py`
resolves it properly from `/proc/<pid>/maps` plus the program headers.

### 3.6 RIP-relative, never absolute

Inside this blob every global is reached with a RIP-relative displacement.
A stub that references a global with an absolute SIB encoding reads an
unmapped page and the process dies with SIGSEGV at once (the "vX" crash).
When you scan for a global's references, scan for the *displacement*, not
the absolute address — and remember that `c7 05 <disp32> <imm32>` is 10
bytes, so the next instruction is `disp_offset + 8`.

### 3.7 A patch that changes the control flow

`--divisor-fix` replaces a memory load with a constant. The value is the
same, but the *timing* changes: the ring consumer no longer faults when
the ring capacity is still 0, so it spins instead of dying, and the
translation strategy changes with it. A patch that "only changes a
constant" can still change the control flow.

### 3.8 A symptom that is not a cause

The pool-B deadlock was real, and the "the pool-B fix removes the
deadlock" measurement was real too — taken on blobs whose app **never
started translating**. `poolBmap=0x7` on a blob that had not initialised
anything means "nothing had touched the pools yet", not "the pools are
healthy". Two of the three "fixes" in this repo were validated this way.
**A measurement on a subject that never started is not a measurement.**

### 3.9 The right answer to the wrong question

The ART `FinalizerWatchdog` kills a still-starting app at ~99 s. That was
a real blocker and it was worth understanding — but after the mode fix it
no longer fires, and `ro.hw_timeout_multiplier` does **not** have to be
landed. Do not add it speculatively: it only hides real stalls. The
acceptance matrix is run with `dalvik.vm.extra-opts` **cleared** so that
the shipped configuration is the one being tested.

---

## 4. The measurement recipe

```sh
# 1. build the candidate
python3 tools/patch-houdini-pool.py --in donor.so --out /tmp/cand.so \
    --pool-b 16 --no-ring-path

# 2. put it on the device and swap it in (this restarts the framework)
adb push /tmp/cand.so /data/local/tmp/libhoudini.cand.so
ADB_SERIAL=$S bash tools/houdini-swap.sh /data/local/tmp/libhoudini.cand.so cand
#    -> it prints the bytes zygote has mapped. READ THEM.

# 3. wait for the package manager, clear the keyguard, then ONE first try
ADB_SERIAL=$S bash tools/game-first-load.sh \
    com.king.candycrushsaga .CandyCrushSagaActivity 150 cache

# 4. read the state
ADB_SERIAL=$S python3 tools/poolprobe.py <pid>

# 5. repeat, and repeat with a full data clear
ADB_SERIAL=$S bash tools/game-repeat-load.sh \
    com.king.candycrushsaga .CandyCrushSagaActivity 3 cache
ADB_SERIAL=$S bash tools/game-first-load.sh \
    com.king.candycrushsaga .CandyCrushSagaActivity 150 data
```

**The fingerprint of the fixed state:**

```
inited=0x1   ringCap=0x4   poolBcnt=0x10   poolBmap=0xffff
```

`poolBmap=0xffff` is the one that matters: all sixteen workspaces are
**free**, so no guest thread is holding one and none is waiting for one.
The donor's `poolBmap=0x0` means the single workspace is taken and every
further guest thread spins on it.

**The fingerprint of the broken state:**

```
inited=0x0   ringCap=0x0   modecnt=0x2
```

---

## 5. What is still open

* **Why the patched blob raises the counter at all.** The donor never
  does. The counter is raised inside the obfuscated translator and the
  triggering guest opcode has not been identified. The fix does not depend
  on the answer — the ring path is unreachable now — but a future Mesa or
  blob change could reintroduce it.
* **The pool-B workspace is a concurrency limit, not a leak fix.** The
  workspace is held for the whole life of a guest thread, so the pool
  bounds how many guest threads can translate at once. Sixteen is
  comfortable for these titles; a title with more threads would need a
  bigger pool, and the bitmap is one `u32`, so the ceiling is 31.
* **The magenta screen on Shadow Fight 2** — see
  [../../19-gl-spoofing.md](../19-gl-spoofing.md) and the section on the
  drirc A/B below. The app *loads* on the first try now, but renders
  Unity's magenta failure screen. The drirc's `force_glsl_version` is the
  per-app knob; note that in Mesa it only forces the default `#version`
  for shaders that **lack** an explicit one, so it is not the same thing
  as the version the app is *told* about.
