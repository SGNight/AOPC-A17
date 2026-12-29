# BlueStacks' AOSP fork as a bypass reference: the Android 16 tree

## Which tree is the authority

The reference is the BlueStacks AOSP fork at `~/Downloads/bst-aosp`. It is not
one tree: it is four patch sets over `android-16.0.0_r4`, and git history
identifies the newest.

| Content | Where | Files | Last commit |
|---|---|---:|---|
| BlueStacks' own A13 commits, kept verbatim and named by upstream SHA | `patches/android-16/a13-authority/` | 273 | `0479d09` (2026-08-05) |
| A13 patches re-made for A16 | `patches/android-16/a13-completion/` | 231 | `0479d09` (2026-08-05) |
| Consolidated per-project A16 patches | `patches/android-16/patches/` | 129 | `f5da3dd` (2026-07-27) |
| Device-tree sources not tracked by upstream AOSP (`libnb.cpp` and friends) | `patches/android-16/untracked-src/` | 96 | `0626e6b` (2026-07-14) |

The branch is `feature/english-translation` at `8c9f2af` (2026-12-03), on top
of `android-16.0.0_r4` at `2a37a73` (2026-08-11). The working tree is clean
(`git status --porcelain` is empty), so quoted content is committed.

The repository's rule in
`docs/development-history/android16-merge/houdini16-integration.md`:

> Android 13 remains the authority for BlueStacks native-bridge behavior. The
> Intel Android 16 delivery is the authority only for the version-specific
> translator payload and its Android 16 platform requirements.

The A16 tree is a union: A13 commits are provenance, `a13-completion` is the
A16 re-make of changed parts, and `patches/` is the consolidated result. Every
file quoted from git includes its commit.

This note is the A16-specific follow-up to the A13 sweep in `docs/log.md`
(2026-12-03, `games-debugging`), which took the per-app model and three
properties from the A13 tree. This round reads the A16 tree's native-bridge and
framework machinery and asks what else it holds.

## Eight mechanisms that affect what an app sees

| # | Mechanism | Location in git | Defends against |
|---|---|---|---|
| 1 | ART binds a cpuinfo file over `/proc/cpuinfo` (and `/etc/cpuinfo`) | `a13-authority/art/7151a453…` *"[A13] Port cpuinfo bindmount"*; A16 re-make `a13-completion/art-houdini16-cpuinfo.patch` (`0479d09`) adds `/system/etc/houdini/cpuinfo.<isa>.txt` as the first source | an ARM app reading the x86_64 cpuinfo |
| 2 | Same per app: `/etc/xcpuinfo` bound over `/proc/cpuinfo` for a listed package | `a13-completion/frameworks-base-xcpu.patch` (`0479d09`), from `a13-authority/frameworks-base/0063-A13-Add-config.db-entry-xcpu.patch` | per-game cpuinfo differing from the system's |
| 3 | ART rewrites `android.os.Build` ABI fields in the app process | `a13-completion/art-native-bridge-compat.patch` (`0479d09`), in `SetupEnvironment()` | `Build.SUPPORTED_ABIS` saying `x86_64` |
| 4 | Property shadow inside bionic, per app, with `bst.<prop>` override namespace | `a13-authority/bionic/0006`, `0007`, `0011`; A16 re-make `a13-completion/bionic-property-read-hooks.patch` (`0479d09`) | every `ro.*` a detection SDK reads |
| 5 | `libnb` rewrites `/proc/<pid>/maps`: `PROT_EXEC` becomes private flag `0x10000` | `untracked-src/aosp16__device_generic_common/nativebridge/libnb.cpp` (`0626e6b`), `MapsPatch_1301` | an ARM app counting x86 mappings |
| 6 | `libnb` forwards v7/v8 callbacks and caps compatibility at loaded backend version | `a13-completion/device-common-nativebridge-v8.patch` (`0479d09`) | a runtime calling an absent callback slot |
| 7 | binfmt_misc + arm64 lib dir bound over `/system/lib64/arm64` | `a13-completion/device-common-houdini16.patch` (`0479d09`) | an arm64 binary executed by the x86_64 system |
| 8 | bionic exports `ioperm`/`iopl`, linker allows text relocations on x86 | `a13-authority/bionic/0001`, `0002` | old x86 games, not arm64 detection |

