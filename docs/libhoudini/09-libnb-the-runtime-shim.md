# libnb: runtime shim for patching Houdini in memory

This note records moving three translator fixes out of the `libhoudini.so`
binary and into an in-memory shim, plus the two bugs that shim had which
prevented AOPC from booting.

Both bugs have the same shape: something that is not present is read as if it
were. Both crashed the zygote inside `Runtime::Init`, which appears externally
as a boot loop.

| Item | Value |
|---|---|
| Shim location | `android_17/device/aopc/aopc/libnb/` - `libnb.so`, the native bridge ART loads. Also published at <https://github.com/SGNight/libnb>. |
| Shipped blob | unmodified Intel donor, sha256 `a252c506ea7435d99839f8ae741908f8c19e2d67a445919146128eabe7fee9cb` |
| Previously shipped blob | statically patched donor, sha256 `5c4f83b03b6f5b1159fe19d32a65677e6529b02e866f154d59d28df48da8ec7c` |
| Three patched bytes | `0x291357` and `0x2917cc` (pool-B count 1→16), `0x445d11` (ring-path test 2→−1); see [07](07-translation-mode-switch.md) |

## Why a shim exists

AOPC previously shipped a blob with three bytes changed. That worked and was
measured (see [08](08-methodology.md)), but a modified blob cannot be checked
against Intel's published digest and must be redone for every Intel release.

With the shim, the tree ships the unmodified Intel blob and the patch lives in
source next to the table describing what each byte does:

```
/system/lib64/libhoudini.so   the pristine Intel donor
/system/lib64/libnb.so        the shim: loads the donor, patches it, forwards
ro.dalvik.vm.native.bridge=libnb.so
```

ART reads `ro.dalvik.vm.native.bridge` at zygote start
(`frameworks/base/core/jni/AndroidRuntime.cpp:1147`), passes it to the runtime
as `-XX:NativeBridge=`, and the runtime `dlopen()`s it and resolves one symbol:
`NativeBridgeItf`.

## Two load paths

The translator is reached two ways, and a pristine blob must be patched on both.

**ART path.** The zygote `dlopen()`s `libnb.so`, which loads `libhoudini.so`,
patches the loaded image, and forwards all twenty callbacks of ART's
`NativeBridgeCallbacks` (v8, 168 bytes). The shim has a `static_assert` on that
size because a table of the wrong length is read at the wrong offsets.

**Exec path.** binfmt_misc hands an arm64 executable to `/system/bin/houdini64`.
That binary links the translator: `libhoudini.so` is its `DT_NEEDED` and it
calls the translator's symbols directly. No libnb callback is made in that
process.

The exec path is closed by placing libnb in the middle:

```
houdini64  --DT_NEEDED-->  libnb.so  --DT_NEEDED-->  libhoudini.so
                                 |
                                 +-- ELF constructor: load the translator, patch it
```

- `libnb/tools/patch-houdini64-bridge.py` rewrites one `.dynstr` string
  (`libhoudini.so` → `libnb.so`, same length so no offset moves), and `build.sh`
  checks it on every build.
- The patch is applied in an ELF constructor, not on the first callback. The
  exec path makes no callback, so a lazy patch would never land there. In the
  ART path, ART `dlopen()`s the shim, the constructor patches the translator,
  and only then does ART call `initialize()`, so the translator is never used
  unpatched.
- libnb has the translator as its own `DT_NEEDED` (`shared_libs: ["libhoudini"]`),
  so the loader brings in exactly one copy and the symbols `houdini64` imports
  still resolve to it.

## Bug 1: a pointer that did not outlive its callback

The first patch engine found the translator's program headers with
`dl_iterate_phdr()` and kept the pointer passed to the callback:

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

`dlpi_phdr` was read from a frame that no longer existed. On glibc the same
mistake reads stale but mapped stack and may survive; on bionic the stack is
clobbered and the program-header pointer becomes a wild address.

Symptom on AOPC: the system boot-looped. The zygote died inside `Runtime::Init`
before any Java ran:

```
#00 pc 0000000000022290  /system/lib64/libnb.so (libnb::ApplyBridgePatches(void*)+240)
#01 pc 00000000000220f7  /system/lib64/libnb.so (android::(anonymous namespace)::RealBridge()+311)
#02 pc 0000000000021bfc  /system/lib64/libnb.so (android::(anonymous namespace)::nb_isCompatibleWith(unsigned int)+12)
#03 ... /apex/com.android.art/lib64/libnativebridge.so (LoadNativeBridge+479)
#04 ... libart.so (art::Runtime::Init(art::RuntimeArgumentMap&&)+34516)
signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), fault addr 0x0000002b31a01040 (read)
```

The crash was in `isCompatibleWith`, ART's first call into the bridge after
`dlopen`. The faulting address is `dlpi_phdr` with its high 32 bits clobbered,
and the tombstone's "memory near rbx" shows the translator's ELF header at the
base address: the right module was found and only the pointer to its headers
was wrong.

A zygote dying in `Runtime::Init` is indistinguishable externally from a
bootloader problem: the system reboots repeatedly.

### Fix and regression test

The callback now copies the fields it needs (`dlpi_addr`, `dlpi_phdr`,
`dlpi_phnum`) into the caller's struct, and everything afterwards works on the
copy. `dlpi_phdr` itself is safe to keep because it points into the linker's
program-header array for the loaded object, which lives as long as the object.

`libnb/test/patchhex_test.cpp` is the regression test. It reads the copied
fields after `dl_iterate_phdr()` returns and checks them against what the
callback saw while valid. It builds and runs on the PC with no NDK and no
system image:

```sh
cd device/aopc/aopc/libnb
cmake -S test -B /tmp/libnb-test
cmake --build /tmp/libnb-test
ctest --test-dir /tmp/libnb-test --output-on-failure
```

## Bug 2: a refused patch site was read back anyway

The engine ends with a read-back: after writing a byte it reads it again to
prove the patch is visible in the mapping and the page was writable. That
read-back ran over every site in the table, including sites the engine had just
refused:

- a vaddr in no loaded segment, and
- a byte carrying neither the expected nor the replacement value (the
  wrong-build case).

A refused site has no valid address. `base + vaddr` points nowhere and reading
it is a wild read. On AOPC this caused the same SIGSEGV inside `Runtime::Init`
and a boot loop. It would have occurred on a different build of the blob than
the one the table targets, which is exactly the case the byte check protects.

The fix reads back only sites that were actually written or that already
carried the replacement. Refused sites are left alone.

### Test coverage

`libnb/test/patch_engine_test.cpp` runs the engine against a real shared object
loaded normally (`test/probe_target.c`) and checks four things:

- the expected byte is written and its neighbours are not;
- a byte already carrying the replacement is left as is;
- a byte carrying neither value is not written;
- a vaddr in no segment is refused and the engine does not crash reading it
  back.

It also checks that the page's protection is restored as found and that a
writable page elsewhere in the module stays writable. The latter guards
against a bug in the reference implementation: it `mprotect()`s a hard-coded
range covering `.text` and `.data`, then restores the whole range to `r-x`,
stripping write permission from `.data`; the translator then faults on its
first global write. Per-page `mprotect` avoids that.

The probe byte is in `.rodata` deliberately. Its page is read-only, so the
engine must make it writable and restore protection; a writable probe would
bypass that path.

Restoring the old read-back loop in a copy of `src/patch_engine.cpp` makes the
test die with SIGSEGV.

## Verifying the in-memory patch

A statically patched blob cannot be distinguished from a runtime-patched one by
looking at the file: file and mapping contain the same bytes. With the shim
they differ, which is the proof:

| Offset | File on the system | Zygote mapping |
|---|---|---|
| `0x291357` | `01` (pristine) | `10` (patched) |
| `0x2917cc` | `01` (pristine) | `10` (patched) |
| `0x445d11` | `02` (pristine) | `ff` (patched) |

`tools/libnb-verify.sh` reads both sides and prints them side by side.
`tools/libnb-install.sh` installs the arrangement on a system (donor + shim +
bridge property) and can restore it.

