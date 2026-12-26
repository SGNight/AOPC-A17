# 09 — libnb: the runtime shim, and the boot loops it caused

This is the record of moving the three fixes out of the blob and into a
shim that patches the translator **in memory**, and of the bugs that shim
had, which showed up as a device that would not boot.

Both bugs have the same shape: **something that is not there gets read as if
it were**. Both killed the zygote inside `Runtime::Init`, which from the
outside looks exactly like a device that boot-loops.

| | |
|---|---|
| **The shim** | `android_17/device/aopc/aopc/libnb/` — `libnb.so`, the native bridge ART loads. **Published on its own: <https://github.com/SGNight/libnb>**, so other trees can pull it. |
| **The blob that ships** | the **unmodified Intel donor**, sha256 `a252c506ea7435d99839f8ae741908f8c19e2d67a445919146128eabe7fee9cb` |
| **The blob that used to ship** | the statically patched one, `5c4f83b03b6f5b1159fe19d32a65677e6529b02e866f154d59d28df48da8ec7c` |
| **The three bytes** | `0x291357` and `0x2917cc` (pool-B count 1→16), `0x445d11` (ring-path test 2→−1) — see [07](07-translation-mode-switch.md) |

## Why a shim at all

The port shipped a blob with three bytes changed. That works, and it was
measured working (see [08](08-methodology.md)), but a blob that is not the
blob Intel published cannot be checked against Intel's own digest, and it
has to be re-made for every new Intel release.

With the shim, the tree ships **the blob Intel shipped**, and the patch
lives in source next to the table that says what each byte does:

```
/system/lib64/libhoudini.so   the pristine Intel donor
/system/lib64/libnb.so        the shim: loads the donor, patches it, forwards
ro.dalvik.vm.native.bridge=libnb.so
```

ART reads `ro.dalvik.vm.native.bridge` at zygote start
(`frameworks/base/core/jni/AndroidRuntime.cpp:1147`), passes it to the
runtime as `-XX:NativeBridge=`, and the runtime `dlopen()`s it and resolves
one symbol from it: `NativeBridgeItf`.

## The part that is easy to get wrong: there are TWO paths in

The translator is reached two ways, and a pristine blob has to be patched on
**both**.

**The ART path.** The zygote dlopen()s `libnb.so`, which loads
`libhoudini.so` itself, patches the loaded image and forwards all twenty
callbacks of ART's `NativeBridgeCallbacks` (v8, 168 bytes — the shim has a
`static_assert` on that size, because a table of the wrong length is read at
the wrong offsets).

**The exec path.** binfmt_misc hands an arm64 *executable* to
`/system/bin/houdini64`. That binary **links** the translator: `libhoudini.so`
is its `DT_NEEDED` and it calls the translator's symbols directly. No libnb
callback is ever made in that process.

So the exec path is closed by putting libnb in the middle of it:

```
houdini64  --DT_NEEDED-->  libnb.so  --DT_NEEDED-->  libhoudini.so
                                 |
                                 +-- ELF constructor: load the translator, patch it
```

* `libnb/tools/patch-houdini64-bridge.py` rewrites the one `.dynstr` string
  (`libhoudini.so` → `libnb.so`, the same length, so no offset moves) and
  `build.sh` checks it on every build.
* The patch is applied in an **ELF constructor**, not on the first callback.
  The exec path makes no callback, so a lazy patch would never land there.
  It is also the right order in the ART path: ART dlopen()s the shim, the
  constructor patches the translator, and only then does ART call
  `initialize()` — the translator is never used unpatched.
* libnb has the translator as its own `DT_NEEDED`
  (`shared_libs: ["libhoudini"]`), so the loader brings in exactly one copy of
  it and the symbols `houdini64` imports still resolve to it.

## The bug: a pointer that did not outlive its callback

The first version of the patch engine found the translator's program headers
with `dl_iterate_phdr()` and **kept the pointer the callback was given**:

```cpp
inline int FindModule(dl_phdr_info* info, size_t, void* arg) {
  ModuleView* view = static_cast<ModuleView*>(arg);
  if (info->dlpi_addr == view->base) {
    view->info = info;      // <- points at the LINKER's stack frame
    return 1;
  }
  return 0;
}
```

bionic builds that `dl_phdr_info` on its own stack
(`bionic/linker/linker.cpp`, `do_dl_iterate_phdr`):

