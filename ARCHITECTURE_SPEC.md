# Android 17 x86_64 Bare-Metal Architecture Specification

> Status: verified 2026-12-12. Lunch target `aopc-trunk_staging-userdebug`
> (real PC hardware — Intel iGPU + AMD — not Cuttlefish, not emulator, not
> Android-x86). Scripts (`tools/*.sh`, `./build.sh`) are the executable truth.
> Cross-refs: `docs/00–16`, `patches/README.md`,
> `config/aopc.fragment`, `AGENTS.md`.

## 1. Executive Overview

This repository (`aosp-aopc-x86_64`) is the **~2 MB port layer** for running
native **Android 17 (Trunk Staging)** on bare-metal x86_64 PCs. Neither
upstream tree is committed — `./build.sh sync` fetches AOSP (`android_17/`,
~350 GB, 1084 projects pinned in `manifests/aosp-android17-pinned.xml`) and
mainline kernel (`linux/`, tag `5e357b17c0c27529e0b1b9f1cf9abac3050b4d6f` =
**v7.3.11** + 21 patches).
Everything this port adds lives in `android_17/device/aopc/`,
`android_17/vendor/{litegapps,termux,x86/fdroid,x86/pclauncher}`,
`android_17/external/mesa3d` (build source, not a fork),
`patches/`, `tools/`, `config/`, `firmware/`, `docs/`, `manifests/`.

Unlike traditional emulator or Android-x86 builds, this architecture integrates:
* **Mainline Linux Kernel (v7.3.11)** — tag `5e357b17c0c27529e0b1b9f1cf9abac3050b4d6f`, built with AOSP
  prebuilt clang (`USE_LLVM=1`, must stay 1). GPU firmware is compiled **into**
  `bzImage` via `CONFIG_EXTRA_FIRMWARE` + `CONFIG_EXTRA_FIRMWARE_DIR="@X86_ROOT@/firmware"`
  (`config/aopc.fragment:213-214`); NVIDIA GSP (61 MB Ada blob vs 24 MB
  bzImage) ships in a **second initramfs**, not the kernel (see `tools/mkdisk.sh`
  GPU-firmware block).
* **Upstream Mesa 3D 26.3.3** (`android_17/external/mesa3d`, in-tree source — Soong's
  `Android.bp` builds only gfxstream/virtio guest modules, so the full GL driver
  is cross-built out-of-tree with meson+NDK per `docs/05-mesa-graphics.md` §4.3
  Option B). Default `DRIVERS=iris,radeonsi,nouveau,virgl,softpipe,zink`,
  `VULKAN_DRIVERS=nouveau` (auto-dropped with zink if no rustc ≥1.82 for NAK),
  `ABIS="x86_64 x86"`. radeonsi builds LLVM-free (`-Damd-use-llvm=false`, ACO
  path); softpipe is the mandatory safety net (only EGL on the image — no
  ANGLE/SwiftShader GL — so no match = zygote `couldn't find an OpenGL ES
  implementation` crash-loop); zink+NVK is the **supported** path on nouveau
  chipsets ≥0x160 (HP GA107 = 0x177; nouveau GL faults GSP type:69 there).
* **Minigbm Gralloc Customization (5 patches)** — `patches/android/external/minigbm/0001–0005`:
  linear-only pc platform, virgl context-before-alloc, amdgpu dumb/GTT backend
  (GEM_MMAP, 256-B stride pad), simpledrm fallback, display-node selection,
  never-hold-DRM-master, mapping-only render-node keep, allocate-on-display-GPU.
* **Mesa patches (12 active, on upstream 26.3.3)** —
  `patches/android/external/mesa3d/0001–0012`: kms_swrast on any KMS device,
  never-hold-DRM-master, softpipe dmabuf import, nouveau R8G8B8A8 display
  target, nouveau no-debug-dump-on-error, per-process display-GPU pick, zink
  dma-buf plane offset, the vendored meson subprojects, AOSP's Soong
  conversion, the zink validation-layer fix, and the per-app `drirc` options
  (`force_gles_version`, `force_gl_version_suffix`, `force_gl_extensions`,
  `EGL_VENDOR`, `EGL_VERSION`, the per-app Vulkan identity) that make a game read
  a phone's GL identity. The tree's Mesa baseline is the `mesa-26.3.3` tarball
  (`4bc4d2e6…` from the `chaotic-cx/mesa-mirror` archive, byte-for-byte the
  upstream release tarball `36d5dd6f…`; pinned in `tools/sync-sources.sh`).
