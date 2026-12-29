# The translation-mode switch

This page explains why a patched libhoudini blob never drew, and the fix that
is built into AOPC. Read it before changing `tools/patch-houdini-pool.py`. Three
earlier fixes in this repository were wrong because they did not account for
this switch.

## Summary

For each translation request, libhoudini chooses between translating inline
and handing the request to a shared "contexts ring", controlled by one global
counter:

```text
0x445d0b  cmp dword [0x67466c], 2
0x445d12  jae 0x4466de        ; -> the ring consumer, 0x291a70
```

- `0x67466C` starts at 1 in the file.
- Six sites in the obfuscated translator raise it to 2.
- The ring exists only after the pool initialiser `0x291550` runs.
- The initialiser is reached only from the dispatcher `0x472E10`, which runs on
  the eighth translation request of a context (`cmp ecx, 8` at `0x4464CE`).

If the counter reaches 2 before the initialiser runs, the guest thread takes
the ring path, the ring does not exist, and the process spins in the ring-empty
wait at `0x291B42` forever. No first frame.

Measured on the live machine (Candy Crush, `clear=cache`):

| Blob | `inited` | `ringCap` | Mode `0x67466C` | Outcome |
|---|---|---|---|---|
| Donor, unmodified | `0x1` | `0x4` | `0x1` | Draws in about 20 s |
| Any earlier AOPC patch | `0x0` | `0x0` | `0x2` | Never draws, spins |
| Donor with mode forced to 2 at runtime | `0x0` | `0x0` | `0x2` | Never draws |

The last row is the control experiment: the unmodified donor breaks when the
counter is forced to 2, proving the counter is the cause rather than another
patch change.

## Correct fix

Do not patch the ring's divisor, and do not call the initialiser from the ring
wait.

### `--no-ring-path`

The test is:

```text
0x445d0b  83 3d 5a e9 22 00 02   cmp dword [0x67466c], 2
0x445d12  0f 83 c6 09 00 00      jae 0x4466de
```

The immediate of the `cmp` is a sign-extended byte. Changing it from `02` to
`ff` compares against `-1`, so `jae` is taken only when the counter is
`>= 0xffffffff`, which never happens. The shared-ring path becomes unreachable
and the inline path is always used, matching what the unmodified donor does on
AOPC.

One byte at `0x445D11`: `02` to `ff`.

```sh
python3 tools/patch-houdini-pool.py --in donor.so --out patched.so \
    --pool-b 16 --no-ring-path
```

### `--mode-pin N`

`--mode-pin N` rewrites the immediate of the six direct stores:

```text
0x27ed37 0x27f70e 0x27fc00 0x2bc7a2 0x2bcc0e 0x2bcf32
    c7 00 02 00 00 00   mov dword [rax], 2
```

to `mov dword [rax], N`.

This is not sufficient. There is also an indirect writer:

```text
0x27dd3e  48 8d 35 27 69 3f 00   lea rsi, [0x67466c]
0x27dd45  48 89 b2 39 1a 00 00   mov qword [rdx + 0x1a39], rsi
```

It saves the counter's address in a struct field and stores through it later.
A per-site patch cannot reach it. Bad Piggies reaches it: with `--mode-pin 1`
the counter still reaches 2 at about t=16 s. Use `--no-ring-path` unless
per-site behaviour is specifically wanted.

Results (Candy Crush, `clear=cache`):

| Blob | Bytes changed | First-try load | `inited` | `poolBcnt` | `modecnt` | `poolBmap` |
|---|---|---|---|---|---|---|
| Donor | 0 | 19.4 s / 20.6 s | 1 | 1 | 1 | `0x1` |
| `--pool-b 1 --mode-pin 1` | 6 | 14.4 s | 1 | 1 | 1 | `0x1` |
| `--pool-b 16 --mode-pin 1` | 8 | 14.0 s | 1 | `0x10` | 1 | `0xffff` |
| `--pool-b 1 --divisor-fix` | 6 | Never draws | 0 | 0 | 2 | `0x0` |
| `--pool-b 16 --divisor-fix` | 8 | Never draws | 0 | 0 | 2 | `0x0` |

The mode-pinned blob is faster than the donor (14 s versus 20 s): the inline
path does not hand the request to the ring and wait for it.

