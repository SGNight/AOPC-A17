# 12 — BlueStacks' AOSP fork as a bypass reference: the Android 16 tree, what it holds, and what is worth taking

## 0. Which tree is the authority

The reference is the BlueStacks AOSP fork at `~/Downloads/bst-aosp`. It is not one
tree: it is four patch sets over `android-16.0.0_r4`, and the git history says
which of them is the newest.

| what | where | files | last commit |
|---|---|---|---|
| BlueStacks' own A13 commits, kept verbatim and named by their upstream SHA | `patches/android-16/a13-authority/` | 273 | `0479d09` (2026-08-05) |
| the A13 patches re-made for A16 | `patches/android-16/a13-completion/` | 231 | `0479d09` (2026-08-05) |
| the consolidated per-project A16 patches | `patches/android-16/patches/` | 129 | `f5da3dd` (2026-07-27) |
| the device-tree sources upstream AOSP does not track (`libnb.cpp` and friends) | `patches/android-16/untracked-src/` | 96 | `0626e6b` (2026-07-14) |

The branch is `feature/english-translation` at `8c9f2af` (2026-12-03), on top of
`android-16.0.0_r4` at `2a37a73` (2026-08-11). **The working tree is clean**
(`git status --porcelain` is empty), so everything quoted below is the committed
content and not a local edit.

The repository states its own rule in
`docs/development-history/android16-merge/houdini16-integration.md`:

> Android 13 remains the authority for BlueStacks native-bridge behavior. The
> Intel Android 16 delivery is the authority only for the version-specific
> translator payload and its Android 16 platform requirements.

So the A16 tree is a **union**: the A13 commits are the provenance, the
`a13-completion` set is the A16 re-make of the parts that had to change, and
`patches/` holds the consolidated result. Every file quoted here is quoted from
the git, with the commit that carries it.

This page is the **A16-specific follow-up** to the A13 sweep recorded in
`docs/log.md` (2026-12-03, `games-debugging`): that round took the per-app model
and three properties out of the A13 tree. This round reads the **A16** tree's
native-bridge and framework machinery and asks what else it holds.

## 1. The eight mechanisms in that tree that touch what an app sees

| # | mechanism | where it lives (git) | what it defends against |
|---|---|---|---|
| 1 | **ART binds a cpuinfo file over `/proc/cpuinfo`** (and over `/etc/cpuinfo`) | `a13-authority/art/7151a453…` *"[A13] Port cpuinfo bindmount"*; the A16 re-make `a13-completion/art-houdini16-cpuinfo.patch` (`0479d09`) adds `/system/etc/houdini/cpuinfo.<isa>.txt` as the **first** source | a guest that reads the host's cpuinfo |
| 2 | **the same, per app**: `/etc/xcpuinfo` bound over `/proc/cpuinfo` for a listed package | `a13-completion/frameworks-base-xcpu.patch` (`0479d09`), from `a13-authority/frameworks-base/0063-A13-Add-config.db-entry-xcpu.patch` | a per-game cpuinfo that differs from the system's |
| 3 | **ART rewrites `android.os.Build`'s ABI fields in the app process** | `a13-completion/art-native-bridge-compat.patch` (`0479d09`), in `SetupEnvironment()` | `Build.SUPPORTED_ABIS` saying `x86_64` |
| 4 | **a property shadow inside bionic**, per app, with a `bst.<prop>` override namespace | `a13-authority/bionic/0006`, `0007`, `0011`; the A16 re-make `a13-completion/bionic-property-read-hooks.patch` (`0479d09`) | every `ro.*` a detection SDK reads |
| 5 | **`libnb` rewrites `/proc/<pid>/maps`**: `PROT_EXEC` becomes a private flag `0x10000` | `untracked-src/aosp16__device_generic_common/nativebridge/libnb.cpp` (`0626e6b`), `MapsPatch_1301` | a guest that counts x86 mappings |
| 6 | **`libnb` forwards the v7/v8 callbacks** and caps compatibility at the loaded backend's version | `a13-completion/device-common-nativebridge-v8.patch` (`0479d09`) | a runtime calling an absent callback slot |
| 7 | **binfmt_misc + the arm64 lib dir bound over `/system/lib64/arm64`** | `a13-completion/device-common-houdini16.patch` (`0479d09`) | an arm64 binary executed by the host |
| 8 | **bionic exports `ioperm`/`iopl`, and the linker allows text relocations on x86** | `a13-authority/bionic/0001`, `0002` | old x86 games, **not** an arm64 game's detection |