Mechanisms 1–5 are bypass machinery. 6–8 are compatibility work, listed so they
are not mistaken for bypasses.

### Mechanism 1 detail: an AOSP feature that AOSP removed

A13 commit `7151a453…` is a BlueStacks delta on top of AOSP code. AOSP already
had:

```
snprintf(cpuinfo_path, "/system/etc/cpuinfo.%s.txt", instruction_set);
MountCpuinfo(cpuinfo_path);          // bind over /proc/cpuinfo
// then /system/lib{,64}/<isa>/cpuinfo
```

BlueStacks added a second target (`/etc/cpuinfo`) and a first-choice source
controlled by the system:

```
snprintf(cpuinfo_path, "/data/downloads/.oh/cpuinfo/%s/cpuinfo", instruction_set);
if (MountCpuinfo(cpuinfo_path)) return;      // per-instruction-set, runtime
```

Google removed the whole thing in AOSP commit `840cef6d90` (2025-05-20, Lev
Rumyantsev, `art/libnativebridge/native_bridge.cc`):

> libnativebridge: Remove cpuinfo bind-mount
>
> Native bridge implementations must intercept accesses to /proc/cpuinfo
> instead and emulate it for ARM code.

AOPC's A17 tree carries that removal (the commit is in `android_17/art`'s
history), so `art/libnativebridge/native_bridge.cc` has no cpuinfo mount;
`PreInitializeNativeBridge()` only computes the code-cache path.

Google's position is that the translator must intercept `/proc/cpuinfo` and
emulate it. `libhoudini.so` does that: `sub_2B6340` intercepts
`open("/proc/cpuinfo")` and serves a synthesized file (see
[11-the-guest-cpuinfo.md](11-the-guest-cpuinfo.md)). BlueStacks' A16 patch
(`a13-completion/art-houdini16-cpuinfo.patch`) re-adds what Google removed
because their Houdini 16 payload does not emulate it well enough for them.
Mechanism 1 works against the platform direction.

## What AOPC already has, measured on the system

The live system is `192.168.31.182:33445` (root). Its hardware is a 13th Gen
Intel Core i5-1340P with 16 online CPUs.

| Mechanism | AOPC's answer | Where |
|---|---|---|
| 1 - cpuinfo bind mount | not used; the translator emulates it as AOSP asks, and the module's `guest_paths` rule answers the ARM process with the profile's file | `tools/aopc-spoof/spoof.json` → `defaults.guest_paths` |
| 2 - per-app cpuinfo | yes, and stronger: eight profiles, each with its own `cpu.arm64.txt`, merged into config at install time | `tools/aopc-spoof/profiles/<name>/` |
| 3 - `Build` rewrite in app process | yes: `build-fields.c` writes `SUPPORTED_ABIS`, `SUPPORTED_32_BIT_ABIS`, `SUPPORTED_64_BIT_ABIS`, `CPU_ABI`, `CPU_ABI2` on the class in the app's own JVM | `tools/aopc-spoof/src/build-fields.c` |
| 4 - property shadow | yes, and larger: 157 global properties + 9 app properties over all five property-read entry points (`__system_property_get`, `find`, `read`, `read_callback`, `find_nth`) | `tools/aopc-spoof/src/prop-table.c`, `aopc-spoof.c` |
| 5 - maps | yes, and strictly stronger: the kernel drops x86 mappings from one app's `/proc/<pid>/maps` outright (a positive `show()` return skips the record) instead of renaming protection bits | `patches/linux/0008-proc-the-maps-filter-keeps-the-host-s-libraries-and-hides-its-binaries.patch` |
| 6 - v8 callbacks | yes: `libnb` advertises `version = 8` and forwards `getTrampolineWithJNICallType`, `getTrampolineForFunctionPointer`, `isNativeBridgeFunctionPointer` | `android_17/device/aopc/aopc/libnb/src/main.cpp` |

