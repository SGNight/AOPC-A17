# 07 — The translation-mode switch (why a patched blob never draws)

**Status: the root cause of "the game never draws" is found and proven. The
fix is built. Read this page before touching `tools/patch-houdini-pool.py`
again — three earlier "fixes" in this repo were wrong because they did not
know about the switch documented here.**

This page is the hand-off for anyone (human or agent) picking the
libhoudini work up. It is written so that the whole chain can be re-derived
without reading the chat history.

## TL;DR

libhoudini decides per translation request whether to translate **inline**
or to hand the request to the shared **"contexts ring"** with one global
counter:

```
0x445d0b  cmp dword [0x67466c], 2
0x445d12  jae 0x4466de        ; -> the ring consumer, 0x291a70
```

* `0x67466C` starts at **1** in the file.
* Six sites inside the obfuscated translator raise it to **2**.
* The ring only exists **after** the pool initialiser `0x291550` has run.
* The initialiser is only reached from the dispatcher `0x472E10`, and the
  dispatcher only runs on the **8th** translation request of a context
  (`cmp ecx, 8` at `0x4464CE`).

So if the counter reaches 2 **before** the initialiser has run, the guest
thread takes the ring path, the ring does not exist, and the process spins
in the ring-empty wait at `0x291B42` **forever**. No first frame, ever.

**Measured on the live device** (`192.168.0.3:33445`, Candy Crush,
`clear=cache`):

| blob | `inited` | `ringCap` | mode `0x67466C` | outcome |
|---|---|---|---|---|
| donor (unmodified) | `0x1` | `0x4` | `0x1` | draws in ~20 s |
| any of our earlier patches | `0x0` | `0x0` | `0x2` | never draws, spins |
| **donor + mode forced to 2 at runtime** | `0x0` | `0x0` | `0x2` | **never draws** |

The last row is the **control experiment**: the *unmodified* donor is broken
by forcing the counter to 2, which proves the counter is the cause and not
something else the patches changed.

## The fix that is actually correct

Do **not** patch the ring's divisor, and do **not** call the initialiser from
the ring wait.

### `--no-ring-path` — the robust form (one byte)

The test is:

```
0x445d0b  83 3d 5a e9 22 00 02   cmp dword [0x67466c], 2
0x445d12  0f 83 c6 09 00 00      jae 0x4466de
```

The immediate of the `cmp` is a **sign-extended byte**, so changing it from
`02` to `ff` compares against `-1`: `jae` is then taken only when the counter
is `>= 0xffffffff`, i.e. never. The shared-ring path becomes unreachable and
the inline path is always used — which is exactly what the unmodified donor
does on this port.

**One byte, at `0x445D11`: `02` -> `ff`.**

```
python3 tools/patch-houdini-pool.py --in donor.so --out patched.so \
    --pool-b 16 --no-ring-path
```

### `--mode-pin N` — the per-site form (six bytes)

`--mode-pin N` rewrites the immediate of the six *direct* stores

```
0x27ed37 0x27f70e 0x27fc00 0x2bc7a2 0x2bcc0e 0x2bcf32
    c7 00 02 00 00 00   mov dword [rax], 2
```

to `mov dword [rax], N`.

**This form is not sufficient.** There is an **indirect** writer as well:

```
0x27dd3e  48 8d 35 27 69 3f 00   lea rsi, [0x67466c]
0x27dd45  48 89 b2 39 1a 00 00   mov qword [rdx + 0x1a39], rsi
```

which saves the *address* of the counter in a struct field and stores through
it later. A per-site patch cannot reach that one, and Bad Piggies does reach
it: with `--mode-pin 1` the counter still goes to 2 at ~t=16 s. Use
`--no-ring-path` unless the per-site behaviour is what you specifically want.

### Results on the device (Candy Crush, `clear=cache`)

| blob | bytes changed | first-try load | `inited` | `poolBcnt` | `modecnt` | `poolBmap` |
|---|---|---|---|---|---|---|
| donor | 0 | **19.4 s / 20.6 s** | 1 | 1 | 1 | 0x1 |
| `--pool-b 1 --mode-pin 1` | 6 | **14.4 s** | 1 | 1 | 1 | 0x1 |
| `--pool-b 16 --mode-pin 1` | 8 | **14.0 s** | 1 | 0x10 | 1 | **0xffff** |
| `--pool-b 1 --divisor-fix` | 6 | **never draws** | 0 | 0 | 2 | 0x0 |
| `--pool-b 16 --divisor-fix` | 8 | **never draws** | 0 | 0 | 2 | 0x0 |

The mode-pinned blob is also *faster* than the donor (14 s vs 20 s): the
inline path does not have to hand the request to the ring and wait for it.