Mechanisms 1, 2, 3, 4 and 5 are the bypass machinery. 6, 7 and 8 are
compatibility work and are listed so that they are not mistaken for bypasses.

### 1.1 Mechanism 1 in detail — it is an AOSP feature, and AOSP removed it

The A13 commit `7151a453…` is a **BlueStacks delta on top of AOSP's own code**.
The AOSP side already had it:

```
snprintf(cpuinfo_path, "/system/etc/cpuinfo.%s.txt", instruction_set);
MountCpuinfo(cpuinfo_path);          // bind over /proc/cpuinfo
// then /system/lib{,64}/<isa>/cpuinfo
```

and BlueStacks added two things to it: a **second target** (`/etc/cpuinfo`) and
a **first-choice source** that the host controls:

```
snprintf(cpuinfo_path, "/data/downloads/.oh/cpuinfo/%s/cpuinfo", instruction_set);
if (MountCpuinfo(cpuinfo_path)) return;      // per-instruction-set, runtime
```

**Then Google removed the whole thing.** AOSP commit `840cef6d90` (2025-05-20,
Lev Rumyantsev, `art/libnativebridge/native_bridge.cc`):

> libnativebridge: Remove cpuinfo bind-mount
>
> Native bridge implementations must intercept accesses to /proc/cpuinfo
> instead and emulate it for guest code.

Our A17 tree carries that removal (the commit is in `android_17/art`'s history),
so `art/libnativebridge/native_bridge.cc` here has **no** cpuinfo mount at all —
`PreInitializeNativeBridge()` only computes the code-cache path.

**This is the single most important thing in the comparison.** Google's position
is that the *translator* must intercept `/proc/cpuinfo` and emulate it. Our
`libhoudini.so` does exactly that: `sub_2B6340` intercepts the guest's
`open("/proc/cpuinfo")` and serves a synthesized file (see
[11-the-guest-cpuinfo.md](11-the-guest-cpuinfo.md)). BlueStacks' A16 patch
(`a13-completion/art-houdini16-cpuinfo.patch`) **re-adds what Google removed**,
because their Houdini 16 payload does not emulate it well enough for them.

So mechanism 1 is a fork *against* the platform's direction, not with it.

## 2. What the port already has, measured on the device

The device is the live port at `192.168.31.182:33445` (root). The port's own
hardware is a **13th Gen Intel Core i5-1340P** with 16 online CPUs.

| mechanism | the port's answer | where |
|---|---|---|
| 1 — cpuinfo bind mount | **not used**; the translator emulates it (as AOSP asks) and the module's `guest_paths` rule answers the guest with the profile's own file | `tools/aopc-spoof/spoof.json` → `defaults.guest_paths` |
| 2 — per-app cpuinfo | **yes, and stronger**: eight profiles, each with its own `cpu.arm64.txt`, merged into the config at install time | `tools/aopc-spoof/profiles/<name>/` |
| 3 — `Build` rewrite in the app process | **yes**: `build-fields.c` writes `SUPPORTED_ABIS`, `SUPPORTED_32_BIT_ABIS`, `SUPPORTED_64_BIT_ABIS`, `CPU_ABI`, `CPU_ABI2` on the class, in the app's own JVM | `tools/aopc-spoof/src/build-fields.c` |
| 4 — property shadow | **yes, and much bigger**: 157 global properties + 9 guest properties, over **all five** property-read entry points (`__system_property_get`, `find`, `read`, `read_callback`, `find_nth`) | `tools/aopc-spoof/src/prop-table.c`, `aopc-spoof.c` |
| 5 — maps | **yes, and strictly stronger**: the kernel drops the x86 mappings from one app's `/proc/<pid>/maps` outright (a positive `show()` return skips the record), instead of renaming the protection bits | `patches/linux/0008-proc-keep-the-x86-modules-out-of-one-app-s-maps.patch` |
| 6 — v8 callbacks | **yes**: `libnb` advertises `version = 8` and forwards `getTrampolineWithJNICallType`, `getTrampolineForFunctionPointer`, `isNativeBridgeFunctionPointer` | `android_17/device/aopc/aopc/libnb/src/main.cpp` |

**The measured identity** — what an app reads in the port's own process (from
`../../codm/README.md` and the device):