Measured identity as read in AOPC's own process (from `../../codm/README.md`
and the system):

```
CPU_ABI=arm64-v8a  SUPPORTED_ABIS=[arm64-v8a, armeabi-v7a, armeabi]
os.arch=aarch64    uname.machine=aarch64    TYPE=user   SDK_INT=37
FINGERPRINT=samsung/SM-X910/SM-X910:17/CP2A.260605.016/b3f1a92c07:user/release-keys
HARDWARE=kalama    MODEL=SM-X910             bridge=absent
```

No `Intel`, no `x86`. The build is retail-shaped where it counts:
`ro.build.type=user`, `ro.build.flavor=SM-X910-user`, `ro.secure=1`,
`ro.allow.mock.location=0`, `ro.build.characteristics=tablet`,
`ro.hardware=kalama`, `ro.hardware.egl=adreno`, `ro.hardware.vulkan=adreno`,
`ro.product.first_api_level=33`, fingerprint `…:user/release-keys`.

## Picks

### Pick 1: the property list is a spec, and it leaves one entry open

Mechanism 4 is worth taking as a list, not as code. BlueStacks' bionic shadow is
a curated set of properties detection SDKs read and what a phone answers
(`a13-authority/bionic/0006-A13-Hiding-or-Faking-props-for-3rd-party-apps.patch`,
~40 names). Comparing it with AOPC's table left five candidates; AOPC's oracle,
the reference phone's dump (`docs/codm/data/phone-getprop-2026-11-15.txt`),
answers four:

| Property | Phone dump | AOPC live area | AOPC table |
|---|---|---|---|
| `ro.boot.veritymode` | absent | absent | absent |
| `wifi.interface` | absent | absent | absent |
| `wifi.direct.interface` | absent | absent | absent |
| `ro.board.platform2` | absent | absent | absent |
| `ro.secure` | `1` | `1` | not carried |

Measured on the live system (2026-12-03): AOPC has 768 properties, the phone
783, and those four are in neither. For four of the five, an app already gets
the phone's answer: no such property.

The first three are deliberately not taken. AOPC's audit
(`tools/audit-spoof-props.py`) holds the table to the phone dump with two
rules: a property the phone has must carry the phone's value, and one the phone
lacks must be marked not found and given no value, because a property that
exists only on AOPC is a fingerprint like a wrong value. Publishing
`ro.boot.veritymode=enforcing` or `wifi.interface=wlan0` would invent a
property the reference phone does not have: an app asking gets nothing on the
phone and a value here. A retail Samsung with AVB says `enforcing`, but the
phone AOPC measures against says nothing. The three stay absent.

`ro.secure` is the open entry and is now in the table. The phone has `1`,
AOPC's image has `1` (AOSP gives `ro.secure=1` for every variant except `eng`,
`build/make/core/build-system.html`), and the module's table carried nothing,
so the answer came from the property area and followed the variant. It is now
in the table with the phone's value.

Cost: nothing is rebuilt. The entry is in the module's property table
(`tools/aopc-spoof/spoof.json` → `defaults.props`), the module re-reads config
in every app process, and live config is the instrument: one variable at a time,
no reboot, no image. `tools/audit-spoof-props.py` holds the table to the
reference phone's dump and is the gate.

### Pick 2: `ro.board.platform2` and Samsung-specific properties: hold

The list is worth having; the values are not ours to invent. Recorded so the
next reader does not re-derive it.

### Pick 3: core count is inconsistent, measured, and the obvious fix crashes a game

AOPC's identity is an eight-core Tab S9 Ultra (the profile's `cpu.arm64.txt`
carries eight `processor` blocks). The machine has sixteen online CPUs:

```
/sys/devices/system/cpu/online    -> 0-15
/sys/devices/system/cpu/possible  -> 0-15
nproc                              -> 16
```

