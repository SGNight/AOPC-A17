# 15 — Roadmap: where the port stands

This page used to be the **forward plan** for the port (phases 0–8, written
before any of it existed). That plan is done. This is now the **current
state plus what is actually open**, with the still-true technical conclusions
from the old plan kept in §4.

Everything here is checked against the tree and against `AGENTS.md`. When
the two disagree, `AGENTS.md` and the scripts win — see
[13-troubleshooting](13-troubleshooting.md).

**As of 2026-10-25.**

---

## 1. Phase status

| Phase | Subject | State |
|---|---|---|
| 0 | Baseline (AOSP sync, kernel clone, host deps) | ✅ done |
| 1 | Cuttlefish reference build | ⏭️ **skipped by design** — the target was real hardware from the start |
| 2 | Kernel (config, patches, firmware) | ✅ done — v7.3.11, 23 patches |
| 3 | Device target, boot to shell | ✅ done |
| 4 | Boot to UI (SwiftShader first) | ✅ done, then superseded by Mesa GLES on the Intel GPU |
| 5 | minigbm + Intel GPU | ✅ done — `iris` builds and runs on hardware |
| 6 | One image, every desktop GPU | 🟡 **built, not hardware-verified** on AMD and NVIDIA |
| 7 | HAL long tail | 🟡 **partial** — audio/WiFi/BT firmware in flight, SELinux still permissive |
| 8 | Hardening (AVB, A/B, OTA, CTS/VTS) | ⬜ not started |

**Phase 4 before Phase 5** — booting a software-rendered UI before touching
Mesa — remains the single decision that kept this project schedulable. It is
the one part of the old plan worth keeping verbatim as guidance: *do not let
the graphics work block the rest of the port.*

## 2. Open items, highest value first

### 2.1 Flash and verify the 2026-10-16 image

**Nothing below can be trusted until this happens.** The live device still
runs the previous image, so the 5-entry `drirc`, the `aopc_seed.sh` redirect
and the aopc-ui audit fixes exist **in the image only**. Every claim in
`AGENTS.md` marked "not verified on hardware" is waiting on this one flash.

### 2.2 The Unity cold-start stall (the last real blocker)

Angry Birds 2 / Among Us / Shadow Fight 2 sit at ~800 % CPU with a black
window, then ANR: `Input dispatching timed out … Waited 5000ms for
MotionEvent` — a busy main thread, not a GL fault. The main thread is a
single frame inside `libhoudini.so` with **no blocking syscall**: executing
translated ARM flat out, not waiting on the GPU.

- The input leash on translated apps is **10 minutes**
  (`ActivityRecord.TRANSLATED_APP_DISPATCHING_TIMEOUT_MILLIS = 600000`),
  not 30 s — `aopc-translated-app-leash-10min.patch` supersedes the value in
  `aopc-anr-leash-for-translated-apps.patch`. **So an ANR that reports
  `Waited 5000ms` means the leash did not reach that app**, not that the
  timeout was too short. (The two patches define the same constant, so the
  effective value depends on patch order — merge them.)
- Warm starts are fine (Among Us displayed in **1.765 s** on relaunch).
- Every ANR is triggered by `source=MOUSE action=HOVER_MOVE` — a mouse
  hover, which a touchscreen would never generate.
- Mesa's on-disk shader cache is **off by default on Android by upstream
  design**, not broken: `external/mesa3d/src/util/disk_cache_os.c:1017` sets
  `disable_by_default = true` under `DETECT_OS_ANDROID`. The 2026-10-23
  experiment never cleared the DISABLE flag, so the cache was never created.
  **No rebuild needed** — `setprop debug.mesa.shader.cache.disable false`
  plus `debug.mesa.shader.cache.dir` is the whole fix. It is **not** a Unity
  engine cache — Unity does not persist one on GLES.

### 2.3 Phase 6 hardware verification

`iris`, `radeonsi`, `nouveau`, `virgl`, `softpipe` and `zink` all build into
one `libgallium_dri.so`, but **only the Intel path has been booted**. The
test hardware has an AMD Raphael iGPU at `17:00.0` and an NVIDIA GA104 at
`01:00.0` — the check is short: boot, then `dumpsys SurfaceFlinger | grep
GLES` should name `radeonsi` on AMD and `nouveau` on NVIDIA. SurfaceFlinger
not crash-looping *is* the gralloc test.

### 2.4 Phase 7 — the HAL long tail

- **SELinux is permissive.** Flipping it to enforcing is the gate on
  everything else being real.
- **Audio** — SOF firmware (`sof-tgl.ri`) and a topology
  (`sof-hda-generic-2ch.tplg`) are staged; the AIDL audio HAL is not wired.
- **Bluetooth** — the MT7922 radio needs `mt7921e` (WiFi half) plus the BT
  firmware; without it the radio never appears.