`--pool-b N` is the separate fix for the pool-B workspace deadlock, documented
in [06-pool-b-deadlock](06-pool-b-deadlock.md). The donor ships one pool-B
workspace, and a second guest thread spins forever waiting for it.

## Acceptance matrix for the shipped blob

Blob: `--pool-b 16 --no-ring-path`, sha256
`5c4f83b03b6f5b1159fe19d32a65677e6529b02e866f154d59d28df48da8ec7c`, three
bytes from the donor. Machine: Intel hardware, Android 17. Every run is a first
try: the app is started once, and the result is Android's own
`ActivityTaskManager: Fully drawn` marker plus a liveness check.

| Game | `clear=cache` x3 | `clear=data` (`pm clear`) | First-try draw time |
|---|---|---|---|
| Candy Crush `com.king.candycrushsaga` | 3/3 drawn and alive | 1/1 drawn and alive | 13.5-14.4 s |
| Bad Piggies `com.rovio.baba` | 3/3 drawn and alive | 1/1 drawn and alive | 21.3-25.3 s |

`poolBmap = 0xffff` in every passing run: all sixteen workspaces are free, so
no guest thread holds or waits for one. `inited = 1`, `ringCap = 4`. The donor
for comparison: Candy Crush 19.4-20.6 s, and Bad Piggies never drew; it died of
an input-dispatch ANR.

The ART `FinalizerTimeoutMs` override is not needed. With
`dalvik.vm.extra-opts` cleared the matrix still passes (Candy Crush 3/3, Bad
Piggies 1/1), so `ro.hw_timeout_multiplier` does not need to be landed in
`device.mk`. Do not add it speculatively.

### Cold boot

The bind mount used by `tools/houdini-swap.sh` does not survive a reboot. For a
cold-boot test the blob must be placed in the partition:

```sh
adb root; adb remount
adb push android_17/device/aopc/aopc/houdini/lib64/libhoudini.so \
    /data/local/tmp/libhoudini.shipped.so
adb shell cp /data/local/tmp/libhoudini.shipped.so /system/lib64/libhoudini.so
adb reboot
```

Cold boot, first try, `clear=cache`:

| Blob | Candy Crush | Bad Piggies |
|---|---|---|
| Donor | 41.9 s | 26.9 s |
| Patched, in `/system` | 50.6 s | 27.6 s |

