# 03 — The remaining blocker: Android's own startup watchdog

With the pool deadlock fixed, the games stopped deadlocking. They now
**translate** — and then get killed by Android.

```
ANR in com.rovio.baba
Reason: Process com.rovio.baba failed to complete startup
```

This is `ActivityManagerService`'s **bind-application watchdog**, not an
input-event ANR. (Every ANR in this port used to be triggered by
`source=MOUSE action=HOVER_MOVE` — a mouse *hover*, which a touchscreen would
never generate.)

## 1. Where the 15 s comes from

```
frameworks/base/core/java/android/os/Build.java:1767
    public static final int HW_TIMEOUT_MULTIPLIER =
        SystemProperties.getInt("ro.hw_timeout_multiplier", 1);

frameworks/base/services/core/java/com/android/server/am/ActivityManagerService.java:651
    static final int BIND_APPLICATION_TIMEOUT = 15 * 1000 * Build.HW_TIMEOUT_MULTIPLIER;
```

`Build.HW_TIMEOUT_MULTIPLIER` is a `static final` initialised when the class
loads, i.e. **in zygote, at boot**. `ro.hw_timeout_multiplier` is therefore
not settable at runtime — `ro.*` is read-only once the property service is
up — and it must be present **before** zygote starts.

Everything else that scales with it:

| Site | Timeout |
|---|---|
| `ActivityManagerService.java:648` | `PROC_START_TIMEOUT` = 10 s × mult |
| `ActivityManagerService.java:651` | `BIND_APPLICATION_TIMEOUT` = 15 s × mult |
| `ActivityManagerService.java:664/665` | `BROADCAST_FG_TIMEOUT` 10 s, `BROADCAST_BG_TIMEOUT` 60 s × mult |
| `ActivityManagerConstants.java:320` | `DEFAULT_SERVICE_TIMEOUT` = 20 s × mult |
| `BroadcastConstants.java:63/65/307/487` | 10 s × mult, cold-start abandon, … |
| `StackTracesDumpHelper.java:79/83/296` | 2 s / 10 s / 20 s × mult |

Multiplying it globally therefore also multiplies every broadcast and
service timeout — worth knowing before choosing the knob.

## 2. Why the guest needs longer than 15 s

The guest is ARM64 and the host is x86_64, so Houdini must **JIT** every
guest basic block. `libunity.so` alone is tens of megabytes of ARM code.

Measured on the live device with the v4 blob (correctly addressed — see
[04](04-measurement-addressing.md)):

```
  t= 3.8 s   ctxRead =   99 606      dRead = +98 660
  t= 5.6 s   ctxRead =  172 077      dRead = +66 072
  t= 7.4 s   ctxRead =  218 982      dRead = +46 905
  t= 9.1 s   ctxRead =  253 282      dRead = +34 300
  t=10.8 s   ctxRead =  278 321      dRead = +25 039
  t=12.6 s   ctxRead =  299 588      dRead = +21 267
```

Two things to read out of that table:

1. **It is working.** Tens of thousands of translation requests per second,
   for ten seconds, with RSS climbing from ~230 MB to ~345 MB. This is not a
   hang.
2. **The rate is decaying** — 98 k/s → 21 k/s over nine seconds. That is the
   profile of a JIT walking a very large library and *not* finding new hot
   code: the early burst is the start-up path, then it settles into the
   steady per-block cost.

Note also `ctxWritePub - ctxRead ≈ 400–650`: there are several hundred
requests queued at any moment, so the translator is genuinely behind.

## 3. The obvious fix, and how to land it

`ro.hw_timeout_multiplier` is a plain product property. The port layer
already owns a `PRODUCT_SYSTEM_PROPERTIES` block in
`android_17/device/aopc/aopc/device.mk` (the same block that sets
`ro.dalvik.vm.native.bridge=libhoudini.so` around line 1346), so the
one-line landing is:

```make
    ro.hw_timeout_multiplier=4 \
```

`4` gives `bindApplication` 60 s instead of 15 s.