```
CPU_ABI=arm64-v8a  SUPPORTED_ABIS=[arm64-v8a, armeabi-v7a, armeabi]
os.arch=aarch64    uname.machine=aarch64    TYPE=user   SDK_INT=37
FINGERPRINT=samsung/SM-X910/SM-X910:17/CP2A.260605.016/b3f1a92c07:user/release-keys
HARDWARE=kalama    MODEL=SM-X910             bridge=absent
```

No `Intel`, no `x86`. The port's own build is already retail-shaped where it
counts: `ro.build.type=user`, `ro.build.flavor=SM-X910-user`, `ro.secure=1`,
`ro.allow.mock.location=0`, `ro.build.characteristics=tablet`,
`ro.hardware=kalama`, `ro.hardware.egl=adreno`, `ro.hardware.vulkan=adreno`,
`ro.product.first_api_level=33`, fingerprint `…:user/release-keys`.

## 3. The picks

### Pick 1 — the property list is a *spec*, and it leaves **one** entry open

Mechanism 4 is worth taking **as a list, not as code**. BlueStacks' bionic
shadow is a curated set of "properties a device-detection SDK reads, and what a
phone answers" (`a13-authority/bionic/0006-A13-Hiding-or-Faking-props-for-3rd-party-apps.patch`,
~40 names). Comparing it with the port's table left five candidates, and the
port's own oracle — the reference phone's dump
(`docs/codm/data/phone-getprop-2026-11-15.txt`) — answers four of
them:

| property | the phone's dump | the port's live area | the port's table |
|---|---|---|---|
| `ro.boot.veritymode` | **absent** | **absent** | absent |
| `wifi.interface` | **absent** | **absent** | absent |
| `wifi.direct.interface` | **absent** | **absent** | absent |
| `ro.board.platform2` | **absent** | **absent** | absent |
| `ro.secure` | `1` | `1` | **not carried** |

Measured on the live port (2026-12-03): the port has **768** properties, the
phone **783**, and those four are in neither. So for four of the five the
answer an app gets is already the phone's answer — "there is no such
property".

**This is the correction, and it is why the first three are NOT taken.** The
port's audit (`tools/audit-spoof-props.py`) holds the table to the phone's dump
with two rules: a property the phone **has** must carry the phone's value, and
a property the phone does **not** have must be marked *not found* and given no
value — because "a property that only exists on the port is a fingerprint in
the same way a wrong value is". Publishing `ro.boot.veritymode=enforcing` or
`wifi.interface=wlan0` would **invent** a property the reference phone does
not have: an app that asks gets nothing on a phone and a value here. A retail
Samsung with AVB does say `enforcing`; the phone this port measures against
says nothing at all, and the phone is the oracle the port's own gate uses.
**So the three stay absent.**

**`ro.secure` is the one the list really left open, and it is now in the
table.** The phone has `1`, the port's image has `1` (AOSP gives
`ro.secure=1` for every variant but `eng`,
`build/make/core/build-system.html`), and the module's table carried nothing —
so the answer came from the property area and would follow the variant. It is
in the table now, with the phone's value.

**What taking it costs.** Nothing is rebuilt. The entry is in the module's
property table (`tools/aopc-spoof/spoof.json` → `defaults.props`), the module
re-reads its config **in every app process**, and the port's own instrument is
the live config — one variable at a time, no reboot, no image.
`tools/audit-spoof-props.py` holds the whole table to the reference phone's dump
and is the gate.

### Pick 2 — `ro.board.platform2` and the Samsung-specific properties: **hold**

Already argued above. The list is worth *having*; the values are not ours to
invent. Recorded so that the next reader does not re-derive it.

### Pick 3 — the core count is inconsistent, it is **measured**, and the obvious fix crashes a game

The port's identity is an **eight-core** Tab S9 Ultra (the profile's
`cpu.arm64.txt` carries eight `processor` blocks). The host has **sixteen**
online CPUs:

```
/sys/devices/system/cpu/online    -> 0-15
/sys/devices/system/cpu/possible  -> 0-15
nproc                              -> 16
```

**The leak is measured, in a game's own log.** The per-game sweep
(`docs/log.md`, 2026-12-03) records Free Fire MAX's own line:

```
SystemInfo CPU = ARM64 FP ASIMD AES, Cores = 16
```

`Cores` is Unity's `SystemInfo.processorCount`, which comes from
`Runtime.availableProcessors()` -> the guest's `sysconf(_SC_NPROCESSORS_ONLN)` ->
bionic's `get_nprocs()` -> **`/sys/devices/system/cpu/online`**
(`bionic/libc/bionic/sysinfo.cpp:62-70`). So the guest is told **eight** cores by the
cpuinfo the module serves and **sixteen** by the one API a game is most likely
to ask. Note what the same line shows: `CPU = ARM64 FP ASIMD AES` is the **phone's**
string, so the `AT_HWCAP` half of the identity is right — **the count is what is left**.

**And the obvious fix was already tried, and it crashed the game.**
The port's log carries the `cores` row of that round's "consistency gaps"
table ([`../log.md`](../log.md), 2026-11-18), and the recipe that measured it
(the DynamoRIO build for the port) is gone with the rest of the one-off tools:

> The sysfs redirect to `0-7` was measured to crash Free Fire Max with
> `SIGSEGV` in `libunity.so`; a partial fake is worse than none, because the
> guest's own allocator and its thread masks have to agree with the number.

and the conclusion of the table:

> Both need the value to be **true** (or consistently false) *everywhere the
> guest can look* -- `possible`, `online`, `present`, `/proc/stat`'s per-CPU
> lines, `sched_getaffinity`'s mask, `/proc/meminfo`, `sysinfo(3)`. An
> instrumentation engine can intercept one call site; it cannot make a machine
> have eight cores.

**So a `guest_paths` rule for `/sys/devices/system/cpu/online` is NOT the
pick.** It is the partial fake that was measured to crash Free Fire MAX, and
the module's path rules are exactly that kind of single-call-site
interception. It would also change the translator's own counting (the
translator reads that file to build the guest's cpuinfo), so it is a
behaviour change in the translator and not a file swap.

**What is left is a decision, not an import:**

* **Make the count true everywhere** — a kernel project. `possible`, `online`, `present`,
  `/proc/stat`'s per-CPU lines and `sched_getaffinity`'s mask all have to agree with the
  eight the identity claims, or the guest's allocator and its thread masks
  disagree with the number it was told. This is the DynamoRIO page's own
  conclusion.
* **Or make the identity follow the host** — the claimed device's core count
  is taken from the machine (`nproc`), the way BlueStacks' own `xcpuinfo` follows their
  VM's four. No code, no crash risk; the cost is that the eight-core Tab S9
  Ultra profile then only fits an eight-core host.
* **Or leave it** — and know that the core count is the one number in the
  identity that is not the phone's.

**The port's `/proc/meminfo` fake is the other half of that table and it is
already the right one**: the module serves `assets/meminfo.arm64` with the x86
lines gone and **the port's own numbers left in place** — "the numbers left as
the port's own, because the framework reads the real file and a game told two
different totals is a game told a lie" (`docs/log.md`, 2026-12-03). The core
count is the same kind of problem and wants the same kind of answer.

### Pick 4 — the string-encryption rule, for the day a spoofed string enters a platform binary

BlueStacks' `a13-authority/bionic/0011-A13-Add-property-for-arm-translator.patch`
adds `obs_str.hpp`: a constexpr string encryptor whose strings do **not** appear
in `libc.so`'s `.rodata`, so a game that greps the binary for `ngg-client` or
`Qualcomm` finds nothing. The same file hides the BlueStacks package prefix by
reversing it at runtime (`reverse("skcatseulb.moc")` → `com.bluestacks`).

**The port does not need this today**, and the reason is worth writing down:
every spoofed string the port owns lives in **the module's own `.so`** (in
`/data/adb/modules/…`, which the path policy denies to the app) or in a **file**
the module serves from `/data/local/tmp/aopc-guest` (also denied). Neither is in
a platform binary a game can map.

**The rule this pick buys:** if a spoofed value is ever moved into
`libart.so`, `libc.so` or the framework, its literal must not be greppable in
that binary. That is a constraint on Pick 1's `wifi.interface` (a harmless
string, but the rule is the rule) and on any future ART-level change.

## 4. What is **not** worth taking, and why