Both work cold. The patched build is slower on Candy Crush cold and faster warm
(13.5 s versus the donor's 19-20 s). Treat the cold number as the first sample
of a cold translator cache rather than a regression; it was taken once, right
after a reboot.

### Reproducing

The shipping image does not patch the blob on disk. `libnb` is the native
bridge ART loads, and it applies these three bytes in memory at load time. The
blob in the tree is the unmodified donor.

```sh
# what the image does: libnb patches the blob at load time
adb logcat -c
adb shell am start -n com.rovio.baba/com.rovio.abba.vkquality.VkQualityActivity
adb logcat -d -s libnb      # must show 3 sites applied, 3/3 verified live

# the static blob is still the control for that: same three bytes, applied
# at build time instead of load time. tools/apply-houdini-patch.sh writes it
# outside the tree.
bash tools/apply-houdini-patch.sh
adb push out/houdini/libhoudini.patched.so /data/local/tmp/libhoudini.patched.so
ADB_SERIAL=192.168.0.3:33445 bash tools/houdini-swap.sh \
    /data/local/tmp/libhoudini.patched.so any
ADB_SERIAL=192.168.0.3:33445 bash tools/game-repeat-load.sh \
    com.king.candycrushsaga .CandyCrushSagaActivity 3 cache
```

Caveat: the first run after a framework restart, which the swap triggers with
`stop; start`, failed once for Candy Crush. The guest trapped repeatedly in
JIT-generated code, logged by houdini as an ARM backtrace dump. Every later run
passes. The cold-boot case must re-swap because the bind mount does not survive
reboot.

## Rejected approaches

These are still in `tools/patch-houdini-pool.py` and must not be reintroduced.

### `--divisor-fix`

```text
0x291aba  mov esi, dword [0x87af2c]   ; the ring capacity
0x291ac0  div esi                     ; <- SIGFPE when the capacity is still 0
```

Replacing the load with the constant 4 removes the SIGFPE but breaks the app:
the app never raises the mode counter, so it takes the ring path with no ring
and hangs. Reproduced with `--pool-b 1 --divisor-fix` alone (6 bytes changed
from the donor): the app reaches `mode=2`, `inited=0`, and never draws.

The divisor fix is not needed once the mode counter is pinned. With `mode == 1`
the ring consumer is not entered before the initialiser runs, so the capacity
is already 4.

### `--wait-init`

The ring-empty wait block at `0x291B42` was rewritten to call a guarded stub
that runs the initialiser `0x291550` once, guarded by the "pools initialised"
flag `0x87AED4`.

This breaks the app. The initialiser takes a global mutex (`0x87AED0`) and then
blocks in a loop at `0x291740` until every pool-A workspace is claimed by a
guest thread. Calling it from the ring consumer means the guest thread waiting
for the ring must claim the workspace, a self-deadlock that unwinds only via
the condvar timeout. The app then runs at 100% CPU on one core and never draws.

### The `vX` SIGSEGV: absolute versus RIP-relative addressing

Not a separate bug, a symptom of the same class of mistake. Inside this blob
every global access is RIP-relative. A stub referencing a global with an
absolute SIB encoding reads an unmapped page and the process dies with SIGSEGV
immediately. See [06-pool-b-deadlock](06-pool-b-deadlock.md).

## Every reference to the mode counter

A scan for RIP-relative references to `0x67466C` finds eleven sites: six direct
writers, one indirect writer, and four readers:

| vaddr | Instruction | Role |
|---|---|---|
| `0x27ed30` | `lea rax,[0x67466c]` + `mov dword [rax],2` | Writer, direct |
| `0x27f707` | Same | Writer, direct |
| `0x27fbf9` | Same | Writer, direct |
| `0x2bc79b` | Same | Writer, direct |
| `0x2bcc07` | Same | Writer, direct |
| `0x2bcf2b` | Same | Writer, direct |
| `0x27dd3e` | `lea rsi,[0x67466c]` + `mov [rdx+0x1a39],rsi` | Writer, indirect |
| `0x445d0b` | `cmp dword [0x67466c],2` | The switch |
| `0x456ac0` | `cmp dword [rbx],1` | Reader, native-bridge glue |
| `0xd2aa9` | `cmp dword [rcx],1` | Reader |
| `0xbaa43` | `lea rcx,[0x67466c]` | Reader; address embedded in JIT-emitted code |

The scan that finds them:

```js
Memory.scan(base, m.size, '48 8d 05 ?? ?? ?? ?? c7 00 02 00 00 00', { ... });
```

`c7 05 <disp32> <imm32>` is 10 bytes, so the next instruction is
`disp_offset + 8`, not `+ 4`.

## The six mode-2 store sites

All six are the same two-instruction sequence inside the obfuscated translator.
The code uses computed jumps, so it does not read as normal control flow:

```text
0x27ed30  lea rax, [0x67466c]
0x27ed37  mov dword [rax], 2
0x27ed3d  lea rax, [0x2de53]      ; dispatch table entry
0x27ed44  mov rcx, rax
0x27ed47  xor rcx, rbx
0x27ed4a  and eax, ebx
0x27ed4c  lea rax, [rcx + rax*2]
0x27ed50  jmp rax
```

They are located at runtime with Frida's `Memory.scan()` rather than hard-coded
offsets; see [Frida](../18-frida.md). The same pattern verifies the
`--pool-b` stores.

## What the mode-2 path is

A crash tombstone from a run taking the mode-2 path shows the translator
calling the linker's internal symbol:

```text
Cause: trying to execute non-executable memory.
backtrace:
  #00 pc 000000000019bfb0  linker64 (__dl_solist_get_head()+0)
  #01 pc 00000000002a4aac  libhoudini.so
```

`__dl_solist_get_head()` returns the head of the dynamic linker's `so_list`.
Houdini walks that list to find guest library load addresses, so the mode-2
path is an "ask the linker where the guest code is" path that makes the
translator use the shared ring.

Important caveat: this SIGSEGV is an artefact of Frida. With Frida injected,
the agent is another entry in the linker's `so_list`, and houdini picks the
wrong entry and jumps through a data pointer. Without Frida the same state
hangs instead of crashing. Do not chase the SIGSEGV; chase the mode counter.

## Addresses, confirmed live

| What | vaddr | Note |
|---|---|---|
| Mode counter | `0x67466C` | 1 = inline path, 2 = ring path |
| Mode check | `0x445D0B` | `cmp dword [0x67466C], 2` |
| Mode check branch | `0x445D12` | `jae 0x4466DE` |
| Dispatcher | `0x472E10` | Calls initialiser at `0x472E41` |
| Dispatcher cadence | `0x4464CE` | `cmp ecx, 8`; per-context counter at `ctx+0x794` |
| Ring consumer | `0x291A70` | Ring path worker loop |
| Ring-empty wait | `0x291B42` | Missing ring becomes an infinite spin |
| Ring capacity | `0x87AF2C` | Set to 4 by initialiser at `0x291659` |
| Pool initialiser | `0x291550` | Mutex `0x87AED0`, flag `0x87AED4` |
| Pool-A wait loop | `0x291740` | Blocks until every pool-A workspace is claimed |
| Pool-B count | `0x291351`, `0x2917C6` | `--pool-b` patches both |
| Pool-B map | `0x87AF50` | Free-workspace bitmap |
| Pool-B table | `0x87AF48` | Base of the `N * 0x25C30` workspace array |

## Measurement recipe

1. Run `adb root`, then `tools/houdini-swap.sh <blob> any`. The swap restarts
   the framework because apps fork from zygote and inherit its mapping. Without
   the restart the app runs the old blob and A/B results are wrong. The swap
   verifies the bytes zygote has mapped.
2. Wait for `cmd package resolve-activity` to resolve again. Right after a
   framework restart `am start` returns `-92` (`START_CLASS_NOT_FOUND`) and the
   app never launches.
3. Clear the keyguard: `input keyevent KEYCODE_WAKEUP` and
   `wm dismiss-keyguard`. A locked screen looks like a hang.
4. Compare like-for-like on cache state: `clear=cache` every run. A poisoned
   cache from an earlier aborted run makes every blob look broken.
5. Read globals with `tools/poolprobe.py <pid>`: `inited`, `ringCap`,
   `poolBcnt`, `poolBmap`, `modecnt`. The fingerprint of the never-draws bug is
   `inited=0`, `ringCap=0`, `modecnt=2`.

## Live instrumentation

- `tools/frida/houdini-mode-trace.js` hooks the initialiser, dispatcher, ring
  consumer, mode check, and six mode-2 stores; it dumps globals every 2 s. The
  stores are found with `Memory.scan()`, so no offsets are hard-coded.
- `tools/frida/houdini-mode-pin.js` forces the mode counter to a value read
  from `/data/local/tmp/mode-target`. This enables the control experiment: the
  donor breaks when the counter is forced to 2.

Attach early: the counter is raised about 300 ms after app start, and a Frida
attach takes about a second. Poll `pidof` in a tight loop and attach as soon as
the process appears.

## Open questions

- Why does the patched blob raise the counter at all? The donor never does.
  The counter is raised inside the obfuscated translator, and the triggering
  guest opcode has not been identified. Catching the backtrace of the store is
  the next step. The Frida agent perturbs the linker's `so_list`, so the trace
  must come from a blob that does not crash when the mode-2 path runs, or the
  store must be caught before the path continues.
- Whether any app on AOPC needs the mode-2 path. The donor never uses it for
  Candy Crush or Bad Piggies, but disabling it is a behaviour change and needs
  both games tested plus a soak run.
- Bad Piggies is separate. With `--pool-b 16 --mode-pin 1` it does initialise
  (`inited=1`, `ringCap=4`), but the counter still reaches 2 at about t=16 s
  through the indirect writer, after which `poolBmap` settles at `0x1fff`, 12
  of 16 workspaces held, and CPU climbs from 275% to 740% over the next 30 s.
  The app then dies of an input-dispatch ANR ("Waited 36450 ms for
  MotionEvent"), not a pool deadlock. `--no-ring-path` is the candidate fix;
  measure it on the machine.
- The pool-B deadlock is only half-fixed. `--pool-b 16` gives every guest
  thread its own workspace, but the workspace is held for the whole life of the
  thread, so the pool is a concurrency limit, not a leak fix. See
  [06-pool-b-deadlock](06-pool-b-deadlock.md).