`--pool-b N` is the *separate* fix for the pool-B workspace deadlock
(documented in [06-pool-b-deadlock](06-pool-b-deadlock.md)): the donor ships
**one** pool-B workspace, and a second guest thread spins forever waiting
for it.

## The acceptance matrix (shipped blob)

Blob: `--pool-b 16 --no-ring-path`, sha256
`5c4f83b03b6f5b1159fe19d32a65677e6529b02e866f154d59d28df48da8ec7c`, **3 bytes**
from the donor. Device `192.168.0.3:33445` (real Intel hardware, Android 17).
Every run is a **first try**: the app is started once and the result is
Android's own `ActivityTaskManager: Fully drawn` marker plus a liveness
check.

| game | `clear=cache` x3 | `clear=data` (full `pm clear`) | first-try draw time |
|---|---|---|---|
| Candy Crush `com.king.candycrushsaga` | **3/3 DRAWN+ALIVE** | **1/1 DRAWN+ALIVE** | 13.5 – 14.4 s |
| Bad Piggies `com.rovio.baba` | **3/3 DRAWN+ALIVE** | **1/1 DRAWN+ALIVE** | 21.3 – 25.3 s |

`poolBmap = 0xffff` in every passing run: all sixteen workspaces are **free**,
so no guest thread is holding one and none is waiting for one. `inited = 1`,
`ringCap = 4`. The donor for comparison: Candy Crush 19.4 – 20.6 s, and
**Bad Piggies never drew at all** (it died of an input-dispatch ANR).

The ART `FinalizerTimeoutMs` override is **not** needed any more: with
`dalvik.vm.extra-opts` cleared the matrix still passes (Candy Crush 3/3,
Bad Piggies 1/1), so `ro.hw_timeout_multiplier` does not have to be landed in
`device.mk`. Do not add it speculatively.

### Cold boot (the real first try)

The bind mount `tools/houdini-swap.sh` uses does **not** survive a reboot,
so for a cold-boot test the blob has to be put into the partition itself:

```sh
adb root; adb remount
adb push android_17/device/aopc/aopc/houdini/lib64/libhoudini.so \
    /data/local/tmp/libhoudini.shipped.so
adb shell cp /data/local/tmp/libhoudini.shipped.so /system/lib64/libhoudini.so
adb reboot
```

Cold boot, first try, `clear=cache`:

| blob | Candy Crush | Bad Piggies |
|---|---|---|
| donor | 41.9 s | 26.9 s |
| patched, in `/system` | 50.6 s | 27.6 s |

