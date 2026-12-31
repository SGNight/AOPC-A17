# Roadmap and current state

This page describes AOPC's current state and open items. Earlier revisions
contained a forward plan for phases 0-8; those phases are done or superseded,
and the still-valid technical conclusions are kept below.

When this page and `AGENTS.md` or the scripts disagree, the scripts win; see
[troubleshooting](13-troubleshooting.md).

Last reviewed: 2026-10-25.

## Phase status

| Phase | Subject | State |
|---|---|---|
| 0 | Baseline: AOSP sync, kernel clone, PC dependencies | Done |
| 1 | Cuttlefish reference build | Skipped by design; AOPC targets real hardware |
| 2 | Kernel: config, patches, firmware | Done; v7.3.11, 25 patches |
| 3 | Device target, boot to shell | Done |
| 4 | Boot to UI, SwiftShader first | Done, then replaced by Mesa GLES on Intel |
| 5 | minigbm and Intel GPU | Done; `iris` builds and runs on hardware |
| 6 | One image for every desktop GPU | Built; not hardware-verified on AMD and NVIDIA |
| 7 | HAL long tail | Partial; audio, WiFi, and Bluetooth pending; SELinux permissive |
| 8 | Hardening: AVB, A/B, OTA, CTS/VTS | Not started |

The decision that kept the project schedulable was phase 4 before phase 5:
boot a software-rendered UI before touching Mesa, and do not let graphics block
the rest. That guidance still applies.

## Open items, highest value first

### Verify the latest image on hardware

The live machine runs an older image. The 5-entry `drirc`, the `aopc_seed.sh`
redirect, and the aopc-ui audit fixes exist in the image only. Claims marked
"not verified on hardware" wait on flashing the current image.

### Unity cold-start stall

Angry Birds 2, Among Us, and Shadow Fight 2 sit at about 800% CPU with a black
window, then ANR with `Input dispatching timed out ... Waited 5000ms for
MotionEvent`. The main thread is busy inside `libhoudini.so` without a blocking
syscall: it is executing translated ARM code, not waiting on the GPU.

- The input leash for translated apps is 10 minutes
  (`ActivityRecord.TRANSLATED_APP_DISPATCHING_TIMEOUT_MILLIS = 600000`), not
  30 seconds. `aopc-translated-app-leash-10min.patch` supersedes the value in
  `aopc-anr-leash-for-translated-apps.patch`. An ANR reporting `Waited 5000ms`
  means the leash did not reach that app. Both patches define the same
  constant, so the effective value depends on patch order; merge them.
- Warm starts are fine: Among Us displayed in 1.765 seconds on relaunch.
- Every ANR was triggered by `source=MOUSE action=HOVER_MOVE`, a mouse hover
  that a touchscreen would not generate.
- Mesa's on-disk shader cache is off by default on Android, not broken.
  `external/mesa3d/src/util/disk_cache_os.c:1017` sets `disable_by_default =
  true` under `DETECT_OS_ANDROID`. The 2026-10-23 experiment never cleared the
  DISABLE flag, so no cache was created. No rebuild is needed:
  `setprop debug.mesa.shader.cache.disable false` plus
  `debug.mesa.shader.cache.dir` is the fix. Unity does not persist a shader
  cache on GLES.

### Phase 6 hardware verification

`iris`, `radeonsi`, `nouveau`, `virgl`, `softpipe`, and `zink` all build into
one `libgallium_dri.so`, but only the Intel path has been booted. The test
machine has an AMD Raphael iGPU at `17:00.0` and an NVIDIA GA104 at `01:00.0`.
Boot and check `dumpsys SurfaceFlinger | grep GLES`: it should name `radeonsi`
on AMD and `nouveau` on NVIDIA. SurfaceFlinger not crash-looping is the gralloc
test.

### Phase 7: HAL long tail

- SELinux is permissive. Enforcing is the gate on everything else being real.
- Audio: SOF firmware (`sof-tgl.ri`) and topology
  (`sof-hda-generic-2ch.tplg`) are staged; the AIDL audio HAL is not wired.
- Bluetooth: the MT7922 radio needs `mt7921e` for WiFi plus BT firmware;
  without it the radio never appears.
- WiFi: `iwlwifi` firmware modules ship in a deliberately narrow list.
- Camera: an external HAL exists and declares `camera.external`;
  `android.hardware.camera` is deliberately not claimed because there is no
  built-in sensor.
