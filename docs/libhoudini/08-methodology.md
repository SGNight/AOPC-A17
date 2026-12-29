# How the libhoudini fix was found

This page describes the instruments, the order they were used in, and the traps
that cost the most time. [07-translation-mode-switch.md](07-translation-mode-switch.md)
covers the root cause and the patch.

All measurements were on real hardware: a Lenovo ThinkPad with an Intel iGPU
and an AMD GPU running Android 17 x86_64, not QEMU. The QEMU image has no GPU
stack that can run these apps, so every measurement here is from hardware.

## Instruments

| Tool | What it does | What it proved |
|---|---|---|
| `tools/houdini-swap.sh` | Bind-mounts a blob over `/system/lib64/libhoudini.so`, restarts the framework, then verifies the bytes zygote has mapped | Without the framework restart every A/B result is wrong: apps fork from zygote and inherit its mapping |
| `tools/poolprobe.py` | Reads pool and ring globals from `/proc/<pid>/mem` | The diagnosis rested on four numbers: `inited`, `ringCap`, `modecnt`, `poolBmap` |
| `tools/houdini_addr.py` | Resolves a `libhoudini.so` vaddr to its runtime address from `/proc/<pid>/maps` plus ELF program headers | Globals live in `.bss`, an anonymous mapping; `load_base + vaddr` reads another object's bytes and returns plausible garbage, which produced a wrong pool table believed for days |
| `tools/game-first-load.sh` | One first try, then DRAWN+ALIVE, NEVER-DREW, DREW-THEN-DEADLOCK, or KEYGUARD, with `clear=none\|cache\|data` | "The app started" and "the app drew" are different questions; only Android's `Fully drawn` marker plus a liveness check is evidence |
| `tools/game-repeat-load.sh` | Repeats the first try N times and summarises verdicts | A single run is not a result; cold-start flakiness only appeared in repetitions |
| `tools/houdini-progress.sh` | Samples RSS and the contexts-ring read pointer | Separates "translating" from "stuck" |
| `tools/houdini-thread-dump.sh` | Runs `debuggerd -b <pid>` for every native thread | Shows where the main thread is |
| `tools/frida/houdini-mode-trace.js` | Frida hooks for the pool initialiser, dispatcher, ring consumer, mode check, and six mode-2 stores found with `Memory.scan()` | Proved the counter is raised about 300 ms into app life and where |
| `tools/frida/houdini-mode-pin.js` | Frida forces the mode counter to a value read from the machine | Control experiment: forcing the counter to 2 breaks the unmodified donor the same way patched blobs broke |
| `tools/patch-houdini-pool.py` | The patcher: `--pool-b N`, `--no-ring-path`, `--mode-pin N` | Refuses to write unless every site still has the expected bytes |
| `tools/apply-houdini-patch.sh` | Regenerates the shipped blob from the donor behind a donor-sha256 guard | Reproducibility |

The Frida details are in [Frida](../18-frida.md): spawning is unavailable, the
attach must be early, `frida-server` dies on every framework restart, and the
SIGSEGV in the tombstone is a Frida artefact.

## Order that worked

1. Find a symptom that can be counted. "The game hangs" is not measurable;
   "Android never logged `Fully drawn`" is. Every tool above turns an impression
   into a number.
2. Read the live state of the suspected subsystem. `poolprobe.py` and the
   address resolver gave `inited=0 ringCap=0 modecnt=2` for a broken app and
   `inited=1 ringCap=4 modecnt=1` for a working one. That difference was the
   whole search space.
3. Bisect the patch one byte at a time: pool-b only, divisor only, wait-init
   only, and combinations. This ruled out `--divisor-fix` and `--wait-init`,
   which were new bugs rather than fixes.
4. Find the switch in the binary. Once `modecnt` was suspect, scanning every
   RIP-relative reference to its address found the switch at `0x445D0B` and the
   six writers.
5. Prove causation. Force the counter to 2 in the unmodified donor. That
   reproduces the failure, proving the counter is the cause.
6. Patch at the test, not at the writers, because one writer is indirect.

## Traps

### Stale cache

`clear=none` made every blob look broken because the first aborted run left a
poisoned cache. The donor only drew in about 8 s with `clear=cache`. Every A/B
since uses `clear=cache`, and the acceptance matrix also runs `clear=data` (a
full `pm clear`, a genuine first-ever run). Always compare like-for-like cache
state.

