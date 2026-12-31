# AOPC x86 Patches for AOSP

Changes needed to build AOPC. They are kept here as patch files rather than as commits in a fork,
because a fork means rebasing on every uprev and leaves 1083 untouched AOSP projects looking touched.

None of these are upstreamable as they stand, so this directory is where they
live rather than a staging area on the way to a mailing list.

## Layout

The directory a patch sits in determines where it applies; the patch content is
never parsed to find the target.

```
patches/
  linux/                              -> the kernel clone (linux/, pinned v7.3.11)
    0001-drm-virtio-....patch
  android/
    <repo manifest project path>/     -> android_17/<same path>
      0001-....patch
  grub/                               -> GRUB gfxmenu source patch
    0001-....patch
```

`<repo manifest project path>` is the project path exactly as the manifest
spells it:

| Patch directory | Applies to | Count |
|---|---|---:|
| `patches/android/art/` | `android_17/art` | 3 |
| `patches/android/bionic/` | `android_17/bionic` | 4 |
| `patches/android/build/make/` | `android_17/build/make` | 1 |
| `patches/android/build/release/` | `android_17/build/release` | 1 |
| `patches/android/build/soong/` | `android_17/build/soong` | 3 |
| `patches/android/cts/` | `android_17/cts` | 1 |
| `patches/android/external/libdrm/` | `android_17/external/libdrm` | 1 |
| `patches/android/external/mesa3d/` | `android_17/external/mesa3d` (Mesa 26.3.3) | 13 |
| `patches/android/external/minigbm/` | `android_17/external/minigbm` | 6 |
| `patches/android/frameworks/base/` | `android_17/frameworks/base` | 36 |
| `patches/android/frameworks/libs/binary_translation/` | `android_17/frameworks/libs/binary_translation` (Digitalis) | 11 |
| `patches/android/frameworks/native/` | `android_17/frameworks/native` | 21 |
| `patches/android/hardware/interfaces/` | `android_17/hardware/interfaces` | 1 |
| `patches/android/packages/apps/Launcher3/` | `android_17/packages/apps/Launcher3` | 7 |
| `patches/android/packages/apps/Settings/` | `android_17/packages/apps/Settings` | 4 |
| `patches/android/packages/modules/ConfigInfrastructure/` | `android_17/packages/modules/ConfigInfrastructure` | 1 |
| `patches/android/packages/modules/Connectivity/` | `android_17/packages/modules/Connectivity` | 1 |
| `patches/android/system/core/` | `android_17/system/core` | 3 |
| `patches/android/system/fs/fs_mgr/` | `android_17/system/fs/fs_mgr` | 1 |
| `patches/android/system/sepolicy/` | `android_17/system/sepolicy` | 1 |
| `patches/android/system/vold/` | `android_17/system/vold` | 1 |
| `patches/linux/` | `linux/` (mainline v7.3.11) | 25 |
| `patches/grub/` | GRUB gfxmenu build | 1 |
| Total | | 147 |

That is 121 Android patches across 21 projects, 25 kernel patches, and 1 GRUB
patch.

The kernel sits beside `android/` rather than under it because it is a plain
git clone, not a manifest project.