* **Framework / HAL patches** — `frameworks/base` 35 (the AOPC desktop shell's
  SystemUI changes and the key mapper's bridge), `frameworks/native` 20 (the
  SurfaceFlinger composite on the display GPU under PRIME, the mapping engine in
  `libinputflinger`, and the rest of the input stack), `bionic` 3 (the property
  layer), `hardware/interfaces` 1 (audio: built-in-mic address, drop duplicate
  bluetooth.audio VINTF, ALSA card-by-capability), `packages/apps/Launcher3` 7
  (the taskbar, the drawer and the desktop form factor).
  Kernel: **20** (virtio-gpu ABGR/XBGR framebuffer accept, firmware_loader
  fallback-timeout 5 s, the nouveau headless-3D-controller guard restored
  2026-10-07 for the RTX 4060 hybrid, the mt76 tracepoint-class rename, the path
  policy and the armed-app memory answer). Superseded nouveau originals:
  `patches/linux-dropped-nouveau/` 3 (`*.disabled` — history only, stale
  context, do not reapply).
* **Desktop Mode overlays** — `device/aopc/aopc/overlay/.../config.xml`
  (84 lines): `config_isDesktopModeSupported`, `..._DevOptionSupported`,
  `config_enterDesktopByDefaultOnFreeformDisplay`, `config_freeformWindowManagement`,
  wallpaper-behind-windows, `config_cursorWindowSize` 8192 (vs 2048 default),
  plus `default_wallpaper.jpg` (nodpi / sw600dp / sw720dp).
* **GApps** — LiteGapps core `LiteGapps-core-x86_64-17.0-20261001-official.zip`
  → `files.tar.xz` → `x86_64/37/system/{product,system_ext}/`: **native x86_64**
  GMS (`lib/x86_64/*.so`), not ARM-behind-translator, at
  `android_17/vendor/litegapps/`.
* **Termux** (`vendor/termux/`, universal APK w/ `lib/x86_64/*`, platform-signed
  so its shell runs as uid 0) and **F-Droid** (`vendor/x86/fdroid/`, 1.23.2 /
  vc1023052, presigned + `preprocessed:true` so it can self-update).
* **pclauncher (in development, Stage A)** — separate repo cloned by
  `tools/sync-sources.sh` to `vendor/x86/pclauncher`, Soong-built (not a Gradle
  APK import), shipped **alongside** `Launcher3QuickStep`, not instead of it.

---

## 2. High-Level Architecture Mapping

```text
Root repo = port layer (~2 MB versioned; linux/ + android_17/ fetched, not committed)
  build.sh ......... sync | mesa | kernel(+config) | android | image |
                     run | test | usb | logs | clean   (default target:
                     aopc-trunk_staging-userdebug; there is NO iso target)
  tools/ ........... mkdisk.sh, build-mesa.sh, run-qemu.sh, test-vm.sh,
                     sync-sources.sh, write-usb.sh, collect-logs.sh,
                     enable-swap.sh, fetch-apps.sh, frida.sh,
                     stage-aopcui.sh, stage-keymapper.sh,
                     nvprobe.c, vkprobe.c, houdini-*.py, pool-dump.py
  config/ .......... aopc.fragment (merged over b/android-6.12 base)
  firmware/ ........ i915/ MTL (4) + amdgpu/ Raphael (13), built into bzImage
  patches/ ......... linux/ (21) + android/{external/{mesa3d(12),minigbm(6)},
                     frameworks/base(35), frameworks/native(20),
                     hardware/interfaces(1), packages/apps/Launcher3(7),
                     art(1), system/vold(1)}
  manifests/ ....... aosp-android17-pinned.xml (1084 projects)
  docs/00-20 ........ design docs (05-graphics, 03-kernel, 19-gl-spoofing
                     carry the detail)
       |
       +-- linux/ (mainline v7.3.11 tag 5e357b17c0c27529e0b1b9f1cf9abac3050b4d6f + 21 patches -> bzImage)
       |
       +-- android_17/ (~350 GB checkout)
             device/aopc/aopc/ .. target, init rc, fstab, overlays, mesa/
             vendor/litegapps/ ........ native x86_64 GMS (GmsCore, Phonesky,
                                        GSF + 2 sync adapters; XMLs via copy)
             vendor/termux/ ........... platform-signed shell (uid 0)
             vendor/x86/fdroid/ ....... F-Droid 1.23.2 presigned prebuilt
             vendor/x86/pclauncher/ ... desktop launcher (Stage A, alongside)
             packages/apps/Launcher3/ . stock source + 7 patches
             frameworks/base/.../SystemUI/  stock source, unpatched
             external/minigbm/ ........ gralloc + 5 patches
             external/mesa3d/ ......... GL build source + 12 patches
```