The leak is measured in a game's own log. The per-game sweep (`docs/log.md`,
2026-12-03) records Free Fire MAX's line:

```
SystemInfo CPU = ARM64 FP ASIMD AES, Cores = 16
```

`Cores` is Unity's `SystemInfo.processorCount`, from
`Runtime.availableProcessors()` → the ARM process's
`sysconf(_SC_NPROCESSORS_ONLN)` → bionic's `get_nprocs()` →
`/sys/devices/system/cpu/online` (`bionic/libc/bionic/sysinfo.cpp:62-70`). The
ARM process is told eight cores by the cpuinfo the module serves and sixteen by the
API a game is most likely to ask. The same line shows `CPU = ARM64 FP ASIMD AES`
is the phone's string, so the `AT_HWCAP` half of the identity is right; the
count is what remains.

The obvious fix was already tried and crashed the game. AOPC's log has the
`cores` row of the 2026-11-18 consistency-gaps table
([`../log.md`](../log.md)), and the recipe that measured it (the DynamoRIO
build for AOPC) is gone with the other one-off tools:

> The sysfs redirect to `0-7` was measured to crash Free Fire Max with
> `SIGSEGV` in `libunity.so`; a partial fake is worse than none, because the
> ARM process's own allocator and its thread masks have to agree with the number.

And the table's conclusion:

> Both need the value to be true (or consistently false) everywhere the
> ARM app can look -- `possible`, `online`, `present`, `/proc/stat`'s per-CPU
> lines, `sched_getaffinity`'s mask, `/proc/meminfo`, `sysinfo(3)`. An
> instrumentation engine can intercept one call site; it cannot make a machine
> have eight cores.

A `guest_paths` rule for `/sys/devices/system/cpu/online` is therefore not the
pick. It is the partial fake measured to crash Free Fire MAX, and the module's
path rules are single-call-site interception. It would also change the
translator's own counting (the translator reads that file to build the ARM process
cpuinfo), making it a translator behaviour change, not a file swap.

Remaining options are a decision, not an import:

- **Make the count true everywhere**: a kernel project. `possible`, `online`,
  `present`, `/proc/stat` per-CPU lines, and `sched_getaffinity` mask must agree
  with the claimed eight, or the ARM process's allocator and thread masks disagree
  with the number given. This is the DynamoRIO page's conclusion.
- **Make the identity follow the x86_64 machine**: take the claimed device's
  core count from `nproc`, the way BlueStacks' `xcpuinfo` follows their VM's
  four. No code, no crash risk; the cost is that the eight-core Tab S9 Ultra
  profile only fits an eight-core system.
- **Leave it**: knowing the core count is the one number in the identity that
  is not the phone's.

AOPC's `/proc/meminfo` fake is already the right approach: the module serves
`assets/meminfo.arm64` with x86 lines removed and AOPC's own numbers left in
place, because the framework reads the real file and a game told two different
totals is told a lie (`docs/log.md`, 2026-12-03). The core count is the same
kind of problem.

### Pick 4: the string-encryption rule for spoofed strings in platform binaries

BlueStacks'
`a13-authority/bionic/0011-A13-Add-property-for-arm-translator.patch` adds
`obs_str.hpp`, a constexpr string encryptor whose strings do not appear in
`libc.so`'s `.rodata`, so a game grepping the binary for `ngg-client` or
`Qualcomm` finds nothing. The same file hides the BlueStacks package prefix by
reversing it at runtime (`reverse("skcatseulb.moc")` → `com.bluestacks`).

AOPC does not need this today: every spoofed string lives in the module's own
`.so` (in `/data/adb/modules/…`, which the path policy denies to apps) or in a
file the module serves from `/data/local/tmp/aopc-guest` (also denied). Neither
is in a platform binary a game can map.

The rule this buys: if a spoofed value ever moves into `libart.so`, `libc.so`,
or the framework, its literal must not be greppable in that binary. That is a
constraint on Pick 1's `wifi.interface` (a harmless string, but the rule is the
rule) and any future ART-level change.