- Power, battery, lid, and suspend/resume are untested and cannot be validated
  in a VM.

### CLI bridge

`persist.aopc.nb.cli` is not in the last image (`strings ... | grep -c` on
`libandroid_runtime.so` returns 0). Setting the property changes nothing, and
an arm64 load still dies with
`is for EM_AARCH64 (183) instead of EM_X86_64 (62)`. It needs a rebuild.

Before spending a rebuild, check the app's `lib/x86_64/`. An app shipping its
own x86_64 libraries needs no bridge; see
[ARM compatibility](20-arm-compat.md).

### Housekeeping

- `android_17/vendor/` is git-ignored; only recipe files are force-tracked.
  `git ls-files | grep -cE '\.(apk|jar|zip)$'` is 0. LiteGapps GMS is local-only
  and unrecoverable if deleted.
- The mouse pointer in QEMU was never confirmed visible; the guest enumerates
  `QEMU QEMU USB Mouse` as `Sources: MOUSE`.

## Sequenced next actions

1. Flash the current image and re-run the hardware checks.
2. Measure translated-app cold start: confirm whether the leash reaches the
   app, and whether the `HOVER_MOVE`-triggered ANR disappears on a
   touchscreen-equivalent input path.
3. Rebuild Mesa with `util/disk_cache` intact under `-Dplatforms=android` and
   confirm with `MESA_SHADER_CACHE_SHOW_STATS=1` that files are written.
4. Boot the image on the AMD and NVIDIA machines to close phase 6.
5. Audio and Bluetooth, then SELinux enforcing.
6. Only then phase 8: AVB/dm-verity, dynamic partitions, A/B, OTA, CTS/VTS.

## Technical conclusions that remain true

### radeonsi is not LLVM-bound

`meson.build:57` defines `amd_with_llvm = with_llvm.allowed() and
get_option('amd-use-llvm')`, so the LLVM requirement is conditional. With
`#if !AMD_LLVM_AVAILABLE`, `radeonsi/si_pipe.c:663` sets `use_aco = 1` on every
shader stage. ACO is Mesa's own AMD backend and needs no LLVM. Passing
`-Damd-use-llvm=false` with `-Dllvm=disabled` gives a working radeonsi.

The real dependency is libelf, not LLVM:
`ERROR: Problem encountered: Gallium driver radeonsi requires libelf`.
`src/amd/common/ac_rtld.c` includes `<gelf.h>` unconditionally and is compiled
into `ac_common` regardless of shader compiler. `USE_LIBELF` appears in only two
places (`ac_rgp.c`, `radv_shader.c`), neither in radeonsi's own Gallium code,
but `si_shader_binary.c` and `si_debug_gfx_compute.c` call `ac_rtld_*`
unguarded. Deleting the meson check only trades a configure failure for a
link failure.

`tools/build-mesa.sh` cross-builds libelf from
`android_17/external/elfutils`, already in the tree and `vendor_available`.
Three details make it work:

- `-include AndroidFixup.h` and `-I bionic-fixup`: bionic lacks `libintl.h`
  and `error()`. elfutils ships stubs in `bionic-fixup/`, and its `Android.bp`
  force-includes them. Without this every file fails on `#include <libintl.h>`.
  The first attempt hid this because the compile loop had
  `2>/dev/null || true`; that swallowing is gone and a failed file is fatal.
- `-DHAVE_CONFIG_H -D_GNU_SOURCE -DNMNES=1000 -D_FILE_OFFSET_BITS=64
  -std=gnu99`, copied from `elfutils_defaults`. `external/elfutils/config.h` is
  pre-made for Android, so no autoconf run is needed.
- A two-line `config.h` shim turning `USE_ZSTD` back off: `elf_strptr()` pulls
  in `elf_compress.c`, and the tree's `config.h` sets `USE_ZSTD 1`, but the
  NDK sysroot has no zstd. The shim does `#include_next <config.h>` and
  `#undef USE_ZSTD`. zlib is in the sysroot, so `USE_ZLIB` stays on.

Do not use zink over RADV as an escape. RADV's libelf use is optional, so it
would build, but it adds a translation layer and a second driver stack to
debug.

### AMD gralloc: `-DDRV_AMDGPU` is a dead end