---

## 3. Directory & Component Mapping

### 3.1. Kernel Stack
* **Source:** `linux/` — plain git clone (not a manifest project), tag
  `5e357b17c0c27529e0b1b9f1cf9abac3050b4d6f` = **v7.3.11** (stable-tree tag; needs the `stable` remote on a
  fresh clone — `torvalds/linux` has no stable tags). Built with AOSP prebuilt
  clang, `USE_LLVM=1` (must stay 1; Android requires CC_IS_CLANG/AS_IS_LLVM).
* **Config:** `config/aopc.fragment` merged over
  `kernel/configs/b/android-6.12/android-base.config` (the 6.18 fragment is an
  empty placeholder) via `x86_64_defconfig + merge_config + olddefconfig`.
  `./build.sh kernel-config` audits: 9 DROPPED symbols expected on mainline
  (ACK-only ASHMEM/CPU_FREQ_TIMES/DM_DEFAULT_KEY/UID_SYS_STATS/QUOTA2×2 +
  removed SCHED_DEBUG/NF_CT_PROTO_DCCP/NF_CT_PROTO_UDPLITE); anything else is a
  regression. `CONFIG_EXTRA_FIRMWARE_DIR="@X86_ROOT@/firmware"` is expanded via
  a scratch copy (`logs/aopc.fragment.expanded`) — Kconfig does no variable
  expansion, and no absolute path is checked in.
* **Firmware:** `firmware/` — 17 blobs + licences, vendored in git from
  linux-firmware `main` (decompressed; distro ships .zst, kernel needs plain):
  `i915/` MTL set ×4 (2026-08-12, byte-identical to upstream HEAD as of
  2026-10-05) + `amdgpu/` Raphael set ×13 + `dcn_3_1_5_dmcub` (10/13 refreshed
  to upstream HEAD 2026-10-06 after Sep-8 drift; `dcn_3_1_5_dmcub` 178→240 KB).
  Gaps: `rtl_nic/rtl8168h-2.fw` absent → r8169 wired ethernet fails on the HP
  laptop (WiFi unaffected); `fragment:326` references a
  `tools/fetch-firmware.sh` that does not exist.
* **Patches:** `patches/linux/` → `linux/`, applied by
  `./build.sh sync patches` (re-runnable, dedups by git-log subject, hard error
  if a patch neither applies nor reverse-applies). **3 active, sequentially
  numbered:** `0001-drm-virtio-...` + `0002-firmware_loader-...` +
  `0003-drm-nouveau-guard-headless-3D-controllers-against-at.patch` (restored
  2026-10-07 for the i7-14th-gen + RTX 4060 hybrid laptop: consolidates the
  dropped 3-patch series into one — clear `DRIVER_ATOMIC` when no
  `atomic_commit` + skip fbdev setup when `num_crtc==0`, both placed in
  `nouveau_drm_probe()` where no `goto` skips them).
  Superseded originals stay as history in `patches/linux-dropped-nouveau/` ×3
  (`*.disabled`, stale context — do NOT re-apply).

### 3.2. Graphics & Display Stack
* **Mesa builder:** `tools/build-mesa.sh` — cross-builds upstream
  `android_17/external/mesa3d` (in-tree source) out-of-tree with meson + NDK
  into `out/mesa/`, installs as **device prebuilts** under the gitignored
  `android_17/device/aopc/aopc/mesa/` (`mesa/lib64/...` +
  `mesa/lib/...`; recipe versioned, ~20 MB of `.so` not). Defaults:
  `DRIVERS=iris,radeonsi,nouveau,virgl,softpipe,zink`,
  `VULKAN_DRIVERS=nouveau`, `ABIS="x86_64 x86"` (both ABIs required — 64-bit
  Mesa alone renders SF on virgl while every 32-bit app process aborts).
  Ship as `cc_prebuilt_library_shared` (NOT `PRODUCT_COPY_FILES` — the build
  rejects ELF there): `libEGL_mesa` + `libGLESv2_mesa` (`relative_install_path:
  "egl"`, `_mesa` in SONAME so it resolves as `libEGL_${ro.hardware.egl}.so`
  without colliding with the loader), `libgallium_dri` (direct NEEDED on the
  vendor lib path, not dlopened from `dri/`), `vulkan.nouveau` (NVK as Android
  Vulkan HAL in `hw/`; loader ignores ICD json and dlopens
  `vulkan.${ro.hardware.vulkan}.so`). Failed `mesa` builds leave the previous
  `.so` in place and `android` still succeeds — check mesa's own exit code.
  Mesa MUST precede `android` (no `libgallium_dri.so` → Soong stops).