- **WiFi** — `iwlwifi` firmware modules ship (a deliberately narrow list).
- **Camera** — an **external** HAL exists and declares `camera.external`;
  `android.hardware.camera` is deliberately **not** claimed (there is no
  built-in sensor).
- **Power / battery / lid / suspend-resume** — untested; cannot be validated
  in a VM.

### 2.5 The CLI bridge, if it is ever wanted

`persist.aopc.nb.cli` is **not in the last image** (`strings … | grep -c` on
`libandroid_runtime.so` → 0), so `setprop persist.aopc.nb.cli 1` changes
nothing and an arm64 load still dies at `is for EM_AARCH64 (183) instead of
EM_X86_64 (62)`. It needs a rebuild.

**Before spending that rebuild:** check the app's `lib/x86_64/`. A tool that
ships its own x86_64 libs needs no bridge at all — see
[20 — ARM compatibility](20-arm-compat.md) §3.4.

### 2.6 Housekeeping

- The whole `android_17/vendor/` tree is git-ignored (`.gitignore:48`); only
  9 recipe files are force-tracked, and `git ls-files | grep -cE '\.(apk|jar|zip)$'`
  is **0**. LiteGapps GMS is local-only and **unrecoverable if deleted**.
- The mouse pointer in QEMU was never confirmed visible (the guest enumerates
  `QEMU QEMU USB Mouse` as `Sources: MOUSE`).

## 3. Sequenced next actions

1. **Flash the 2026-10-16 image** and re-run the hardware checks. Until
   then, every "verified" claim newer than 2026-10-15 is unverified.
2. **Measure the translated-app cold start**: does the leash actually reach
   the app (the ANR says `Waited 5000ms`, so today it does not), and does
   the `HOVER_MOVE`-triggered ANR disappear on a touchscreen-equivalent
   input path?
3. **Check the shader-cache stub** — rebuild Mesa with
   `util/disk_cache` intact under `-Dplatforms=android` and confirm with
   `MESA_SHADER_CACHE_SHOW_STATS=1` that files are written.
4. **Boot the image on the AMD and NVIDIA box** to close Phase 6.
5. **Audio + Bluetooth**, then **SELinux enforcing**.
6. Only then: Phase 8 (AVB/dm-verity, dynamic partitions, A/B, OTA, CTS/VTS).

## 4. Technical conclusions from the old plan that are still true

These cost real time to establish and are still worth having on the record.

### radeonsi is not LLVM-bound

`meson.build:57` — `amd_with_llvm = with_llvm.allowed() and
get_option('amd-use-llvm')`, so the LLVM requirement is *conditional*. With
`#if !AMD_LLVM_AVAILABLE`, `radeonsi/si_pipe.c:663` sets `use_aco = 1` on
every shader stage: ACO is Mesa's own AMD backend and needs no LLVM. So
`-Damd-use-llvm=false` alongside `-Dllvm=disabled` gives a working radeonsi.