**For a quick device experiment** without a rebuild, `/system` is ext4 and
writable on this port:

```bash
adb shell 'cp /system/build.prop /data/local/tmp/build.prop.bak'
adb shell 'printf "\nro.hw_timeout_multiplier=4\n" >> /system/build.prop'
adb reboot && adb wait-for-device
```

**For the shipped fix**, prefer a *targeted* increase over a global one: a
`frameworks/base` patch that scales `BIND_APPLICATION_TIMEOUT` only for
processes that are running under the native bridge would leave the broadcast
and service timeouts alone. The port layer already carries ten
`frameworks/base` patches, so this fits the existing structure — but it costs
a full `frameworks/base` rebuild, whereas the product property costs only the
`device.mk` change.

Both were left **unlanded** pending an explicit decision; see the
open-items list in [README.md](README.md).

## 4. Can the translator be made parallel instead?

That would be the better fix — it makes the app *fast* rather than merely
patient. The infrastructure is there: four `dTi` worker threads exist (v4),
the pending ring exists at `0x87AEF8`, and `sub_291CF0` is the worker loop.

### The decision point

`sub_472E10` ("get a translation context") chooses between:

* **inline** — translate the block on the calling thread (`sub_291810`), or
* **parallel** — push the context onto the pending ring (`0x87AEF8`) and wake
  a worker (`sub_298EE0(&unk_87AEE0)`).

Byte-accurate disassembly of the decision (the donor contains Tigress "Maze"
data blobs, so a linear `objdump` desyncs for ~48 bytes at `0x472EE0`; start
at a real instruction boundary):

```
00472ee3  cmpl $0x0,0x87aedc      ; pool B count
00472eea  je   0x47300b           ;   -> v11 = 1
00472ef0  cmpl $0x4,0x87af10      ; pending-queue count
00472ef7  setb %al
00472efa  cmpl $0x0,0x87aed8      ; pool A count
00472f01  setne %bpl
00472f05  and  %al,%bpl           ; v11 = (pendCnt < 4) && (poolA != 0)
…
00472fee  cmpl $0x0,0x87aed8      ; pool A count
00472ff5  jne  0x47301c           ;   -> the pool-A bookkeeping path
00472ff7  test %bpl,%bpl
00472ffa  jne  0x47305a           ;   -> push onto the pending ring
00472ffc  jmp  0x291810           ;   -> inline translation
…
0047305a  lea  0x87aef8,%rax
0047306a  call 0x2923c0           ;   sub_2923C0(pending, ctx)
00473072  test %eax,%eax
00473074  je   0x472ffc           ;   ring full -> fall back to inline
00473076  lea  0x87aee0,%rdi
0047307d  call 0x298ee0            ;   wake the worker
```

With the live values (`poolB = 4`, `poolA = 4`, `pendCnt = 0`) **`v11` is
provably 1**, so the parallel path should be taken — yet the pending ring
stays empty for the whole run:

```
pend: pendArray=479002400 pendRead=0 pendWriteRes=0 pendWritePub=0 pendCap=4 pendCnt=0
```

### The experiment that settled it

The first pool patcher carried a `--force-parallel` diagnostic that turned
the conditional into an unconditional jump (`0x472FFA`: `75 5e` → `eb 5e`),
so the push was taken whenever the code reached the decision point. That
patcher was removed in the 2026-10-28 tool cleanup — the diagnostic was a
dead end and `tools/patch-houdini-pool.py` does not carry it — so the
experiment cannot be repeated as it was run. The result it produced is what
matters:

Result: **nothing changed.** The pending ring is still untouched
(`pendWriteRes = 0`), and `dword_67BBA4` — the counter the pool-A
bookkeeping path decrements at `0x47301C` — stays frozen at **256** for the
entire run:

```
  t= 3.8  pendWriteRes=0  ctxTick=256
  t= 5.6  pendWriteRes=0  ctxTick=256
  …
  t=12.6  pendWriteRes=0  ctxTick=256
```

A counter that is decremented tens of thousands of times a second cannot
read 256 six times in a row. **Execution never reaches `0x472FF7` at all.**
`sub_472E10` leaves earlier, through the early return at `0x472E72`.