```cpp
for (soinfo* si = solist_get_head(); si != nullptr; si = si->next) {
  dl_phdr_info dl_info;        // <- a stack local
  ...
  rv = cb(&dl_info, sizeof(dl_phdr_info), data);
}                             // <- dl_info is gone after this
```

so `dlpi_phdr` was read out of a frame that no longer existed. On glibc the
same mistake reads stale-but-mapped stack and survives by luck; on bionic the
stack is clobbered and the program-header pointer comes back as a wild
address.

**What it looked like on the device:** the port **boot-looped**. The zygote
died inside `Runtime::Init`, before a single line of Java ran:

```
#00 pc 0000000000022290  /system/lib64/libnb.so (libnb::ApplyBridgePatches(void*)+240)
#01 pc 00000000000220f7  /system/lib64/libnb.so (android::(anonymous namespace)::RealBridge()+311)
#02 pc 0000000000021bfc  /system/lib64/libnb.so (android::(anonymous namespace)::nb_isCompatibleWith(unsigned int)+12)
#03 ... /apex/com.android.art/lib64/libnativebridge.so (LoadNativeBridge+479)
#04 ... libart.so (art::Runtime::Init(art::RuntimeArgumentMap&&)+34516)
signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), fault addr 0x0000002b31a01040 (read)
```

Note where it died: `isCompatibleWith` — ART's *first* call into the bridge,
right after `dlopen`. The faulting address is `dlpi_phdr` with its high
32 bits clobbered, and the tombstone's "memory near rbx" shows the
translator's ELF header at the base address, i.e. the right module was
found and only the pointer to its headers was wrong.

A zygote that dies in `Runtime::Init` is indistinguishable, from the
outside, from a device whose bootloader is unhappy: it reboots, and it
reboots again.

### The fix, and the guard

The callback now **copies** the fields it needs (`dlpi_addr`, `dlpi_phdr`,
`dlpi_phnum`) into the caller's struct, and everything afterwards works on
the copy. `dlpi_phdr` itself is still safe to keep: it points into the
linker's program-header array for the loaded object, which lives as long as
the object does.

`libnb/test/patchhex_test.cpp` is the regression test. It reads the copied
fields **after** `dl_iterate_phdr()` has returned and checks them against
what the callback saw while it was still valid. It builds and runs on the
host with no NDK and no device:

```sh
cd device/aopc/aopc/libnb
cmake -S test -B /tmp/libnb-test
cmake --build /tmp/libnb-test
ctest --test-dir /tmp/libnb-test --output-on-failure
```

## The second bug: a refused patch site was read back anyway

The engine ends with a read-back: after writing a byte it reads it again, to
prove the patch is visible in the mapping and that the page really was
writable. That read-back ran over **every** site in the table, including the
sites the engine had just *refused*:

- a vaddr that is in no loaded segment, and
- a byte that carries neither the expected nor the replacement value — the
  wrong-build case.

A refused site has no address to read. `base + vaddr` points nowhere, and
reading it is a wild read. On the device that is the same failure as the bug
above: a SIGSEGV inside `Runtime::Init`, which from the outside is a device
that boot-loops. It would have bitten on a **different build of the blob**
than the one this table was written for — exactly the case the byte check
exists to protect.

The fix is to read back only the sites that were actually written, or that
already carried the replacement. A refused site is left alone.

### The guard

`libnb/test/patch_engine_test.cpp` runs the engine against a real shared
object loaded the real way (`test/probe_target.c`), and checks the four
things that matter:

- the expected byte is written, and its neighbours are not;
- a byte that already carries the replacement is left as it is;
- a byte that carries neither value is **not** written;
- a vaddr in no segment is refused, and the engine does not crash reading it
  back.

It also checks that the page's protection is put back the way it was found,
and that a writable page elsewhere in the module is still writable
afterwards. That last one is the guard against the bug the reference
implementation has: it `mprotect()`s a hard-coded range covering `.text`
**and** `.data`, then puts the whole range back to `r-x`, which strips the
write permission from `.data` — and the translator then faults on its first
global write. Per-page mprotect cannot do that.

The probe byte lives in `.rodata` on purpose. Its page is read-only, so the
engine really has to make it writable and really has to put the protection
back; a writable probe would skip that path and prove nothing about it.

To confirm the test guards what it claims to, put the old read-back loop back
into a copy of `src/patch_engine.cpp`: the test then dies with SIGSEGV.

## How the in-memory patch is proved

A statically patched blob cannot be told apart from a runtime-patched one by
looking at the file: the file and the mapping are the same bytes. With the
shim they **disagree**, and that is the proof:

| | file on the device | the zygote's mapping |
|---|---|---|
| `0x291357` | `01` (pristine) | `10` (patched) |
| `0x2917cc` | `01` (pristine) | `10` (patched) |
| `0x445d11` | `02` (pristine) | `ff` (patched) |

`tools/libnb-verify.sh` reads both sides and prints them side by side, and
`tools/libnb-install.sh` puts the arrangement on a device (donor + shim +
the bridge property) and can put it back.

The shim's own log is the second proof, and one line of it matters more
than the rest:

```
libnb: real bridge /system/lib64/libhoudini.so loaded, NativeBridgeItf version 8
libnb: bridge build id 2747b95bd407148e139ca403d595f9f954561741 (Intel Houdini 17.0.0_z.39885.g)
libnb: pool_b_reset   0x01 -> 0x10 at vaddr 0x291357 -- pool-B workspace count 1 -> 16 (the reset path)
libnb: pool_b_init    0x01 -> 0x10 at vaddr 0x2917cc -- pool-B workspace count 1 -> 16 (the gate function)
libnb: ring_path_test 0x02 -> 0xff at vaddr 0x445d11 -- shared-ring translation path made unreachable
libnb: patch summary: 3 applied, 0 already present, 0 failed, 3/3 verified live
libnb: pool_b_count   = 0x0 (expected before initialize: 0x0)
```

`pool_b_count = 0x0` proves the pool was **not** already sized by the
unpatched code before the patch went in. If it reads `0x1`, the translator
initialised its pools during `dlopen`, before the patch landed, and the
patched byte never governed the pool size — which is the pool-B deadlock
again, with no error message anywhere.

## The device run (2026-11-22): the shim works on the port

This is the first time the shim was ever run on the port. Before it, the
ARRANGEMENT was right and the shim had never been through ART's
`LoadNativeBridge` path at all.

Installed with `tools/libnb-install.sh install`, then rebooted. The port
came up in 2 minutes, `sys.boot_completed=1`, `init.svc.bootanim=stopped`.

The three file-vs-memory disagreements, read out of the **live zygote**
(pid 804) and then out of the **live game process** (pid 5267):

```
    ok       @0x291357  file=01 (pristine donor)  memory=10 (patched)
    ok       @0x2917cc  file=01 (pristine donor)  memory=10 (patched)
    ok       @0x445d11  file=02 (pristine donor)  memory=ff (patched)
```

`/system/lib64/libhoudini.so` on the device is still `a252c506…` — the
donor, byte for byte. The patch exists only in the mapping.

The game process is the one that matters, and it is the one that has the
arm64 libraries in it:

```
lib/arm64/libunity.so
lib/arm64/libil2cpp.so
lib/arm64/libmain.so
lib/arm64/libvkquality.so
...
```

so the translator really is translating, and the patch is live in the
process that runs the translated code.

The pool-B globals in the game process, which is where the pool-B deadlock
used to happen:

| global | value | meaning |
|---|---|---|
| `0x87aedc` (count) | `0x10` | 16 workspaces — the patched value, not the donor's 1 |
| `0x87af50` (map) | `0xffff` | the full 16-bit pool map, the known-good signature |
| `0x67466c` (ring counter) | `0x02` | the shared ring is where the donor leaves it |

### The games draw

This is the part the whole patch set exists for: [08](08-methodology.md)
measured that without the ring-path byte the games **never draw** — they
start, they translate, they sit on a blank screen. With the shim they
draw:

| game | result |
|---|---|
| Angry Birds 2 (`com.rovio.baba`) | ran 60 s alive, wrote 1.6 MB (compiled ART output included), **renders its animated menu scene** |
| Modern Strike (`com.gamedevltd.modernstrike`) | ran 60 s alive, reached `SystemInfo CPU = …`, `Device Model 'samsung SM-X910'`, `CPU 'arm64-v8a'`, **renders its loading screen with 3D graphics** |

A 184-second soak of Angry Birds 2 (`tools/game-long-test.sh com.rovio.baba 180`)
held the app in the **foreground** for the whole run
(`topResumedActivity=…com.rovio.abba.vkquality.VkQualityActivity`) with the
process alive throughout and the CPU time climbing steadily — translation is
CPU-bound on the main thread, so a rising counter is the translator working,
not a stall. Verdict: `RESUMED after 5s -> the app reached a foreground
activity`.