The real tiling-aware `backend_amdgpu` does not build and would not work if it
did:

- `dri.c`, which `amdgpu.c` depends on, appears in no build file: not
  `Android.bp`, not `Makefile`, not `meson.build`. The link fails on
  `dri_dlopen`, `dri_init`, `dri_query_modifiers`, and `dri_close`.
- Adding `dri.c` only moves the problem. `amdgpu.c` does
  `dlopen(DRI_DRIVER_DIR/radeonsi_dri.so)` and resolves
  `__driDriverGetExtensions_radeonsi`. AOPC's `libgallium_dri.so` exports no
  `__driDriverGetExtensions*` symbols; Mesa 26.2 dropped that loader ABI, still
  absent in 26.3.3. `DRI_DRIVER_DIR` is never defined, so the path stringizes
  to a literal. AOSP never intended this backend to be buildable.

A backend must exist because `drv_backend_list` matches the kernel driver name
and nothing in it is called `amdgpu`. `INIT_DUMB_DRIVER(radeon)` is the pre-GCN
driver, so without something gralloc fails at init on any Radeon.

The fix is `INIT_DUMB_DRIVER_WITH_NAME(amdgpu_dumb, "amdgpu")`, the same
dumb-buffer treatment NVIDIA already has: linear only, no tiling and no
modifiers. That is a performance ceiling, not a correctness problem, and it is
the same ceiling `backend_nouveau` runs under. Tiled allocation on AMD needs a
minigbm backend ported to Mesa's current API or a gbm-backed allocator; both
are separate work.

### What NVIDIA needs that AMD does not

NVIDIA's blocker was never Mesa. `backend_nouveau` is already in minigbm's
dispatch list unconditionally, built from `INIT_DUMB_DRIVER(nouveau)`: linear
dumb buffers, no tiling, but it allocates and scans out.

What NVIDIA needs is GSP firmware. From Turing onward, display and memory init
live behind the GPU System Processor, and nouveau drives them by handing it
signed firmware. Without it the driver binds and cannot light a display, which
looks like a nouveau bug. The blobs are tens of MB per generation, so they are
packed compressed into `gpufw.img` and passed as a second initrd rather than
linked through `CONFIG_EXTRA_FIRMWARE`.

Expect NVIDIA to be slower than AMD. nouveau cannot reclock most cards, so the
GPU may sit at boot clocks. That is a driver limitation, not an AOPC bug, and
should be measured and reported.

### Two-GPU machines: check node order

`card0` is probe order, not preference. `aopc_select_egl.sh` prefers integrated
over discrete because on a hybrid laptop the panel hangs off the integrated
GPU. A desktop where the discrete card drives the monitor inverts that. If the
display is blank with a driver bound, check that order first.

## Do not do these

- Do not let init take the two-mount-namespace path on kernel 7.3 or newer.
  AOPC runs one mount namespace and must keep it that way: a second namespace
  makes init call `unshare(CLONE_NEWNS)`, which on 7.3+ hands pid 1's filesystem
  state to `validate_fs_switch()`, reverting the shared state to nullfs. Pid 1
  lookups then fail with ENOENT, init property writes are refused, and boot
  stalls on `servicemanager.ready`. AOPC stays in one namespace because its
  APEXes are uncompressed (`PRODUCT_COMPRESSED_APEX := false`), so apexd mounts
  them before `/data` and `NeedsTwoMountNamespaces()` is false. Re-compressing
  the APEXes brings the failure back. See `AGENTS.md` and `docs/log.md`.
- Do not re-import the donor `libwebviewchromium_plat_support.so` unpatched. Its
  `JNI_OnLoad` starts with an `svc #0x100f` marker that Houdini's trampoline
  answers with garbage; every translated app opening a WebView dies with
  `Bad JNI version returned from JNI_OnLoad`.
- Do not reapply `patches/linux-dropped-nouveau/` (`*.disabled`).
- Do not rebuild the guest ARM libraries from source. They build wrong or not
  at all; they ship as donor prebuilts.
- Do not set a global GL version. `drirc` has no global knob, and 300 is not a
  safe default; see [GL spoofing](19-gl-spoofing.md).
- Do not restore SmartDock. It left the image on 2026-10-11.
- Do not rename a prebuilt to dodge an error. A same-path prebuilt of a
  source-built library is an install collision; a same-name one is a
  duplicate-module error.