### Why it leaves early

`sub_445B70` (the translation handler) calls **two** things, and the
difference between them is the whole story:

```
callers of sub_472E10  :  sub_445B70   @ 0x4464D9
callers of sub_291A70  :  sub_445B70   @ 0x4466DE   (acquire)
callers of sub_291810  :  sub_472E10   @ 0x473006   (inline translate)
                          sub_291CF0   @ 0x291E5C   (worker)
```

`sub_291A70` (acquire) is the **hot path**: it pops a context from the
contexts ring, takes a pool-B workspace and translates. `sub_472E10`
("get a context") is the **context-acquisition** path, and the handler only
enters it once a counter has reached eight:

```c
v42 = *(DWORD *)(v52 + 1940) + 1;
*(DWORD *)(v52 + 1940) = v42;
if ( v41 != 0 ) goto LABEL_64;
v23 = (unsigned short)(v11 >> 2);
if ( v42 >= 8 )
{
    v43 = sub_472E10(0);
    if ( v43 == 2 )               // "2" == queued to a worker
    {
        v23 = (unsigned short)(v11 >> 2);
        *(DWORD  *)(v52 + 1940) = 0;
        *(QWORD  *)(v52 + 1944) = -1;
    }
}
```

So `sub_472E10` is a *batch/prefetch* entry point, not the per-request path.
Its "inline vs parallel" decision therefore governs a small fraction of the
work, and the fraction that does reach it bails out at the ring-empty test:

```
00472f3c  cmp %edx,%ecx
00472f3e  je   0x472e72      ; "the contexts ring is empty" -> return 0
```

### What was ruled out along the way

* **The null-slot theory — refuted by measurement.** `sub_291550` creates
  only **three** context objects (`qword_87AF40` is a 96-byte block = 3 × 32)
  for a **four**-slot ring, so a stale duplicate pointer sits in slot 3. It
  is *not* NULL, though, so the `je 0x472e72` at `0x472FB5` never fires.
  Reading the four slots live:

  ```
  ctx slots : ['0x…0040', '0x…0000', '0x…0020', '0x…0040']   # slot 3 == slot 0
  pend slots: ['NULL', 'NULL', 'NULL', 'NULL']
  ```

* **Capacity 3 — no effect.** A build with `--capacity 3` (the contexts ring
  resized to match the three objects, divisor included) behaves identically:
  `pendWriteRes` stays 0, `ctxTick` stays 256, `ctxCnt` drops 2 → 1 and the
  translation rate is unchanged. The mismatch was real but it is not what
  gates the worker path.

* **Forcing the branch — no effect.** `--force-parallel` (`0x472FFA`:
  `jne` → `jmp`) makes the push unconditional at the decision point, and the
  pending ring is *still* never written and `dword_67BBA4` *still* never
  moves. Combined with the counter being frozen, this proves execution never
  reaches `0x472FF7`.

### The conclusion that matters

The four `dTi` workers are not "idle because of a bug" — they are idle because
**the per-request path never hands them anything**. The parallel path exists
for a bulk/prefetch operation that this workload does not trigger.

So parallelism is **not** a one-byte patch away. Making it pay off would mean
changing how the contexts ring allocates contexts, which is a substantially
deeper change than the pool patch — and it is the wrong first move, because
the app is not deadlocked, it is merely slower than 15 seconds.

### Recommended order of work

1. **Land `ro.hw_timeout_multiplier`** — one line, and it directly addresses
   the measured failure. Verify AB2 and Shadow Fight 2 reach gameplay.
2. Only then look at making translation parallel, and only if the games are
   still too slow to be usable.

### Open threads

* Confirm the ring-empty exit by instrumenting the counter at `v52 + 1940`
  and the ring indices in the same sample, so the two can be compared
  atomically rather than a millisecond apart.
* `v52 + 1940` is the handler's own "requests since the last worker queue"
  counter. If it saturates at 8 and never resets, that is the direct
  evidence that the `sub_472E10 == 2` return never happens.