| bst mechanism | verdict |
|---|---|
| 1 — the ART cpuinfo bind mount | **No.** Google removed it on purpose (`840cef6d90`) because the translator must emulate the file. Our translator does emulate it. On top of that the mount would be *behind* the translator's own interception — the translator reads the bind-mounted file and synthesises from **block 0** again, which is the exact loss of the per-cluster `CPU part` values the profile depends on ([11](11-the-guest-cpuinfo.md)). The module's rule answers the guest with the profile file itself, which is strictly better. |
| 2 — the per-app `/etc/xcpuinfo` bind | **No**, for the same reason, and the content is backwards for us: `bst_etc/xcpuinfo` is an **Intel** i7-9750H cpuinfo, for BlueStacks' *x86* games. |
| 3 — the ART `Build` rewrite | **Already covered** by the module's `build-fields.c`, which does the same write on the class, in the app's own JVM. |
| 4 — the bionic property shadow | **No.** The module already answers **all five** property-read entry points, which is what the anti-cheat's rule VM actually uses (it walks the property area by index). A bionic patch is a libc rebuild for a smaller surface, and a bug in libc bricks the device. |
| 5 — the `libnb` maps patch | **No.** Ours is stronger: the kernel removes the x86 mappings from the maps of one app; BlueStacks only renames the protection bits and needs a kernel patch to do even that. |
| 6 — the v7/v8 callbacks | **Already done.** `libnb` advertises `version = 8`. |
| 7 — binfmt_misc | **Already done** by the port's own `init.aopc.rc` / `houdini` rc. |
| 8 — `ioperm`/`iopl` and the text-relocation linker relaxation | **Not a bypass.** Compatibility for old x86 native code; an arm64 game under Houdini does not want them. |

## 5. The summary

* **The port's bypass is ahead of BlueStacks' on every mechanism that matters.**
  Where BlueStacks patches the framework, the port patches the *guest's* syscall
  dispatcher and the *kernel*, which are the two layers a framework patch cannot
  reach. The census (`../../codm/README.md`) is the
  evidence: the guest's own file list is twenty-one paths, and the rest is
  already handled.
* **The one thing BlueStacks has that the port does not is a *table* of what a
  detection SDK reads.** That table is the pick, and against the port's own
  oracle — the reference phone's dump — it leaves **one** property open
  (`ro.secure`), which is now in the module's table. The three that looked
  like gaps are properties the **phone does not have either**, so the port must
  not publish them.
* **The BlueStacks `ro.board.platform2` value is not ours to take.** It is a
  Galaxy Note 20's; the port claims a Tab S9 Ultra.
* **The processor count is already a runtime choice on this port** — the profile's
  `cpu.arm64.txt` is the file, and the module serves it. BlueStacks'
  contribution there is the *idea* that the file is a runtime artefact the host
  writes, which `aopc_seed.sh` already is.
* **The one number in the identity that is not the phone's is the core count,**
  and it is measured: Free Fire MAX's own line reads `Cores = 16` against an
  eight-core Tab S9 Ultra. The sysfs redirect that would fix it was measured to
  crash that same game (the port's log, 2026-11-18), so
  this is a decision — make the count true everywhere, or let the identity
  follow the host — and not a patch to import.

## 6. Not claimed

* **Nothing was changed.** No file in the port's source, in the module, in the
  image or on the device was modified while writing this page. The measurements
  above are `getprop` and `adb shell` reads.
* **The A16 tree was read, not built.** BlueStacks' A16 image was never booted,
  so every statement about *their* runtime behaviour is a statement about their
  source, and every statement about *ours* is a measurement or a reading of the
  port's own tree.
* **No game was run.** The property gaps are gaps in the table; that they change
  a verdict is not measured, and the anti-cheat's own rules are not re-read here.
* **The core-count fix was not chosen and not tried.** The inconsistency is
  measured (Free Fire MAX's `Cores = 16`) and the archive records that the partial
  fake crashes it; neither of the two remaining routes (a kernel-wide
  consistent count, or an identity that follows `nproc`) was built or measured
  here. The route that *was* measured — the sysfs redirect to `0-7` — is the one that
  crashed the game, and it is not a pick.
* **`ro.board.platform2` for the Tab S9 Ultra is unknown.** It was not looked up
  from a device dump, because the port has no Tab S9 Ultra dump.