* **Mesa patches:** `patches/android/external/mesa3d/0001–0012` (see §1).
* **Gralloc / Minigbm:** `android_17/external/minigbm/` + 5 patches (§1).
* **GPU selection at boot:** `device/aopc/aopc/aopc_select_egl.sh` (471
  lines) runs as `aopc-select-egl` service (`vendor_shell`, `exec_start` on
  `early-init`, which BLOCKS init until it returns). It inspects
  `/sys/class/drm/` + `/sys/bus/virtio/drivers/virtio_gpu/`, picks display vs
  render (PRIME offload) GPUs by connectors/`boot_vga`, and publishes
  `vendor.aopc.gpu` (→ `ro.hardware.egl` = `mesa`, via init property trigger;
  costs exactly one SF abort per boot — unavoidable with a property trigger),
  `vendor.aopc.vulkan_hal` (→ `ro.hardware.vulkan` = `nouveau` only when the
  render GPU is nouveau, else `pastel`/SwiftShader; NVK would otherwise open,
  enumerate zero devices, and block fallback), and
  `vendor.aopc.hwc.pf_unreliable` (→
  `ro.vendor.hwc.drm.present_fence_not_reliable` = true on virtio-gpu only).
  Critical fix 2026-10-06: sysfs reports `virtio-pci` (transport) while Mesa's
  `droid_filter_device()` matches `virtio_gpu` — the script now maps
  `virtio-pci → virtio_gpu` before publishing, else the VM's only GPU is
  rejected on all 3 EGL retries → swrast `fd=-1` → gralloc import fails →
  5 s texture-abort reboot loop. `frameworks/native` patch 0001 keeps SF
  compositing on the display GPU under PRIME.
* **QEMU result (post-fix):** `renderer: virgl (…RTX 4060…)` host-accelerated
  (was softpipe), 0 rejects/aborts, `./build.sh test` 13/13 PASS, launcher in
  ~82 s. Evidence: `logs/qemu-rootcause-20261006.log`,
  `logs/qemu-test-fix-0503.log`, `out/test/20261006-050342/`.

### 3.3. Device Target & Port Layer
* **Device folder:** `android_17/device/aopc/aopc/` (`device.mk` 1158
  lines, `BoardConfig.mk` 126, `init.aopc.rc` 539, `aopc_select_egl.sh` 471;
  plus `aopc.mk`, `ueventd`, `manifest.xml` + `compatibility_matrix.xml`
  (both intentionally empty — AIDL services ship own fragments; file must exist
  or checkvintf fails), `sepolicy/` (+`private/` for bpffs transitions),
  `audio/`, `media/`, `mesa/` prebuilts, `firmware/`, `display_settings.xml`,
  `external_camera_config.xml`, bring-up helpers `aopc_*.sh` + `aopc_audio_setup.c`
  + `aopc_v4l2_info.c`, `aopc_install.sh`, `README.md`).
* **`device.mk`** — `Launcher3QuickStep` (explicit `PRODUCT_PACKAGES`; inherited
  via `handheld_system_ext.mk` so it needs requesting, else no home app),
  5 GMS APKs (`GmsCore Phonesky GoogleServicesFramework
  GoogleCalendarSyncAdapter GoogleContactsSyncAdapter`) + `Termux` + F-Droid
  import, Mesa/media/audio/camera/display packages, ~60 LiteGapps XML/jar
  `PRODUCT_COPY_FILES`, `aopc_*.sh` installs. No per-chip WiFi HAL — deliberate:
  wpa_supplicant/nl80211 + wificond cover scan/connect/WPA2-3; `BOARD_WLAN_DEVICE
  := desktop` links nothing (no such module), `android.hardware.wifi-service`
  fallback returns NOT_SUPPORTED.