`libnb` is not a patch series here. Its source is tracked directly in
`android_17/device/aopc/aopc/libnb/` and its changes live in the
[`SGNight/libnb`](https://github.com/SGNight/libnb) repository. The AOSP-side
patches needed to integrate and run the native bridge remain in their
project directories, including the ART `loadLibraryExt` fallback in
`patches/android/art/0001-aopc_x86-fall-back-to-loadLibraryExt-when-a-bridge-has-no-loadLibrary.patch`.

## Licensing

The patch files in this directory are not under one license.

- **Android patches** (`patches/android/...`): each patch is a modification of
  the AOSP project it applies to and stays under that upstream project's license
  (AOSP is predominantly Apache-2.0; the file headers and the target project's
  own `LICENSE`/`NOTICE` govern). The patch text is a delta, not a relicensing.
- **Kernel patches** (`patches/linux/...`): modifications of the Linux kernel,
  under GPL-2.0 (see `linux/COPYING` in a synced tree). Patches carrying a
  `Signed-off-by` keep their authorship; none of this makes the kernel anything
  other than GPL-2.0.
- **GRUB patch** (`patches/grub/...`): modification of GRUB, under GRUB's
  upstream license (GPL-3.0+).

The AOPC apps that ship beside these patches carry their own
[AOPC Non-Commercial Share-Alike 1.0](../LICENSE-AOPC-APPS.md) license; that
license does not apply to these patches or to the upstream code they modify.

## Adding a patch

Commit in the project, then export with `git format-patch`. Count the path depth
back to the repo root rather than copying a constant:

```sh
# 2 levels down from android_17/ (e.g. art, bionic)
cd android_17/bionic
git format-patch -o ../../patches/android/bionic <base>..HEAD

# 3 levels down (e.g. external/minigbm, frameworks/base)
cd android_17/external/minigbm
git format-patch -o ../../../patches/android/external/minigbm <base>..HEAD
```

Numbering is per directory and patches apply in sorted order, so keep the
`NNNN-` prefixes sequential when a later patch depends on an earlier one.
Changes to libnb belong in the libnb repository, not in `patches/`.

- AOSP fold (2026-12-24): 185 patches were folded down to 87 (later grown to
  106) and renumbered from `0001` with no gaps.
- Kernel fold (2026-12-15): 29 patches were folded down to 17 (later grown to
  25). Folded patches kept the number of the first patch they absorbed, so
  gaps in `patches/linux/` are intentional (`0008` absorbs the maps filter
  follow-ups, `0010` the path policy, `0016` the table size, `0017` the memory
  body, `0022` the uid).

Always verify the series reproduces cleanly after changing any patch:

```sh
./tools/check-patch-series.sh
```

## Applying

```sh
./build.sh sync patches
```

This is re-runnable. It reverse-applies each patch first to see whether it is
already present and skips those, so it is safe to run against a tree that is
partly or fully patched. A patch that neither applies nor reverse-applies is a
hard error rather than a warning: it means the project is at a revision the
patch was not written against, which is exactly the case where silently
continuing would produce a subtly wrong build.

`libnb` is tracked in `android_17/device/aopc/aopc/libnb/` and built directly;
it is not patched by the sync. The translator payload is fetched after the
patches, and its check reads `libnb`'s patch table.

## Current series

### `linux/` (25 patches, mainline `v7.3.11`)

- `0001`: `drm/virtio`: accept `ABGR8888` and `XBGR8888` framebuffers
- `0002`: `firmware_loader`: default fallback timeout to 5s instead of 60s
- `0003`: `drm/nouveau`: guard headless 3D controllers against atomic errors
- `0004`: `selinux`: report permissive mode to userspace `av` queries too
- `0006`: `proc`: keep `kallsyms`, `iomem`, `ioports`, and `misc` out of app reach
- `0007`: `trace`: opt-in kprobe tracer for file syscalls an app makes
- `0008`: `proc`: maps filter keeps system libraries and hides x86 binaries
- `0009`: `mt76`: rename USB tracepoint class to fix `resolve_btfids` on 7.3.x
- `0010`: `fs`: path policy hides configured paths from armed processes
- `0014`: `acpi`: treat deref of a non-reference value as a type error
- `0015`: `thinkpad-acpi`: use the kernel's EC interface instead of the vendor method
- `0016`: `fs`: raise path policy table capacity to 1024 rules
- `0017`: `fs`: serve tablet memory info (`/proc/meminfo`) to armed apps
- `0018`: `fs/proc`: hide AOPC boot markers from apps
- `0021`: `kernel`: report phone release string and machine to armed apps
- `0022`: `fs`: path policy takes its target UID from the publisher
- `0028`: `proc`: hide tracer state from `/proc/<pid>/status`
- `0029`: `proc`: maps filter serves foreign reader the phone-shaped answer
- `0030`: `fs`: serve phone `/proc/cpuinfo` to armed apps
- `0031`: `net/unix`: hide `adbd`'s socket from armed apps
- `0032`: `aopc`: default static boot flags on in the kernel
- `0033`: `drm/xe`: build display support into the built-in driver
- `0034`: `drm/xe`: map Crescent Island and Nova Lake-P firmware
- `0035`: `platform/x86/ideapad-laptop`: ignore bogus EC rfkill state on Legion Pro 5 16IRX9 (83DF) and Yoga 9 2-in-1 14ILL10 (83LC)
- `0036`: `hid/intel-ish-hid`: let ISHTP client drivers register before firmware loads, so built-in ISH sensors enumerate after asynchronous firmware load

### `grub/` (1 patch)

- `0001`: `gfxmenu`: do not present the cleared screen before repaint

### `android/` (121 patches across 21 projects)

- **`art/` (3):** `0001` `loadLibraryExt` fallback for native bridge; `0002` app-ABI naming for install artifacts; `0003` drop unused `this` capture in app-ISA test lambda (`-Werror`).
- **`bionic/` (4):** `0001` identity table, cores, enumeration, and CPU file; `0002` per-process property area for armed apps; `0003` UID-based arming and AOPC guest CPU file; `0004` an armed process keeps its property area when properties re-init.
- **`build/make/` (1):** `0001` AOPC build ID.
- **`build/release/` (1):** `0001` platform codename `AOPC` (instead of `Baklava`).
- **`build/soong/` (3):** `0001` release slot uses release number; `0002` forward `GOMEMLIMIT` / `GOGC` into `soong_build`; `0003` the build writes AOPC's own `ro.build.description`, on one line.
- **`cts/` (1):** `0001` platform codename theme assets.
- **`external/libdrm/` (1):** `0001` Android build glue for `libdrm` 2.4.134.
- **`external/mesa3d/` (13, Mesa 26.3.3):** `0001` PC EGL (any KMS device, no DRM master, display GPU); `0002` `softpipe` dmabuf import; `0003` `nouveau` display target & pushbuf dump; `0004` `zink` dma-buf plane offset; `0005` read app name out of Android; `0006` vendor meson subprojects for offline build; `0007` drop NDK `Android.mk` glue; `0008` Soong conversion for Mesa 26.3.3; `0009` `zink` survive missing validation layer; `0010` per-app identity in `drirc`; `0011` enable shader cache by default on Android; `0012` update `drirc` comments to match folded patch numbers; `0013` share the Vulkan identity options across Intel, AMD and Nouveau drivers.
- **`external/minigbm/` (6):** `0001` linear-only `pc` platform & virgl context first; `0002` dumb-buffer backend for `amdgpu` and `simpledrm`; `0003` DRM node selection logging and connected-connector preference; `0004` AMD `GEM_MMAP`, GTT allocation, 256-byte stride; `0005` vendor naming for gralloc and library; `0006` the allocator service declares its AIDL interface, so init can start it on demand.
- **`frameworks/base/` (36):**
  - Shell, lock screen and desktop: `0001` desktop shell/keys & `sys.aopc.keyguard_shown`; `0002` empty top bar & stock `QSTiles`; `0005` macOS-style lock screen; `0007` desktop windows/caption/policy; `0008` unlock hint above padlock; `0009` switchable stock top bar/shade; `0010` opt-in console warning; `0011` lock-screen pull-down opens Action Center; `0012` default second display `POSITION_RIGHT`; `0014` `aapt2` knows platform name; `0015` insets leash returns source; `0019` shell panels survive immersive apps; `0020` white-fill cursor palette; `0021` null-return on bitmap OOM; `0022` macOS default wallpaper; `0024` UI patch audit for r2; `0025` boot message font map; `0026` padlock content-scope alpha; `0027` single date & notification column on lock screen; `0028` ICU context for lock-screen date; `0030` shade window sized by state; `0031` attach stock top bar only when window succeeded; `0032` retry boot message after failure; `0034` notification column cap scoped to lock screen; `0035` expose Alarm QS tile; `0036` cycle the four user rotations from the rotation QS tile.
  - Keymapper, input and translated apps: `0003` 10-minute input leash; `0004` native game key mapper `IInputManager` bridge; `0006` long bind-application timeout; `0013` ordered mapper state delivery; `0016` tablet touch screen; `0017` mouse blindfold; `0033` renamed touch screen treated as new request.
  - Identity and hiding: `0018` zygote arms fork and carries identity; `0023` PackageManager hides configured packages; `0029` redact `ADB_ENABLED` for third-party apps (cached & direct provider paths).
- **`frameworks/libs/binary_translation/` (11, Digitalis):** `0001` Digitalis `android17` (`84f377ae`, including AT_RANDOM placement on the guest main stack) ARM64-to-x86_64 backend merged onto AOSP 17 r2; `0002` AOPC guest cpuinfo path and `berberis.rc` gated on `ro.dalvik.vm.native.bridge=libberberis_arm64.so`; `0003` `runtime/arm64` finds AOSP 17 r2's local `init_guest_arch.h`; `0004` `EmitJumpIfCondNotMet` follows AOSP 17 r2's non-const assembler `Label&` API; `0005` drops the removed `MachineEdge::insn_list()` check in the equality-edge NZCV optimization; `0006` links AOSP 17 r2's `libberberis_cpu_emulation_library_arm_or_arm64` into the ARM64 runtime; `0007` compiles the shared direct-jump patcher and exports `TranslateRegionAtFirstGear` for the ARM64 runtime; `0008` gates host CPUID feature flags on leaf presence and OS-enabled AVX state; `0009` guards non-baseline x86 lowering paths behind host feature flags and folds `TZCNT` only with BMI1; `0010` makes gear-up-locked cache entries visible to range invalidation and uses an atomic profile-counter increment; `0011` documents the Digitalis ARM64-to-x86_64 bridge architecture, build, two-gear runtime and known gaps in the module README.
- **`frameworks/native/` (21):**
  - Input and PC mouse: `0001` middle-button drag & hover ANR fix; `0009` loader answers with AOPC names; `0010` touch screen on i2c bus; `0011` SurfaceFlinger compositing on display GPU under PRIME offload; `0014` blindfold property omits emulator wording.
  - Native keymapper (`GameKeyMapper.{cpp,h}`): `0002` core C++ engine in `libinputflinger`; `0003` focused-window gate, aim, modifiers, refused-lift retry, focus change; `0004` mouse side buttons, lock, zoom; `0005` control ID, state blob, push & frame rate; `0006` free look, stick touch & look area; `0007` timeline/run/order; `0008` unified sliding stick; `0012` mouse/tap/rapid tick/aim/reset/cursor switch; `0013` recoil & precise aim; `0015` gamepad axes drive bound stick; `0016` hotkey requests mapper; `0017` 21-field pan bounds (`>= 19`), separate analog stick, modifier-aware click swallowing; `0018` publish focus package outside dispatcher lock; `0019` rename shadowing `count` to `controlCount` (`-Wshadow`); `0020` cursor unfades when shown, disabled mapper suppresses tap, POV/look touch starts on first movement; `0021` mouse drag moves the injected tap and the tap ends where the drag stopped.
- **`hardware/interfaces/` (1):** `0001` PC built-in mic address, VINTF fragment & ALSA card selection by capability.
- **`packages/apps/Launcher3/` (7):** `0001` null-check `mControllers`; `0002` desktop form factor & search-bar switch; `0003` AOPC UI owns taskbar/Win-tap/all-apps; `0004` overview sizing & all-apps fix; `0005` doubled grid density; `0006` wait for keyguard before revealing home & desktop pin receiver; `0007` match home page height to `DeviceProfile`.
- **`packages/apps/Settings/` (4):** `0001` external display settings; `0002` primary display selection & tests; `0003` top-level Device category; `0004` keyboard shortcuts entry on System page.
- **`packages/modules/ConfigInfrastructure/` (1):** `0001` aconfigd rebuilds zero-length or truncated boot flag files and syncs boot copies.
- **`packages/modules/Connectivity/` (1):** `0001` API 37 netd kernel rows covering 7.3.x.
- **`system/core/` (3):** `0001` run init hook after APEXes & keep `kptr_restrict` at 0; `0002` persist boot-stage logs to `/data/local/tmp/bootlogs`; `0003` `SRC=` folder boot from an ext4 filesystem.
- **`system/fs/fs_mgr/` (1):** `0001` skip block-device checks for `MS_BIND` entries and skip `/data` when it is already mounted.
- **`system/sepolicy/` (1):** `0001` yield Widevine label to vendor policy.
- **`system/vold/` (1):** `0001` mount foreign volumes read-only.

Everything else AOPC needs lives in `android_17/device/aopc/aopc/`
(device target, init scripts, sepolicy, overlays, identity data, firmware),
the top-level AOPC app directories, and `tools/`.