The **real** dependency was libelf, not LLVM:
`ERROR: Problem encountered: Gallium driver radeonsi requires libelf`.
`src/amd/common/ac_rtld.c` includes `<gelf.h>` unconditionally and is
compiled into `ac_common` whatever the shader compiler is. `USE_LIBELF`
appears in exactly two places (`ac_rgp.c`, `radv_shader.c` — neither in
radeonsi's own gallium code), but `si_shader_binary.c` and
`si_debug_gfx_compute.c` call `ac_rtld_*` **unguarded**, so deleting the
meson check would only trade a configure failure for a link failure.

`tools/build-mesa.sh` cross-builds libelf from `android_17/external/elfutils`
(already in the tree, already `vendor_available`). Three non-obvious things
made it work:

- **`-include AndroidFixup.h` and `-I bionic-fixup`** — bionic has no
  `libintl.h` and no `error()`. elfutils ships stubs in `bionic-fixup/`, and
  `Android.bp`'s `android:` target block force-includes them. Without this
  *every* file fails on `#include <libintl.h>` — which the first attempt
  swallowed silently, because the compile loop had `2>/dev/null || true`.
  That swallow is gone; a failed file is now fatal.
- **`-DHAVE_CONFIG_H -D_GNU_SOURCE -DNMNES=1000 -D_FILE_OFFSET_BITS=64
  -std=gnu99`**, copied from `elfutils_defaults`. `external/elfutils/config.h`
  is pre-made for Android, so no autoconf run is needed.
- **A two-line `config.h` shim that turns `USE_ZSTD` back off.**
  `elf_strptr()` pulls in `elf_compress.c`, and the tree's `config.h` sets
  `USE_ZSTD 1`; there is no zstd in the NDK sysroot. The shim does
  `#include_next <config.h>` and `#undef USE_ZSTD`. zlib *is* in the sysroot,
  so `USE_ZLIB` stays on.

Do not reach for zink-over-RADV as an escape: RADV's own libelf use is
optional, so it would build, but it trades a known compile problem for an
extra translation layer and a second driver stack to debug.

### AMD gralloc: `-DDRV_AMDGPU` is a dead end

The real `backend_amdgpu` (tiling-aware) does not build and would not work
if it did:

- `dri.c`, which `amdgpu.c` depends on, appears in **no** build file — not
  `Android.bp`, not `Makefile`, not `meson.build`. The link fails on
  `dri_dlopen`, `dri_init`, `dri_query_modifiers`, `dri_close`.
- Adding `dri.c` only moves the problem. `amdgpu.c` does
  `dlopen(DRI_DRIVER_DIR/radeonsi_dri.so)` and resolves
  `__driDriverGetExtensions_radeonsi`. Our `libgallium_dri.so` exports
  **zero** `__driDriverGetExtensions*` symbols — Mesa 26.2 dropped that (still gone in 26.3.3)
  loader ABI — and `DRI_DRIVER_DIR` is never defined anywhere, so the path
  stringizes to a literal. AOSP never intended this backend to be buildable.

The dependency on a backend existing is real though: `drv_backend_list`
matches on the kernel driver name and nothing in it is called `amdgpu`;
`INIT_DUMB_DRIVER(radeon)` is the *pre-GCN* driver, so without something,
gralloc fails at init on any Radeon.

Fix: `INIT_DUMB_DRIVER_WITH_NAME(amdgpu_dumb, "amdgpu")` — the same
dumb-buffer treatment NVIDIA already has. **Linear only, no tiling, no
modifiers.** That is a performance ceiling, not a correctness problem, and it
is the identical ceiling `backend_nouveau` runs under. Tiled allocation on
AMD needs either a minigbm backend ported to Mesa's current API or a
gbm-backed allocator; both are separate work.

### What NVIDIA needs that AMD does not

NVIDIA's blocker was never Mesa. `backend_nouveau` is already in minigbm's
dispatch list, unconditionally, built from `INIT_DUMB_DRIVER(nouveau)` —
linear dumb buffers, no tiling, but it allocates and scans out.

What it needs instead is **GSP firmware**. From Turing onward, display and
memory init live behind the GPU System Processor, and nouveau drives them by
handing it signed firmware. Without that the driver binds and then cannot
light a display — which reads as a nouveau bug and is not one. The blobs are
tens of MB per generation, so they are packed compressed into `gpufw.img` and
passed as a second initrd, not linked through `CONFIG_EXTRA_FIRMWARE`.

Expect NVIDIA to be **slower than AMD**, not equal. nouveau cannot reclock
most cards, so the GPU may sit at boot clocks. That is a driver limitation,
not a port bug, and it should be measured and stated rather than explained
away.

### On a two-GPU machine, check which node is which

`card0` is probe order, not preference. `aopc_select_egl.sh` prefers
integrated over discrete because on a hybrid laptop the panel hangs off the
integrated part, but a desktop with a discrete card driving the monitor
inverts that. If the display comes up blank with a driver bound, that
ordering is the first thing to check.

## 5. Do not do these

- **Do not let init take the two-mount-namespace path on kernel 7.3 or
  newer.** The port runs one mount namespace, and it has to stay that way: a
  second namespace makes init call `unshare(CLONE_NEWNS)`, which on 7.3+ hands
  pid 1's filesystem state to `validate_fs_switch()`, which reverts the shared
  state to nullfs — pid 1's own lookups then fail with ENOENT, every init
  property write is refused and the boot stalls on `servicemanager.ready`.
  The port stays in one namespace because its APEXes are uncompressed
  (`PRODUCT_COMPRESSED_APEX := false`), so apexd can mount them before
  `/data` and `NeedsTwoMountNamespaces()` is false. Re-compressing the APEXes
  would bring the failure back. See `AGENTS.md` and `docs/log.md`.
- **Do not re-import the donor `libwebviewchromium_plat_support.so`
  unpatched.** Its `JNI_OnLoad` starts with an `svc #0x100f` marker that
  Houdini's trampoline answers with garbage; every translated app that opens
  a WebView dies with `Bad JNI version returned from JNI_OnLoad`.
- **Do not reapply `patches/linux-dropped-nouveau/`** (`*.disabled`).
- **Do not rebuild the guest ARM libs from source.** They build wrong or not
  at all; they ship as donor prebuilts.
- **Do not set a global GL version.** `drirc` has no global knob and 300 is
  not a safe default — see [19 — Per-game GL identity spoofing](19-gl-spoofing.md).
- **Do not restore SmartDock.** It left the image on 2026-10-11 and its
  provenance record was deleted with the docs cleanup on 2026-10-25.
- **Do not rename a prebuilt to dodge an error.** A same-**path** prebuilt of
  a source-built lib is an install collision; a same-**name** one is a
  duplicate-module error. Renaming hides the first and leaves the second.