## What is not worth taking

| BlueStacks mechanism | Verdict |
|---|---|
| 1 - ART cpuinfo bind mount | No. Google removed it deliberately (`840cef6d90`) because the translator must emulate the file; ours does. The mount would also sit behind the translator's interception: the translator reads the bind-mounted file and synthesizes from block 0 again, losing the per-cluster `CPU part` values the profile depends on ([11](11-the-guest-cpuinfo.md)). The module's rule serves the profile file itself, which is better. |
| 2 - per-app `/etc/xcpuinfo` bind | No, for the same reason, and the content is backwards: `bst_etc/xcpuinfo` is an Intel i7-9750H cpuinfo for BlueStacks' x86 games. |
| 3 - ART `Build` rewrite | Already covered by the module's `build-fields.c`, which does the same write on the class in the app's own JVM. |
| 4 - bionic property shadow | No. The module already answers all five property-read entry points, which the anti-cheat's rule VM uses (it walks the property area by index). A bionic patch means a libc rebuild for a smaller surface, and a libc bug bricks the system. |
| 5 - `libnb` maps patch | No. Ours is stronger: the kernel removes x86 mappings from one app's maps; BlueStacks only renames protection bits and needs a kernel patch even for that. |
| 6 - v7/v8 callbacks | Already done. `libnb` advertises `version = 8`. |
| 7 - binfmt_misc | Already done by AOPC's `init.aopc.rc` / `houdini` rc. |
| 8 - `ioperm`/`iopl` and text-relocation linker relaxation | Not a bypass. Compatibility for old x86 native code; an arm64 game under Houdini does not need them. |

## Summary

- AOPC's bypass is ahead of BlueStacks' on every mechanism that matters. Where
  BlueStacks patches the framework, AOPC patches the ARM syscall dispatcher
  and the kernel, the two layers a framework patch cannot reach. The census
  (`../../codm/README.md`) shows the ARM process's own file list is twenty-one paths
  and the rest is handled.
- The one thing BlueStacks has that AOPC does not is a table of what a
  detection SDK reads. That table is the pick, and against the reference
  phone's dump it left one property open (`ro.secure`), now in the module's
  table. The three apparent gaps are properties the phone lacks too, so AOPC
  must not publish them.
- BlueStacks' `ro.board.platform2` value is not ours to take: it belongs to a
  Galaxy Note 20, while AOPC claims a Tab S9 Ultra.
- The processor count is already a runtime choice in AOPC: the profile's
  `cpu.arm64.txt` is the file, served by the module. BlueStacks' contribution is
  the idea that the file is a runtime artifact written by the system, which
  `aopc_seed.sh` already is.
- The one number in the identity that is not the phone's is the core count,
  measured by Free Fire MAX's own line reading `Cores = 16` against an
  eight-core Tab S9 Ultra. The sysfs redirect that would fix it crashed that
  game (log, 2026-11-18), so this is a decision: make the count true everywhere,
  or let the identity follow the x86_64 machine. It is not a patch to import.

## Not claimed

- Nothing was changed. No file in AOPC's source, module, image, or system was
  modified while writing this. Measurements are `getprop` and `adb shell`
  reads.
- The A16 tree was read, not built. BlueStacks' A16 image was never booted, so
  statements about their runtime behaviour describe their source, and
  statements about AOPC are measurements or readings of its tree.
- No game was run. The property gaps are gaps in the table; whether they change
  a verdict is not measured, and the anti-cheat's rules are not re-read here.
- The core-count fix was not chosen or tried. The inconsistency is measured
  (`Cores = 16`) and the archive records that the partial fake crashes it;
  neither remaining route (a kernel-wide consistent count, or identity following
  `nproc`) was built or measured here. The measured route (sysfs redirect to
  `0-7`) crashed the game and is not a pick.
- `ro.board.platform2` for the Tab S9 Ultra is unknown, not looked up from a
  device dump because AOPC has no Tab S9 Ultra dump.