* **`BoardConfig.mk`** — `TARGET_ARCH x86_64` + `TARGET_2ND_ARCH x86` (both
  ABIs), `TARGET_NO_BOOTLOADER/KERNEL/RECOVERY=true` (GRUB on ESP loads
  bzImage+ramdisk directly, docs/11-image-installer.md option A), no AVB/A-B, product+system_ext
  folded into `/system` (disk needs 3 partitions not 5), ext4 (writable for
  bring-up), system 6 GiB / vendor 2 GiB, `BOARD_USES_METADATA_PARTITION=true`
  (else first-stage init dies switching root), SwiftShader Vulkan + ANGLE
  fallback (`TARGET_VULKAN_SUPPORT/USES_VULKAN`), NL80211 supplicant.
* **`init.aopc.rc`** — `mount_all --early/--late` (`/data` never mounts
  without the device's own commands), `aopc-select-egl` service, Vulkan HAL relay
  (`vendor.aopc.vulkan_hal → ro.hardware.vulkan`), `ro.hardware.egl` trigger,
  `present_fence_not_reliable` per-GPU, stay-awake/debug/dump services. Guest
  runs `selinux=permissive` (kmsg-verified; README "enforcing" is stale).
* **`fstab.aopc`** — GPT PARTNAME by-name mounts
  (`CONFIG_EFI_PARTITION=y` required): system+vendor ro `first_stage_mount` at
  `/system`+`/vendor` (NOT `/` — system-as-root unsupported; ramdisk stays
  root, then execs `/system/bin/init`), `/metadata` first-stage (aconfig flag
  storage; missing → system_server flag crash-loop), `/data` latemount
  (`errors=panic`, quota). Boot device located by
  `androidboot.boot_part_uuid=<ESP PARTUUID>` (topology-independent; the
  `boot_devices=` sysfs path would hardcode QEMU virtio-blk and break NVMe/AHCI).
* **Overlays:** `overlay/frameworks/base/core/res/res/values/config.xml`
  (84 lines) — `config_isDesktopModeSupported` +
  `..._DevOptionSupported` + `config_enterDesktopByDefaultOnFreeformDisplay` +
  `config_freeformWindowManagement`, internal display hosts desktop,
  wallpaper-behind-windows, `config_cursorWindowSize` 8192 KB (8 MB vs 2 MB
  default), + `default_wallpaper.jpg` ×3 densities.
* **Silent-failure traps:** wrong `ANDROID_TARGET` succeeds into
  `out/target/product/<other>` — check `TARGET_PRODUCT` line +
  `out/target/product/aopc/` freshness; `./build.sh` unsets/unaliases
  grep shims (agent `grep --color`/ugrep wrappers break
  `product_config.mk`); interrupted `repo sync` leaves empty trees (`sync
  verify` repairs); `soong_build` OOMs ~28 GB on 31 GB RAM — needs swap,
  `JOBS=8`, `GOMEMLIMIT` unset; never `-j$(nproc)`, max `-j16`, one build at a
  time.

---

## 4. Key System Apps & Modifications Mapping

When making modifications for the Android 17 x86_64 build, locate the relevant source files and patch locations below:

### 4.1. Launcher3 / Taskbar / Desktop Launcher
* **Source:** `android_17/packages/apps/Launcher3/` (present, unmodified — no
  upstream edits; patch dir is the mechanism, kept clean).
* **Patches:** `patches/android/packages/apps/Launcher3/` ×2:
  `0001-taskbar-null-check-mControllers-before-reading-cueBa.patch` (at
  sw800dp+ Launcher3 takes its taskbar path and NPEs in
  `TaskbarNavButtonController.onRecentsButtonLayoutChanged` → home never
  appears; at 240 dpi the panel reports sw533dp → phone layout works) +
  `0002-desktop-form-factor-enable-desktop-mode-in-launcher.patch`.
* **Installed module:** `Launcher3QuickStep` (`PRODUCT_PACKAGES` in
  `device.mk:646+`; inherited via `handheld_system_ext.mk`, not droppable by
  deleting a line — explicit request needed, else no home app). Third-party
  PcLauncher removed 2026-10-05. `app_widgets` feature must be declared or
  `CustomWidgetManager` NPE crash-loops the launcher (`device.mk:401+`).
* **pclauncher (Stage A, in development):** separate repo at
  `vendor/x86/pclauncher` (Soong-built from source — `Android.bp`,
  Gradle files, `app/ core/ feature/ platform/`), shipped ALONGSIDE
  Launcher3QuickStep; its HomeActivity declares `CATEGORY_LAUNCHER` +
  `CATEGORY_HOME` so Android asks which home to use.
* **Rule:** out-of-tree edits live as `git format-patch` files under
  `patches/android/<manifest path>/` (NNN-sequential per dir); apply via
  `./build.sh sync patches`. No edits inside AOSP projects without an explicit
  in-session request; no `repo` state changes / branch switches / write ops in
  AOSP projects.

### 4.2. SystemUI — stock, unpatched
* **Source:** `android_17/frameworks/base/packages/SystemUI/`. There is **no**
  `patches/android/frameworks/base/` directory — no SystemUI patch exists in
  this tree. Any future SystemUI edit must be added as
  `patches/android/frameworks/base/NNNN-*.patch` (manifest path =
  destination) and applied with `./build.sh sync patches`.
* Covers taskbar/nav, status bar + QS shade, keyguard on desktop.

### 4.3. Settings App — stock
* **Source:** `android_17/packages/apps/Settings/`. No patch dir exists for it;
  desktop toggles / resolution / HW info ride on the framework overlay (§3.3),
  not on Settings edits.

### 4.4. Core Frameworks (frameworks/base + frameworks/native)
* **Sources:** `android_17/frameworks/base/` (WM policy, cutouts, kbd/mouse,
  cursor) + `android_17/frameworks/native/` (1 patch:
  `0001-surfaceflinger-composite-on-the-display-GPU-under-PR.patch` —
  keeps SF on the display GPU under PRIME render offload).
* **Overlay:** `device/aopc/aopc/overlay/frameworks/base/` (§3.3).
* **Audio HAL picks:** `patches/android/hardware/interfaces/` ×3 — built-in-mic
  address kept, duplicate `bluetooth.audio` VINTF fragment dropped, ALSA card
  by capability (one image across machines). Audio bring-up notes: card comes
  up muted → `aopc_audio_setup` vendor binary unmutes (shell/`/dev/snd` neverallow
  blocks a script); `rtl_nic/rtl8168h-2.fw` gap breaks r8169 wired (see §3.1).

---

## 5. Google Apps (GApps) Integration

### 5.1. Location & Source
* **Dir:** `android_17/vendor/litegapps/` — `Android.bp` + `system/`.
* **Payload:** `LiteGapps-core-x86_64-17.0-20261001-official.zip` →
  `files/files.tar.xz` → `x86_64/37/system/{product,system_ext}/`. **Native
  x86_64** (`lib/x86_64/*.so`), no ARM translator. `du` = **341 MB, 49 files**
  on disk (`device.mk` comment says "48 files" — stale by one); product and
  system_ext fold into `/system` (`BoardConfig.mk:37-38`), so the payload maps
  1:1 with no relocation.

### 5.2. Core Components Installed
1. **GmsCore** (Play Services): `system/product/priv-app/GmsCore/`
2. **Phonesky** (Play Store): `system/product/priv-app/Phonesky/`
3. **GoogleServicesFramework** + **GoogleCalendarSyncAdapter** +
   **GoogleContactsSyncAdapter** (all 5 are `PRODUCT_PACKAGES` in
   `device.mk:1147-1151`; GSF jar also ships as
   `system/product/framework/com.google.android.dialer.support.jar`)
4. **XMLs + jar via `PRODUCT_COPY_FILES`** (`device.mk:1097-1145`, ~60 lines):
   `product/etc/{permissions,sysconfig,default-permissions,preferred-apps}/`
   (incl. `privapp-permissions-google*.xml` — required, not optional) +
   `system_ext/etc/permissions/*.xml` + the dialer-support jar.
5. **Not GMS, same mechanism:** `Termux` (`vendor/termux/`, universal APK w/
   `lib/x86_64/*`, `certificate: "platform"` so shell = uid 0) and F-Droid
   (`vendor/x86/fdroid/F-Droid.apk`, 1.23.2/vc1023052, `presigned` +
   `preprocessed:true` so self-updates keep working).

### 5.3. Build Rules & Signing (`device.mk` + `vendor/*/Android.bp`)
* APKs canNOT go in `PRODUCT_COPY_FILES` (`build/make/core/Makefile:97` →
  "use BUILD_PREBUILT instead"; Soong's successor is `android_app_import`,
  as in `packages/apps/Car/DialerPrebuilt/Android.bp`). Each APK is a module
  in its `Android.bp`, added by name to `PRODUCT_PACKAGES`; XMLs/jars stay as
  copies (restriction is APKs-only).
* **GMS: `presigned: true`, NO `certificate:` — deliberate, both directions
  verified by building:** (1) `certificate: "platform"` makes Soong RE-SIGN
  with the AOSP platform key (measured: 1 Google META-INF sig → 0, re-signed)
  → `GooglePlayServicesUtil: ... signature is invalid`, Finsky
  `ERR_AUTHENTICATION_FAILED`, no device identifier; (2) deleting the property
  fails the build — `app_import.go:425-430` enforces exactly one of
  `certificate | presigned | default_dev_cert` (`default_dev_cert` = AOSP test
  key, equally wrong). `presigned` keeps Google's signature intact.
* **Termux is the opposite:** `certificate: "platform"` REQUIRED (no
  inter-APK signature checks to break; platform key = uid-0 shell, reach to
  `/data/data/com.termux`, privileged `pkg`). **F-Droid is presigned** (must
  keep Ciaran Gultnieks cert `43238d51...` or store updates stop installing)
  + `preprocessed: true` (targetSdk 30 → APK Sig v2 covers whole archive;
  Soong repack would wreck it).

---

## 6. Build Flow, Images, Run, Test

Order matters: **sync → mesa → kernel → android → image → run**.
`mesa` is REQUIRED before `android` (no `libgallium_dri.so` → Soong stops).
Full build 2026-10-06: 216,494 targets, 0 errors, 4h45m; boots to Launcher on
Meteor Lake / Alder Lake / Kaby Lake R (`sys.boot_completed` ~3.5 min, Mesa
iris GLES 3.2, zero aborts; capture `/run/media/lenovo/Dev/logs/bootlog.txt`).

| Step | Command | Notes / env |
|---|---|---|
| sync | `./build.sh sync [aosp\|kernel\|patches\|verify]` | `JOBS=32`, `REFERENCE=<path>` (borrow objects, minutes not days). `verify` repairs empty trees after interrupted sync. No SSH key on this host — global `https://github.com/` rewrite for `git@github.com:` required. |
| mesa | `./build.sh mesa` | `DRIVERS`, `VULKAN_DRIVERS`, `ABIS`, `BINDGEN`. Host deps: llvm/clc/spirv/clang dev pkgs (installed). python 3.14 host vs 3.11 for AOSP (`~/.local/bin/py311/python3` first on PATH). Check mesa's OWN exit code (stale `.so` trap). |
| kernel | `./build.sh kernel [kernel-config]` | `JOBS` capped at 16. `USE_LLVM=1` mandatory. Refreshing `firmware/` → kernel rebuild + image. |
| android | `./build.sh android` | `ANDROID_TARGET` default pc combo. `JOBS=8` here; `soong_build` needs swap + `GOMEMLIMIT` unset. |
| image | `./build.sh image` | `DISK_SIZE_MB=14336` (14 G), `SYSTEM_MB=6144` (4096 measured min), `VENDOR_MB=2048`, `METADATA_MB=64`, `GRUB_DEFAULT=2` verbose (the default) / 0 quiet / 1 mitigations-off, `KERNEL_EXTRA_ARGS`. Rootless (no loop/mount/sudo): sgdisk+dd+mtools+e2fsprogs+grub2-mkstandalone. ESP PARTUUID `9d4ae3f2-…-000000000001` = `androidboot.boot_part_uuid`. GRUB_TIMEOUT 20 (was 5, user's in-flight change). `COMPRESS=1` → `android-pc.img.zst` (`-3`; `unzstd` to restore). |
| iso | `./build.sh iso` | `ISO_USERDATA_MB=1024`, `ISO_LABEL`. GPT-hybrid "dd-able" ISO 4.1 GB: ext4s trimmed to fs size, `resize2fs -M` (system 6G→2.2G, vendor 2G→351M), xorriso `-append_partition` ×5 + `-appended_part_as_gpt`, python PARTNAME/PARTUUID patch + GPT CRC32 recompute. UEFI + USB-stick only — optical can NEVER work (`sr.c:657` `GENHD_FL_NO_PART`, no by-name on /dev/sr0). Bliss `bootable/aaropa` (files-on-ISO9660 + loop initrd) not reusable without upstream init patches. Verified: `DISK=android-pc.iso ./build.sh test` 13/13 PASS (launcher 71 s); `out/test/20261006-131542/`, `logs/mkiso-*.log`, `logs/iso-test-20261006-1315.log`. |
| run | `./build.sh run` / `qemu.sh` | `GPU=virgl` (verified, rendered launcher), `DISPLAY_MODE=auto\|gtk\|vnc\|none` (Wayland host: `GDK_BACKEND=x11` for GTK; `vnc` over SSH), `ADB_PORT=5555` (host fwd; guest port is `persist.adb.tcp.port`, 33445 in captures), `CPUS=8 MEM=8G`. Virtio-console logcat/kmsg (`hvc0/hvc1`), NOT 16550 UART (loglevel-7 UART starves guest → watchdog). Runtime in `out/disk/` (`logcat.txt kmsg.txt screencap.raw qmp.sock`). QMP `screendump` always black on GL scanout — use `screencap.raw`/VNC. Second VM fails naming the PID that holds ADB_PORT; `ps`+`kill <pid>`, never `pkill -f` (matches own shell). |
| test | `./build.sh test` | `TIMEOUT=600`; asserts launcher resumed (13/13 PASS). |
| usb/logs | `./build.sh usb /dev/sdX` / `logs [/dev/sdX]` | `--wipe-data`, `--dry-run`. |
| clean | `./build.sh clean` | Does NOT touch `android_17/out/` (1 h rebuild) — manual + deliberate. |

Host (Fedora 44, 24T/31 GB/120 GB free): **`dnf`, never `apt`**; 120 GB fits
incremental only (fresh full needs ~+200 GB); zram 8G + file swap (`chattr +C`
before `fallocate` on btrfs or EINVAL); `~/.local/aosp-deps` absent (script
falls back to system tools); Mesa vs Soong need DIFFERENT bindgen versions
(`BINDGEN=~/.cargo/bin/bindgen` 0.73.2 for Mesa; never overwrite
`out/soong/.../bin/bindgen`).
Long jobs: `setsid … < /dev/null > logs/<name>.log 2>&1 &`; never
delete/overwrite logs — date-suffix new ones; report failures verbatim
(log tail + artifact listing).

---

## 7. Verified State, Open Gaps, Rules

**Verified 2026-10-06:** full build 216,494 targets / 0 errors; boots to
Launcher on 3 Intel generations; ISO path 13/13 PASS; QEMU virgl path 13/13
PASS (launcher ~82 s); Mesa `git-56273679a5` CAMDBG-free; amdgpu FW at upstream
HEAD + `bzImage #3` + image rebuilt. Artifacts: `linux/arch/x86/boot/bzImage`,
`android_17/out/` (125 GB), `android-pc.img` (15 GB root, gitignored),
`android-pc.iso` (4.1 GB, gitignored via `*.iso`).

**Uncommitted in-flight changes (user's — do NOT commit/fix/revert):**
Launcher3QuickStep replacing PcLauncher; LiteGapps GMS (`presigned`, no
`certificate:` — deliberate); Termux platform-signed (uid-0 shell); 3 nouveau
kernel patches in `patches/linux-dropped-nouveau/` (dropped, don't reapply);
`mkdisk.sh` GRUB_TIMEOUT 5→20.

**Known gaps:** `rtl_nic/rtl8168h-2.fw` missing (r8169 wired fails, WiFi OK);
`fragment:326` → nonexistent `tools/fetch-firmware.sh`; `simple`/`plain` QEMU
GPU modes untested post-fix; nouveau guard 0003 needs a boot verdict on the
RTX 4060 hybrid (oops gone = upstream covers it, keep as belt-and-braces;
oops present = patch earns its place — either way report kmsg);
`device.mk` "48 files" comment vs 49 on disk; `docs/index.md` +
root `README.md` stale (kernel 7.2-rc6 / "one patch" / AMD-gralloc-blocked /
"enforcing" SELinux); `BoardConfig.mk:19` `~/amar/x86/linux` path stale.

**Rules:** port layer (`device/aopc`, `vendor/*`, `tools/`, `patches/`) is the
user's work area; NO edits inside upstream trees (`frameworks/ system/
packages/ kernel/ external/ vendor/…` — note: AOSP `vendor/`) without an
explicit in-session request; no `repo` state changes / branch switches / git
write ops in AOSP projects; no destructive commands (`rm -rf out/|.repo/`,
`git clean -fdx`, `make clobber`) without approval; no `sudo` for builds (only
`dnf install`); never disable SELinux; logs live in `logs/` (gitignored) +
`/run/media/lenovo/Dev/logs/` (hardware `bootlog.txt` success,
`bootlog.prev.txt` QEMU crash loop, `kmsg.txt props.txt screencap.png`); build
staging + QEMU runtime in `out/` (gitignored: `out/mesa/`, `out/disk/`,
`out/test/`); `demo/` + `open_wallpapers/` + SuperTuxKart benches out of scope for this
spec (the raw bench captures were removed in the 2026-10-25 docs cleanup).