The shim's log is the second proof. One line matters most:

```
libnb: real bridge /system/lib64/libhoudini.so loaded, NativeBridgeItf version 8
libnb: bridge build id 2747b95bd407148e139ca403d595f9f954561741 (Intel Houdini 17.0.0_z.39885.g)
libnb: pool_b_reset   0x01 -> 0x10 at vaddr 0x291357 -- pool-B workspace count 1 -> 16 (the reset path)
libnb: pool_b_init    0x01 -> 0x10 at vaddr 0x2917cc -- pool-B workspace count 1 -> 16 (the gate function)
libnb: ring_path_test 0x02 -> 0xff at vaddr 0x445d11 -- shared-ring translation path made unreachable
libnb: patch summary: 3 applied, 0 already present, 0 failed, 3/3 verified live
libnb: pool_b_count   = 0x0 (expected before initialize: 0x0)
```

`pool_b_count = 0x0` proves the pool was not already sized by unpatched code
before the patch was applied. If it reads `0x1`, the translator initialized its
pools during `dlopen` before the patch landed, and the patched byte never
governed pool size, causing the pool-B deadlock with no error message.

## System run (2026-11-22)

This was the first run of the shim on AOPC. Before it, the arrangement was
correct but the shim had never gone through ART's `LoadNativeBridge` path.

Installed with `tools/libnb-install.sh install`, then rebooted. AOPC came up in
2 minutes, `sys.boot_completed=1`, `init.svc.bootanim=stopped`.

The three file-vs-memory differences, read from the live zygote (pid 804) and
then from the live game process (pid 5267):

```
    ok       @0x291357  file=01 (pristine donor)  memory=10 (patched)
    ok       @0x2917cc  file=01 (pristine donor)  memory=10 (patched)
    ok       @0x445d11  file=02 (pristine donor)  memory=ff (patched)
```

`/system/lib64/libhoudini.so` on the system is still `a252c506…`, the donor
byte for byte. The patch exists only in the mapping.

The game process contains the arm64 libraries:

```
lib/arm64/libunity.so
lib/arm64/libil2cpp.so
lib/arm64/libmain.so
lib/arm64/libvkquality.so
...
```

So the translator is translating, and the patch is live in the process running
translated code.

Pool-B globals in the game process, where the pool-B deadlock used to happen:

| Global | Value | Meaning |
|---|---|---|
| `0x87aedc` (count) | `0x10` | 16 workspaces - the patched value, not the donor's 1 |
| `0x87af50` (map) | `0xffff` | the full 16-bit pool map, the known-good signature |
| `0x67466c` (ring counter) | `0x02` | the shared ring is where the donor leaves it |

### Games render

[08](08-methodology.md) measured that without the ring-path byte the games
never draw: they start, translate, and stay on a blank screen. With the shim
they draw:

| Game | Result |
|---|---|
| Angry Birds 2 (`com.rovio.baba`) | ran 60 s alive, wrote 1.6 MB (compiled ART output included), renders its animated menu scene |
| Modern Strike (`com.gamedevltd.modernstrike`) | ran 60 s alive, reached `SystemInfo CPU = …`, `Device Model 'samsung SM-X910'`, `CPU 'arm64-v8a'`, renders its loading screen with 3D graphics |

A 184-second soak of Angry Birds 2
(`tools/game-long-test.sh com.rovio.baba 180`) kept the app in the foreground
for the whole run
(`topResumedActivity=…com.rovio.abba.vkquality.VkQualityActivity`), with the
process alive and CPU time climbing steadily. Translation is CPU-bound on the
main thread, so a rising counter means the translator is working, not stalled.
Verdict: `RESUMED after 5s -> the app reached a foreground activity`.

`ro.dalvik.vm.native.bridge` reads `libnb.so`, and the exec path is covered:
`/system/bin/houdini64` has `DT_NEEDED libnb.so`, and running it against a
non-library produces a translator error
(`CANNOT LINK EXECUTABLE "--help": library "--help" not found`), showing the
runner loaded and the translator answered.