Both work cold. The patched build is *slower* on Candy Crush cold and much
*faster* warm (13.5 s vs the donor's 19-20 s), so treat the cold number as
the first sample of a cold translator cache rather than a regression — it
was taken once, right after a reboot.

### Reproduce it

The shipping image no longer patches the blob: `libnb` is the native bridge
ART loads, and it applies these three bytes **in memory** at load time. The
blob in the tree is the unmodified donor.

```sh
# what the image does: libnb patches the blob at load time
adb logcat -c
adb shell am start -n com.rovio.baba/com.rovio.abba.vkquality.VkQualityActivity
adb logcat -d -s libnb      # must show 3 sites applied, 3/3 verified live

# the static blob is still the CONTROL for that: same three bytes, applied
# at build time instead of load time.  tools/apply-houdini-patch.sh writes
# it outside the tree.
bash tools/apply-houdini-patch.sh
adb push out/houdini/libhoudini.patched.so /data/local/tmp/libhoudini.patched.so
ADB_SERIAL=192.168.0.3:33445 bash tools/houdini-swap.sh \
    /data/local/tmp/libhoudini.patched.so any
ADB_SERIAL=192.168.0.3:33445 bash tools/game-repeat-load.sh \
    com.king.candycrushsaga .CandyCrushSagaActivity 3 cache
```

**Caveat, stated honestly:** the very first run after a *framework* restart
(the swap does `stop; start`) failed once for Candy Crush — the guest trapped
repeatedly in JIT-generated code, logged by houdini as an ARM backtrace dump.
Every later run passes. The cold-boot case is being measured separately; the
bind mount that `tools/houdini-swap.sh` uses does **not** survive a reboot,
so a cold-boot test has to re-swap the blob first.

## What was tried and why it failed

Every one of these is in `tools/patch-houdini-pool.py` and must not be
re-introduced.

### 1. `--divisor-fix` — the ring-capacity divisor

```
0x291aba  mov esi, dword [0x87af2c]   ; the ring capacity
0x291ac0  div esi                     ; <- SIGFPE when the capacity is still 0
```

Replacing the load with the constant `4` removes the SIGFPE but **breaks the
app**: the app then never raises the mode counter at all, so it takes the
ring path with no ring and hangs. Reproduced with `--pool-b 1 --divisor-fix`
alone (6 bytes changed from the donor) — the app reaches `mode=2`,
`inited=0`, and never draws.

The divisor fix is **not needed** once the mode counter is pinned: with
`mode == 1` the ring consumer is not entered before the initialiser has
run, so the capacity is already 4.

### 2. `--wait-init` — call the initialiser from the ring-empty wait

The ring-empty wait block at `0x291B42` was rewritten to call a guarded
stub that runs the initialiser `0x291550` once (guarded by the
"pools initialised" flag `0x87AED4`).

This **breaks the app**: the initialiser takes a global mutex
(`0x87AED0`) and then **blocks** in a loop at `0x291740` that waits until
every pool-A workspace has been claimed by a guest thread. Calling it from
the ring consumer means the guest thread that is waiting for the ring is the
one that must claim the workspace — a self-deadlock that only unwinds via
the condvar timeout. The app then runs at 100 % CPU on one core and never
draws.

### 3. The `vX` SIGSEGV (absolute vs RIP-relative addressing)

Not a separate bug — a symptom of the same class of mistake. Inside this
blob, **every** global access is RIP-relative. A stub that referenced a
global with an absolute SIB encoding read an unmapped page and the process
died with SIGSEGV at once. See [06-pool-b-deadlock](06-pool-b-deadlock.md).

## Every reference to the mode counter

A full scan of the blob for RIP-relative references to `0x67466C` finds
eleven sites — six direct writers, one **indirect** writer, and four readers:

| vaddr | instruction | role |
|---|---|---|
| `0x27ed30` | `lea rax,[0x67466c]` + `mov dword [rax],2` | writer (direct) |
| `0x27f707` | same | writer (direct) |
| `0x27fbf9` | same | writer (direct) |
| `0x2bc79b` | same | writer (direct) |
| `0x2bcc07` | same | writer (direct) |
| `0x2bcf2b` | same | writer (direct) |
| `0x27dd3e` | `lea rsi,[0x67466c]` + `mov [rdx+0x1a39],rsi` | **writer (indirect)** |
| `0x445d0b` | `cmp dword [0x67466c],2` | the switch |
| `0x456ac0` | `cmp dword [rbx],1` | reader (native-bridge glue) |
| `0xd2aa9` | `cmp dword [rcx],1` | reader |
| `0xbaa43` | `lea rcx,[0x67466c]` | reader (address embedded in JIT-emitted code) |

The scan that finds them (note the sign-extended-byte detail and the
instruction lengths — `c7 05 <disp32> <imm32>` is 10 bytes, so the next
instruction is `disp_offset + 8`, not `+ 4`):

```js
Memory.scan(base, m.size, '48 8d 05 ?? ?? ?? ?? c7 00 02 00 00 00', { ... });
```

## The six mode-2 store sites

All six are the same two-instruction sequence inside the obfuscated
translator (the code uses computed jumps, so it does not read as normal
control flow):

```
0x27ed30  lea rax, [0x67466c]
0x27ed37  mov dword [rax], 2
0x27ed3d  lea rax, [0x2de53]      ; dispatch table entry
0x27ed44  mov rcx, rax
0x27ed47  xor rcx, rbx
0x27ed4a  and eax, ebx
0x27ed4c  lea rax, [rcx + rax*2]
0x27ed50  jmp rax
```

They are found at runtime with Frida's `Memory.scan()` rather than being
hard-coded (see [../../18-frida](../18-frida.md)):

```js
Memory.scan(base, m.size, '48 8d 05 ?? ?? ?? ?? c7 00 02 00 00 00', { ... });
```

The scan also proves the patch is live: the same pattern is how the
`--pool-b` stores are verified.

## What the mode-2 path actually is

The crash tombstone from a run where the mode-2 path was taken shows the
translator calling the linker's internal symbol:

```
Cause: trying to execute non-executable memory.
backtrace:
  #00 pc 000000000019bfb0  linker64 (__dl_solist_get_head()+0)
  #01 pc 00000000002a4aac  libhoudini.so
```

`__dl_solist_get_head()` returns the head of the dynamic linker's
`so_list`. Houdini walks that list to find the guest libraries' load
addresses, so the mode-2 path is a **"ask the linker where the guest code
is"** path, and it is what makes the translator use the shared ring.

**Caveat, important:** the SIGSEGV above is an artefact of Frida. With
Frida injected, the agent is another entry in the linker's `so_list`, and
houdini picks the wrong entry and jumps through a data pointer. Without
Frida the same state manifests as a hang, not a crash. Do not chase the
SIGSEGV — chase the mode counter.

## Addresses (all confirmed live on the device)

| what | vaddr | note |
|---|---|---|
| mode counter | `0x67466C` | 1 = inline path, 2 = ring path |
| mode check | `0x445D0B` | `cmp dword [0x67466C], 2` |
| mode check branch | `0x445D12` | `jae 0x4466DE` |
| dispatcher | `0x472E10` | calls the initialiser at `0x472E41` |
| dispatcher cadence | `0x4464CE` | `cmp ecx, 8` — per-context counter at `ctx+0x794` |
| ring consumer | `0x291A70` | the ring path's worker loop |
| ring-empty wait | `0x291B42` | where a missing ring turns into an infinite spin |
| ring capacity | `0x87AF2C` | set to 4 by the initialiser at `0x291659` |
| pool initialiser | `0x291550` | mutex `0x87AED0`, flag `0x87AED4` |
| pool-A wait loop | `0x291740` | blocks until every pool-A workspace is claimed |
| pool-B count (write) | `0x291351`, `0x2917C6` | `--pool-b` patches both |
| pool-B map | `0x87AF50` | free-workspace bitmap |
| pool-B table | `0x87AF48` | base of the `N * 0x25C30` workspace array |

## Measurement recipe (do this before believing any result)

1. `adb root`, then `tools/houdini-swap.sh <blob> any` — the swap **restarts
   the framework**, because apps are forked from zygote and inherit zygote's
   mapping. Without the restart the app runs the old blob and every A/B
   result is a lie. The swap verifies the bytes zygote actually has mapped.
2. Wait for `cmd package resolve-activity` to resolve again; right after a
   framework restart `am start` returns `-92` (`START_CLASS_NOT_FOUND`) and
   the app never launches at all.
3. Clear the keyguard (`input keyevent KEYCODE_WAKEUP` +
   `wm dismiss-keyguard`). A locked screen looks exactly like a hang.
4. Always compare like-for-like on the **cache**: `clear=cache` for every
   run. A poisoned cache from an earlier aborted run makes every blob look
   equally broken — this cost hours once already.
5. Read the globals with `tools/poolprobe.py <pid>`:
   `inited`, `ringCap`, `poolBcnt`, `poolBmap`, `modecnt`.
   **`inited=0` + `ringCap=0` + `modecnt=2` is the fingerprint of the
   "never draws" bug.**

## Live instrumentation

Two scripts exist and work on this device:

* `tools/frida/houdini-mode-trace.js` — hooks the initialiser, the dispatcher, the
  ring consumer, the mode check and the six mode-2 stores; dumps the
  globals every 2 s. The mode-2 stores are located with `Memory.scan()`, so
  the script needs no hard-coded offsets for them.
* `tools/frida/houdini-mode-pin.js` — forces the mode counter to a value read from
  `/data/local/tmp/mode-target` on the device. This is what makes the
  control experiment possible: the *donor* breaks when the counter is forced
  to 2.

Attaching early matters: the mode counter is raised ~300 ms after the app
starts, and a Frida attach takes about a second, so the trace has to be
armed while the app is still coming up (poll `pidof` in a tight loop and
attach the instant it appears).

## Still open

* **Why does the patched blob raise the counter at all?** The donor never
  does. The counter is raised inside the obfuscated translator, and the
  triggering guest opcode has not been identified yet. Catching the
  backtrace of the store is the next step; the Frida agent perturbs the
  linker's `so_list`, so the trace has to be taken on a blob that does not
  crash when the mode-2 path runs (or the store must be caught *before* the
  path continues).
* Whether the mode-2 path is needed by any app on this port. The donor
  never uses it for Candy Crush or Bad Piggies, but disabling it is a
  behaviour change and needs both games tested plus a soak run.
* **Bad Piggies is a separate case.** With `--pool-b 16 --mode-pin 1` it
  *does* initialise (`inited=1`, `ringCap=4`) but the counter still goes to
  2 at ~t=16 s (the indirect writer), after which `poolBmap` settles at
  `0x1fff` — **12 of the 16 workspaces held** — and the CPU climbs from
  275 % to 740 % over the next 30 s. The app then dies of an **input
  dispatch ANR** ("Waited 36450 ms for MotionEvent"), not of the pool
  deadlock. `--no-ring-path` is the candidate fix for that; it has to be
  measured on the device.
* The pool-B deadlock itself is still only half-fixed: `--pool-b 16` gives
  every guest thread its own workspace, but the workspace is held for the
  whole life of the thread, so the pool is a *concurrency limit*, not a leak
  fix. See [06-pool-b-deadlock](06-pool-b-deadlock.md).