* If the ring-empty exit is confirmed, the natural experiment is to give
  `sub_472E10` a way to *create* a context rather than only recycle one —
  i.e. raise the number of context objects `sub_291550` allocates (the 96-byte
  block at `qword_87AF40`).

## 4b. A second, separate watchdog: ART's FinalizerWatchdog

While the app was still translating, ART killed it at ~99 s with

```
E AndroidRuntime: FATAL EXCEPTION: FinalizerWatchdogDaemon
  java.util.concurrent.TimeoutException: ReferenceQueueDaemon timed out
```

That is ART, not the framework's 15 s startup watchdog. The watchdog is
`art::FinalizerWatchdogDaemon`; it gives the `ReferenceQueueDaemon`
`Opt::FinalizerTimeoutMs` milliseconds (default **10000**, see
`art/runtime/runtime_options.def` and `art/runtime/parsed_options.cc`) to
make progress, and throws if it does not.

It can be raised **without a rebuild**, because `dalvik.vm.extra-opts` is
parsed when the zygote starts and every app inherits it:

```sh
adb shell 'setprop dalvik.vm.extra-opts "-XX:FinalizerTimeoutMs=120000"'
adb shell 'setprop ctl.restart zygote'
```

With the timeout raised the app survives past 99 s and keeps translating
at 100 % CPU on one core — but it still never drew a frame, because the
real blocker was the translation-mode switch
([07-translation-mode-switch.md](07-translation-mode-switch.md)).

**After the mode fix this watchdog is no longer the blocker.** The whole
acceptance matrix (both games, `clear=cache` and `clear=data`) passes with
`dalvik.vm.extra-opts` **cleared**, i.e. with ART's default 10 s timeout.
So `ro.hw_timeout_multiplier` does **not** have to be landed in
`device.mk` for these games — do not add it speculatively, it only hides
real stalls.

Note the difference between the two timeouts: `ro.hw_timeout_multiplier`
multiplies the *framework*'s timeouts (ANR, `BIND_APPLICATION_TIMEOUT`,
broadcast) and is read in the zygote's class initialiser, so it has to be
in `build.prop` before boot. ART's `FinalizerTimeoutMs` is a different
watchdog, and it can be changed at runtime.

## 5. What is *not* the cause (all measured, all negative)

| Hypothesis | Test | Result |
|---|---|---|
| GPU / GL version / extensions | 5-way drirc A/B (baseline, no-QCOM-ext, Adreno 540, Adreno 630, no entry at all) | **no effect whatsoever** — identical `ctxRead`, RSS and main-thread PC |
| Shader cache | `MESA_SHADER_CACHE_DIR` with a writable 0777 dir, `SHOW_STATS=1`, env verified in `/proc/<pid>/environ` | Mesa writes **zero** files |
| WebView | `libwebviewchromium_plat_support.so` patched (one `svc` → `nop`) | WebView works; not implicated |
| The `fugu` gate | A/B, forced Pixelbook path | no effect |
| Unity engine cache | measured app data: `files/` 72 K, `cache/` 1 580 K, `code_cache/` 9.2 M | nothing shader-related |
| `vulkan.pastel` (SwiftShader) | removed from `PRODUCT_PACKAGES` | apps now use Mesa GLES on the real Intel GPU; the stall is upstream of rendering |
| Memory pressure | ~3 390 maps, far below `max_map_count` 65 530 | no mmap-exhaustion retry loop |
| The region hash table | (measured with the now-removed `tools/houdini-hashdump.py`) 579/16 384 buckets live, 1 224 entries, longest chain 41, **no cyclic chains, no duplicate keys** | not pathological |

## 6. The scripts

```bash
export ADB_SERIAL=192.168.1.59:33445
python3 tools/poolprobe.py <pid>                             # live pool state
# (the region-hash table dumper was removed; the live view is tools/poolprobe.py)
# (the drirc A/B harness was removed; the rendering question it opened is
#  measured by tools/dric-gl-version-ab.sh -- see 19-gl-spoofing.md)
```