### Not a libnb issue

Modern Strike logs `SystemInfo CPU = x86-64 SSE3 SSE4.1 SSE4.2 AVX` here,
where the 2026-11-18 baseline runs logged `ARM64 FP ASIMD AES`. This is the
known CPU tell documented in [`../log.md`](../log.md), 2026-10-31, and in
[the single CODM page](../codm/README.md): the baseline runs had a Frida
`uname()` hook attached and this run did not. The `x86-64 …` string is AOPC's
own value and belongs to the spoofing work, not the bridge.

The one `EGL_BAD_ALLOC` in the Modern Strike log is a secondary window
surface, not the game's main one; the game rendered anyway. It did not appear
in older runs because the game build differed (1.84.5 vs 1.85.8).

### Ordering

The donor has five ELF constructors of its own, and they run before libnb's
constructor because dependencies are initialized first. The donor's init code
therefore runs against unpatched bytes.

This was checked rather than assumed: the donor's constructors were walked for
a path to the three patch sites. The only reachable one is the pool-B reset
path (`0x30c0d0 → 0x2ad9d0 → 0x291340`), which writes the count global that the
pool-B gate (`0x2917cc`) then overwrites before anything allocates. The
ring-path site and the gate are not reachable from the donor's constructors.
The system agrees: `pool_b_count` reads `0x0` at patch time, and the game ends
up with `0x10` / `0xffff`.

### Four install script bugs found by the run

The shim worked; the tooling installing it did not:

1. **`sed` without the `s` command.** `libnb-install.sh` wrote
   `sed -i '|a|b|' file`; toybox rejected it with `bad pattern` and `set -e`
   aborted the install midway, leaving `/system` mounted rw and the bridge
   property half-changed.
2. **A second install overwrote its own backup.** The backup was overwritten
   with already-modified files, so a later `restore` would restore a
   `build.prop` pointing at a `libnb.so` the restore had deleted. The backup is
   now written only if absent.
3. **`sha256sum` over a legitimately absent file.** After a restore,
   `libnb.so` is gone, which is correct, but `sha256sum` exits non-zero and
   `set -e` aborted before the final remount.
4. **`mount -o remount` needs root.** After reboot, AOPC's adbd returns as the
   shell user. `adb root` restarts adbd, and commands sent before it finishes
   run as shell and fail with `not user mountable in fstab`, which looks like a
   filesystem refusal. The result was `/system` left rw for the rest of the
   session.

AOPC boots fine either way because it mounts `/` ro from `fstab.aopc` on every
boot, which is why issue 4 went unnoticed until mount state was checked
directly. The script now takes a root shell, waits for it, and checks the
remount result instead of `|| true`:

```
== /system is writable
...
== /system is read-only again
```

`tools/libnb-verify.sh` had a matching bug: `adb shell` inside a `while read`
loop consumes stdin, and stdin was the list of patch sites, so only the first
site was checked while the script still printed `OK`.

## Build gates

`build.sh` refuses to build a tree unless:

| Gate | Failure condition |
|---|---|
| `tools/check-houdini-blob.sh` | the shipped blob is not the pristine donor |
| `libnb/tools/check-patches.py` | the shipped blob does not hold the byte expected at every patch site (a new Intel build must fail the build instead of shipping an unpatchable bridge) |
| `libnb/tools/patch-houdini64-bridge.py --check` | the binfmt runner links the translator directly, which would run it unpatched on the exec path |

## What the shim does not change

- **Property surface.** `ro.dalvik.vm.native.bridge` is still read by ART at
  zygote start; renaming the bridge does not change what an app sees because
  the spoof (`tools/aopc-spoof`) already answers `0` for it; see
  `../codm/README.md`.
- **Target ISA.** The shim forwards whatever ISA ART hands it
  (`FORCE_GUEST_ISA`, off by default, is for the non-zygote path only).
- **The three bytes.** They are exactly the three AOPC shipped, with the same
  meaning. The shim changes where they are applied, not what they are.