### Framework restart

Apps fork from zygote and inherit zygote's mapping of `libhoudini.so`. Swapping
the file on disk does nothing until the framework restarts. `tools/houdini-swap.sh`
does the restart and verifies the bytes zygote has mapped. That printout is the
only proof the A/B is real.

### `am start` right after a framework restart

It returns `-92` (`START_CLASS_NOT_FOUND`) because the package manager has not
republished the activity. The app never launches and the test measures nothing.
Wait until `cmd package resolve-activity` resolves again.

### Keyguard

A locked screen looks exactly like a hang. Run
`input keyevent KEYCODE_WAKEUP` and `wm dismiss-keyguard` before every
measurement.

### `.bss` addressing

Pool globals are in `.bss`, an anonymous mapping where file offset is not
runtime address. Reading `load_base + vaddr` gives another object's bytes that
look plausible. `tools/houdini_addr.py` resolves it from `/proc/<pid>/maps` plus
program headers.

### RIP-relative addressing

Inside this blob every global is reached with a RIP-relative displacement. A
stub using absolute SIB encoding reads an unmapped page and the process dies
with SIGSEGV immediately (the "vX" crash). Scan for the displacement, not the
absolute address, and remember that `c7 05 <disp32> <imm32>` is 10 bytes, so the
next instruction is `disp_offset + 8`.

### A patch that changes control flow

`--divisor-fix` replaces a memory load with a constant. The value is the same,
but timing changes: the ring consumer no longer faults when capacity is 0, so
it spins instead of dying, and the translation strategy changes. A patch that
only changes a constant can still change control flow.

### A symptom that is not a cause

The pool-B deadlock was real, and the measurement that the pool-B fix removed
it was real too, but both were taken on blobs whose app never started
translating. `poolBmap=0x7` on a blob that had not initialised anything means
nothing had touched the pools yet, not that the pools are healthy. Two of three
earlier fixes were validated this way. A measurement on a subject that never
started is not a measurement.

### Answering the wrong question

ART's `FinalizerWatchdog` kills a still-starting app at about 99 s. That was a
real blocker worth understanding, but after the mode fix it no longer fires,
and `ro.hw_timeout_multiplier` does not need to be set. Do not add it
speculatively; it only hides real stalls. The acceptance matrix runs with
`dalvik.vm.extra-opts` cleared so the shipped configuration is tested.

## Measurement recipe

```sh
# 1. build the candidate
python3 tools/patch-houdini-pool.py --in donor.so --out /tmp/cand.so \
    --pool-b 16 --no-ring-path

# 2. put it on the machine and swap it in (restarts the framework)
adb push /tmp/cand.so /data/local/tmp/libhoudini.cand.so
ADB_SERIAL=$S bash tools/houdini-swap.sh /data/local/tmp/libhoudini.cand.so cand
#    -> it prints the bytes zygote has mapped. Read them.

# 3. wait for the package manager, clear the keyguard, then one first try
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

Fingerprint of the fixed state:

```text
inited=0x1   ringCap=0x4   poolBcnt=0x10   poolBmap=0xffff
```

`poolBmap=0xffff` matters: all sixteen workspaces are free, so no guest thread
holds or waits for one. The donor's `poolBmap=0x0` means the single workspace is
taken and every further guest thread spins on it.

Fingerprint of the broken state:

```text
inited=0x0   ringCap=0x0   modecnt=0x2
```

## Open questions

- Why the patched blob raises the counter at all. The donor never does. The
  counter is raised inside the obfuscated translator, and the triggering guest
  opcode is unknown. The fix does not depend on the answer because the ring
  path is unreachable now, but a future Mesa or blob change could reintroduce
  it.
- The pool-B workspace is a concurrency limit, not a leak fix. The workspace is
  held for the whole life of a guest thread, so the pool bounds how many guest
  threads translate at once. Sixteen is comfortable for these titles; more
  threads would need a larger pool, and the bitmap is one `u32`, so the ceiling
  is 31.
- The magenta screen on Shadow Fight 2: see
  [GL spoofing](../19-gl-spoofing.md) and the drirc A/B section. The app loads
  on the first try now but renders Unity's magenta failure screen. The drirc's
  `force_glsl_version` is the per-app knob. In Mesa it only forces the default
  `#version` for shaders that lack an explicit one, so it is not the version
  the app is told about.