`ro.dalvik.vm.native.bridge` reads `libnb.so`, and the exec path is closed
too: `/system/bin/houdini64` has `DT_NEEDED libnb.so`, and running it
against a non-library produces a proper translator error
(`CANNOT LINK EXECUTABLE "--help": library "--help" not found`), which
means the runner loaded and the translator answered.

### What was NOT a libnb problem

Modern Strike logs `SystemInfo CPU = x86-64 SSE3 SSE4.1 SSE4.2 AVX` here,
where the 2026-11-18 baseline runs logged `ARM64 FP ASIMD AES`. That is
**the known CPU tell**, documented in the port's log
([`../log.md`](../log.md), 2026-10-31) and in
[the single CODM page](../codm/README.md) —
the baseline runs had a Frida `uname()` hook attached and this run did not. The
`x86-64 …` string is the port's own value and belongs to the spoofing work,
not to the bridge.

The one `EGL_BAD_ALLOC` in the Modern Strike log is a **secondary** window
surface, not the game's main one: the game rendered anyway. It did not
appear in the older runs only because the game was a different build then
(1.84.5 vs 1.85.8).

### A note on the ordering

The donor has five ELF constructors of its own, and they run **before**
libnb's constructor, because a library's dependencies are initialised
first. So the donor's own init code runs against the *unpatched* bytes.

That was checked rather than assumed: the donor's constructors were walked
for a path to the three patch sites, and the only one reachable is the
pool-B reset path (`0x30c0d0 → 0x2ad9d0 → 0x291340`), which writes the
count global that the pool-B **gate** (`0x2917cc`) then overwrites before
anything allocates. The ring-path site and the gate are not reachable from
the donor's constructors at all. The device agrees: `pool_b_count` reads
`0x0` at patch time, and the game ends up with `0x10` / `0xffff`.

### The install scripts were wrong in four ways, and the device found all of them

The shim worked; the tooling that puts it on the device did not, and the
device run is what exposed it:

1. **`sed` without the `s` command.** `libnb-install.sh` wrote
   `sed -i '|a|b|' file`; toybox rejected it with `bad pattern` and
   `set -e` aborted the install **half way through**, leaving `/system`
   mounted rw and the bridge property half-changed.
2. **A second install overwrote its own backup.** The backup was
   overwritten with the *already modified* files, so a later `restore`
   would have put back a `build.prop` pointing at a `libnb.so` the restore
   had just deleted. The backup is now written only if it is not there.
3. **`sha256sum` over a file that is legitimately absent.** After a
   restore, `libnb.so` is *gone*, and that is the correct outcome — but
   `sha256sum` exits non-zero, and with `set -e` that aborted the script
   **before** the final remount.
4. **`mount -o remount` needs root, and the root was never taken.** After a
   reboot the port's adbd comes back as the *shell* user. `adb root`
   restarts adbd, and any command sent before that finishes runs as shell
   and fails with `not user mountable in fstab` — which reads like the
   filesystem refusing. The result was a `/system` left **rw** for the rest
   of the session.

The port boots fine either way (it mounts `/` ro from `fstab.aopc` on
every boot), which is exactly why #4 went unnoticed until the mount state
was checked directly. The script now takes the root shell and waits for it,
and **checks the result** of the remount instead of `|| true`:

```
== /system is writable
...
== /system is read-only again
```

`tools/libnb-verify.sh` had a matching bug: `adb shell` inside a `while
read` loop **consumes stdin**, and stdin was the list of patch sites — so
only the first site was ever checked, and the script still printed `OK`.
A green result that measured a third of what it claimed.

## The gates

`build.sh` refuses to build a tree that is not arranged like this:

| gate | what it fails on |
|---|---|
| `tools/check-houdini-blob.sh` | the shipped blob is not the pristine donor |
| `libnb/tools/check-patches.py` | the shipped blob does not hold the byte the patch table expects at every site (a new Intel build has to fail the build, not ship an unpatchable bridge) |
| `libnb/tools/patch-houdini64-bridge.py --check` | the binfmt runner links the translator directly, so the exec path would run it unpatched |

## What the shim does NOT change

* **The property surface.** `ro.dalvik.vm.native.bridge` is still read by ART
  at zygote start; renaming the bridge does not change what an app sees,
  because the spoof (`tools/aopc-spoof`) already answers `0` for it — see
  `../codm/README.md`.
* **The guest ISA.** The shim forwards whatever ISA ART hands it
  (`FORCE_GUEST_ISA`, off by default, is for the non-zygote path only).
* **The three bytes.** They are exactly the three the port shipped, with
  exactly the same meaning. The shim changes *where* they are applied, not
  *what* they are.
